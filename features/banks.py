"""Banks: which bank an account is with, what the bank publishes about its fees, and what
that means for the user (below-minimum warning, fee calendar, cost of paying only the
card minimum, and which SMS senders belong to the bank).

The banks: static/shared/banks.json (features/bank_marks.py). Their figures: data/banks_eg.json, made by
data/build_banks.py, for the banks in Egypt. Every figure there has a source and a date, and says which
account type and tier it covers. A figure it doesn't have is shown as unknown, never guessed. What the
user types always wins.

Used by app.py (ACCOUNTS section): parse_form(), save(), view(), below_minimum().
Used by others: get_bank(), senders_for(), account_senders(), low_balances(), expected_fees().
"""
import calendar
import json
import logging
import math
import re
import threading
from datetime import date
from functools import lru_cache, wraps
from pathlib import Path

from flask import g, jsonify, request

from features import bank_marks

log = logging.getLogger(__name__)
_lock = threading.RLock()     # two taps must not take one fee twice
CATALOG_FILE = Path(__file__).resolve().parent.parent / "data" / "banks_eg.json"

PRODUCTS = {
    "bank": {"current": "Current account", "savings": "Savings account", "payroll": "Payroll account",
             "wallet": "Mobile wallet", "prepaid": "Prepaid card"},
    "card": {"credit_card": "Conventional credit card", "islamic_card": "Islamic or charge card"},
}

# Figures the account form shows. Each: label, units it can have, highest value, whether 0
# makes sense ("free"), and the account types it doesn't apply to.
FIELDS = {
    "minimum_balance": {"kind": "bank", "label": "Minimum balance", "units": ["EGP"], "max": 1e9},
    "below_minimum_fee": {"kind": "bank", "label": "Fee when below the minimum", "units": ["EGP/month"], "max": 1e6},
    "account_fee": {"kind": "bank", "label": "Account fee",
                    "units": ["EGP/month", "EGP/quarter", "EGP/year"], "max": 1e6},
    "credit_card_annual_fee": {"kind": "card", "label": "Yearly card fee", "units": ["EGP/year"], "max": 1e6},
    "monthly_interest": {"kind": "card", "label": "Monthly interest", "units": ["percent/month"], "max": 100,
                         "not_for": ["islamic_card"], "riba": True},
    "minimum_payment": {"kind": "card", "label": "Minimum payment", "units": ["percent"], "max": 100, "positive": True},
    "minimum_payment_floor": {"kind": "card", "label": "Minimum payment is at least", "units": ["EGP"],
                              "max": 1e6, "positive": True},
    "late_payment_fee": {"kind": "card", "label": "Late payment fee",
                         "units": ["EGP", "percent of minimum payment"], "max": 1e6},
    "foreign_transaction_fee": {"kind": "card", "label": "Foreign purchase fee", "units": ["percent"], "max": 100},
    "grace_days": {"kind": "card", "label": "Days without interest, up to", "units": ["days"], "max": 120,
                   "positive": True},
}
UNIT_LABELS = {
    "EGP": "EGP", "EGP/month": "EGP a month", "EGP/quarter": "EGP a quarter", "EGP/year": "EGP a year",
    "percent": "%", "percent/month": "% a month", "percent of minimum payment": "% of the minimum payment",
    "days": "days",
}
FORM_KEYS = ("bank_code", "product_type", "tier", "terms", "annual_fee_month", "sms_sender")
OTHER, SKIPPED = "other", ""            # accounts.bank_code; NULL = never asked
# The name a bank's messages come from, or its short number (up to 6 digits). A person's phone
# number is longer, so it never fits.
SENDER = re.compile(r"(?=.*[A-Za-z])[A-Za-z0-9 ._&+'/@!-]{2,11}|\d{3,6}")
SENDER_HELP = "Type the sender as your Messages app shows it: a name up to 11 letters, or a short number up to 6 digits"
MAX_OWN_SENDERS = 12
LEGACY_SENDER_BANK = "cib"              # what the app read before accounts had a bank
SAVINGS_NOTE = {
    "text": "This account pays interest. Major fiqh bodies, including the International Islamic Fiqh Academy, "
            "rule that interest on loans is riba and forbidden. Egypt's Dar al-Ifta sees bank savings as an "
            "investment and allows their return. Ask a scholar you trust.",
    "links": [{"label": "Fiqh Academy, Resolution 10", "url": "https://iifa-aifi.org/en/32234.html"},
              {"label": "Dar al-Ifta, Fatwa 5111", "url": "https://www.dar-alifta.org/ar/fatwa/details/15661/"}],
}


# ── schema ──────────────────────────────────────────────────────────────────

