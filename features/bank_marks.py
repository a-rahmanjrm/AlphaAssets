"""Which bank something is with, so that it shows that bank's icon.

static/shared/banks.json has the banks by country; the pages and the Android app read it, too. An account with a bank
chosen in its form shows that one. Else the bank is found: by the sender of the account's messages, then by what is
written (a name, a lender). Banks with one brand in two countries are two banks: the account's currency says which.
Nothing found is "", and a general bank icon stands there. The fees are in features/banks.py.
"""
from __future__ import annotations

import json
import re
import unicodedata
from functools import lru_cache
from pathlib import Path

FILE = Path(__file__).resolve().parent.parent / "static" / "shared" / "banks.json"
NONE = "none"                   # the person wants the general icon, whatever is written
COUNTRY = {"EGP": "EG", "AED": "AE", "SAR": "SA", "QAR": "QA", "KWD": "KW", "BHD": "BH", "OMR": "OM", "JOD": "JO", "LBP": "LB",
           "IQD": "IQ", "MAD": "MA", "TND": "TN", "TRY": "TR", "SDG": "SD", "CNY": "CN", "USD": "US", "GBP": "GB", "CHF": "CH",
           "JPY": "JP", "CAD": "CA", "AUD": "AU", "INR": "IN", "SGD": "SG"}


def migrate(conn) -> None:
    for table in ("certificates", "loans"):
        columns = {r[1] for r in conn.execute(f"PRAGMA table_info({table})")}
        if columns and "bank_icon" not in columns:
            conn.execute(f"ALTER TABLE {table} ADD COLUMN bank_icon TEXT NOT NULL DEFAULT ''")      # "" = found by itself


@lru_cache(maxsize=1)
def banks() -> dict[str, dict]:
    return {b["code"]: b for b in json.loads(FILE.read_text(encoding="utf-8"))["banks"]}


def plain(text: str) -> str:
    """Small letters, one form of each Arabic letter, single spaces: as in static/features/looks.js."""
    text = "".join(c for c in unicodedata.normalize("NFKD", str(text).lower()) if not unicodedata.combining(c) and c != "ـ")
    return re.sub(r"[\W_]+", " ", text.translate(str.maketrans("أإآٱىة", "اااايه"))).strip()


@lru_cache(maxsize=1)
def _names() -> list[tuple[str, bool, dict]]:
    """(name, it has to be all that is written, bank), the longest first; then as in the file."""
    out = []
    for bank in banks().values():
        alone = {plain(n) for n in bank["names"] if n.startswith("=")}
        full = [plain(bank["name"]), plain(bank["ar"])]
        full += [re.sub(r" (egypt|مصر)$", "", n) for n in full]        # nobody writes the country of their own bank
        for name in dict.fromkeys([*(plain(n) for n in bank["names"]), *full]):
            out.append((name, name in alone, bank))
    return sorted(out, key=lambda n: -len(n[0]))


def _best(hits: list[tuple[str, bool, dict]], country: str) -> str:
    """Of the longest name that fits: the bank in *country*, else the first one."""
    same = [bank for name, _, bank in hits if len(name) == len(hits[0][0])] if hits else []
    return next((b["code"] for b in same if b["country"] == country), same[0]["code"] if same else "")


def find(text: str, currency: str = "") -> str:
    """The bank whose name is in *text* as whole words, or ""."""
    text = f" {plain(text)} "
    return _best([n for n in _names() if (text == f" {n[0]} " if n[1] else f" {n[0]} " in text)], COUNTRY.get(currency, ""))


def find_sender(sender: str, currency: str = "") -> str:
    """The bank a message comes from. Senders have no spaces: "BanqueMisr", "QNBALAHLI", "ADCB-EG"."""
    country, tight = COUNTRY.get(currency, ""), plain(sender).replace(" ", "")
    if not tight:
        return ""
    return (_best([n for n in _names() if n[0].replace(" ", "") == tight], country) or find(sender, currency)
            or _best([n for n in _names() if len(n[0]) > 4 and n[0].replace(" ", "") in tight], country))


def senders(db) -> dict[int, str]:
    """Who sent each account's last message; the bank it was read as, where the sender wasn't kept."""
    rows = db._execute("SELECT account_id, COALESCE(NULLIF(sender, ''), json_extract(parsed_json, '$.bank'), '') AS who, MAX(id)"
                       " FROM bank_messages WHERE account_id IS NOT NULL"
                       " AND COALESCE(NULLIF(sender, ''), json_extract(parsed_json, '$.bank'), '') != '' GROUP BY account_id", fetch="all")
    return {r["account_id"]: r["who"] for r in rows}


def of_account(account: dict | None, told: dict[int, str]) -> str:
    """An account or a card: the bank chosen, else found. *told*: senders(db)."""
    if not account:
        return ""
    code, currency = account.get("bank_code"), account.get("currency") or ""
    if code:
        return code if code in banks() else ""          # "other": the person said it is none of these
    try:
        typed = json.loads(account.get("terms_json") or "{}").get("sms_sender") or ""
    except (ValueError, AttributeError):
        typed = ""
    return find_sender(typed, currency) or find_sender(told.get(account["id"], ""), currency) or find(account["name"], currency)


def of_entry(chosen: str, written: str, name: str, currency: str, account: dict | None, told: dict[int, str]) -> str:
    """A certificate or a loan: what was chosen, else the bank *written* there; nothing written: what its *name* or its
    account says."""
    if chosen:
        return chosen if chosen in banks() else ""
    if written.strip():
        same = plain(account["name"]) == plain(written) if account else False        # a lender picked from the accounts
        return of_account(account, told) if same else find(written, currency)
    return find(name, currency) or of_account(account, told)


def icon_in(value) -> str | None:
    """The choice as it is stored, or None when there is no such bank."""
    if value in (None, ""):
        return ""
    return value if isinstance(value, str) and (value == NONE or value in banks()) else None
