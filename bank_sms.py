"""
bank_sms.py
-----------
Reads bank SMS alerts whose wording is known exactly (CIB Egypt today) into
plain fields. No database access here: app.py decides what each message does
to the user's accounts.

Every message becomes one *event* with the same fields, whatever the bank or
the language (see EVENT_FIELDS and docs/bank-sms-events.md). llm_reader.py
returns the same event for every other bank, so app.py does not care which
reader produced it.

Formats seen in real CIB alerts (December 2026), English and Arabic. The
numbers, amounts, names and merchants below are made up:

  card_charge       Your credit card ending with#1111 was charged for EGP 1200.00 at
                    SOME SHOP on 11/12/26 at 23:44. Card available limit is EGP 800.00.
                    Your credit card #3333 was charged for EGP 190.00 at NETFLIX.COM on
                    09/12/26 at 04:28. Available limit is 2300.00 and the available ...
  card_payment      تم سداد مبلغ 5000.00 جم فى بطاقتكم الائتمانية المنتهية بـ 3333 بتاريخ 12-12-26
  account_debit     Your account ending with ********4444 is debited with amount
                    EGP 5,000.00DR On 13 DEC 2026 with transfer to another account.
  account_credit    (the same, "is credited with amount ... CR")
  debit_card        تم خصم EGP 125.00 من بطاقة الخصم المباشر # **5555 باستخدام Apple Pay
                    عند SOME SHOP في 12/12/26 16:56الرصيد المتاح EGP6000.00.
                    تم خصم مبلغ EGP 50.00 من بطاقة الخصم المباشر المنتهية بـ **5555 عند
                    SOME SHOP في 17/12/26 15:24 ، الرصيد المتاح EGP 6000.00
  debit_card_refund تم اضافة المعاملة من SOME SHOP بقيمة EGP 5.00 إلى بطاقتك المنتهية بـ
                    **5555 . الرصيد المتاح EGP 6005.00
                    تم اضافة المعاملة الخاصة بـ SOME SHOP على بطاقتكم المنتهية بـ 5555
                    بقيمة EGP 380.00 بتاريخ 08-12-2026
  instapay_out      يرجى العلم انه تم تنفيذ تحويل لحظي بمبلغ 100.00 جم من حسابك المنتهي بـ
                    ********4444 برقم مرجعي 0a1b2c3d بتاريخ 12-12-2026 17:05 ...
  instapay_in       ... بمبلغ 2000.00 جم إلى حسابك المنتهي بـ ********4444 من <name>
                    برقم مرجعي 4e5f6a7b بتاريخ 09-12-2026 15:54 ...
  ad                offers (a link, or "terms and conditions apply" wording)
  notice            texts with no money in them (e.g. an appointment reminder)
  unknown           has money wording but no known format; the user decides

Dates: card and debit card alerts use DD/MM/YY; card payments DD-MM-YY,
InstaPay and refunds DD-MM-YYYY (phones show those dashed dates reversed,
because the digits sit inside right-to-left text); account alerts
"13 DEC 2026" (the bank's value date, which can be days after the money moved).
"""

from __future__ import annotations

import hashlib
import re
from datetime import date, datetime

# The event every reader returns. "direction" is what the message does to the
# account it names: debit = money out (or more owed on a card), credit = money
# in (or less owed on a card), none = no money moved.
EVENT_FIELDS = {
    "kind": "one of KINDS",
    "direction": "debit | credit | none",
    "amount": "number, as written (no sign)",
    "currency": "ISO code, e.g. EGP",
    "digits": "last digits of the card or account, as written",
    "merchant": "shop or service, for card and debit card alerts",
    "counterparty": "sender name for money in, as written",
    "ref": "bank reference, e.g. an InstaPay reference",
    "event_at": "YYYY-MM-DD HH:MM, or YYYY-MM-DD without a time",
    "has_time": "true when the message gave a time",
    "bank_balance": "account balance after it, when the SMS says",
    "card_available": "card available limit after it, when the SMS says",
    "detail": "extra wording, e.g. 'transfer to another account'",
    "tags": "list: subscription, supplementary, cash, salary, fee, instalment, loan",
    "category": "a spending category hint from the model, or ''",
}
KINDS = {
    "card_charge": "debit", "card_refund": "credit", "card_payment": "credit",
    "account_debit": "debit", "account_credit": "credit",
    "debit_card": "debit", "debit_card_refund": "credit",
    "instapay_out": "debit", "instapay_in": "credit",
    "ad": "none", "notice": "none", "unknown": "none",
}

