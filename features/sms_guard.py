"""Which bank SMS wait for one tap because they look unusual.

Anyone can send an SMS that shows a bank's name as its sender, so a message a phone
sends in is only recorded by itself when it fits the account. Three rules, all
measured against the account's own figures:

1. The bank's balance (or available limit) in the message is far from what the app
   has after this amount: more than EGP 1,000 and more than 10% off. Small gaps are
   normal (fees no SMS states) and are still taken over from the bank.
2. A large amount with no such figure to back it up: over EGP 5,000 and more than
   3 times the largest of its kind in the last 180 days, or, with fewer than 5 to
   compare with, more than the account holds.
3. A date in the future: that figure would hide every real message until then.

Waiting messages move nothing. No database here except the switch.
"""
from __future__ import annotations

from datetime import date, timedelta
from money_words import CUR

SETTING = "sms_hold_unusual"        # "1" (default) or "0", per database
HELD = "held"                       # bank_messages.note: it looked unusual when it came
GAP, GAP_SHARE = 1000.0, 0.10
LARGE, LARGE_TIMES = 5000.0, 3
HISTORY_DAYS, HISTORY_MIN = 180, 5


def enabled(db) -> bool:
    return db.get_setting(SETTING, "1") != "0"


def switch(db, on: bool) -> None:
    db.set_setting(SETTING, "1" if on else "0")


def _egp(n: float) -> str:
    return f"{'−' if n < 0 else ''}{CUR} {abs(n):,.2f}".removesuffix(".00")


def future(event_day: str, today: date) -> str:
    if event_day > (today + timedelta(days=1)).isoformat():
        return "This message is dated in the future. Check it with your bank before you apply it."
    return ""


def gap(bank_says: float, expected: float, size: float, what: str) -> str:
    """*size*: what 10% is taken of (the balance, or a card's credit limit)."""
    if abs(bank_says - expected) <= max(GAP, GAP_SHARE * abs(size)) + 0.005:
        return ""
    return (f"It says your {what} is {_egp(bank_says)}, but {_egp(expected)} was expected. "
            "Sender names can be faked, so check your bank's app, then apply it if it's right.")


def large(amount: float, earlier: list[float], size: float) -> str:
    """*earlier*: amounts of the same direction recorded before it; *size*: what the
    account holds."""
    if amount <= LARGE:
        return ""
    if len(earlier) >= HISTORY_MIN:
        if amount <= LARGE_TIMES * max(earlier):
            return ""
        why = f"the largest one before was {_egp(max(earlier))}"
    elif amount > size:
        why = f"the account has {_egp(size)}"
    else:
        return ""
    return (f"{_egp(amount)} is unusually large here: {why}. "
            "Sender names can be faked, so check your bank's app, then apply it if it's right.")