def migrate(conn) -> None:
    have = {r[1] for r in conn.execute("PRAGMA table_info(accounts)")}
    for name, kind in (("bank_code", "TEXT"), ("product_type", "TEXT"),
                       ("terms_json", "TEXT NOT NULL DEFAULT '{}'"), ("min_balance", "REAL")):
        if name not in have:
            conn.execute(f"ALTER TABLE accounts ADD COLUMN {name} {kind}")
    # A fee the bank took, once per account, fee and period. txn_id: the card transaction.
    # budget_item_id + budget_action: what recording it did to the budget, for undo.
    conn.execute("""
        CREATE TABLE IF NOT EXISTS bank_fees (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            account_id INTEGER NOT NULL, fee_key TEXT NOT NULL, period TEXT NOT NULL,
            amount REAL NOT NULL, day TEXT NOT NULL, txn_id INTEGER,
            budget_item_id INTEGER, budget_action TEXT NOT NULL DEFAULT '', budget_json TEXT NOT NULL DEFAULT '',
            created_at TEXT NOT NULL DEFAULT (datetime('now', 'localtime')),
            UNIQUE(account_id, fee_key, period))""")
    conn.execute("""
        CREATE TABLE IF NOT EXISTS bank_fee_budget (
            account_id INTEGER NOT NULL, fee_key TEXT NOT NULL, period TEXT NOT NULL,
            budget_item_id INTEGER NOT NULL,
            PRIMARY KEY (account_id, fee_key))""")


# ── catalog ─────────────────────────────────────────────────────────────────

@lru_cache(maxsize=1)
def catalog() -> dict:
    return json.loads(CATALOG_FILE.read_text(encoding="utf-8"))


@lru_cache(maxsize=1)
def _by_code() -> dict[str, dict]:
    """Every bank of the list, in its order, with the catalog's figures and senders where it has them."""
    known = {b["code"]: b for b in catalog()["banks"]}
    listed = {b["code"]: {"pickable": True, "sms_senders": [], "figures": {}, **known.pop(b["code"], {}), "code": b["code"],
                          "name_en": b["name"], "name_ar": b["ar"], "short": b["short"], "type": b.get("type", "conventional"),
                          "country": b["country"], "icon": b.get("icon", b["code"]), "names": [n.lstrip("=") for n in b["names"]]}
              for b in bank_marks.banks().values()}
    return listed | known       # InstaPay isn't a bank: it can't be picked


def get_bank(code: str | None) -> dict | None:
    """The catalog entry for *code* (None for "other", skipped or unknown)."""
    return _by_code().get(code or "")


def senders_for(code: str | None) -> list[str]:
    """The SMS sender names known for a bank. Empty when none was ever verified."""
    bank = get_bank(code)
    return list(bank["sms_senders"]) if bank else []


def products_for(code: str | None, kind: str) -> list[str]:
    bank = get_bank(code)
    if kind == "card":
        return ["islamic_card"] if bank and bank["type"] == "islamic" else ["credit_card", "islamic_card"]
    if bank and bank["type"] == "wallet":
        return ["wallet"]
    return ["current", "savings", "payroll", "prepaid"] if bank else list(PRODUCTS["bank"])


def _options(code: str | None, product: str | None) -> dict[str, list[dict]]:
    """The bank's figures that cover this account type, as form fields."""
    bank = get_bank(code)
    if not bank or not product:
        return {}
    out = {}
    for field, options in bank["figures"].items():
        fits = [o for o in options if o["products"] is None or product in o["products"]]
        if fits and field in FIELDS:
            out[field] = fits
    if "minimum_payment" in out:
        floors = [{**{k: v for k, v in o.items() if k != "min_value"}, "value": o["min_value"], "unit": "EGP"}
                  for o in out["minimum_payment"] if o.get("min_value")]
        if floors:
            out["minimum_payment_floor"] = floors
    return out


def tiers_for(code: str | None, product: str | None) -> list[str]:
    names = [o["tier"] for options in _options(code, product).values() for o in options if o["tier"]]
    return list(dict.fromkeys(names))


def published(code: str | None, product: str | None, tier: str = "") -> dict[str, dict]:
    """field -> the bank's published figure for this account type and tier. A figure that
    depends on the tier is left out until the tier is known: it isn't guessed."""
    out = {}
    for field, options in _options(code, product).items():
        hit = next((o for o in options if tier and o["tier"] == tier), None) \
            or next((o for o in options if not o["tier"]), None)
        if hit:
            out[field] = {k: v for k, v in hit.items() if k not in ("products", "tier")} | {"origin": "bank"}
    return out


