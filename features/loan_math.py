"""Loan arithmetic for features/loans.py: no database, no Flask, Decimal throughout.

Two families of debt behave differently, and mixing them up gives wrong advice:

  accruing  ('reducing', 'revolving'): interest is worked out every month on what is
            still owed, so paying extra saves interest. `balance` is that principal.
  fixed     ('flat', 'sale', 'free'): the whole price was agreed on day one. `balance`
            is what is left of the agreed total, and paying extra only ends the plan
            sooner, unless the lender agrees to an early-settlement discount.

Months are plain numbers (year * 12 + month - 1), so they can be added and compared.
"""
from decimal import ROUND_HALF_UP, Decimal

CENT = Decimal("0.01")
ZERO = Decimal(0)
ACCRUING = ("reducing", "revolving")
FIXED = ("flat", "sale", "free")
MAX_MONTHS = 600   # 50 years: beyond this a debt is shown as never ending


def D(value) -> Decimal:
    return value if isinstance(value, Decimal) else Decimal(str(value or 0))


def cents(value) -> Decimal:
    return D(value).quantize(CENT, ROUND_HALF_UP)


def month_index(period: str) -> int:
    """'YYYY-MM' (or an ISO date) as a month number."""
    return int(period[:4]) * 12 + int(period[5:7]) - 1


def month_name(index: int) -> str:
    return f"{index // 12:04d}-{index % 12 + 1:02d}"


def monthly_rate(annual_rate) -> Decimal:
    """Annual percent to the monthly fraction banks use: rate / 12."""
    return D(annual_rate) / 1200


def level_payment(principal, annual_rate, months: int) -> Decimal:
    """The equal monthly payment that clears a reducing-balance loan in *months*."""
    principal, i = D(principal), monthly_rate(annual_rate)
    if i == 0:
        return cents(principal / months)
    return cents(principal * i / (1 - (1 + i) ** -months))


def flat_interest(principal, annual_rate, months: int) -> Decimal:
    """Flat-rate interest: the rate is charged on the full original amount all along."""
    return cents(D(principal) * D(annual_rate) / 100 * months / 12)


def charge_for(balance: Decimal, rate: Decimal, months: int, method: str) -> Decimal:
    """Interest for *months* months on an accruing balance (0 when none has passed)."""
    if months <= 0 or balance <= 0:
        return ZERO
    if method == "revolving":   # unpaid interest itself earns interest
        return cents(balance * ((1 + rate) ** months - 1))
    return cents(balance * rate * months)


def yearly_cost(received, payment, months: int, last_payment=None) -> dict:
    """What a plan really costs per year, from the cash alone.

    *received* is the money (or cash price) actually had on day one, after any fee
    taken up front. Finds the monthly rate that makes the payments worth exactly that.
    Returns {"apr": monthly rate x 12, "ear": with compounding}, in percent, or None
    for each when there is no answer.
    """
    received, payment = float(received), float(payment)
    last = float(payment if last_payment is None else last_payment)
    paid = payment * (months - 1) + last
    if received <= 0 or months <= 0 or payment <= 0:
        return {"apr": None, "ear": None}
    if paid <= received + 0.005 * months:
        return {"apr": 0.0, "ear": 0.0}

    def present(i: float) -> float:
        v = 1 / (1 + i)
        return payment * (1 - v ** (months - 1)) / i + last * v ** months

    low, high = 1e-9, 1.0
    while present(high) > received and high < 1e6:
        high *= 2
    for _ in range(200):
        mid = (low + high) / 2
        if present(mid) > received:
            low = mid
        else:
            high = mid
    return {"apr": round(low * 1200, 2), "ear": round(((1 + low) ** 12 - 1) * 100, 2)}


def compounded_yearly(annual_rate) -> float:
    """The effective annual rate of a monthly-compounding rate."""
    return round(((1 + float(D(annual_rate)) / 1200) ** 12 - 1) * 100, 2)


def grow(balance, annual_rate, months: int) -> Decimal:
    """What a balance becomes if nothing is paid for *months* months."""
    return cents(D(balance) * (1 + monthly_rate(annual_rate)) ** months)


