"""
bank_sms.py
-----------
Reads CIB (Egypt) SMS alerts into plain fields. No database access here:
app.py decides what each message does to the user's accounts.

Formats seen in real CIB alerts (December 2026), English and Arabic. The
numbers, amounts and merchants below are made up:

  card_charge     Your credit card ending with#1111 was charged for EGP 1200.00 at
                  SOME SHOP on 11/12/26 at 23:44. Card available limit is EGP 800.00.
                  Your credit card #3333 was charged for EGP 190.00 at NETFLIX.COM on
                  09/12/26 at 04:28. Available limit is 2300.00 and the available ...
  card_payment    تم سداد مبلغ 5000.00 جم فى بطاقتكم الائتمانية المنتهية بـ 3333 بتاريخ 26-12-12
  account_debit   Your account ending with ********4444 is debited with amount
                  EGP 5,000.00DR On 13 DEC 2026 with transfer to another account.
  account_credit  (the same, "is credited with amount ... CR")
  debit_card      تم خصم EGP 125.00 من بطاقة الخصم المباشر # **5555 باستخدام Apple Pay
                  عند SOME SHOP في 12/12/26 16:56الرصيد المتاح EGP6000.00.
  instapay_out    يرجى العلم انه تم تنفيذ تحويل لحظي بمبلغ 100.00 جم من حسابك المنتهي بـ
                  ********4444 برقم مرجعي 0a1b2c3d بتاريخ 2026-12-12 17:05 ...
  instapay_in     ... بمبلغ 2000.00 جم إلى حسابك المنتهي بـ ********4444 من <name>
                  برقم مرجعي 4e5f6a7b بتاريخ 2026-12-09 15:54 ...
  ad              offers and notices (a link and no transaction wording)
  unknown         anything else; the user decides

Dates: card and debit card alerts use DD/MM/YY, card payments YY-MM-DD,
InstaPay YYYY-MM-DD, account alerts "13 DEC 2026" (the bank's value date,
which can be a day after the money moved).
"""

from __future__ import annotations

import hashlib
import re
from datetime import date, datetime

# Direction marks and isolates that phones may copy along with Arabic text.
_BIDI = re.compile("[‎‏‪-‮⁦-⁩؜﻿]")
_ARABIC_DIGITS = str.maketrans("٠١٢٣٤٥٦٧٨٩۰۱۲۳۴۵۶۷۸۹", "01234567890123456789")
_MONTHS = {m: i for i, m in enumerate(
    ["JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC"], 1)}

NUM = r"(\d[\d,]*(?:\.\d+)?)"
_YA = "[يى]"   # CIB writes both "في" and "فى"

CARD_CHARGE = re.compile(
    r"credit\s+card\s+(?:ending\s+with\s*)?#\s*(?P<digits>\d{3,4})\s+was\s+charged\s+for\s+"
    r"(?P<cur>[A-Z]{3})\s*" + NUM.replace("(", "(?P<amount>", 1) +
    r"\s+at\s+(?P<merchant>.+?)\s+on\s+(?P<d>\d{1,2})/(?P<m>\d{1,2})/(?P<y>\d{2,4})"
    r"(?:\s+at\s+(?P<hh>\d{1,2}):(?P<mm>\d{2}))?",
    re.I | re.S,
)
CARD_AVAILABLE = re.compile(r"available\s+limit\s+is\s+(?:EGP\s*)?" + NUM, re.I)
CARD_REFUND = re.compile(
    r"credit\s+card\s+(?:ending\s+with\s*)?#\s*(?P<digits>\d{3,4}).{0,40}?"
    r"(?:credited|refunded|reversed)\s+(?:for|with|by)\s+(?P<cur>[A-Z]{3})\s*"
    + NUM.replace("(", "(?P<amount>", 1),
    re.I | re.S,
)
CARD_PAYMENT = re.compile(
    r"تم\s+سداد\s+مبلغ\s+" + NUM.replace("(", "(?P<amount>", 1) +
    r".{0,40}?بطاق.{0,40}?المنتهي[ةه]?\s*بـ?\s*\**\s*(?P<digits>\d{3,4})"
    r"(?:.{0,20}?بتاريخ\s*(?P<a>\d{2,4})-(?P<b>\d{1,2})-(?P<c>\d{1,4}))?",
    re.S,
)
ACCOUNT_MOVE = re.compile(
    r"account\s+ending\s+with\s+\**\s*(?P<digits>\d{3,4})\s+is\s+(?P<dir>debited|credited)\s+"
    r"with\s+amount\s+(?P<cur>[A-Z]{3})\s*" + NUM.replace("(", "(?P<amount>", 1) +
    r"\s*(?:DR|CR)?\s*(?:On\s+(?P<d>\d{1,2})\s+(?P<mon>[A-Za-z]{3})[A-Za-z]*\s+(?P<y>\d{4}))?"
    r"(?:\s+with\s+(?P<detail>[^.]+))?",
    re.I | re.S,
)
DEBIT_CARD = re.compile(
    r"تم\s+خصم\s+(?P<cur>[A-Z]{3})\s*" + NUM.replace("(", "(?P<amount>", 1) +
    r"\s+من\s+بطاقة\s+الخصم",
    re.S,
)
INSTAPAY = re.compile(
    r"تحويل\s+لحظ" + _YA + r"\s+بمبلغ\s+" + NUM.replace("(", "(?P<amount>", 1) +
    r"\s*(?:جم|جنيه|EGP)?\s+(?P<dir>من|إلى|الى|إلي|الي)\s+حسابك",
    re.S,
)