# ── the account form ────────────────────────────────────────────────────────

def _stored(account: dict | None) -> dict:
    try:
        terms = json.loads((account or {}).get("terms_json") or "{}")
    except ValueError:
        terms = {}
    return terms if isinstance(terms, dict) else {}


def _number(raw) -> float | None:
    if isinstance(raw, bool):
        return None
    try:
        value = float(raw)
    except (TypeError, ValueError):
        return None
    return value if math.isfinite(value) else None


def parse_form(data: dict, kind: str, account: dict | None = None) -> tuple[dict | None, str | None]:
    """The bank part of an account form as columns to save, or an error. Anything the form
    didn't send stays as it is, so a form without bank fields returns {}."""
    if not any(k in data for k in FORM_KEYS):
        return {}, None
    account = account or {}
    terms = _stored(account)
    figures = dict(terms.get("figures") or {})
    old = (account.get("bank_code"), account.get("product_type"), terms.get("tier") or "")

    code = account.get("bank_code")
    if data.get("bank_code") is not None:
        code = str(data["bank_code"]).strip()
        if code not in (OTHER, SKIPPED) and not (get_bank(code) and get_bank(code)["pickable"]):
            return None, "Choose a bank from the list"
    product = account.get("product_type")
    if "product_type" in data:
        product = str(data["product_type"] or "").strip() or None
        if product and product not in PRODUCTS[kind]:
            return None, "Choose the account type from the list"
    if product and product not in products_for(code, kind):
        if "product_type" in data:
            return None, "This bank doesn't have that account type"
        product = None
    tier = terms.get("tier") or ""
    if "tier" in data:
        tier = str(data["tier"] or "").strip()
        if tier and tier not in tiers_for(code, product):
            return None, "Choose the account or card level from the list"
    elif tier not in tiers_for(code, product):
        tier = ""

    known = published(code, product, tier)
    if (code, product, tier) != old:
        # Figures from another bank or account type don't describe this account.
        figures = {k: v for k, v in figures.items() if v.get("origin") != "bank"}
    sent = data.get("terms")
    if sent is not None and not isinstance(sent, dict):
        return None, "Bank figures must be a list of fields"
    for field, raw in (sent or {}).items():
        spec = FIELDS.get(field)
        if spec is None or spec["kind"] != kind:
            return None, "Unknown bank figure"
        value, unit = (raw.get("value"), raw.get("unit")) if isinstance(raw, dict) else (raw, None)
        if value is None or value == "":
            figures.pop(field, None)
            continue
        value, unit = _number(value), unit or spec["units"][0]
        if unit not in spec["units"]:
            return None, f"{spec['label']}: unknown unit"
        high = 100 if unit.startswith("percent") else spec["max"]
        if value is None or not (0 < value if spec.get("positive") else 0 <= value) or value > high:
            return None, f"{spec['label']}: enter a number between 0 and {high:,.0f}"
        bank_fig, kept = known.get(field), figures.get(field)
        if kept and (kept["value"], kept["unit"]) == (value, unit):
            continue                                    # unchanged: keep its source and date
        if bank_fig and (bank_fig["value"], bank_fig["unit"]) == (value, unit):
            figures[field] = bank_fig                   # the source comes from here, never from the form
        else:
            figures[field] = {"value": value, "unit": unit, "origin": "user"}
    if product == "islamic_card":
        figures.pop("monthly_interest", None)

    month = terms.get("annual_fee_month")
    if "annual_fee_month" in data:
        month = _number(data["annual_fee_month"] or 0)
        if month is None or month != int(month) or not 0 <= month <= 12:
            return None, "Choose the month from the list"
        month = int(month) or None
    sender = terms.get("sms_sender") or ""
    if "sms_sender" in data:
        sender = str(data["sms_sender"] or "").strip()
        if sender and not SENDER.fullmatch(sender):
            return None, SENDER_HELP
    minimum = figures.get("minimum_balance", {}).get("value")
    terms = {k: v for k, v in {"figures": figures, "tier": tier, "annual_fee_month": month,
                               "sms_sender": sender}.items() if v}
    return {"bank_code": code, "product_type": product, "terms_json": json.dumps(terms, ensure_ascii=False),
            "min_balance": minimum}, None


def save(db, account_id: int, columns: dict) -> None:
    if columns:
        db._execute("UPDATE accounts SET bank_code = ?, product_type = ?, terms_json = ?, min_balance = ? WHERE id = ?",
                    (columns["bank_code"], columns["product_type"], columns["terms_json"], columns["min_balance"],
                     account_id))