# A bank alert is short. Anything longer is cut before it is parsed or stored,
# so no text can keep the patterns below busy.
MAX_SMS_CHARS = 1000

# Direction marks and isolates that phones may copy along with Arabic text.
_BIDI = re.compile("[\u200e\u200f\u202a-\u202e\u2066-\u2069\u061c\ufeff]")
ARABIC_DIGITS = str.maketrans("٠١٢٣٤٥٦٧٨٩۰۱۲۳۴۵۶۷۸۹", "01234567890123456789")
MONTHS = {m: i for i, m in enumerate(
    ["JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC"], 1)}

NUM = r"(\d[\d,]*(?:\.\d+)?|\.\d{1,2})"      # ".93" has no leading zero in some alerts
_YA = "[يى]"   # CIB writes both "في" and "فى"


def _named(name: str) -> str:
    return NUM.replace("(", f"(?P<{name}>", 1)


CARD_CHARGE = re.compile(
    r"credit\s+card\s+(?:ending\s+with\s*)?#\s*(?P<digits>\d{3,6})\s+was\s+charged\s+for\s+"
    r"(?P<cur>[A-Z]{3})\s*" + _named("amount") +
    r"\s+at\s+(?P<merchant>.{1,80}?)\s+on\s+(?P<d>\d{1,2})/(?P<m>\d{1,2})/(?P<y>\d{2,4})"
    r"(?:\s+at\s+(?P<hh>\d{1,2}):(?P<mm>\d{2}))?",
    re.I | re.S,
)
CARD_AVAILABLE = re.compile(r"available\s+limit\s+is\s+(?:EGP\s*)?" + NUM, re.I)
# "Over the limit by X" means the available credit is -X, and so does "available limit is -X".
CARD_OVER_LIMIT = re.compile(
    r"(?:(?:over|exceed(?:ed|s|ing)?)\s+(?:the\s+|your\s+)?(?:credit\s+|card\s+)?limit\s+by\s+(?:EGP\s*)?" + NUM + r")"
    r"|(?:available\s+limit\s+is\s+(?:EGP\s*)?-\s*" + NUM + r")", re.I)


def _card_available(text: str) -> float | None:
    """The card's available credit as the SMS states it, or None. Over the limit it is negative."""
    over = CARD_OVER_LIMIT.search(text)
    if over:
        return -_amount(over.group(1) or over.group(2))
    avail = CARD_AVAILABLE.search(text)
    return _amount(avail.group(1)) if avail else None
