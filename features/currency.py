"""Currencies, savings accounts and cash received.

One main currency per database (setting main_currency, EGP until changed). Free to spend
and every total are in it. A bank account can be in another currency: its balance is kept
in its own money, and it counts at a rate kept beside it (accounts.fx_rate). That rate is
the published one, renewed every day (features/fx.py), or the person's own (fx_own = 1).
Cards, debts and everything else are in the main currency. A budget item can be priced in
another one: its amount is then an estimate that follows the rate until it is paid.

A savings account (accounts.is_savings) counts in Free to spend only while its
counts_in_disc switch is on.

Cash received is typed as banknotes and added to the banknotes counted before.
"""
from __future__ import annotations

import json
import math
from decimal import Decimal

import db_manager        # its clock, the one the tests move
from features import fx
from features.spending import InputError, all_or_nothing, json_body, json_errors
from money_words import CUR

# code: (name, the notes and coins people carry)
CURRENCIES: dict[str, tuple[str, tuple[float, ...]]] = {
    "EGP": ("Egyptian pound", (200, 100, 50, 20, 10, 5, 1, 0.5, 0.25)),
    "USD": ("US dollar", (100, 50, 20, 10, 5, 2, 1, 0.25, 0.1, 0.05, 0.01)),
    "EUR": ("Euro", (500, 200, 100, 50, 20, 10, 5, 2, 1, 0.5, 0.2, 0.1, 0.05, 0.02, 0.01)),
    "GBP": ("British pound", (50, 20, 10, 5, 2, 1, 0.5, 0.2, 0.1, 0.05, 0.02, 0.01)),
    "SAR": ("Saudi riyal", (500, 200, 100, 50, 20, 10, 5, 2, 1, 0.5, 0.25, 0.1, 0.05, 0.01)),
    "AED": ("UAE dirham", (1000, 500, 200, 100, 50, 20, 10, 5, 1, 0.5, 0.25)),
    "KWD": ("Kuwaiti dinar", (20, 10, 5, 1, 0.5, 0.25, 0.1, 0.05, 0.02, 0.01)),
    "QAR": ("Qatari riyal", (500, 200, 100, 50, 10, 5, 1, 0.5, 0.25)),
    "OMR": ("Omani rial", (50, 20, 10, 5, 1, 0.5, 0.1, 0.05, 0.02, 0.01)),
    "BHR": ("Bahraini dinar", (20, 10, 5, 1, 0.5, 0.1, 0.05, 0.02, 0.01)),
    "JOD": ("Jordanian dinar", (50, 20, 10, 5, 1, 0.5, 0.25, 0.1, 0.05)),
    "MAD": ("Moroccan dirham", (200, 100, 50, 20, 10, 5, 2, 1, 0.5, 0.2, 0.1)),
    "TRY": ("Turkish lira", (200, 100, 50, 20, 10, 5, 1, 0.5, 0.25, 0.1, 0.05)),
    "CAD": ("Canadian dollar", (100, 50, 20, 10, 5, 2, 1, 0.25, 0.1, 0.05)),
    "AUD": ("Australian dollar", (100, 50, 20, 10, 5, 2, 1, 0.5, 0.2, 0.1, 0.05)),
    "CHF": ("Swiss franc", (1000, 200, 100, 50, 20, 10, 5, 2, 1, 0.5, 0.2, 0.1, 0.05)),
    "MXN": ("Mexican peso", (1000, 500, 200, 100, 50, 20, 10, 5, 2, 1, 0.5)),
}
MAX_RATE = 1_000_000
MAX_NOTES = 1_000_000


# ── banknotes ───────────────────────────────────────────────────────────────

def canon(note) -> str:
    """A note's key in cash_denominations: "200", "0.5"."""
    try:
        value = float(note)
    except (TypeError, ValueError, OverflowError):
        return ""
    return f"{value:g}" if math.isfinite(value) else ""


def notes(code: str) -> list[float]:
    return list(CURRENCIES.get(code, CURRENCIES["EGP"])[1])


def counted_notes(db) -> dict[str, int]:
    """The banknotes counted last, without anything that isn't a note and a number."""
    try:
        kept = json.loads(db.get_setting("cash_denominations", "") or "{}")
    except ValueError:
        kept = {}
    out = {}
    for note, count in (kept.items() if isinstance(kept, dict) else ()):
        if canon(note) and isinstance(count, (int, float)) and count:
            out[canon(note)] = out.get(canon(note), 0) + int(count)
    return out