def _bank_card(bank: dict) -> dict:
    """What a bank tile needs."""
    return {k: bank[k] for k in ("code", "name_en", "name_ar", "short", "type", "country", "icon", "names") if k in bank} | {
        "islamic": bank["type"] == "islamic", "senders": bank["sms_senders"]}


def view(account: dict) -> dict:
    """The bank side of an account for the API."""
    terms, code, product = _stored(account), account.get("bank_code"), account.get("product_type")
    bank = get_bank(code)
    from features.loans import riba_view        # here, because that module comes after this one
    pays_interest = riba_view() and bool(bank) and bank["type"] == "conventional" and product == "savings"
    return {
        "ask_bank": code is None,
        "bank": _bank_card(bank) if bank else None,
        "product_label": PRODUCTS[account["kind"]].get(product or "", ""),
        "tier": terms.get("tier", ""),
        "figures": terms.get("figures", {}),
        "annual_fee_month": terms.get("annual_fee_month"),
        "sms_sender": terms.get("sms_sender", ""),
        "savings_note": SAVINGS_NOTE if pays_interest else None,
    }


def below_minimum(account: dict, balance: float) -> dict | None:
    """The warning for a bank account under its minimum balance, or None."""
    minimum = account.get("min_balance")
    if account["kind"] != "bank" or not minimum or balance >= minimum - 0.005:
        return None
    fee = (_stored(account).get("figures") or {}).get("below_minimum_fee")
    short_by = round(minimum - balance, 2)
    code = account.get("currency") or "EGP"       # the minimum is in the account's own money
    text = f"{code} {short_by:,.2f} below the {code} {minimum:,.2f} minimum."
    if fee and fee["value"]:
        text += f" The bank may take {code} {fee['value']:,.2f} a month until it is back above it."
    elif not fee:
        text += " The bank may take a fee. Check your contract for the amount."
    return {"minimum": minimum, "short_by": short_by, "fee": fee["value"] if fee else None, "text": text}


def low_balances(db) -> list[dict]:
    """Every active bank account under its minimum (for alerts)."""
    out = []
    for a in db.get_accounts("bank"):
        warning = below_minimum(a, db.get_account_balance(a))
        if warning:
            out.append({"account_id": a["id"], "name": a["name"], **warning})
    return out


def own_senders(db) -> list[str]:
    """Sender names the user added, whatever their accounts are (setting sms_senders)."""
    try:
        kept = json.loads(db.get_setting("sms_senders", "") or "[]")
    except ValueError:
        kept = []
    return [n for n in kept if isinstance(n, str) and SENDER.fullmatch(n)] if isinstance(kept, list) else []


def account_senders(db) -> list[str]:
    """The SMS senders the phone may read: the ones the user added, those of the banks in their
    accounts, plus any typed on an account. Accounts from before the bank question keep reading CIB."""
    accounts = db.get_accounts("bank") + db.get_accounts("card")
    names = own_senders(db)
    for a in accounts:
        names += senders_for(a.get("bank_code"))
        typed = _stored(a).get("sms_sender")
        if typed:
            names.append(typed)
    unnamed = [a for a in accounts if not a.get("bank_code")]
    if len(unnamed) == len(accounts) or any(a.get("sms_digits") for a in unnamed):
        names += senders_for(LEGACY_SENDER_BANK)
    return list(dict.fromkeys(n.strip().upper() for n in names))


# ── fee calendar ────────────────────────────────────────────────────────────

FEE_LABELS = {"account_fee": "Account fee", "below_minimum_fee": "Below-minimum fee",
              "credit_card_annual_fee": "Yearly card fee"}


def _month_end(y: int, m: int) -> date:
    return date(y, m, calendar.monthrange(y, m)[1])


def _add_months(y: int, m: int, n: int) -> tuple[int, int]:
    i = y * 12 + m - 1 + n
    return i // 12, i % 12 + 1


def _next_period(unit: str, day: date, charged: set[str], fee_month: int | None) -> tuple[str, date | None, bool]:
    """(period, last day it is expected by, whether the period has begun) for the first
    period from *day* on that isn't recorded yet."""
    if unit == "EGP/year":
        if not fee_month:
            y = day.year
            while str(y) in charged:
                y += 1
            return str(y), None, y == day.year
        y = day.year if fee_month >= day.month else day.year + 1
        while str(y) in charged:
            y += 1
        # The bank can take it a little before or after the month the user remembers.
        due = _month_end(y, fee_month)
        return str(y), due, (due - day).days <= 62
    step = 3 if unit == "EGP/quarter" else 1
    y, m = day.year, day.month
    if step == 3:
        m = (m - 1) // 3 * 3 + 3
    first = True
    while True:
        key = f"{y}-Q{m // 3}" if step == 3 else f"{y}-{m:02d}"
        if key not in charged:
            return key, _month_end(y, m), first
        (y, m), first = _add_months(y, m, step), False