def normalize(text: str) -> str:
    """Strip direction marks, use ASCII digits and single spaces."""
    text = _BIDI.sub("", text or "").translate(_ARABIC_DIGITS)
    return re.sub(r"\s+", " ", text).strip()


def text_hash(text: str) -> str:
    return hashlib.sha256(normalize(text).encode("utf-8")).hexdigest()


def _amount(raw: str) -> float:
    return round(float(raw.replace(",", "")), 2)


def _year(raw: str) -> int:
    y = int(raw)
    return y + 2000 if y < 100 else y


def _stamp(y: int, m: int, d: int, hh: int | None = None, mm: int | None = None) -> str | None:
    """'YYYY-MM-DD HH:MM' ('YYYY-MM-DD' without a time), or None if not a real date."""
    try:
        day = date(y, m, d)
    except ValueError:
        return None
    if hh is None:
        return day.isoformat()
    if not (0 <= hh < 24 and 0 <= mm < 60):
        return day.isoformat()
    return f"{day.isoformat()} {hh:02d}:{mm:02d}"


def _find_dmy(text: str) -> tuple[str | None, bool]:
    """A DD/MM/YY date and an HH:MM time anywhere in *text*. Returns (stamp, has_time)."""
    dm = re.search(r"(\d{1,2})/(\d{1,2})/(\d{2,4})", text)
    if not dm:
        return None, False
    tm = re.search(r"(?<![\d/])(\d{1,2}):(\d{2})(?!\d)", text)
    hh, mm = (int(tm.group(1)), int(tm.group(2))) if tm else (None, None)
    stamp = _stamp(_year(dm.group(3)), int(dm.group(2)), int(dm.group(1)), hh, mm)
    return stamp, bool(stamp and len(stamp) > 10)


def _base(kind: str) -> dict:
    return {"kind": kind, "amount": None, "currency": "EGP", "digits": "", "merchant": "",
            "counterparty": "", "ref": "", "event_at": None, "has_time": False,
            "bank_balance": None, "card_available": None, "detail": ""}