def replay(terms: dict, opening: dict, events: list[dict]) -> dict:
    """Where a debt stands after its recorded *events*, worked out from scratch.

    Nothing but the events is stored, so undoing one is just leaving it out.
    terms:   method, rate (monthly), fee (monthly), share (interest part of a fixed total)
    opening: balance, month (last month already dealt with when the loan was added)
    events:  {id, kind due|extra|balance|settle, month, amount, fee} in recorded order
    """
    method, rate, fee, share = terms["method"], terms["rate"], terms["fee"], terms["share"]
    fixed = method in FIXED
    balance, through = opening["balance"], opening["month"]
    interest_left = cents(balance * share) if fixed else ZERO
    rows, paid_in, settled = [], {}, False
    interest_paid = fees_paid = principal_paid = ZERO
    for event in events:
        amount, kind, month = event["amount"], event["kind"], event["month"]
        interest = fees = ZERO
        if kind == "balance":
            principal = balance - amount   # the lender's own figure replaces ours
            balance = amount
            # It includes interest up to last month; this month's is still to come.
            through = max(through, month - 1)
            interest_left = cents(balance * share) if fixed else ZERO
        elif kind == "settle":
            fees = event["fee"]
            figure = amount - fees
            still_principal = balance - interest_left if fixed else balance
            interest = max(figure - still_principal, ZERO)
            principal = figure - interest
            balance, interest_left, settled = ZERO, ZERO, True
        else:
            if kind == "due":
                gap = max(month - through, 0)
                fees = min(fee * gap, amount)
                if not fixed:
                    interest = charge_for(balance, rate, gap, method)
                through = max(through, month)
                paid_in[month] = paid_in.get(month, ZERO) + amount
            if fixed:
                part = amount - fees
                interest = interest_left if part >= balance else min(cents(part * share), interest_left)
                interest_left -= interest
                balance = max(balance - part, ZERO)
            else:
                balance = max(balance + interest - (amount - fees), ZERO)
            principal = amount - fees - interest
        if kind != "balance":
            interest_paid += interest
            fees_paid += fees
            principal_paid += principal
        rows.append({"id": event["id"], "interest": interest, "fees": fees,
                     "principal": principal, "balance": balance})
    return {"balance": balance, "through": through, "interest_left": interest_left,
            "paid_in": paid_in, "rows": rows, "settled": settled,
            "interest_paid": interest_paid, "fees_paid": fees_paid, "principal_paid": principal_paid}


def due_now(terms: dict, opening: dict, state: dict, month: int) -> dict:
    """This month's payment: {"left": still to pay, "interest": the interest and fee in
    it, "payoff": the most that can be paid, "started": whether this month counts at all}."""
    balance, fee = state["balance"], terms["fee"]
    none = {"left": ZERO, "interest": ZERO, "payoff": balance, "started": False}
    if balance <= 0 or month <= opening["month"]:
        return none
    if any(m > month for m in state["paid_in"]):
        return none   # a later month is already recorded, so this one is behind us
    gap = max(month - state["through"], 0)
    fees = fee * gap
    if terms["method"] in FIXED:
        interest = ZERO
        one_month = fee if gap else ZERO
    else:
        interest = charge_for(balance, terms["rate"], gap, terms["method"])
        one_month = (charge_for(balance, terms["rate"], 1, terms["method"]) + fee) if gap else ZERO
    payoff = balance + interest + fees
    paid = state["paid_in"].get(month, ZERO)
    left = min(max(terms["payment"] + fee - paid, ZERO), payoff)
    return {"left": left, "interest": one_month, "payoff": payoff, "started": True}


def first_unpaid(due: dict, month: int) -> int:
    return month if due["left"] > 0 else month + 1


def never_ends(terms: dict, balance: Decimal) -> bool:
    """Negative amortisation: the payment doesn't even cover the month's interest."""
    return (terms["method"] in ACCRUING and balance > 0
            and terms["payment"] <= charge_for(balance, terms["rate"], 1, terms["method"]))


def _open(debt: dict) -> dict:
    return {**debt, "bal": debt["state"]["balance"], "thr": debt["state"]["through"],
            "int_left": debt["state"]["interest_left"], "done": None}