def _budget_link(db, account_id: int, fee_key: str) -> dict | None:
    """The budget item made for this fee, if the user hasn't deleted it."""
    link = db._execute("SELECT * FROM bank_fee_budget WHERE account_id = ? AND fee_key = ?",
                       (account_id, fee_key), fetch="one")
    item = db.get_budget_item(link["budget_item_id"]) if link else None
    if link and (item is None or not (item["description"] or "").startswith(FEE_LABELS[fee_key])):
        return None     # deleted, or the number was reused or repurposed: no longer this fee's
    return {"period": link["period"], "item": dict(item)} if link else None


def _live_records(db) -> list[dict]:
    """Recorded fees, dropping card ones whose transaction the user undid on the card page.
    One at a time: two pages loading at once must not both put the budget item back."""
    with db.transaction():
        return _drop_undone(db)


def _drop_undone(db) -> list[dict]:
    rows = [dict(r) for r in db._execute("SELECT * FROM bank_fees ORDER BY day DESC, id DESC", fetch="all")]
    live = []
    for r in rows:
        if r["txn_id"]:
            if db.get_transaction(r["txn_id"]) is None:
                before = db.get_discretionary_balance()["discretionary"]
                _forget(db, r)
                db.log_disc_event("Budget", before, db.get_discretionary_balance()["discretionary"],
                                  f"{FEE_LABELS[r['fee_key']]} undone on the card, back in the budget")
                continue
        live.append(r)
    return live


def expected_fees(db, day: date | None = None) -> list[dict]:
    """The next fee of each kind for every active account, soonest first."""
    day = day or date.today()
    charged: dict[tuple, set] = {}
    for r in _live_records(db):
        charged.setdefault((r["account_id"], r["fee_key"]), set()).add(r["period"])
    out = []
    for a in db.get_accounts("bank") + db.get_accounts("card"):
        if not db.in_main_currency(a):
            continue            # its fees come in its own money: they can't join the budget as they are
        terms = _stored(a)
        figures = terms.get("figures") or {}
        for key in FEE_LABELS:
            fig = figures.get(key)
            if not fig or not fig["value"]:
                continue
            if key == "below_minimum_fee" and not (
                    a["kind"] == "bank" and below_minimum(a, db.get_account_balance(a))):
                continue
            period, due, begun = _next_period(fig["unit"], day, charged.get((a["id"], key), set()),
                                              terms.get("annual_fee_month"))
            link = _budget_link(db, a["id"], key)
            monthly = fig["unit"] == "EGP/month"
            out.append({
                "account_id": a["id"], "account": a["name"], "kind": a["kind"], "fee_key": key,
                "label": FEE_LABELS[key], "amount": fig["value"], "unit": fig["unit"], "period": period,
                "expected_by": due.isoformat() if due else None, "can_record": begun, "figure": fig,
                "in_budget": bool(link) and (monthly or link["period"] == period),
            })
    return sorted(out, key=lambda f: (f["expected_by"] or "9999", f["account"], f["label"]))


def _category() -> str:
    """The budget category for a bank fee: the category list's own if it has one."""
    try:
        import categories
        for c in categories.CATEGORIES:
            if re.search(r"\bbank|\bfees?\b", f"{c['key']} {c['name']}", re.I):
                return c["name"]
    except (ImportError, AttributeError, KeyError):
        pass
    return "Utility Bills"


def _spending(action: str, db, **fields) -> None:
    """Tell the spending record, if that part is installed. The money has already moved,
    so a problem there is logged and never undoes or blocks the fee."""
    try:
        from features import spending
    except ImportError:
        return
    try:
        if action == "record":
            spending.record(db, **fields)
        else:
            spending.remove(db, fields["ref_kind"], fields["ref_id"])
    except Exception:
        log.exception("Bank fee: spending %s failed", action)


def _forget(db, row: dict) -> None:
    """Drop a fee record and put the budget back as it was before the fee."""
    db._execute("DELETE FROM bank_fees WHERE id = ?", (row["id"],))
    if row["budget_action"] == "ticked":
        item = db.get_budget_item(row["budget_item_id"])
        if item and item["is_checked"]:
            db.toggle_budget_item_checked(item["id"])
    elif row["budget_action"] == "removed":
        item = json.loads(row["budget_json"])
        new_id = db.add_budget_item(item["category"], item["amount"], item["description"] or "",
                                    billing_day=item["billing_day"] or 0)
        db._execute("INSERT OR REPLACE INTO bank_fee_budget VALUES (?, ?, ?, ?)",
                    (row["account_id"], row["fee_key"], row["period"], new_id))
    _spending("remove", db, ref_kind="card_txn" if row["txn_id"] else "bank_fee", ref_id=row["txn_id"] or row["id"])