CARD_REFUND = re.compile(
    r"credit\s+card\s+(?:ending\s+with\s*)?#\s*(?P<digits>\d{3,6}).{0,40}?"
    r"(?:credited|refunded|reversed)\s+(?:for|with|by)\s+(?P<cur>[A-Z]{3})\s*" + _named("amount"),
    re.I | re.S,
)
# The same refund in another order: "The transaction on your credit card #1111
# from SOME SHOP with EGP 5.00 on 11/12/26 at 23:44 has been refunded".
CARD_REFUND_2 = re.compile(
    r"transaction\s+on\s+your\s+credit\s+card\s+(?:ending\s+with\s*)?#\s*(?P<digits>\d{3,6})\s+from\s+"
    r"(?P<merchant>.{1,80}?)\s+with\s+(?P<cur>[A-Z]{3})\s*" + _named("amount") +
    r"\s+on\s+.{6,24}?\s+has\s+been\s+refunded",
    re.I | re.S,
)
CARD_PAYMENT = re.compile(
    r"تم\s+سداد\s+مبلغ\s+" + _named("amount") +
    r".{0,40}?بطاق.{0,40}?المنتهي[ةه]?\s*بـ?\s*\**\s*(?P<digits>\d{3,6})"
    r"(?:.{0,20}?بتاريخ\s*(?P<a>\d{1,4})-(?P<b>\d{1,2})-(?P<c>\d{1,4}))?",
    re.S,
)
ACCOUNT_MOVE = re.compile(
    r"account\s+ending\s+with\s+\**\s*(?P<digits>\d{3,6})\s+is\s+(?P<dir>debited|credited)\s+"
    r"with\s+amount\s+(?P<cur>[A-Z]{3})\s*" + _named("amount") +
    r"\s*(?:DR|CR)?\s*(?:On\s+(?P<d>\d{1,2})\s+(?P<mon>[A-Za-z]{3})[A-Za-z]*\s+(?P<y>\d{4}))?"
    r"(?:\s+with\s+(?P<detail>[^.]{1,120}))?",
    re.I | re.S,
)
DEBIT_CARD = re.compile(
    r"تم\s+خصم\s+(?:مبلغ\s+)?(?:(?P<cur>[A-Z]{3})\s*)?" + _named("amount") +
    r"\s*(?:جم|جنيه|(?P<cur2>[A-Z]{3}))?\s+من\s+(?:بطاقة\s+)?الخصم",
    re.S,
)
DEBIT_REFUND = re.compile(r"تم\s+[اإأ]ضافة\s+(?:قيمة\s+)?(?:ال)?معاملة", re.S)
_REFUND_AMOUNT = re.compile(
    r"بقيمة\s*(?:(?P<cur>[A-Z]{3})\s*)?" + _named("amount") + r"\s*(?:جم|جنيه|(?P<cur2>[A-Z]{3}))?")
_REFUND_MERCHANT = re.compile(
    r"معاملة\s+(?:الخاصة\s+بـ?\s*|من\s+)(?P<m>.{1,80}?)\s+(?:بقيمة|على|علي|إلى|الى|إلي|الي)\s")
INSTAPAY = re.compile(
    r"تحويل\s+لحظ" + _YA + r"\s+بمبلغ\s+" + _named("amount") +
    r"\s*(?:جم|جنيه|EGP)?\s+(?P<dir>من|إلى|الى|إلي|الي)\s+حسابك",
    re.S,
)
_ENDING_DIGITS = re.compile(r"المنتهي[ةه]?\s*بـ?\s*#?\s*\**\s*(\d{3,6})")
_BALANCE = re.compile(r"الرصيد\s*المتاح\s*:?\s*(?:EGP|جم)?\s*" + NUM)
_HYPHEN_DATE = re.compile(r"(?<![\d-])(\d{1,4})-(\d{1,2})-(\d{1,4})(?![\d-])(?:\s+(\d{1,2}):(\d{2}))?")

# Money wording: a message with any of this is never an offer or a notice.
_MONEY_WORDS = re.compile(
    r"charged|debited|credited|declined|refund|تم\s+خصم|تم\s+سداد\s+مبلغ|تحويل\s+لحظ|إيداع|ايداع"
    r"|تم\s+[اإأ]ضافة\s+(?:قيمة\s+)?(?:ال)?معاملة",
    re.I,
)
# Offer wording: links, "terms and conditions apply", CIB's tax number line.
_AD_WORDS = re.compile(
    r"https?://|www\.|الشروط\s*والأحكام|الشروط\s*والاحكام|رقم\s*ت\s*\.?\s*ض|العرض\s+سار"
    r"|terms\s+(?:and|&)\s+conditions|لا\s+تشارك\s+بياناتك",
    re.I,
)
# An amount of money anywhere in the text.
_ANY_AMOUNT = re.compile(r"(?:EGP|USD|EUR|جم|جنيه)\s*\d|\d[\d,.]*\s*(?:EGP|USD|EUR|جم|جنيه)", re.I)


