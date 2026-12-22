"""Turn a researched tariff file into data/banks_eg.json, the catalog the app reads.

    python3 data/build_banks.py <research.json>

A figure is kept only with an https source, a date and a believable value. Every kept
figure becomes a list of options, each saying which account type and tier it covers, so
the app never shows a savings figure on a current account or a Gold fee on a Classic card.
The SCOPE table below holds what the research notes say in words.
"""
import json
import re
import sys
from pathlib import Path

OUT = Path(__file__).with_name("banks_eg.json")

# figure -> (believable range, allowed units)
FIELDS = {
    "minimum_balance": ((0, 10_000_000), {"EGP"}),
    "below_minimum_fee": ((0, 2_000), {"EGP/month"}),
    "account_fee": ((0, 5_000), {"EGP/month", "EGP/quarter", "EGP/year"}),
    "credit_card_annual_fee": ((0, 30_000), {"EGP/year"}),
    "foreign_transaction_fee": ((0, 15), {"percent"}),
    "late_payment_fee": ((0, 2_000), {"EGP", "percent of minimum payment"}),
    "monthly_interest": ((0, 10), {"percent/month"}),
    "minimum_payment": ((1, 100), {"percent"}),
    "grace_days": ((1, 70), {"days"}),
    "supplementary_card_fee": ((0, 30_000), {"EGP/year"}),
    "cash_advance_fee": ((0, 200), {"EGP", "percent"}),
    "instapay_fee": ((0, 5), {"EGP", "percent"}),
}
ACCOUNT_FIELDS = ("minimum_balance", "below_minimum_fee", "account_fee")
SHORT = {
    "nbe": "NBE", "banque_misr": "BM", "cib": "CIB", "qnb": "QNB", "banque_du_caire": "BDC", "aaib": "AAIB",
    "alexbank": "ALEX", "hsbc_eg": "HSBC", "faisal_islamic": "FIB", "adib_eg": "ADIB", "albaraka_eg": "ABE",
    "kfh_eg": "KFH", "emirates_nbd_eg": "ENBD", "credit_agricole_eg": "CAE", "fabmisr": "FAB", "hdb": "HDB",
    "arab_bank_eg": "AB", "egbank": "EGB", "suez_canal_bank": "SCB", "saib": "SAIB", "ebank": "EBE",
    "vodafone_cash": "VC", "instapay": "IPN",
}
SAVINGS, CURRENT = ["savings"], ["current"]
# Figures the notes limit to something the user's own account may not be: dropped.
DROP = {
    ("credit_agricole_eg", "minimum_balance"): "The published minimum is for opening the account, not for keeping it.",
    ("hsbc_eg", "credit_card_annual_fee"): "Free only above a yearly spend; the fee below it was not found.",
}
# (bank, figure) -> {tier name in the research: (account types, tier shown to the user)}; "" is the headline.
SCOPE = {
    ("banque_misr", "minimum_balance"): {"": (CURRENT, "Super Cash Current Daily")},
    ("banque_misr", "below_minimum_fee"): {"": (CURRENT, "Super Cash Current Daily")},
    ("banque_misr", "account_fee"): {"": (CURRENT, "Super Cash Current Daily")},
    ("banque_du_caire", "minimum_balance"): {"Current": (CURRENT, None), "Savings": (SAVINGS, None)},
    ("alexbank", "minimum_balance"): {
        "Saving": (SAVINGS, None), "Current Account": (CURRENT, None),
        "Pension Saving": (SAVINGS, "Pension Saving"), "Youth Saving": (SAVINGS, "Youth Saving")},
    ("alexbank", "account_fee"): {"": (SAVINGS, None)},
    ("albaraka_eg", "minimum_balance"): {
        "Individuals (general)": (CURRENT, None), "Local currency saving": (SAVINGS, None),
        "Daily profit current": (CURRENT, "Daily profit current")},
    ("credit_agricole_eg", "below_minimum_fee"): {
        "Current": (CURRENT, None), "Ahlan Digital": (CURRENT, "Ahlan Digital"),
        "Excellence": (CURRENT, "Excellence")},
    ("fabmisr", "minimum_balance"): {"": (SAVINGS, None)},
    ("fabmisr", "supplementary_card_fee"): {"All except World Elite": (None, None), "World Elite": (None, "World Elite")},
    ("hsbc_eg", "account_fee"): {"": (None, "Personal Banking")},
}
# (bank, figure, note for the general figure, the figures the note gives for other types)
EXCEPTIONS = [
    ("alexbank", "account_fee", "", [{"products": CURRENT, "value": 60, "unit": "EGP/month"}]),
    ("hsbc_eg", "account_fee", "Taken quarterly", [
        {"tier": "Advance", "value": 0}, {"tier": "Premier (balance based)", "value": 0}]),
    ("credit_agricole_eg", "account_fee", "", [{"products": CURRENT, "tier": "Ahlan Digital", "value": 120}]),
    ("albaraka_eg", "account_fee", "", [{"products": CURRENT, "tier": "Daily profit current", "value": 55}]),
]
# Everything found for this bank is for one card only.
ONE_CARD = {"nbe": "Standard Mastercard"}
CARD_FIELDS = tuple(f for f in FIELDS if f not in ACCOUNT_FIELDS and f != "instapay_fee")


