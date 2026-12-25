"""Exchange rates: foreign charges in EGP, with the card's foreign purchase fee.

Rates come from the Central Bank of Egypt's page of average market rates (nine
currencies). For other currencies, or when that page can't be read, they come
from a free public rate service, and the user is told so. They are kept per day
in fx_rates.json next to the databases, so an old message uses its own day's rate.

Every result is an estimate: a bank converts at its own rate on the day it
settles the purchase. The user can put in the real amount later.

    python3 -m features.fx        try both sources from this machine
"""
from __future__ import annotations

import html
import json
import logging
import math
import os
import re
import tempfile
import threading
import time
import urllib.error
import urllib.request
from datetime import date, datetime, timedelta

CBE_URL = "https://www.cbe.org.eg/en/economic-research/statistics/exchange-rates"
OTHER_URL = "https://open.er-api.com/v6/latest/USD"
SOURCES = {"cbe": {"name": "Central Bank of Egypt", "url": CBE_URL},
           "other": {"name": "Exchange Rate API", "url": "https://www.exchangerate-api.com"}}
# The name as the Central Bank writes it → (code, how many units its rate is for).
CBE_NAMES = {"us dollar": "USD", "euro": "EUR", "pound sterling": "GBP", "swiss franc": "CHF", "japanese yen": "JPY",
             "saudi riyal": "SAR", "kuwaiti dinar": "KWD", "uae dirham": "AED", "chinese yuan": "CNY"}
AGENT = "AlphaAssets/1.0 (self-hosted personal finance app; one request a day)"   # say who asks; never pose as a browser
KEEP_DAYS = 800
NEAR_DAYS = 7          # a rate this close is used without asking (weekends, holidays)
RETRY = 6 * 3600
JUMP = 0.20            # a bigger change than this in one step needs the second source to agree
CODE = re.compile(r"[A-Z]{3}")

_lock = threading.RLock()
_path: str | None = None
_cache: dict | None = None
_state = {"tried": 0.0, "error": "", "thread": None}
log = logging.getLogger("wfa.fx")


class FxError(Exception):
    pass


# ── reading the sources ─────────────────────────────────────────────────────

def _get(url: str) -> str:
    request = urllib.request.Request(url, headers={"User-Agent": AGENT, "Accept": "text/html,application/json"})
    try:
        with urllib.request.urlopen(request, timeout=20) as response:
            return response.read(2_000_000).decode("utf-8", "replace")
    except (urllib.error.URLError, OSError, ValueError) as exc:
        raise FxError(f"no answer ({getattr(exc, 'code', None) or getattr(exc, 'reason', exc)})") from None


def parse_cbe(page: str) -> tuple[str, dict[str, list[float]]]:
    """(day, {code: [buy, sell]}) in EGP for one unit, from the Central Bank's page."""
    text = re.sub(r"<(script|style)\b.*?</\1>", " ", page, flags=re.S | re.I)
    stated = re.search(r"Average\s+Market\s+Rate\s+in\s+EGP\s+(\d{1,2}\s+[A-Za-z]{3,9}\s+\d{4})",
                       html.unescape(re.sub(r"<[^>]+>|\s+", " ", text)), re.I)
    if not stated:
        raise FxError("the page was refused or has changed")
    for fmt in ("%d %b %Y", "%d %B %Y"):
        try:
            day = datetime.strptime(re.sub(r"\s+", " ", stated[1]), fmt).date()
            break
        except ValueError:
            continue
    else:
        raise FxError("the page's date can't be read")
    rates = {}
    for row in re.findall(r"<tr\b.*?</tr>", text, re.S | re.I):
        cells = [html.unescape(re.sub(r"<[^>]+>|\s+", " ", c)).strip()
                 for c in re.findall(r"<td\b[^>]*>(.*?)</td>", row, re.S | re.I)]
        if len(cells) != 3:
            continue
        named = re.fullmatch(r"([A-Za-z ]+?)\s*(\d+)?", re.sub(r"\s+", " ", cells[0]))
        code = CBE_NAMES.get(named[1].lower()) if named else None
        try:
            buy, sell = (float(c.replace(",", "")) / int(named[2] or 1) for c in cells[1:])
        except (TypeError, ValueError, ZeroDivisionError):
            continue
        if code and math.isfinite(buy + sell) and 0 < buy <= sell <= buy * 1.1:
            rates[code] = [round(buy, 6), round(sell, 6)]
    if "USD" not in rates:
        raise FxError("the page has no US dollar rate")
    return day.isoformat(), rates


