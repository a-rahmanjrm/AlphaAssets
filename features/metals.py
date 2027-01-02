"""Gold and silver: today's price of a gram in the person's main currency.

The world price of an ounce comes from gold-api.com (free, no key) in US dollars and is
turned into the main currency with the day's exchange rate (features/fx.py). Shops add
their own margin: on 2027-01-01 an Egyptian shop sold gold 4.5% and bought it 3.5% above this, so
the page says that shop prices may differ.

What someone typed as the value of their own gold is never changed by itself: the page says
what it is worth now, and one tap takes that figure over.

    python3 -m features.metals        try the source from this machine
"""
from __future__ import annotations

import json
import logging
import math
import os
import re
import tempfile
import threading
import time
from datetime import datetime, timezone

import db_manager
from features import fx

NAV = ("metals", "/metals", "Gold and silver",
       '<path d="M6 9h12l3 10H3z"/><path d="M9 5h6l1.5 4h-9z"/>')
SOURCE = {"name": "gold-api.com", "url": "https://gold-api.com"}
API = "https://api.gold-api.com/price/"
OUNCE = 31.1034768          # grams in a troy ounce
METALS = {"gold": ("XAU", (200.0, 100_000.0)), "silver": ("XAG", (2.0, 5_000.0))}     # what an ounce can believably cost in dollars
# (metal, how it is called, how much of it is pure)
KINDS = {"gold": [("24", "24 karat", 1.0), ("22", "22 karat", 22 / 24), ("21", "21 karat", 21 / 24), ("18", "18 karat", 18 / 24), ("14", "14 karat", 14 / 24)],
         "silver": [("999", "999", 0.999), ("925", "925", 0.925), ("800", "800", 0.8)]}
SHOWN = ("24", "21", "18", "999", "925")
WORDS = {"gold": re.compile(r"\bgold\b|ذهب|\boro\b", re.I), "silver": re.compile(r"\bsilver\b|فض[ةه]|\bplata\b", re.I)}
GRAMS = {"grams": 1.0, "gram": 1.0, "g": 1.0, "kg": 1000.0, "oz": OUNCE}
EVERY = 3 * 3600
JUMP = 0.20                 # a bigger step than this is believed only when the next answer says the same

_lock = threading.RLock()
_path: str | None = None
_cache: dict | None = None
_held: dict = {}            # an unbelievable answer, until the next one
_state = {"thread": None}
log = logging.getLogger("wfa.metals")


# ── the world price ─────────────────────────────────────────────────────────

def parse(body: str, metal: str) -> dict:
    """{"usd", "at"}: what an ounce costs in dollars, and since when."""
    symbol, (least, most) = METALS[metal]
    try:
        data = json.loads(body)
        usd = float(data["price"])
        if data.get("symbol") != symbol or data.get("currency", "USD") != "USD" or isinstance(data["price"], bool) or not least <= usd <= most:
            raise ValueError
        at = datetime.fromisoformat(str(data["updatedAt"]).replace("Z", "+00:00")).astimezone(timezone.utc)
    except (KeyError, TypeError, ValueError, AttributeError):
        raise fx.FxError("the answer can't be read") from None
    return {"usd": round(usd, 4), "at": at.strftime("%Y-%m-%dT%H:%M:%SZ")}


def _load() -> dict:
    global _cache
    with _lock:
        if _cache is None:
            _cache = {}
            try:
                with open(_path or "", encoding="utf-8") as f:
                    kept = json.load(f)
                _cache = {m: kept[m] for m in METALS if isinstance(kept.get(m), dict) and {"usd", "at"} <= set(kept[m])}
            except (OSError, ValueError, AttributeError):
                pass
        return _cache


def store(metal: str, price: dict) -> bool:
    """Keep it, unless it jumped: then only when the next answer says the same."""
    with _lock:
        last, held = _load().get(metal), _held.pop(metal, None)
        if last and abs(price["usd"] / last["usd"] - 1) > JUMP and not (held and abs(price["usd"] / held["usd"] - 1) <= 0.05):
            _held[metal] = price
            return False
        _load()[metal] = price
        if _path:
            handle, temp = tempfile.mkstemp(dir=os.path.dirname(_path), prefix=".metals")   # 0600
            with os.fdopen(handle, "w", encoding="utf-8") as f:
                json.dump(_load(), f)
            os.replace(temp, _path)
        return True


def refresh() -> dict:
    said = {}
    for metal, (symbol, _) in METALS.items():
        try:
            price = parse(fx._get(API + symbol), metal)
            said[metal] = price["at"] if store(metal, price) else "error: it moved more than 20%, waiting for a second answer"
        except fx.FxError as exc:
            said[metal] = f"error: {exc}"
        if said[metal].startswith("error"):
            log.warning("metal prices, %s: %s", metal, said[metal])
    return said


def _run() -> None:
    while True:
        try:
            refresh()
        except Exception:
            log.exception("metal prices")
        time.sleep(EVERY)


def start() -> None:
    if os.environ.get("WFA_FX") == "0":
        return
    with _lock:
        if _state["thread"] is None:
            _state["thread"] = threading.Thread(target=_run, name="metal-prices", daemon=True)
            _state["thread"].start()


# ── in the person's own money ───────────────────────────────────────────────