def _step(d: dict, month: int, pay_cap: Decimal | None = None) -> dict:
    """One month of one debt: charge interest and the fee, make the regular payment."""
    terms = d["terms"]
    gap = max(month - d["thr"], 0)
    fees = terms["fee"] * gap
    interest = ZERO
    if terms["method"] not in FIXED:
        interest = charge_for(d["bal"], terms["rate"], gap, terms["method"])
    d["thr"] = max(d["thr"], month)
    wanted = terms["payment"] if pay_cap is None else max(pay_cap - fees, ZERO)
    if terms["method"] in FIXED:
        part = min(wanted, d["bal"])
        interest = d["int_left"] if part >= d["bal"] else min(cents(part * terms["share"]), d["int_left"])
        d["int_left"] -= interest
        d["bal"] -= part
        principal = part - interest
    else:
        part = min(wanted, d["bal"] + interest)
        d["bal"] += interest - part
        principal = part - interest
    return {"period": month_name(month), "payment": part + fees, "interest": interest,
            "fees": fees, "principal": principal, "balance": d["bal"], "spare": wanted - part}


def project(debt: dict, month: int) -> dict:
    """The schedule ahead if only the regular payment is made from now on.
    debt: {terms, state, due}. months is None when the debt never ends."""
    d, rows = _open(debt), []
    at = first_unpaid(debt["due"], month)
    stuck = never_ends(debt["terms"], d["bal"])
    limit = 12 if stuck else MAX_MONTHS
    while d["bal"] > 0 and len(rows) < limit:
        partial = debt["due"]["left"] if not rows and at == month and month in debt["state"]["paid_in"] else None
        rows.append(_step(d, at, partial))
        at += 1
    ended = d["bal"] <= 0
    return {"rows": rows, "months": len(rows) if ended else None,
            "ends": rows[-1]["period"] if ended and rows else None,
            "interest": sum((r["interest"] for r in rows), ZERO) if ended else None,
            "fees": sum((r["fees"] for r in rows), ZERO) if ended else None,
            "total": sum((r["payment"] for r in rows), ZERO) if ended else None}


def order(debts: list[dict], strategy: str, riba_first: bool = True) -> list[dict]:
    """Which debt gets the extra money first.

    avalanche: the one where extra money saves the most interest. A fixed-price debt saves
    nothing by paying early, so it ranks after every accruing one, by its real yearly cost.
    snowball: the smallest balance, for quick wins.
    """
    def key(d):
        riba = 0 if d["riba"] or not riba_first else 1
        if strategy == "snowball":
            return (riba, d["state"]["balance"], d["id"])
        saves = d["terms"]["rate"] if d["terms"]["method"] in ACCRUING else ZERO
        return (riba, -saves, -D(d.get("cost") or 0), d["state"]["balance"], d["id"])
    return sorted(debts, key=key)


def plan(debts: list[dict], month: int, extra=ZERO, strategy: str = "avalanche",
         riba_first: bool = True, roll: bool = True) -> dict:
    """Pay every debt's regular payment, and put *extra* a month on one debt at a time.
    With *roll*, the payment of a finished debt joins the extra money."""
    extra = D(extra)
    live = [_open(d) for d in order(debts, strategy, riba_first) if d["state"]["balance"] > 0]
    interest = fees = freed = ZERO
    at, finished = month, []
    while any(d["done"] is None for d in live) and at - month < MAX_MONTHS:
        spare = extra + (freed if roll else ZERO)
        for d in live:
            if d["done"] is not None or at < first_unpaid(d["due"], month):
                continue
            partial = d["due"]["left"] if at == month and month in d["state"]["paid_in"] else None
            row = _step(d, at, partial)
            interest += row["interest"]
            fees += row["fees"]
            if d["bal"] <= 0:
                d["done"] = at
                finished.append(d)
                freed += d["terms"]["payment"]
                if roll:
                    spare += row["spare"]
        for d in live:
            if spare <= 0:
                break
            if d["done"] is not None:
                continue
            part = min(spare, d["bal"])
            if d["terms"]["method"] in FIXED:
                cost = d["int_left"] if part >= d["bal"] else min(cents(part * d["terms"]["share"]), d["int_left"])
                d["int_left"] -= cost
                interest += cost
            d["bal"] -= part
            spare -= part
            if d["bal"] <= 0:
                d["done"] = at
                finished.append(d)
                freed += d["terms"]["payment"]
        at += 1
    ended = all(d["done"] is not None for d in live)
    return {
        "order": [{"id": d["id"], "ends": month_name(d["done"]) if d["done"] is not None else None}
                  for d in live],
        "months": (max(d["done"] for d in live) - month + 1 if live else 0) if ended else None,
        "ends": (month_name(max(d["done"] for d in live)) if live else None) if ended else None,
        "interest": interest if ended else None,
        "fees": fees if ended else None,
    }