# ── what a card costs ───────────────────────────────────────────────────────

MAX_MONTHS = 1200


def minimum_only(balance: float, rate: float, percent: float, floor: float) -> dict:
    """Paying only the minimum each month, with no new purchases: the first payment and
    interest, the months until it is clear and the interest paid by then. months is None
    when it never clears, or when no smallest payment is known (a pure percentage never
    reaches zero, so any number of months would be made up)."""
    pay = lambda b: min(b, max(b * percent / 100, floor))   # noqa: E731
    first = round(pay(balance), 2)
    first_interest = round((balance - first) * rate / 100, 2)
    out = {"first_payment": first, "first_interest": first_interest, "months": None, "total_interest": None,
           "never_clears": False}
    if not floor and first < balance:
        return out
    owed, months, interest = balance, 0, 0.0
    while owed > 0.005 and months < MAX_MONTHS:
        left = owed - round(pay(owed), 2)
        added = round(left * rate / 100, 2)
        if left + added >= owed:
            return {**out, "never_clears": True}
        owed, interest, months = left + added, interest + added, months + 1
    if owed > 0.005:
        return {**out, "never_clears": True}
    return {**out, "months": months, "total_interest": round(interest, 2)}


def foreign_fee(card: dict) -> float | None:
    """The card's fee on foreign purchases in percent: what the user has in Accounts, else what
    the card's bank publishes. None = not known."""
    figure = (_stored(card).get("figures") or {}).get("foreign_transaction_fee")
    if not figure:
        code = card.get("bank_code")
        product = card.get("product_type") or "credit_card"
        figure = published(code, product, card.get("tier") or "").get("foreign_transaction_fee") if code else None
    return figure["value"] if figure else None


def card_costs(card: dict, balance: float, foreign: float | None = None) -> dict:
    """The credit card page's cost panel for a statement of *balance*."""
    figures = _stored(card).get("figures") or {}
    value = lambda k: figures[k]["value"] if k in figures else None   # noqa: E731
    rate, percent, floor = value("monthly_interest"), value("minimum_payment"), value("minimum_payment_floor")
    islamic = card.get("product_type") == "islamic_card"
    minimum = None
    if balance > 0 and (percent or floor):
        minimum = round(min(balance, max(balance * (percent or 0) / 100, floor or 0)), 2)
    late, fig = None, figures.get("late_payment_fee")
    if fig and fig["unit"] == "EGP":
        late = fig["value"]
    elif fig and minimum is not None:
        late = minimum * fig["value"] / 100
        late = round(min(max(late, fig.get("min_value", 0)), fig.get("max_value", math.inf)), 2)
    fx = value("foreign_transaction_fee")
    out = {
        "balance": round(balance, 2), "islamic": islamic, "figures": figures, "minimum": minimum,
        "late_fee": late, "grace_days": value("grace_days"),
        "missing": [FIELDS[k]["label"] for k in ("monthly_interest", "minimum_payment", "minimum_payment_floor")
                    if not islamic and k not in figures],
        "interest_free": rate == 0, "minimum_only": None, "foreign": None,
    }
    if not islamic and rate and minimum is not None:
        out["minimum_only"] = minimum_only(balance, rate, percent or 0, floor or 0)
    if foreign and fx is not None:
        fee = round(foreign * fx / 100, 2)
        out["foreign"] = {"amount": foreign, "percent": fx, "fee": fee, "total": round(foreign + fee, 2)}
    return out


# ── routes ──────────────────────────────────────────────────────────────────

def _fail(message: str, status: int = 400):
    return jsonify({"ok": False, "error": message}), status