def dollar(into: str) -> dict | None:
    """One US dollar in *into*, between what a bank buys and sells it for: {"rate", "day", "source_name"}."""
    day = db_manager.date.today().isoformat()
    if into == "USD":
        return {"rate": 1.0, "day": day, "source_name": ""}
    buy, sell = fx.cross("USD", into, day), fx.cross("USD", into, day, buying=True)
    if not buy or not sell:
        return None
    return {"rate": round((buy["rate"] + sell["rate"]) / 2, 4), "day": buy["day"], "source_name": fx.SOURCES[buy["source"]]["name"]}


def gram(metal: str, pure: float, rate: dict | None) -> float | None:
    price = _load().get(metal)
    return round(price["usd"] / OUNCE * pure * rate["rate"], 2) if price and rate else None


def metal_of(asset: dict) -> str:
    return next((m for m, word in WORDS.items() if word.search(asset["asset_name"])), "")


def worth(asset: dict, rate: dict | None) -> dict | None:
    """What an asset that is gold or silver would be worth now. None when it is neither, or isn't weighed."""
    metal, factor = metal_of(asset), GRAMS.get(str(asset["unit"]).strip().lower())
    if not metal or not factor:
        return None
    purity = asset.get("purity") or ""
    kind = next((k for k in KINDS[metal] if k[0] == purity), None)
    each = gram(metal, kind[2], rate) if kind else None
    return {"metal": metal, "purity": purity, "choices": [{"key": k, "label": label} for k, label, _ in KINDS[metal]],
            "grams": round(asset["quantity"] * factor, 4), "now": round(asset["quantity"] * factor * each, 2) if each else None}


def with_worth(db, assets: list[dict]) -> list[dict]:
    """The assets, with "metal" on those that are gold or silver."""
    rate = dollar(db.main_currency()) if any(metal_of(a) for a in assets) else None
    return [{**a, "metal": worth(a, rate)} for a in assets]


def note(db) -> str:
    return "Egyptian shop prices may differ slightly" if db.main_currency() == "EGP" else "Shop prices may differ slightly"


def prices(db) -> dict:
    main, kept = db.main_currency(), _load()
    rate = dollar(main)
    rows = [{"metal": metal, "purity": key, "label": label, "gram": gram(metal, pure, rate)}
            for metal, kinds in KINDS.items() for key, label, pure in kinds if key in SHOWN]
    mine = [a for a in with_worth(db, [dict(r) for r in db.get_all_assets()]) if a["metal"]]
    return {"main": main, "rows": rows, "ounce": {m: kept.get(m) for m in METALS}, "dollar": rate, "source": SOURCE,
            "at": min((p["at"] for p in kept.values()), default=""),
            "note": note(db),
            "mine": [{k: a[k] for k in ("id", "asset_name", "quantity", "unit", "estimated_value_egp", "metal")} for a in mine],
            "worth": round(sum(a["metal"]["now"] or 0 for a in mine), 2)}


def migrate(conn) -> None:
    have = {r[1] for r in conn.execute("PRAGMA table_info(assets)")}
    if have and "purity" not in have:
        conn.execute("ALTER TABLE assets ADD COLUMN purity TEXT NOT NULL DEFAULT ''")      # 24, 21, 18 …, 999, 925 …; '' = nobody said


def register(app, ctx) -> None:
    from flask import jsonify, render_template
    from features.spending import InputError, all_or_nothing, json_body, json_errors

    global _path, _cache
    _path, _cache, db = os.path.join(ctx.files.data_dir, "metal_prices.json"), None, ctx.db

    @app.before_request
    def _metals_start():
        start()

    @app.route("/metals")
    def metals_page():
        return render_template("metals.html")

    @app.route("/api/metals")
    def api_metals():
        return jsonify({"ok": True, **prices(db)})

    @app.route("/api/metals/<int:asset_id>", methods=["PUT"])
    @json_errors
    @all_or_nothing(db)
    def api_metal_asset(asset_id):
        """{"purity": "21"} says what it is made of. {"value": what "now" said} takes today's worth over as its value:
        only the person does that, and only for the figure they saw."""
        row = db._execute("SELECT * FROM assets WHERE id = ?", (asset_id,), fetch="one")
        asset, data = dict(row) if row else None, json_body()
        metal = metal_of(asset) if asset else ""
        if not metal:
            raise InputError("This is no gold or silver")
        if "purity" in data:
            if data["purity"] not in [k for k, *_ in KINDS[metal]]:
                raise InputError("Choose how pure it is")
            db._execute("UPDATE assets SET purity = ? WHERE id = ?", (data["purity"], asset_id))
        if "value" in data:
            value = data["value"]
            if isinstance(value, bool) or not isinstance(value, (int, float)) or not math.isfinite(value) or not 0 < value <= 1e12:
                raise InputError("Enter a valid value")
            old = db.get_discretionary_balance()["discretionary"]
            db._execute("UPDATE assets SET estimated_value_egp = ? WHERE id = ?", (round(float(value), 2), asset_id))
            db.log_disc_event("Asset", old, db.get_discretionary_balance()["discretionary"], f"{asset['asset_name']} at today's price")
            db.log_event("Asset", "revalued", entity_name=asset["asset_name"], amount=round(float(value), 2))
        return jsonify({"ok": True})


if __name__ == "__main__":
    for name, answer in refresh().items():
        print(f"{'FAIL' if answer.startswith('error') else 'OK  '}  {name}: {answer}", _load().get(name, ""))
