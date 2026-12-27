"""Is this charge the one that pays that bill? Used by the bank messages (app.py) and the
spending ledger, so that both give the same answer. No database and no routes here.

A name alone isn't enough: "UBER TRIP" shares its first word with "Uber One", and a ride
isn't the subscription. So where people buy all the time (rides, food, shops) the price and
the day have to fit too, unless the bank's text has the bill's whole name ("UBER *ONE").
"""
from __future__ import annotations

import re

# How sure it is. From PRICE on, the bill is marked paid. MAYBE only asks.
NO, MAYBE, PRICE, NAME = 0, 1, 2, 3

# What people buy again and again at one place, by the ledger's kinds of shop (spending.SLOTS).
EVERYDAY = {"groceries", "eating", "transport", "health", "shopping", "clothes", "home", "fun", "travel"}
# They sell subscriptions, and many other things under the same name.
STORES = {"apple com bill", "itunes", "google play"}

NEAR_DAYS = 3        # around the billing day, for a charge that has the exact price
ASK_DAYS = 5         # ... and for one worth a question
CLOSE = 0.25         # a bill can come a little higher or lower than planned
FOREIGN_CLOSE = 0.05 # the same price in another currency moves with the rate and the bank's fee

AR_LATIN = str.maketrans({
    "ا": "a", "أ": "a", "إ": "e", "آ": "a", "ٱ": "a", "ب": "b", "ت": "t", "ث": "s", "ج": "g",
    "ح": "h", "خ": "kh", "د": "d", "ذ": "z", "ر": "r", "ز": "z", "س": "s", "ش": "sh", "ص": "s",
    "ض": "d", "ط": "t", "ظ": "z", "ع": "a", "غ": "gh", "ف": "f", "ق": "k", "ك": "k", "ل": "l",
    "م": "m", "ن": "n", "ه": "h", "ة": "a", "و": "w", "ي": "y", "ى": "a", "ئ": "e", "ؤ": "o",
    "ء": "", "ـ": "",
})


def name_keys(name: str) -> list[str]:
    """A rough sound key per word, the same for Arabic and Latin spellings
    (كريم, Karim, Kareem → krm; سامي, Samy → sm), so the sender name in an
    InstaPay SMS can be matched with a person in Debts."""
    keys = []
    for word in re.findall(r"[a-z]+", (name or "").translate(AR_LATIN).lower()):
        word = word.replace("ph", "f").replace("q", "k").replace("j", "g").replace("x", "ks")
        key = word[0] + re.sub(r"[aeiouwy]", "", word[1:])
        keys.append(re.sub(r"(.)\1+", r"\1", key))
    return keys


def _letters(text: str) -> str:
    return re.sub(r"[^a-z0-9]+", "", (text or "").lower())


def fit(bill: str, shop: str, least: int = 3) -> tuple[int, bool]:
    """How well a bill's name fits a shop's name in a bank message (0 = not at all), and
    whether the whole name is there. "Netflix" is in NETFLIX.COM, and so is "نتفليكس" (by its
    sound). "Uber One" shares only its first word with UBER TRIP."""
    name, key = _letters(bill), _letters(shop)
    words = [w for w in re.split(r"[^A-Za-z0-9]+", shop or "") if w]
    first = _letters(words[0]) if words else ""
    if len(name) >= least:
        if key and name in key:
            return len(name), True
        return (len(name), False) if len(first) >= 4 and first in name else (0, False)
    sounds, heard = [k for k in name_keys(bill) if len(k) >= 3], name_keys(shop)
    if not sounds or sounds[0] not in heard:
        return 0, False
    return len(sounds[0]), all(k in heard for k in sounds)


def days_apart(billing_day, day: int) -> int:
    """Days between a charge and the bill's day of the month, 0 when the bill has none."""
    if not billing_day:
        return 0
    apart = abs(int(billing_day) - int(day))
    return min(apart, 30 - apart) if apart <= 30 else 0


def rank(bill: str, shop: str, brand: str, kind: str, *, same: bool, close: bool, apart: int) -> int:
    """How sure it is that a charge at *shop* pays *bill*. *brand* and *kind*: what the ledger
    knows about the shop. *same*, *close*: how its price fits. *apart*: days from the bill's day."""
    score, whole = fit(bill, shop)
    if not score:
        return NO
    everyday = kind in EVERYDAY or brand in STORES
    if whole and everyday and _letters(bill) == _letters(brand):
        whole = False   # a subscription called just "Uber": every ride has that name
    if whole or (kind == "subs" and not everyday):
        return NAME
    if everyday:
        if same and apart <= NEAR_DAYS:
            return PRICE
        return MAYBE if close and apart <= ASK_DAYS else NO
    return PRICE if close else MAYBE


# ── what the user said ───────────────────────────────────────────────────────

def shop_key(shop: str) -> str:
    """A shop's name without the numbers that change from one charge to the next."""
    words = re.findall(r"[^\W_]+", (shop or "").lower())
    return " ".join([w for w in words if not w.isdigit()] or words)[:80]


def refused(said: list, bill_id: int, shop: str) -> int:
    """How sure a match has to be *more* than, after "that isn't this bill" about this shop."""
    key = shop_key(shop)
    return max((r[2] for r in said if len(r) == 3 and r[0] == bill_id and r[1] == key), default=NO)


def refuse(said: list, bill_id: int, shop: str, how_sure: int) -> list:
    key = shop_key(shop)
    how_sure = max(how_sure, MAYBE, refused(said, bill_id, shop))
    return [r for r in said if r[:2] != [bill_id, key]][-299:] + [[bill_id, key, how_sure]]