def parse_notes(db, sent) -> dict[str, int]:
    """{"200": 3, …} as sent, checked. A note counted before the main currency changed is
    still in the wallet, so it stays allowed."""
    if not isinstance(sent, dict):
        raise InputError("Enter how many of each banknote you have")
    known = {canon(n) for n in notes(db.main_currency())} | set(counted_notes(db))
    out = {}
    for note, count in sent.items():
        key = canon(note)
        if not key or key not in known:
            raise InputError("One of the banknotes isn't one we know")
        if count in (None, ""):
            count = 0
        if isinstance(count, bool) or not isinstance(count, (int, float, str)):
            raise InputError(f"Enter a valid number of {key} notes")
        try:
            number = float(count)
        except ValueError:
            raise InputError(f"Enter a valid number of {key} notes") from None
        if not math.isfinite(number) or number != int(number) or not 0 <= number <= MAX_NOTES:
            raise InputError(f"Enter a valid number of {key} notes")
        out[key] = int(number)
    return out


def value_of(counts: dict[str, int]) -> float:
    return round(sum(float(note) * count for note, count in counts.items()), 2)


def _recount(total: float, code: str) -> dict[str, int] | None:
    """*total* in the fewest notes of a currency, None when its smallest coin doesn't fit."""
    left, out = Decimal(str(round(total, 2))), {}
    for note in notes(code):
        count, left = divmod(left, Decimal(str(note)))
        if count:
            out[canon(note)] = int(count)
    return None if left else out


# ── accounts ────────────────────────────────────────────────────────────────

def valid_code(code) -> bool:
    return isinstance(code, str) and code in CURRENCIES


def parse_rate(value) -> float:
    """A typed rate; 0 when nothing was typed."""
    if value in (None, ""):
        return 0.0
    try:
        rate = float(value)
    except (TypeError, ValueError, OverflowError):
        raise InputError("Enter a valid exchange rate") from None
    if isinstance(value, bool) or not math.isfinite(rate) or not 0 <= rate <= MAX_RATE:
        raise InputError("Enter a valid exchange rate")
    return round(rate, 6)


def published(code: str, into: str, selling: bool = False) -> dict | None:
    """What one unit of *code* is worth in *into* today, or (*selling*) what a bank sells it
    for: {"rate", "day", "source_name", "near"} or None."""
    found = fx.cross(code, into, db_manager.date.today().isoformat(), buying=selling)
    return found and {"rate": round(found["rate"], 6), "day": found["day"], "near": found["near"],
                      "source_name": fx.SOURCES[found["source"]]["name"]}


def _flag(data: dict, key: str, kept: bool) -> bool:
    if key not in data:
        return kept
    if not isinstance(data[key], bool):
        raise InputError("Choose on or off")
    return data[key]


def _words(data: dict, key: str, kept: str, limit: int, label: str) -> str:
    if key not in data:
        return kept
    value = data[key]
    if value is not None and not isinstance(value, str):
        raise InputError(f"Enter a valid {label}")
    value = " ".join((value or "").split())
    if len(value) > limit:
        raise InputError(f"The {label} is too long ({limit} characters at most)")
    return value


def account_options(db, data: dict, account: dict | None) -> dict:
    """The savings, currency and bank-details part of the account form, for
    db.set_account_options(). A field that isn't sent stays as it is."""
    old, main = account or {}, db.main_currency()
    kind = old.get("kind") or data.get("kind")
    savings = _flag(data, "is_savings", bool(old.get("is_savings")))
    # A new savings account stays out of Free to spend until its switch is on, and an
    # account that becomes one leaves it. An ordinary account always counts.
    counts = _flag(data, "counts_in_disc", bool(old.get("counts_in_disc", 1)) if old.get("is_savings") else not savings)
    if kind != "bank":
        savings, counts = False, True
    code = str(data.get("currency") or old.get("currency") or main).upper()
    if not valid_code(code):
        raise InputError("Choose a currency from the list")
    if kind == "card" and code != main:
        raise InputError(f"Cards are kept in {main}, your main currency")
    rate, own = 0.0, False
    if code != main:
        same = code == (old.get("currency") or main)
        if "fx_rate" in data:
            rate = parse_rate(data["fx_rate"])
            own = rate > 0
        elif same:
            rate, own = float(old.get("fx_rate") or 0), bool(old.get("fx_own"))
        if not own:
            rate = (published(code, main) or {}).get("rate") or (rate if same else 0.0)
    return {"is_savings": savings, "counts_in_disc": counts or not savings, "currency": code, "fx_rate": rate, "fx_own": own,
            "account_number": _words(data, "account_number", old.get("account_number") or "", 40, "account number"),
            "hotline": _words(data, "hotline", old.get("hotline") or "", 120, "support number")}