def _date(raw: str) -> tuple[str, str] | None:
    """("2026-07-14", "published"): the first date in a free-text as_of, and what it dates."""
    found = re.search(r"20\d\d(?:-\d\d){0,2}", str(raw or ""))
    return (found.group(), "retrieved" if "retrieved" in raw else "published") if found else None


def _option(field: str, raw: dict, parent: dict, products, tier) -> tuple[dict | None, str]:
    """One checked option, or the reason it was dropped."""
    get = lambda k: raw.get(k) if raw.get(k) not in (None, "") else parent.get(k)   # noqa: E731
    (low, high), units = FIELDS[field]
    value, unit, url, dated = get("value"), get("unit"), str(get("source_url") or ""), _date(get("as_of"))
    if not url.startswith("https://"):
        return None, "no source"
    if not dated:
        return None, "no date"
    if isinstance(value, bool) or not isinstance(value, (int, float)) or not low <= value <= high:
        return None, f"value {value!r} out of range"
    if unit not in units:
        return None, f"unit {unit!r}"
    if get("confidence") not in ("official", "official_low", "third_party", "press"):
        return None, "unknown confidence"
    out = {"products": products, "tier": tier, "value": value, "unit": unit, "note": get("note") or "",
           "source_url": url, "as_of": dated[0], "as_of_kind": dated[1], "confidence": get("confidence")}
    floor, cap = get("min_value"), get("max_value")
    if floor is not None and cap is not None and floor > cap:
        return None, "floor above cap"
    if floor is not None:
        out["min_value"] = floor
    if cap is not None:
        out["max_value"] = cap
    return out, ""


def clean(raw: dict) -> tuple[dict, list[str]]:
    banks, dropped = [], []
    for b in raw["banks"]:
        key, figures = b["key"], {}
        for field in FIELDS:
            fig = b.get(field)
            if not fig:
                continue
            if (key, field) in DROP:
                dropped.append(f"{key}.{field}: {DROP[(key, field)]}")
                continue
            tiers = {t["tier"]: t for t in fig.get("tiers") or []} or {"": fig}
            scope = SCOPE.get((key, field), {})
            unknown = set(scope) - set(tiers)
            if unknown:
                dropped.append(f"{key}.{field}: SCOPE names missing tiers {sorted(unknown)}, check it")
            options = []
            for i, (name, tier_fig) in enumerate(tiers.items()):
                default_tier = name or (ONE_CARD.get(key) if field in CARD_FIELDS else None)
                products, tier = scope.get(name, (None, default_tier))
                if products is None and field in ACCOUNT_FIELDS:
                    products = ["current", "savings"]   # payroll, wallet and prepaid terms were never sourced
                if products is None and field in CARD_FIELDS:
                    products = ["islamic_card" if b["type"] == "islamic" else "credit_card"]
                # A tier inherits its figure's source. The note describes the headline tier, listed first.
                option, why = _option(field, tier_fig, {**fig, "note": ""} if i else fig, products, tier)
                if option:
                    options.append(option)
                else:
                    dropped.append(f"{key}.{field} {name}: {why}")
            if options:
                figures[field] = options
        senders = [s for s in b.get("sms_senders") or [] if b.get("sms_senders_source")]
        banks.append({
            "code": key, "name_en": b["name_en"], "name_ar": b["name_ar"], "short": SHORT.get(key, b["name_en"][:3].upper()),
            "type": b["type"], "pickable": key != "instapay",   # a transfer app: it holds no balance
            "sms_senders": senders, "figures": figures,
        })
    # Exceptions the research left in a note, each from the same document as its figure.
    by_code = {b["code"]: b["figures"] for b in banks}
    for code, field, note, exceptions in EXCEPTIONS:
        if by_code.get(code, {}).get(field):
            base = by_code[code][field][0]
            base["note"] = note
            by_code[code][field] += [{**base, "note": "", **e} for e in exceptions]
    meta = raw["_meta"]
    return {"version": 1, "as_of": meta["created"], "country": meta["country"], "currency": meta["currency"],
            "banks": banks}, dropped


if __name__ == "__main__":
    catalog, dropped = clean(json.loads(Path(sys.argv[1]).read_text(encoding="utf-8")))
    OUT.write_text(json.dumps(catalog, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    print(f"{len(catalog['banks'])} banks, {sum(len(o) for b in catalog['banks'] for o in b['figures'].values())} figures")
    print("\n".join(f"dropped {d}" for d in dropped))