def parse_other(body: str) -> tuple[str, dict[str, list[float]]]:
    try:
        data = json.loads(body)
        rates, stamp = data["rates"], int(data["time_last_update_unix"])
        egp = float(rates["EGP"])
        if data["result"] != "success" or not (math.isfinite(egp) and egp > 0):
            raise ValueError
        out = {code: [round(egp / v, 6)] * 2 for code, v in rates.items()
               if CODE.fullmatch(code) and code != "EGP" and isinstance(v, (int, float)) and math.isfinite(v) and v > 0}
        out["USD"]   # it must be there
    except (KeyError, TypeError, ValueError, AttributeError):
        raise FxError("the answer can't be read") from None
    return date.fromtimestamp(stamp).isoformat(), out


# ── the stored rates ────────────────────────────────────────────────────────

def _load() -> dict:
    """{"cbe": {day: {code: [buy, sell]}}, "other": {…}}"""
    global _cache
    with _lock:
        if _cache is None:
            _cache = {"cbe": {}, "other": {}}
            try:
                with open(_path or "", encoding="utf-8") as f:
                    stored = json.load(f)
                for source in _cache:
                    _cache[source] = {d: r for d, r in stored.get(source, {}).items() if isinstance(r, dict)}
            except (OSError, ValueError, AttributeError):
                pass
        return _cache


def store(source: str, day: str, rates: dict) -> None:
    with _lock:
        data = _load()
        if day > (date.today() + timedelta(days=1)).isoformat():
            raise FxError("the rate's date is in the future")
        data[source][day] = rates
        oldest = (date.today() - timedelta(days=KEEP_DAYS)).isoformat()
        for name in data:
            data[name] = {d: r for d, r in sorted(data[name].items()) if d >= oldest}
        if _path:
            handle, temp = tempfile.mkstemp(dir=os.path.dirname(_path), prefix=".fx")   # 0600
            with os.fdopen(handle, "w", encoding="utf-8") as f:
                json.dump(data, f, separators=(",", ":"))
            os.replace(temp, _path)


def _believable(rates: dict, other: dict | None) -> bool:
    """A sudden jump in the dollar is either news or a broken page: the second source decides."""
    days = _load()["cbe"]
    if not days:
        return True
    last, new = days[max(days)]["USD"][1], rates["USD"][1]
    if abs(new / last - 1) <= JUMP:
        return True
    return bool(other) and abs(new / other["USD"][1] - 1) <= 0.05


def refresh() -> dict:
    """Ask both sources and keep what they say. {"cbe": day or error text, "other": …}"""
    said, got = {}, {}
    for source, url, parse in (("other", OTHER_URL, parse_other), ("cbe", CBE_URL, parse_cbe)):
        try:
            day, rates = parse(_get(url))
            if source == "cbe" and not _believable(rates, got.get("other")):
                raise FxError("the dollar moved more than 20% and the second source doesn't agree")
            store(source, day, rates)
            got[source], said[source] = rates, day
        except FxError as exc:
            said[source] = f"error: {exc}"
            log.warning("exchange rates, %s: %s", SOURCES[source]["name"], exc)
    _state.update(tried=time.time(), error="" if "cbe" in got else said["cbe"][7:])
    return said


def rate_for(code: str, day: str) -> dict | None:
    """The best rate for one unit on *day*: the Central Bank's if there is one near, else the other's.
    {"buy", "sell", "day", "source", "near"}"""
    code, data, best = (code or "").upper(), _load(), None
    if not CODE.fullmatch(code):
        return None
    for source in ("cbe", "other"):
        days = [d for d, r in data[source].items() if code in r]
        if not days:
            continue
        gap = lambda d: abs((date.fromisoformat(d) - date.fromisoformat(day)).days)   # noqa: E731
        # The day's own rate, else the last one before it (weekends), else the nearest.
        before = [d for d in days if d <= day and gap(d) <= NEAR_DAYS]
        pick = max(before) if before else min(days, key=gap)
        buy, sell = data[source][pick][code]
        found = {"buy": buy, "sell": sell, "day": pick, "source": source, "near": gap(pick) <= NEAR_DAYS}
        if found["near"]:
            return found
        best = best or found
    return best