def register(app, ctx) -> None:
    db = ctx.db

    def _one_at_a_time(view_fn):
        """No second tap in between, and everything it writes is kept, or none of it."""
        @wraps(view_fn)
        def wrapper(*args, **kwargs):
            with _lock, db.transaction():
                return view_fn(*args, **kwargs)
        return wrapper

    def disc() -> float:
        return db.get_discretionary_balance()["discretionary"]

    def account_or_none(account_id, kind=None):
        try:
            account = db.get_account(int(account_id))
        except (TypeError, ValueError, OverflowError):
            return None
        return account if account and not account["is_archived"] and kind in (None, account["kind"]) else None

    def find_fee(data):
        """The expected fee a request names, or None."""
        return next((f for f in expected_fees(db) if f["account_id"] == data.get("account_id")
                     and f["fee_key"] == data.get("fee_key") and f["period"] == data.get("period")), None)

    @app.route("/api/banks")
    def api_banks():
        return jsonify({
            "as_of": catalog()["as_of"],
            "banks": [_bank_card(b) for b in _by_code().values() if b["pickable"]],
            "products": PRODUCTS, "units": UNIT_LABELS,
            "fields": FIELDS, "field_order": list(FIELDS),     # JSON sorts the keys
        })

    @app.route("/api/banks/terms")
    def api_bank_terms():
        """What the bank publishes for one account type and tier (the form's prefill)."""
        code, kind = request.args.get("bank", ""), request.args.get("kind", "bank")
        product, tier = request.args.get("product", ""), request.args.get("tier", "")
        if kind not in PRODUCTS:
            return _fail("Unknown account type")
        options, figures = _options(code, product), published(code, product, tier)
        return jsonify({
            "products": products_for(code, kind), "tiers": tiers_for(code, product), "figures": figures,
            "by_tier": [f for f in options if f not in figures],
        })

    @app.route("/api/bank-sms/senders")
    def api_bank_sms_senders():
        """For the Android app: whose SMS it may read, when this database is the one it sends to."""
        linked = ctx.auth.get_sms_token_info(g.user["id"], g.workspace["id"], "android") is not None
        return jsonify({"senders": account_senders(db), "own": own_senders(db), "phone_linked": linked})

    @app.route("/api/bank-sms/senders", methods=["POST", "DELETE"])
    @_one_at_a_time
    def api_bank_sms_senders_change():
        """Add a sender name to read, or stop reading one that was added: {"name": "MYBANK"}."""
        data = request.get_json(silent=True)
        name = data.get("name") if isinstance(data, dict) else None
        name = " ".join(name.split()).upper() if isinstance(name, str) else ""
        kept = own_senders(db)
        if request.method == "DELETE":
            if name not in kept:
                return _fail("That sender isn't one you added")
            kept.remove(name)
        else:
            if not SENDER.fullmatch(name):
                return _fail(SENDER_HELP)
            if name in account_senders(db):
                return _fail(f"Messages from {name} are already read")
            if len(kept) >= MAX_OWN_SENDERS:
                return _fail(f"You can add up to {MAX_OWN_SENDERS} senders")
            kept.append(name)
        db.set_setting("sms_senders", json.dumps(kept))
        db.log_event("Bank SMS", "sender_removed" if request.method == "DELETE" else "sender_added", entity_name=name)
        return jsonify({"ok": True, "senders": account_senders(db), "own": kept})

    @app.route("/api/bank-fees")
    @_one_at_a_time
    def api_bank_fees():
        names = {a["id"]: a["name"] for a in db.get_all_accounts()}
        recorded = [{"id": r["id"], "account": names.get(r["account_id"], ""), "label": FEE_LABELS[r["fee_key"]],
                     "amount": r["amount"], "day": r["day"]} for r in _live_records(db)[:6]]
        return jsonify({"expected": expected_fees(db), "recorded": recorded})

    @app.route("/api/bank-fees/budget", methods=["POST"])
    @_one_at_a_time
    def api_bank_fee_budget():
        fee = find_fee(request.get_json(silent=True) or {})
        if fee is None:
            return _fail("This fee is no longer expected. Reload the page.", 404)
        if fee["in_budget"]:
            return _fail("It's already in your budget")
        category, before = _category(), disc()
        once = "" if fee["unit"] == "EGP/month" else ", this time only"
        note = f"{fee['label']} · {fee['account']}{once}"[:200]
        day = int(fee["expected_by"][8:]) if fee["expected_by"] else 0
        item_id = db.add_budget_item(category, fee["amount"], note, billing_day=day)
        db._execute("INSERT OR REPLACE INTO bank_fee_budget VALUES (?, ?, ?, ?)",
                    (fee["account_id"], fee["fee_key"], fee["period"], item_id))
        db.log_disc_event("Budget Add", before, disc(), f"[{category}] {note} EGP {fee['amount']:,.2f}")
        db.log_event("Budget", "item_added", entity_name=category, description=note, amount=fee["amount"])
        return jsonify({"ok": True, "id": item_id})

    @app.route("/api/bank-fees/charge", methods=["POST"])
    @_one_at_a_time
    def api_bank_fee_charge():
        """The bank took the fee: move the balance, settle its budget item, keep the record."""
        data = request.get_json(silent=True) or {}
        fee = find_fee(data)
        if fee is None:
            return _fail("This fee is already recorded or no longer expected. Reload the page.", 404)
        if not fee["can_record"]:
            return _fail("It isn't due yet")
        amount = _number(data.get("amount", fee["amount"]))
        if amount is None or not 0 < amount <= 1e9:
            return _fail("Enter the amount the bank took")
        amount = round(amount, 2)
        if amount <= 0:
            return _fail("Enter the amount the bank took")
        today = date.today()
        try:
            day = date.fromisoformat(str(data.get("day") or today.isoformat()))
        except ValueError:
            return _fail("Enter a valid date")
        if day > today:
            return _fail("The date can't be in the future")
        account = db.get_account(fee["account_id"])
        note, before = f"{fee['label']} · {account['name']}", disc()
        row_id = db._execute("INSERT INTO bank_fees (account_id, fee_key, period, amount, day) VALUES (?, ?, ?, ?, ?)",
                             (account["id"], fee["fee_key"], fee["period"], amount, day.isoformat()))
        txn_id = None
        if account["kind"] == "card":
            db.set_account_balance(account, db.get_card_state(account)["available"] - amount)
            txn_id = db.add_transaction(amount=amount, txn_type="Debit", description=note,
                                        txn_date=day.isoformat(), card_id=account["id"])
        else:
            db.set_account_balance(account, db.get_account_balance(account) - amount)
        link, action, saved = _budget_link(db, account["id"], fee["fee_key"]), "", ""
        budget_paid = False
        if link and fee["in_budget"]:
            item, budget_paid = link["item"], bool(link["item"]["is_checked"])
            if fee["unit"] != "EGP/month":      # it was for this time only
                db.delete_budget_item(item["id"])
                action, saved = "removed", json.dumps(item)
            elif not budget_paid:
                db.toggle_budget_item_checked(item["id"])
                action = "ticked"
        db._execute("UPDATE bank_fees SET txn_id = ?, budget_item_id = ?, budget_action = ?, budget_json = ? WHERE id = ?",
                    (txn_id, link["item"]["id"] if link else None, action, saved, row_id))
        db.log_disc_event(account["name"], before, disc(), f"{note} EGP {amount:,.2f}")
        db.log_event("CreditCard" if txn_id else "Payroll", "bank_fee", entity_name=account["name"],
                     description=note, amount=amount)
        # A ticked budget item is already in the spending record, which knows a card
        # transaction by its id and matches the two by itself.
        if txn_id or not (budget_paid or action == "ticked"):
            _spending("record", db, day=day.isoformat(), amount=amount, direction="out", category=_category(),
                      merchant=account["name"], note=note, source="card" if txn_id else "manual",
                      account_id=account["id"], ref_kind="card_txn" if txn_id else "bank_fee",
                      ref_id=txn_id or row_id)
        return jsonify({"ok": True, "id": row_id})

    @app.route("/api/bank-fees/<int:row_id>", methods=["DELETE"])
    @_one_at_a_time
    def api_bank_fee_undo(row_id):
        row = next((r for r in _live_records(db) if r["id"] == row_id), None)
        account = db.get_account(row["account_id"]) if row else None
        if account is None:
            return _fail("Not found", 404)
        before = disc()
        if account["kind"] == "card":
            db.set_account_balance(account, db.get_card_state(account)["available"] + row["amount"])
            if row["txn_id"]:
                db.delete_transaction(row["txn_id"])
        else:
            db.set_account_balance(account, db.get_account_balance(account) + row["amount"])
        _forget(db, row)
        note = f"Undid {FEE_LABELS[row['fee_key']].lower()} EGP {row['amount']:,.2f}"
        db.log_disc_event(account["name"], before, disc(), note)
        db.log_event("CreditCard" if account["kind"] == "card" else "Payroll", "bank_fee_undone",
                     entity_name=account["name"], description=note, amount=row["amount"])
        return jsonify({"ok": True})

    @app.route("/api/accounts/<int:account_id>/costs")
    def api_card_costs(account_id):
        card = account_or_none(account_id, "card")
        if card is None:
            return _fail("Not found", 404)
        state, sums = db.get_card_state(card), {}
        for name in ("balance", "foreign"):
            raw = request.args.get(name, "")
            sums[name] = _number(raw) if raw else None
            if raw and (sums[name] is None or not 0 < sums[name] <= 1e9):
                return _fail("Enter an amount above 0")
        balance = sums["balance"] or max(state["statement_due"]["total"], 0.0) or max(state["statement_estimate"], 0.0)
        return jsonify({"ok": True, "ask_bank": card.get("bank_code") is None, "name": card["name"],
                        **card_costs(card, balance, sums["foreign"])})