def normalize(text: str) -> str:
    """Strip direction marks, use ASCII digits and single spaces."""
    text = _BIDI.sub("", text or "").translate(ARABIC_DIGITS)
    return re.sub(r"\s+", " ", text).strip()


def text_hash(text: str) -> str:
    return hashlib.sha256(normalize(text).encode("utf-8")).hexdigest()


def cut(text: str) -> str:
    """At most MAX_SMS_CHARS, never through the middle of a number or a word."""
    text = (text or "").strip()
    if len(text) <= MAX_SMS_CHARS:
        return text
    head = text[:MAX_SMS_CHARS]
    return head[:max(head.rfind(" "), head.rfind("\n"))].rstrip() if re.search(r"\s", head) else head


# One-time codes and passwords. They must never be stored or sent anywhere.
_CODE_WORD = (r"(?:\bOTP\b|one[\s-]*time\s+(?:pass\w*|pin|code)|verification\s+code|security\s+code|activation\s+code"
              r"|confirmation\s+code|auth\w*\s+code|pass\s?code|\bCVV2?\b|\bm?PIN\b(?:\s+code)?"
              r"|(?:ال)?(?:رمز|كود|رقم)\s+(?:ال)?(?:تحقق|تأكيد|تاكيد|تفعيل|سري|أمان|امان|دخول|مرور|تعريف)"
              r"|كلم[ةه]\s+(?:ال)?(?:سر|مرور)|الرقم\s+السر[يى]|لمرة\s+واحدة)")
_CODE_WORDS = re.compile(_CODE_WORD, re.I)
_CODE_SHOWN = re.compile(
    _CODE_WORD + r"[^\d.]{0,40}?(?:\bis\b|\bare\b|:|=|#|هو|هي)?\s*(?<![\d*])\d(?:[\s-]?\d){3,7}(?![\d*])"
    r"|(?<![\d*.,/])\d{4,8}\s*(?:is|هو|هي)\s+(?:your|the|رمز|كود|كلمة|الرقم|الرمز)", re.I)
_MONEY_MOVED = re.compile(
    r"\b(?:was|is|has\s+been)\s+(?:successfully\s+)?(?:charged|debited|credited|deposited|withdrawn|refunded|used|deducted)"
    r"|you\s+(?:have\s+)?(?:paid|sent|received|spent)|تم\s+(?:خصم|سداد|[اإأ]ضافة|[اإأ]يداع|سحب|تحويل|تنفيذ|شراء)", re.I)


_CODE_WARNING = re.compile(r"never|do\s+not|don'?t|لا\s+ت|عدم\s+(?:مشاركة|ال[إا]فصاح)", re.I)
_CODE_ASKED = re.compile(r"to\s+(?:complete|confirm|verify|proceed|approve|authori[sz]e)|valid\s+(?:for|until)|expires?|"
                         r"ل[إا]تمام|لت[أا]كيد|صالح|enter|use\s+(?:this|code)", re.I)
_MONEY_NOUN = re.compile(r"purchase|withdrawal|transfer|payment|refund|deposit|balance|شراء|سحب|حوالة|الرصيد", re.I)


def is_security_code(text: str) -> bool:
    """A one-time code or password: thrown away before anything is stored. An
    alert that only warns "never share your PIN" is still an alert."""
    t = normalize(cut(text))
    if not _CODE_WORDS.search(t):
        return False
    shown = _CODE_SHOWN.search(t)
    if shown and not re.search(r"call|اتصل|الاتصال|contact|share|تشارك", shown.group(), re.I):
        return True
    if _MONEY_MOVED.search(t):
        return False
    # "Purchase of … Never share your PIN": a warning at the end of an alert.
    return not (_CODE_WARNING.search(t) and _MONEY_NOUN.search(t) and not _CODE_ASKED.search(t))


def _amount(raw: str) -> float:
    return round(float(raw.replace(",", "")), 2)


def _year(raw: str) -> int:
    y = int(raw)
    return y + 2000 if y < 100 else y


def make_stamp(y: int, m: int, d: int, hh: int | None = None, mm: int | None = None) -> str | None:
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