def renew_rates(db) -> bool:
    """Bring the published rate of every foreign account up to date, and log what that did
    to Free to spend. Returns whether anything changed."""
    main, changed = db.main_currency(), False
    for a in db.get_accounts("bank"):
        if a["fx_own"] or a["currency"] in ("", main):
            continue
        now = published(a["currency"], main)
        if not now or abs(now["rate"] - float(a["fx_rate"] or 0)) < 1e-6:
            continue
        before = db.get_discretionary_balance()["discretionary"]
        db.set_account_rate(a["id"], now["rate"])
        after = db.get_discretionary_balance()["discretionary"]
        changed = True
        if abs(after - before) >= 0.005:
            was = f"{a['fx_rate']:g} → " if a["fx_rate"] else ""
            db.log_disc_event("Exchange rate", before, after,
                              f"{a['name']}: {a['currency']} 1 = {main} {was}{now['rate']:g} ({now['source_name']})")
    for item in db.get_all_budget_items():      # what is still to pay in another currency
        if not item["currency"] or item["fx_own"] or item["is_checked"] or item["paid_amount"]:
            continue
        now = published(item["currency"], main, selling=True)
        if not now or abs(now["rate"] - float(item["fx_rate"] or 0)) < 1e-6:
            continue
        before = db.get_discretionary_balance()["discretionary"]
        db.set_budget_item_currency(item["id"], item["currency"], item["foreign_amount"], now["rate"], False,
                                    round(float(item["foreign_amount"]) * now["rate"], 2))
        changed = True
        after = db.get_discretionary_balance()["discretionary"]
        if abs(after - before) >= 0.005:
            db.log_disc_event("Exchange rate", before, after,
                              f"{item['description'] or item['category']}: {item['currency']} "
                              f"{item['foreign_amount']:,.2f} at {now['rate']:g} ({now['source_name']})")
    return changed


def _change_main(db, code: str) -> None:
    """Make *code* the main currency. The numbers stay as typed: only their name changes."""
    old = db.main_currency()
    old_disc = db.get_discretionary_balance()["discretionary"]
    counts = counted_notes(db)
    db.set_setting("main_currency", code)
    db.rename_currency(old, code)
    if counts:
        again = _recount(value_of(counts), code)
        if again is not None:
            db.set_setting("cash_denominations", json.dumps(again))
    renew_rates(db)
    db.log_disc_event("Main currency", old_disc, db.get_discretionary_balance()["discretionary"], f"{old} → {code}")
    db.log_event("Settings", "main_currency", entity_name=code, description=f"{old} → {code}")


# ── routes ──────────────────────────────────────────────────────────────────

def register(app, ctx) -> None:
    from flask import jsonify, request

    db = ctx.db

    def info() -> dict:
        main = db.main_currency()
        rates = {code: published(code, main) for code in CURRENCIES if code != main}
        selling = {code: published(code, main, selling=True) for code in CURRENCIES if code != main}
        return {"ok": True, "main": main, "notes": notes(main), "locked": db.has_money(),
                "choices": [{"code": code, "name": name, "rate": (rates.get(code) or {}).get("rate"),
                             "sell_rate": (selling.get(code) or {}).get("rate"),      # what paying in it costs
                             "rate_day": (rates.get(code) or {}).get("day"),
                             "rate_from": (rates.get(code) or {}).get("source_name", "")}
                            for code, (name, _) in CURRENCIES.items()],
                "needs_rate": [{"id": a["id"], "name": a["name"], "currency": a["currency"]}
                               for a in db.foreign_accounts_without_rate()]}

    @app.route("/api/currency")
    def api_currency():
        with db.transaction():
            return jsonify(info())

    @app.route("/api/currency", methods=["POST"])
    @json_errors
    @all_or_nothing(db)
    def api_currency_set():
        """{"main": "USD"}; once anything is recorded also {"rename": true}: the amounts are
        really in that currency already and only the name was wrong. Nothing is converted."""
        data = json_body()
        code = str(data.get("main") or "").upper()
        if not valid_code(code):
            raise InputError("Choose a currency from the list")
        if code != db.main_currency():
            if db.has_money() and data.get("rename") is not True:
                return jsonify({"ok": False, "needs_rename": True,
                                "error": f"You already recorded amounts in {CUR}. They would keep their numbers "
                                         f"and be called {code}; nothing is converted."}), 422
            _change_main(db, code)
        return jsonify(info())

    @app.route("/api/dashboard/cash/add", methods=["POST"])
    @json_errors
    @all_or_nothing(db)
    def api_cash_add():
        """Cash received: its banknotes join the ones counted before."""
        data = json_body()
        got = parse_notes(db, data.get("denominations"))
        amount = value_of(got)
        if amount <= 0:
            raise InputError("Enter the banknotes you received")
        what = _words(data, "note", "", 120, "note")
        counts = counted_notes(db)
        for note, count in got.items():
            counts[note] = counts.get(note, 0) + count
        before = db.get_discretionary_balance()
        db.set_setting("cash_denominations", json.dumps({k: v for k, v in counts.items() if v}))
        after = db.get_discretionary_balance()
        note = f"Received {CUR} {amount:,.2f}" + (f": {what}" if what else "")
        db.log_disc_event("Cash", before["discretionary"], after["discretionary"], note)
        db.log_event("Cash", "received", entity_name="Cash", description=note, amount=amount)
        return jsonify({"ok": True, "added": amount, "cash": after["cash_balance"]})
