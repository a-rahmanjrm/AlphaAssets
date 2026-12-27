"""Phone numbers: one way to write them, whatever way they were typed or saved on a phone, and
links that open WhatsApp with the words already there. Nothing is sent from here: the person
presses Send in WhatsApp themselves. No routes; the pages that use it are in accounts_auth.py
and shared_debts.py."""
import re
from urllib.parse import quote

HOME = "20"                       # a number typed without a country code is Egyptian
RULE = "Type the number with its country code, like +20 10 1234 5678"
# Countries whose people often write the 0 of the local number after the code: +20 010…
_LOCAL_ZERO = ("20", "966", "971", "962", "964", "249", "44", "49", "33", "90")
_CODES = re.compile(r"1|7|2[07]|3[0-469]|4[013-9]|5[1-8]|6[0-6]|8[1246]|9[0-58]|\d{3}")
_EGYPT = re.compile(r"201[0125]\d{8}")


def parse(text, home: str = "") -> str:
    """"+201012345678" for any way of writing it, or "" when it can't be a phone number.
    *home*: another number of the same person; what has no country code gets that one's."""
    text = re.sub(r"[\u200e\u200f\u202a-\u202e\u2066-\u2069]", "", str(text or "")).strip()     # contacts hide these in numbers
    text = "".join(str(int(c)) if c.isdecimal() else c for c in text)     # ٠١٠ too
    if not re.fullmatch(r"\+?[\d\s().\-/]{5,40}", text):
        return ""
    digits = re.sub(r"\D", "", text)
    if text.startswith("+"):
        pass
    elif digits.startswith("00"):
        digits = digits[2:]
    elif _EGYPT.fullmatch(digits):
        pass                      # the code without its plus
    else:
        digits = _code(home) + digits.lstrip("0")
    code = next((c for c in _LOCAL_ZERO if digits.startswith(c + "0")), "")
    if code:
        digits = code + digits[len(code):].lstrip("0")
    if digits.startswith("20") and not _EGYPT.fullmatch(digits):
        return ""                 # only a mobile number has WhatsApp
    return f"+{digits}" if re.fullmatch(r"[1-9]\d{7,14}", digits) else ""


def _code(number: str) -> str:
    found = _CODES.match(number.lstrip("+")) if number else None
    return found.group() if found else HOME


def show(number: str | None) -> str:
    """With spaces, so that it can be compared by eye."""
    if not number:
        return ""
    if number.startswith("+20") and len(number) == 13:
        return f"+20 {number[3:5]} {number[5:9]} {number[9:]}"
    code = _code(number)
    return f"+{code} {number[1 + len(code):]}"


def whatsapp(number: str, words: str) -> str:
    """Opens WhatsApp at that person with *words* ready to send."""
    return f"https://wa.me/{number.lstrip('+')}?text={quote(words)}"