def parse(text: str) -> dict:
    """Read one SMS. Always returns a dict with 'kind' (see the module docstring)."""
    t = normalize(text)

    m = CARD_CHARGE.search(t)
    if m:
        out = _base("card_charge")
        out.update(amount=_amount(m["amount"]), currency=m["cur"].upper(), digits=m["digits"],
                   merchant=m["merchant"].strip(" .,"))
        hh = int(m["hh"]) if m["hh"] else None
        mm = int(m["mm"]) if m["mm"] else None
        out["event_at"] = _stamp(_year(m["y"]), int(m["m"]), int(m["d"]), hh, mm)
        out["has_time"] = hh is not None
        avail = CARD_AVAILABLE.search(t)
        if avail:
            out["card_available"] = _amount(avail.group(1))
        return out

    m = CARD_REFUND.search(t)
    if m:
        out = _base("card_refund")
        out.update(amount=_amount(m["amount"]), currency=m["cur"].upper(), digits=m["digits"])
        out["event_at"], out["has_time"] = _find_dmy(t)
        avail = CARD_AVAILABLE.search(t)
        if avail:
            out["card_available"] = _amount(avail.group(1))
        return out

    m = CARD_PAYMENT.search(t)
    if m:
        out = _base("card_payment")
        out.update(amount=_amount(m["amount"]), digits=m["digits"])
        if m["a"]:
            a, b, c = m["a"], int(m["b"]), m["c"]
            # CIB writes YY-MM-DD ("26-12-14"); accept YYYY-MM-DD and DD-MM-YYYY too.
            if len(c) == 4:
                out["event_at"] = _stamp(int(c), b, int(a))
            else:
                out["event_at"] = _stamp(_year(a), b, int(c))
        return out

    m = ACCOUNT_MOVE.search(t)
    if m:
        out = _base("account_debit" if m["dir"].lower() == "debited" else "account_credit")
        out.update(amount=_amount(m["amount"]), currency=m["cur"].upper(), digits=m["digits"],
                   detail=(m["detail"] or "").strip())
        if m["d"] and m["mon"][:3].upper() in _MONTHS:
            out["event_at"] = _stamp(int(m["y"]), _MONTHS[m["mon"][:3].upper()], int(m["d"]))
        return out

    m = DEBIT_CARD.search(t)
    if m:
        out = _base("debit_card")
        out.update(amount=_amount(m["amount"]), currency=m["cur"].upper())
        digits = re.search(r"\*+\s*(\d{3,4})|(\d{3,4})\s*\*+", t)
        if digits:
            out["digits"] = digits.group(1) or digits.group(2)
        merchant = re.search(r"عند\s+(.+?)\s+ف" + _YA + r"\s+\d", t)
        if merchant:
            out["merchant"] = merchant.group(1).strip()
        out["event_at"], out["has_time"] = _find_dmy(t)
        balance = re.search(r"الرصيد\s*المتاح\s*:?\s*(?:EGP|جم)?\s*" + NUM, t)
        if balance:
            out["bank_balance"] = _amount(balance.group(1))
        return out

    m = INSTAPAY.search(t)
    if m:
        incoming = m["dir"] != "من"
        out = _base("instapay_in" if incoming else "instapay_out")
        out["amount"] = _amount(m["amount"])
        digits = re.search(r"\*+\s*(\d{3,4})", t[m.end():])
        if digits:
            out["digits"] = digits.group(1)
        ref = re.search(r"مرجع" + _YA + r"\s+([0-9A-Za-z]+)", t)
        if ref:
            out["ref"] = ref.group(1)
        if incoming:
            name = re.search(r"\*+\s*\d{3,4}\s+من\s+(.+?)\s+برقم", t)
            if name:
                out["counterparty"] = name.group(1).strip()
        when = re.search(r"(\d{4})-(\d{1,2})-(\d{1,2})(?:\s+(\d{1,2}):(\d{2}))?", t)
        if when:
            hh = int(when.group(4)) if when.group(4) else None
            mm = int(when.group(5)) if when.group(5) else None
            out["event_at"] = _stamp(int(when.group(1)), int(when.group(2)), int(when.group(3)), hh, mm)
            out["has_time"] = hh is not None
        return out

    looks_like_money = re.search(
        r"charged|debited|credited|declined|تم\s+خصم|تم\s+سداد\s+مبلغ|تحويل\s+لحظ|إيداع|ايداع", t, re.I)
    if re.search(r"https?://|www\.", t, re.I) and not looks_like_money:
        return _base("ad")
    return _base("unknown")


# Where one message starts when several are pasted together.
_STARTS = re.compile(
    r"(?=Your\s+credit\s+card|Your\s+account\s+ending|تم\s+خصم\s+[A-Z]{3}|تم\s+سداد\s+مبلغ|يرجى\s+العلم)",
    re.I,
)


def split_messages(blob: str) -> list[str]:
    """Split pasted text into single messages: at blank lines, then wherever a
    known alert starts in the middle of a block."""
    parts: list[str] = []
    for block in re.split(r"\n\s*\n", (blob or "").replace("\r\n", "\n")):
        block = block.strip()
        if not block:
            continue
        cuts = [m.start() for m in _STARTS.finditer(block) if m.start() > 0]
        start = 0
        for cut in cuts:
            piece = block[start:cut].strip()
            if piece:
                parts.append(piece)
            start = cut
        parts.append(block[start:].strip())
    return [p for p in parts if p]


def event_date(stamp: str | None) -> str:
    """The date part of an event stamp, or today's date."""
    return (stamp or date.today().isoformat())[:10]


def parse_stamp(stamp: str) -> datetime:
    return datetime.fromisoformat(stamp if len(stamp) > 10 else stamp + " 00:00")