def dashed_stamp(a: str, b: str, c: str, hh: int | None = None, mm: int | None = None,
                  today: date | None = None) -> str | None:
    """A dashed date in either order: YYYY-MM-DD, DD-MM-YYYY, or two-digit groups.
    CIB writes DD-MM-YY; with two-digit groups the reading closest to today wins,
    so a YY-MM-DD date still reads right."""
    if len(a) == 4:
        return make_stamp(int(a), int(b), int(c), hh, mm)
    if len(c) == 4:
        return make_stamp(int(c), int(b), int(a), hh, mm)
    today = today or date.today()

    def gap(stamp: str) -> int:
        return abs((date.fromisoformat(stamp[:10]) - today).days)

    options = [s for s in (make_stamp(_year(c), int(b), int(a), hh, mm),     # DD-MM-YY (CIB)
                           make_stamp(_year(a), int(b), int(c), hh, mm)) if s and gap(s) <= 3 * 366]
    return min(options, key=gap) if options else None


def _find_dmy(text: str) -> tuple[str | None, bool]:
    """A DD/MM/YY date and an HH:MM time anywhere in *text*. Returns (stamp, has_time)."""
    dm = re.search(r"(\d{1,2})/(\d{1,2})/(\d{2,4})", text)
    if not dm:
        return None, False
    tm = re.search(r"(?<![\d/])(\d{1,2}):(\d{2})(?!\d)", text)
    hh, mm = (int(tm.group(1)), int(tm.group(2))) if tm else (None, None)
    stamp = make_stamp(_year(dm.group(3)), int(dm.group(2)), int(dm.group(1)), hh, mm)
    return stamp, bool(stamp and len(stamp) > 10)


def _find_date(text: str) -> tuple[str | None, bool]:
    """A dashed date (with an optional time), else a DD/MM/YY one."""
    m = _HYPHEN_DATE.search(text)
    if m:
        hh = int(m.group(4)) if m.group(4) else None
        mm = int(m.group(5)) if m.group(5) else None
        stamp = dashed_stamp(m.group(1), m.group(2), m.group(3), hh, mm)
        if stamp:
            return stamp, len(stamp) > 10
    return _find_dmy(text)


def today() -> date:
    return date.today()


def empty_event(kind: str) -> dict:
    return {"kind": kind, "direction": KINDS[kind], "amount": None, "currency": "EGP",
            "digits": "", "merchant": "", "counterparty": "", "ref": "", "event_at": None,
            "has_time": False, "bank_balance": None, "card_available": None, "detail": "",
            "tags": [], "category": ""}


