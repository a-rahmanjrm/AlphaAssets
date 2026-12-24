"""Records the practice server's real answers for the app's tests (core/src/test/resources/samples).

Start the practice server first (python docs/native/server/sandbox.py), then run this. Run it again when the
server's answers change. Everything in them is invented; never point this at a real server.
"""
import json
import re
import sys
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[3]))
import bank_sms

BASE = "http://127.0.0.1:5099"
OUT = Path(__file__).resolve().parents[1] / "core" / "src" / "test" / "resources" / "samples"
PASSWORD = "sandbox-pass-9"
CALLS = {
    "start": "/api/mobile/start", "summary": "/api/mobile/summary", "dashboard": "/api/dashboard", "unread": "/api/alerts/unread",
    "accounts": "/api/accounts", "budget": "/api/budget", "spending": "/api/spending", "sms": "/api/bank-sms", "report": "/api/reports?kind=month",
    "cash": "/api/dashboard/cash", "setup": "/api/setup", "workspaces": "/api/workspaces", "loans": "/api/loans",
}

# One-time codes never leave the phone: the app knows the clear cases by the server's own rule.
CODES = [
    "Your OTP is 482913 for EGP 500 at SAMPLE on card **1234", "482913 is your verification code", "OTP: 123 456", "Your verification code: 48-29-13",
    "رمز التحقق الخاص بك هو ٤٨٢٩", "كلمة السر لمرة واحدة: 4829 لإتمام شراء بمبلغ 500 جم", "كود التفعيل 48291", "4829 هو رمز الدخول الخاص بك",
    "Use code 4829 as your one-time password. Never share it.", "Your one time password is\n 482 913\nvalid for 5 minutes", "CVV 1234", "Your\u00a0OTP\u00a0is\u00a0482913",
    "Do not share OTP 4821 with anyone. Purchase of EGP 90", "Enter the OTP sent to you to complete your purchase of EGP 90", "\u200fرمز التأكيد: \u200e٤٨٢٩١٣",
    "Your credit card ending with #1111 was charged for EGP 90.00 at SAMPLE SHOP on 24/12/26 at 10:42. Never share your PIN or OTP. Call 19999",
    "تم خصم EGP 50.00 من بطاقة الخصم المباشر المنتهية بـ **5555 عند SAMPLE في 10/12/26 15:24 لا تشارك الرقم السري مع أحد",
    "Your account ending with 4444 is credited with amount EGP 1,500.00 On 24 Dec 2026", "For your security code questions contact 19999", "Your PIN was changed. If it wasn't you call 19999",
    "تم تحويل لحظي بمبلغ 200.00 جم من حسابك المنتهي بـ 4444", "Pin your favourites 2026 offers: 12345 winners",
]


def codes():
    """What the server says to each, and whether it is a clear case."""
    rows = []
    for text in CODES:
        plain = bank_sms.normalize(bank_sms.cut(text))
        shown = bank_sms._CODE_WORDS.search(plain) and bank_sms._CODE_SHOWN.search(plain)
        clear = bool(shown and not re.search(r"call|اتصل|الاتصال|contact|share|تشارك", shown.group(), re.I))
        rows.append({"text": text, "code": bank_sms.is_security_code(text), "clear": clear})
    return rows


def call(path, token=None, body=None):
    headers = {"Accept": "application/json", "Content-Type": "application/json", **({"Authorization": f"Bearer {token}"} if token else {})}
    data = json.dumps(body).encode() if body is not None else None
    with urllib.request.urlopen(urllib.request.Request(BASE + path, data=data, headers=headers), timeout=20) as answer:
        return json.load(answer)


def keep(name, answer):
    (OUT / f"{name}.json").write_text(json.dumps(answer, ensure_ascii=False, indent=1) + "\n", encoding="utf-8", newline="\n")


if __name__ == "__main__":
    OUT.mkdir(parents=True, exist_ok=True)
    keep("codes", codes())
    if "codes" in sys.argv:
        sys.exit()
    welcome = call("/api/mobile/welcome")
    welcome["privacy"], welcome["terms"] = welcome["privacy"][:8], welcome["terms"][:8]     # the shape is enough
    keep("welcome", welcome)
    for who in ("nour", "sami"):
        login = call("/api/mobile/login", body={"username": who, "password": PASSWORD, "device_name": "samples"})
        for name, path in CALLS.items():
            keep(f"{who}-{name}", call(path, login["token"]))
        if who == "nour":
            periods = call("/api/reports?kind=month", login["token"])["periods"]
            earlier = [p["period"] for p in periods if not p["open"]]
            if earlier:
                keep("nour-report-before", call(f"/api/reports?kind=month&period={earlier[0]}", login["token"]))
        call("/api/mobile/logout", login["token"], {})
    print(f"{len(list(OUT.glob('*.json')))} answers in {OUT}")