def cross(code: str, into: str, day: str, buying: bool = False) -> dict | None:
    """One unit of *code* in *into*, through EGP: what a bank gives for it, or (*buying*) what
    one costs. {"rate", "day", "source", "near"} or None."""
    code, into = (code or "").upper(), (into or "EGP").upper()
    par = {"buy": 1.0, "sell": 1.0, "day": day, "source": None, "near": True}
    have, want = (par if c == "EGP" else rate_for(c, day) for c in (code, into))
    if have is None or want is None:
        return None
    rate = have["sell"] / want["buy"] if buying else have["buy"] / want["sell"]
    older = min((r for r in (have, want) if r["source"]), key=lambda r: r["day"], default=par)
    return {"rate": rate, "day": older["day"], "source": older["source"] or "cbe", "near": have["near"] and want["near"]}


def convert(amount: float, code: str, day: str, fee_percent: float | None = None, incoming: bool = False,
            into: str = "EGP") -> dict | None:
    """*amount* of a foreign currency in *into*. Money out uses the sell rate plus the fee; a refund uses the buy
    rate and no fee. None when there is no rate at all. "egp" is the amount before the fee, whatever *into* is."""
    rate = cross(code, into, day, buying=not incoming)
    if rate is None or not amount or not math.isfinite(amount):
        return None
    egp = round(amount * rate["rate"], 2)
    percent = None if incoming else fee_percent
    fee = round(egp * (percent or 0) / 100, 2)
    total = round(egp + fee, 2)
    if total <= 0:
        return None
    return {"currency": code.upper(), "amount": amount, "rate": round(rate["rate"], 4), "rate_day": rate["day"],
            "source": rate["source"], "source_name": SOURCES[rate["source"]]["name"], "near": rate["near"],
            "egp": egp, "fee_percent": percent, "fee": fee, "total": total, "estimated": True}


def known() -> list[str]:
    data = _load()
    codes = {c for days in data.values() for d in list(days)[-1:] for c in days[d]}
    first = [c for c in CBE_NAMES.values() if c in codes]
    return first + sorted(codes - set(first))


# ── keeping them fresh ──────────────────────────────────────────────────────

def _run(after) -> None:
    while True:
        try:
            if date.today().isoformat() not in _load()["cbe"]:
                if "error" not in refresh()["other"] or not _state["error"]:
                    after()                      # messages that waited for a rate
        except Exception:
            log.exception("exchange rates")
        time.sleep(RETRY)


def start(after) -> None:
    if os.environ.get("WFA_FX") == "0":
        return
    with _lock:
        if _state["thread"] is None:
            _state["thread"] = threading.Thread(target=_run, args=(after,), name="fx-rates", daemon=True)
            _state["thread"].start()


def register(app, ctx) -> None:
    from flask import jsonify, request
    from features import banks

    global _path, _cache
    _path, _cache = os.path.join(ctx.files.data_dir, "fx_rates.json"), None

    @app.before_request
    def _fx_start():
        start(ctx.helpers.fx_arrived)

    @app.route("/api/fx")
    def api_fx():
        today = date.today().isoformat()
        rows = []
        for code in known():
            r = rate_for(code, today)
            if r and (r["source"] == "cbe" or request.args.get("all")):
                rows.append({"code": code, **r})
        return jsonify({"ok": True, "rates": rows, "currencies": known(), "sources": SOURCES, "problem": _state["error"]})

    @app.route("/api/fx/convert")
    def api_fx_convert():
        amount = ctx.helpers.amount_in(request.args.get("amount"), "amount")
        code = str(request.args.get("currency") or "").upper()
        percent, known_fee = None, False
        if request.args.get("card_id"):
            card = ctx.db.get_account(ctx.helpers.whole_in(request.args["card_id"], "card", 1, 2**53))
            if card is None or card["kind"] != "card":
                return jsonify({"ok": False, "error": "Choose a card"}), 400
            percent = banks.foreign_fee(card)
            known_fee = percent is not None
        out = convert(amount, code, date.today().isoformat(), percent)
        if out is None:
            return jsonify({"ok": False, "error": f"There is no rate for {code or 'that currency'} yet"}), 422
        return jsonify({"ok": True, "fee_known": known_fee, **out})


if __name__ == "__main__":
    for name, address, reader in (("Central Bank of Egypt", CBE_URL, parse_cbe), ("Exchange Rate API", OTHER_URL, parse_other)):
        try:
            when, table = reader(_get(address))
            print(f"OK    {name}: {when}, 1 USD = {table['USD'][1]} EGP, {len(table)} currencies")
        except FxError as problem:
            print(f"FAIL  {name}: {problem}")