def parse(text: str) -> dict:
    """Read one SMS. Always returns a dict with the EVENT_FIELDS."""
    t = normalize(cut(text))

    m = CARD_CHARGE.search(t)
    if m:
        out = empty_event("card_charge")
        out.update(amount=_amount(m["amount"]), currency=m["cur"].upper(), digits=m["digits"],
                   merchant=m["merchant"].strip(" .,"))
        hh = int(m["hh"]) if m["hh"] else None
        mm = int(m["mm"]) if m["mm"] else None
        out["event_at"] = make_stamp(_year(m["y"]), int(m["m"]), int(m["d"]), hh, mm)
        out["has_time"] = hh is not None
        out["card_available"] = _card_available(t)
        return out

    m = CARD_REFUND.search(t)
    if m:
        out = empty_event("card_refund")
        out.update(amount=_amount(m["amount"]), currency=m["cur"].upper(), digits=m["digits"])
        out["event_at"], out["has_time"] = _find_dmy(t)
        out["card_available"] = _card_available(t)
        return out

    m = CARD_REFUND_2.search(t)
    if m:
        out = empty_event("card_refund")
        out.update(amount=_amount(m["amount"]), currency=m["cur"].upper(), digits=m["digits"],
                   merchant=m["merchant"].strip(" .,"))
        out["event_at"], out["has_time"] = _find_dmy(m.group())
        return out

    m = CARD_PAYMENT.search(t)
    if m:
        out = empty_event("card_payment")
        out.update(amount=_amount(m["amount"]), digits=m["digits"])
        if m["a"]:
            out["event_at"] = dashed_stamp(m["a"], m["b"], m["c"])
        return out

    m = ACCOUNT_MOVE.search(t)
    if m:
        out = empty_event("account_debit" if m["dir"].lower() == "debited" else "account_credit")
        out.update(amount=_amount(m["amount"]), currency=m["cur"].upper(), digits=m["digits"],
                   detail=(m["detail"] or "").strip())
        if m["d"] and m["mon"][:3].upper() in MONTHS:
            out["event_at"] = make_stamp(int(m["y"]), MONTHS[m["mon"][:3].upper()], int(m["d"]))
        return out

    m = DEBIT_CARD.search(t)
    if m:
        out = empty_event("debit_card")
        out.update(amount=_amount(m["amount"]), currency=(m["cur"] or m["cur2"] or "EGP").upper())
        digits = _ENDING_DIGITS.search(t) or re.search(r"\*+\s*(\d{3,6})|(\d{3,6})\s*\*+", t)
        if digits:
            out["digits"] = next(g for g in digits.groups() if g)
        merchant = re.search(r"عند\s+(.{1,80}?)\s+ف" + _YA + r"\s+\d", t)
        if merchant:
            out["merchant"] = merchant.group(1).strip()
        out["event_at"], out["has_time"] = _find_dmy(t)
        balance = _BALANCE.search(t)
        if balance:
            out["bank_balance"] = _amount(balance.group(1))
        return out

    if DEBIT_REFUND.search(t):
        amount = _REFUND_AMOUNT.search(t)
        if amount:
            # A refund to a credit card names it ("الائتمانية"); else it is a debit card.
            out = empty_event("card_refund" if "الائتمان" in t else "debit_card_refund")
            out.update(amount=_amount(amount["amount"]),
                       currency=(amount["cur"] or amount["cur2"] or "EGP").upper())
            digits = _ENDING_DIGITS.search(t)
            if digits:
                out["digits"] = digits.group(1)
            merchant = _REFUND_MERCHANT.search(t)
            if merchant:
                out["merchant"] = merchant["m"].strip(" .،,")
            out["event_at"], out["has_time"] = _find_date(t)
            balance = _BALANCE.search(t)
            if balance:
                out["bank_balance" if out["kind"] == "debit_card_refund" else "card_available"] = \
                    _amount(balance.group(1))
            return out

    m = INSTAPAY.search(t)
    if m:
        incoming = m["dir"] != "من"
        out = empty_event("instapay_in" if incoming else "instapay_out")
        out["amount"] = _amount(m["amount"])
        digits = re.search(r"\*+\s*(\d{3,6})", t[m.end():])
        if digits:
            out["digits"] = digits.group(1)
        ref = re.search(r"مرجع" + _YA + r"\s+([0-9A-Za-z]+)", t)
        if ref:
            out["ref"] = ref.group(1)
        if incoming:
            name = re.search(r"\*+\s*\d{3,6}\s+من\s+(.{1,80}?)\s+برقم", t)
            if name:
                out["counterparty"] = name.group(1).strip()
        when = re.search(r"بتاريخ\s*(.{0,40})", t)
        out["event_at"], out["has_time"] = _find_date(when.group(1) if when else t)
        return out

    if not _MONEY_WORDS.search(t):
        if _AD_WORDS.search(t):
            return empty_event("ad")
        if not _ANY_AMOUNT.search(t):
            return empty_event("notice")
    return empty_event("unknown")


# Where one message starts when several are pasted together.
_STARTS = re.compile(
    r"(?=Your\s+credit\s+card|Your\s+account\s+ending|تم\s+خصم\s+(?:مبلغ\s+)?[A-Z]{3}|تم\s+سداد\s+مبلغ"
    r"|تم\s+[اإأ]ضافة\s+(?:قيمة\s+)?(?:ال)?معاملة|يرجى\s+العلم)",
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
