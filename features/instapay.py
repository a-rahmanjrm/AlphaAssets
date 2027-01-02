"""What an InstaPay transfer costs, whether it is about a debt, and what to suggest to the person.

Pure rules, no database: app.py "BANK SMS" asks here and records the answer. A transfer
never records itself: the person always says what it is about (their rule, 2027-01-01).
What they said before only makes the next question easier.
"""
from __future__ import annotations

from collections import Counter

ABOUT = ("debt", "bill", "none", "own")     # someone's debt, a bill of the budget, something else, between the person's own accounts
FEE_PERCENT, FEE_MIN, FEE_MAX = 0.1, 0.5, 20.0
OPEN = 0.005                        # less than this is no debt
LEARN_FROM = 5                      # the newest answers about the same sender or amount
SAME_AMOUNT = 2                     # an amount alone says something from its second time on


def fee(amount: float) -> float:
    """What the sender pays on top: the SMS states the amount only."""
    return round(min(max(amount * FEE_PERCENT / 100, FEE_MIN), FEE_MAX), 2)


def open_debt(balance: float, incoming: bool) -> float:
    """What this transfer can pay back. *balance*: above zero, they owe the user."""
    return round(max(balance if incoming else -balance, 0.0), 2)


def split(amount: float, balance: float, incoming: bool, extra: str) -> list[tuple[float, str]] | None:
    """The debt entries of a transfer with someone: (amount, "paid" or "debt"). Nothing open: it is a new
    debt. More than is open: *extra* says what the rest is, "debt" (now owed the other way) or "none"
    (no debt). None: that has to be asked first."""
    due = open_debt(balance, incoming)
    if due <= OPEN:
        return [(amount, "debt")]
    if amount <= due + OPEN:
        return [(amount, "paid")]
    if extra not in ("debt", "none"):
        return None
    return [(due, "paid")] + ([(round(amount - due, 2), "debt")] if extra == "debt" else [])


def _usual(answers: list[dict]) -> dict | None:
    """The answer given most of the last times, if it is a clear one. *answers*: newest first."""
    last = [(a["about"], a["uid"] if a["about"] == "debt" else "") for a in answers[:LEARN_FROM]]
    if not last:
        return None
    (about, uid), times = Counter(last).most_common(1)[0]
    return {"about": about, "uid": uid, "times": times} if times * 2 > len(last) else None


def suggest(*, amount: float, name: str, incoming: bool, past: list[dict], people: list[dict], named: str = "") -> dict:
    """{"about", "uid", "why"}: the likely answer, about "" when nothing points to one.
    *past*: earlier answers of the same direction, newest first: {"name", "amount", "about", "uid"}.
    *people*: {"uid", "balance"}. *named*: the one person whose name fits the sender's.
    A debt that is settled is never suggested as paid back once more."""
    due = {p["uid"]: open_debt(p["balance"], incoming) for p in people}

    def learned(answers: list[dict], why: str) -> dict | None:
        usual = _usual(answers)
        if not usual:
            return None
        if usual["about"] == "debt" and due.get(usual["uid"], 0) <= OPEN:
            return {"about": "none", "uid": usual["uid"], "why": "settled"} if usual["uid"] in due else None
        return {"about": usual["about"], "uid": usual["uid"], "why": why}

    if name:
        found = learned([p for p in past if p["name"] == name], "name_before")
        if found:
            return found
        if named:
            return ({"about": "debt", "uid": named, "why": "name"} if due.get(named, 0) > OPEN
                    else {"about": "none", "uid": named, "why": "settled"})
        return {"about": "", "uid": "", "why": ""}
    exact = [uid for uid, open_ in due.items() if open_ > OPEN and abs(open_ - amount) <= OPEN]
    if len(exact) == 1:
        return {"about": "debt", "uid": exact[0], "why": "exact"}
    same = [p for p in past if abs(p["amount"] - amount) <= OPEN]
    found = learned(same, "amount_before") if len(same) >= SAME_AMOUNT else None
    return found or {"about": "", "uid": "", "why": ""}


def likely_bill(amount: float, bills: list[dict], past: list[dict]) -> int | None:
    """The bill this transfer probably pays: the one the same amount paid before, else the only one that
    costs exactly this much. *bills*: what is still unpaid, {"id", "left"}; *past*: as in suggest(), with "bill"."""
    still = {b["id"] for b in bills}
    before = next((p for p in past if abs(p["amount"] - amount) <= OPEN), None)
    if before and before["about"] == "bill":
        return before["bill"] if before["bill"] in still else None
    exact = [b["id"] for b in bills if abs(b["left"] - amount) <= OPEN]
    return exact[0] if len(exact) == 1 else None


def likely_people(amount: float, incoming: bool, people: list[dict], past: list[dict]) -> list[str]:
    """Everyone's uid, the likeliest first: an open debt near this amount, then who it was about most often."""
    often = Counter(p["uid"] for p in past if p["about"] == "debt")

    def order(p: dict):
        due = open_debt(p["balance"], incoming)
        return (due <= OPEN, abs(due - amount) if due > OPEN else 0, -often[p["uid"]], p["uid"])
    return [p["uid"] for p in sorted(people, key=order)]
