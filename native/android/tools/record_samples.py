"""Records the practice server's real answers for the app's tests (core/src/test/resources/samples).

Start the practice server first (python docs/native/server/sandbox.py), then run this. Run it again when the
server's answers change. Everything in them is invented; never point this at a real server.

    python native/android/tools/record_samples.py          all of them
    python native/android/tools/record_samples.py codes    only the security code cases, without a server
    python native/android/tools/record_samples.py known    only the ones with a bank's published figures; needs the server with --rates
    python native/android/tools/record_samples.py payday   only the ones around a paycheck; needs the server with --payday
    python native/android/tools/record_samples.py used     only goals, spending and alerts after someone used them
    python native/android/tools/record_samples.py debts    only loans and the wedding plan after someone used them; needs the server with --payday
    python native/android/tools/record_samples.py months   only reports with months behind them; needs the server with --months
    python native/android/tools/record_samples.py paydays  only the ones about several paychecks a month; needs the server with --months --payday
    python native/android/tools/record_samples.py people   only devices, shared databases and the people on the server
    python native/android/tools/record_samples.py wealth   only currencies, savings accounts, certificates, the banks together and the full report; needs the server with --more
    python native/android/tools/record_samples.py shared   only debts that two people keep together; needs the server with --shared

PRACTICE=http://127.0.0.1:5098 asks a practice server on another port.
"""
import json
import os
import re
import sys
import urllib.request
from datetime import date, timedelta
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[3]))
import bank_sms

BASE = os.environ.get("PRACTICE", "http://127.0.0.1:5099")
OUT = Path(__file__).resolve().parents[1] / "core" / "src" / "test" / "resources" / "samples"
PASSWORD = "sandbox-pass-9"
BEGAN = date.today().isoformat()
CALLS = {
    "start": "/api/mobile/start", "summary": "/api/mobile/summary", "dashboard": "/api/dashboard", "unread": "/api/alerts/unread",
    "accounts": "/api/accounts", "budget": "/api/budget", "spending": "/api/spending", "sms": "/api/bank-sms", "report": "/api/reports?kind=month",
    "cash": "/api/dashboard/cash", "setup": "/api/setup", "workspaces": "/api/workspaces", "loans": "/api/loans",
    "persons": "/api/persons?include_archived=1", "installments": "/api/installments", "donations": "/api/donations",
    "donation-month": "/api/donations/start-month", "bank-fees": "/api/bank-fees", "categories": "/api/categories",
    "budget-settings": "/api/budget/settings", "next-month": "/api/next-month", "life": "/api/life", "savings": "/api/savings",
    "goals": "/api/goals", "marriage": "/api/marriage", "alerts": "/api/alerts", "plan": "/api/loans/plan?extra=1000&strategy=avalanche&riba_first=true",
    "invites": "/api/invites", "report-cycle": "/api/reports?kind=cycle",
}
# Only for nour, who has something everywhere. {bank}, {card} and {loan} are the first ones there are.
MORE = {
    "person": "/api/persons/MON/transactions", "costs": "/api/accounts/{card}/costs", "entries": "/api/cc/transactions?card_id={card}", "banks": "/api/banks",
    "terms": "/api/banks/terms?bank=CIB&product=current&tier=&kind=bank", "readiness": "/api/paycheck/readiness?account_id={bank}", "split": "/api/paycheck/split?amount=38000",
    "loan": "/api/loans/{loan}", "users": "/api/users",
    **{f"log-{name}": f"/api/log/{name}" for name in ("disc", "events", "budget", "cc", "debts", "donations", "savings")},
}
# Asked with a body, but nothing is saved.
ASKED = {
    "can-buy": ("/api/alerts/can-buy", {"amount": 1500, "category": "Clothing"}),
    "loan-preview": ("/api/loans/preview", {"kind": "bank", "method": "reducing", "name": "Sample loan", "principal": 60000, "annual_rate": 24, "months": 24, "start_date": "", "due_day": 5}),
}
LONG = {"rows": 12, "monthly": 6, "banks": 4, "purchases": 6, "schedule": 6}      # the shape is enough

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


def call(path, token=None, body=None, method=None):
    headers = {"Accept": "application/json", "Content-Type": "application/json", **({"Authorization": f"Bearer {token}"} if token else {})}
    data = json.dumps(body).encode() if body is not None else None
    with urllib.request.urlopen(urllib.request.Request(BASE + path, data=data, headers=headers, method=method), timeout=20) as answer:
        return json.load(answer)


def short(answer):
    """The same with its long lists cut. The banks people have, their entries and everything that adds up stay whole."""
    if isinstance(answer, list):
        return [short(part) for part in answer]
    if not isinstance(answer, dict):
        return answer
    return {name: short(part[:LONG[name]] if name in LONG and isinstance(part, list) else part) for name, part in answer.items()}


def known():
    """Accounts whose bank's figures are known, one of them under its minimum, a card someone else uses, fees, exchange rates. This changes the practice server."""
    token = call("/api/mobile/login", body={"username": "nour", "password": PASSWORD, "device_name": "samples"})["token"]
    figures = lambda bank, kind, product, tier="": call(f"/api/banks/terms?bank={bank}&kind={kind}&product={product}&tier={tier}", token)
    card_terms, bank_terms = figures("fabmisr", "card", "credit_card", "Platinum"), figures("banque_du_caire", "bank", "savings")
    keep("nour-terms-card", card_terms)
    typed = lambda terms: {field: {"value": f["value"], "unit": f["unit"]} for field, f in terms["figures"].items()}
    card = call("/api/accounts", token, {"kind": "card", "name": "Travel Card", "credit_limit": 30000, "cutoff_day": 20, "sms_digits": "8888", "bank_code": "fabmisr", "product_type": "credit_card",
                                         "tier": "Platinum", "annual_fee_month": 2, "terms": {**typed(card_terms), "grace_days": {"value": 50, "unit": "days"}},
                                         "holders": [{"digits": "8888", "uid": "MON", "label": "Mona's card"}]})["id"]
    call("/api/accounts", token, {"kind": "bank", "name": "Small Savings", "balance": 1200, "sms_digits": "6666", "bank_code": "banque_du_caire", "product_type": "savings", "terms": typed(bank_terms)})
    call("/api/cc/transaction", token, {"card_id": card, "amount": 10000, "type": "Debit", "description": "SAMPLE TRAVEL"})
    fees = {fee["fee_key"]: fee for fee in call("/api/bank-fees", token)["expected"]}
    one = lambda name: {field: fees[name][field] for field in ("account_id", "fee_key", "period")}
    call("/api/bank-fees/charge", token, {**one("account_fee"), "amount": 120})
    call("/api/bank-fees/budget", token, one("below_minimum_fee"))
    for name, path in (("accounts-known", "/api/accounts"), ("bank-fees-known", "/api/bank-fees"), ("costs-known", f"/api/accounts/{card}/costs"), ("rates", "/api/fx"),
                       ("converted", f"/api/fx/convert?amount=100&currency=USD&card_id={card}")):
        keep(f"nour-{name}", call(path, token))
    call("/api/mobile/logout", token, {})


def payday():
    """What a paycheck asks first, what it answers, and a next month the paycheck doesn't cover. This changes the practice server."""
    token = call("/api/mobile/login", body={"username": "nour", "password": PASSWORD, "device_name": "samples"})["token"]
    bank = call("/api/accounts", token)["banks"][0]["id"]
    due = call(f"/api/paycheck/readiness?account_id={bank}", token)
    keep("nour-readiness-due", due)
    keep("nour-life-undone", short(call("/api/life", token)))
    keep("nour-paid", call("/api/dashboard/payroll", token, {
        "mode": "paycheck", "account_id": bank, "paycheck_amount": 38000, "balance_after": 99125.4, "description": "Salary",
        "precheck": {"banks": {}, "cards": {}, "confirmed": [row["key"] for row in due["rows"]]}}))
    keep("nour-life-pending", short(call("/api/life", token)))
    call("/api/next-month", token, {"category": "Home & Furniture", "description": "New kitchen", "amount": 100000})
    short_of = call("/api/next-month", token)
    keep("nour-next-month-short", short_of)
    call(f"/api/next-month/{max(item['id'] for item in short_of['items'])}", token, method="DELETE")
    call("/api/mobile/logout", token, {})


def used():
    """A goal that was bought, and less in savings than what is set aside. Spending that doesn't count, that is one with a card charge, that isn't sorted, and money that came back.
    An alert that was put off, a thing that was skipped, and a limit whose account is gone. This changes the practice server."""
    token = call("/api/mobile/login", body={"username": "nour", "password": PASSWORD, "device_name": "samples"})["token"]
    goals = {goal["name"]: goal["id"] for goal in call("/api/goals", token)["goals"]}
    call(f"/api/goals/{goals['Weekend in Dahab']}/buy", token, {"amount": 6800, "paid_from": "savings", "category": "Eating Out & Fun"})
    call("/api/savings", token, {"amount": 12000})
    keep("nour-goals-used", call("/api/goals", token))

    accounts = call("/api/accounts", token)
    (bank, other), card = [b["id"] for b in accounts["banks"]], accounts["cards"][0]["id"]
    entry = lambda **fields: call("/api/spending", token, fields)["id"]
    entry(source="bank", account_id=bank, amount=75, take_off=True, merchant="Sample Market", category="Groceries", note="For the party")
    entry(source="cash", amount=48.5, merchant="Zzyzx")
    call(f"/api/spending/{entry(source='cash', amount=310, merchant='Lent to a friend')}/skip", token, {})
    call("/api/cc/transaction", token, {"card_id": card, "amount": 90, "type": "Credit", "description": "Refund SAMPLE SHOP"})
    coffee = entry(source="cash", amount=220, merchant="Coffee with Mona")
    charges = call(f"/api/spending/{coffee}/charges", token)
    keep("nour-charges", charges)
    call(f"/api/spending/{coffee}/same-as", token, {"id": charges["charges"][0]["id"]})
    keep("nour-spending-used", call("/api/spending", token))

    limit = lambda **fields: call("/api/alerts/limits", token, fields)["id"]
    limit(kind="bank_below", target=str(other), amount=1000)
    call(f"/api/alerts/limits/{limit(kind='card_used_above', target=str(card), amount=70, warn_at=100)}", token, {"on": False}, "PUT")
    limit(kind="wants_spend", period="week", amount=1500, warn_at=90)
    limit(kind="single_purchase", amount=1500)
    call("/api/dashboard/payroll", token, {"account_id": other, "amount": 0, "description": ""})          # only an empty account can go
    call(f"/api/accounts/{other}", token, method="DELETE")
    first = call("/api/alerts", token)
    call(f"/api/alerts/{first['alerts'][0]['id']}/snooze", token, {"days": 3})
    call(f"/api/alerts/{first['alerts'][1]['id']}/read", token, {})
    call(f"/api/alerts/waits/{first['waits'][0]['id']}", token, {"status": "skipped"})
    call("/api/alerts/waits", token, {"what": "", "amount": 900, "category": "Clothing"})
    keep("nour-alerts-used", call("/api/alerts", token))
    call("/api/mobile/logout", token, {})


def debts():
    """Loans in use: one that is paid, a month nobody paid, a balance that never ends, a flat rate, a sale, one that is written down twice, one that asks for more than was borrowed, and one that was closed early.
    And a wedding plan with a thing that is bought, one that is late, help that came and help that didn't, a month with its own saving and months the money runs out. This changes the practice server."""
    token = call("/api/mobile/login", body={"username": "nour", "password": PASSWORD, "device_name": "samples"})["token"]
    accounts = call("/api/accounts", token)
    (bank, other), card = [b["id"] for b in accounts["banks"]], accounts["cards"][0]["id"]
    car = next(loan["id"] for loan in call("/api/loans", token)["summary"]["loans"] if loan["name"] == "Car loan")
    call(f"/api/loans/{car}/pay", token, {"kind": "due", "account_id": other, "lower_bank": True, "note": "At the branch"})
    call(f"/api/loans/{car}/pay", token, {"kind": "extra", "amount": 5000, "account_id": bank})
    paid = call("/api/dashboard/payroll", token, {
        "mode": "paycheck", "account_id": bank, "paycheck_amount": 38000, "balance_after": 99125.4, "description": "Salary",
        "precheck": {"banks": {}, "cards": {}, "confirmed": [row["key"] for row in call(f"/api/paycheck/readiness?account_id={bank}", token)["rows"]]}})
    call("/api/paycheck/apply", token, {"run_id": paid["run_id"], "amount": 38000})          # the next month begins, and nobody paid the other loan

    add = lambda **fields: call("/api/loans", token, fields)["id"]
    stuck = add(kind="card", name="Gold Card balance", card_id=card, principal=18000, annual_rate=48, payment=600)
    flat = add(kind="consumer", method="flat", name="Kitchen", lender="Sample Finance", principal=24000, annual_rate=18, months=24, upfront_fee=300, monthly_fee=25, note="Ask for the early figure")
    add(kind="murabaha", method="sale", name="Van", lender="Sample Bank", principal=200000, profit=40000, months=48, late_interest=True)
    add(kind="consumer", method="free", name="Sofa set", principal=9500, months=10)
    add(kind="other", method="free", name="Club", principal=10000, payment=1200, months=10, in_disc=False)
    closed = add(kind="qard", method="free", name="Old help", lender="A friend", principal=3000, months=3)
    keep("nour-settle", call(f"/api/loans/{flat}/settle", token, {"figure": 25000, "fee": 250, "preview": True}))
    call(f"/api/loans/{closed}/settle", token, {"figure": 2800, "fee": 0})
    call("/api/loans/plan", token, {"extra": 1500, "strategy": "snowball", "riba_first": False})
    keep("nour-loans-used", call("/api/loans", token))
    for name, loan in (("paid", car), ("stuck", stuck), ("closed", closed)):
        keep(f"nour-loan-{name}", short(call(f"/api/loans/{loan}", token)))

    things = {thing["name"]: thing["id"] for thing in call("/api/marriage", token)["purchases"]}
    fridge = things.pop("Fridge")
    late, dear, given, *rest = things.values()
    for thing in rest[6:]:
        call(f"/api/marriage/purchases/{thing}", token, method="DELETE")          # a short list is enough
    before = lambda months: f"{(at := int(BEGAN[:4]) * 12 + int(BEGAN[5:7]) - 1 + months) // 12}-{at % 12 + 1:02d}"
    call(f"/api/marriage/purchases/{fridge}/purchase", token, {"actual": 30500})
    call(f"/api/marriage/purchases/{given}/purchase", token, {"actual": 0})
    call(f"/api/marriage/purchases/{late}", token, {"estimate": 4000, "planned_month": before(-1)}, "PUT")
    call(f"/api/marriage/purchases/{dear}", token, {"estimate": 45000, "planned_month": before(2)}, "PUT")
    call(f"/api/marriage/purchases/{rest[0]}", token, {"estimate": 7500}, "PUT")
    call("/api/marriage/contributions", token, {"name": "Grandma", "amount": 5000, "expected_month": before(-2)})
    gifts = {gift["name"]: gift["id"] for gift in call("/api/marriage", token)["contributions"]}
    call(f"/api/marriage/contributions/{gifts['Family gift']}/toggle", token, {"to": True})
    call("/api/marriage/contributions", token, {"name": "Parents", "amount": 20000, "expected_month": before(4)})
    call(f"/api/marriage/savings/{before(1)}", token, {"amount": 1000}, "PUT")
    keep("nour-marriage-used", call("/api/marriage", token))
    call("/api/mobile/logout", token, {})


def months():
    """A month that is over and a pay cycle that isn't, with a score, bills, loans that go down and advice: some taken on, some sent away. This changes the practice server."""
    token = call("/api/mobile/login", body={"username": "nour", "password": PASSWORD, "device_name": "samples"})["token"]
    closed = next(p["period"] for p in call("/api/reports?kind=month", token)["periods"] if not p["open"])
    keep("nour-report-closed", call(f"/api/reports?kind=month&period={closed}", token))
    first, second, *_ = call("/api/reports?kind=cycle", token)["coach"]["items"]
    call(f"/api/insights/coach/{first['id']}", token, {"status": "dismissed"})
    call(f"/api/insights/coach/{second['id']}", token, {"status": "accepted"})
    keep("nour-report-advice", call("/api/reports?kind=cycle", token))
    for advice, status in ((first, "shown"), (second, "shown")):
        call(f"/api/insights/coach/{advice['id']}", token, {"status": status})
    call("/api/mobile/logout", token, {})


def paydays():
    """How the person is paid: before they said it, then with three paychecks, one of them late and one just added. This changes the practice server."""
    token = call("/api/mobile/login", body={"username": "nour", "password": PASSWORD, "device_name": "samples"})["token"]
    bank = call("/api/accounts", token)["banks"][0]["id"]
    keep("nour-paydays", call("/api/paydays", token))
    keep("nour-spending-calendar", short(call("/api/spending?at=", token)))
    late = (date.today() - timedelta(days=3)).day
    said = call("/api/paydays", token, {"times": "many", "day": 1, "sources": [
        {"name": "Salary", "day": late, "main": True, "shares": True}, {"name": "Flat", "day": 5, "main": False, "shares": True},
        {"name": "Lessons", "day": 0, "main": False, "shares": False}]}, method="PUT")
    keep("nour-paydays-many", said)
    flat, lessons = (next(s["id"] for s in said["sources"] if s["name"] == name) for name in ("Flat", "Lessons"))
    keep("nour-readiness-side", call(f"/api/paycheck/readiness?account_id={bank}&source={lessons}", token))
    paid = call("/api/dashboard/payroll", token, {"mode": "paycheck", "account_id": bank, "paycheck_amount": 4000, "balance_after": 103000, "description": "", "source": lessons})
    keep("nour-split-side", call(f"/api/paycheck/split?amount=4000&run_id={paid['run_id']}", token))
    call("/api/paycheck/apply", token, {"run_id": paid["run_id"], "amount": 4000})
    keep("nour-spending-paid", short(call("/api/spending?at=", token)))
    call("/api/mobile/logout", token, {})


def people():
    """Someone who waits for approval, someone who is paused, an admin, and a database that is shared with one and offered to another. This changes the practice server."""
    sign_in = lambda who, device: call("/api/mobile/login", body={"username": who, "password": PASSWORD, "device_name": device})["token"]
    token, tablet, sami = sign_in("nour", "samples"), sign_in("nour", "Tablet"), sign_in("sami", "samples")
    call("/api/mobile/signup", body={"username": "omar", "password": PASSWORD, "phone": "010 0000 0004", "terms": call("/api/mobile/welcome")["terms_version"]})
    shop = call("/api/workspaces", token, {"name": "Shop"})["id"]
    for name in ("sami", "lina"):
        call(f"/api/workspaces/{shop}/members", token, {"username": name})
    invites = call("/api/invites", sami)
    keep("sami-invites-new", invites)
    call(f"/api/invites/{invites[0]['id']}/accept", sami, {})
    keep("sami-workspaces-shared", call("/api/workspaces", sami))
    keep("nour-workspaces-shared", call("/api/workspaces", token))
    ids = {user["username"]: user["id"] for user in call("/api/users", token)}
    call(f"/api/users/{ids['sami']}/limit", token, {"max_workspaces": 5}, "PUT")
    call(f"/api/users/{ids['lina']}/role", token, {"role": "admin", "password": PASSWORD})
    call(f"/api/users/{ids['sami']}/suspend", token, {})
    keep("nour-users-busy", call("/api/users", token))
    keep("nour-user-log", call("/api/users/log", token))
    keep("nour-devices", call("/api/account/sessions", token)[:3])
    call(f"/api/users/{ids['sami']}/restore", token, {})
    for left in (tablet, token):
        call("/api/mobile/logout", left, {})


def wealth():
    """Accounts in dollars and in the savings, certificates, a card over its limit, a bill in dollars, a sender the person added. This changes the practice server."""
    token = call("/api/mobile/login", body={"username": "nour", "password": PASSWORD, "device_name": "samples"})["token"]
    first = next(c for c in call("/api/certificates", token)["certificates"] if len(c["rates"]) > 1)
    call(f"/api/certificates/{first['id']}/payout", token, {"amount": 3300, "day": first["next_payment"]["due_on"]})
    call("/api/bank-sms/senders", token, {"name": "My Bank"})
    keep("nour-certificate-preview", call("/api/certificates", token, {"bank": "CIB", "principal": 50000, "currency": "EGP", "started_on": "2026-01-15", "term_months": 12, "rates": [20], "payout": "monthly", "preview": True}))
    for name, path in (("currency", "/api/currency"), ("certificates", "/api/certificates"), ("overview-banks", "/api/overview/banks"), ("full-report", "/api/report/full"), ("dashboard-more", "/api/dashboard"),
                       ("budget-more", "/api/budget"), ("next-month-more", "/api/next-month"), ("accounts-more", "/api/accounts"), ("life-more", "/api/life"), ("senders", "/api/bank-sms/senders")):
        keep(f"nour-{name}", call(path, token))
    call("/api/mobile/logout", token, {})


def shared():
    """What nour and sami each see of the debts they keep together, and someone new with a number to confirm. This changes the practice server."""
    call("/api/mobile/signup", body={"username": "hana", "password": PASSWORD, "phone": "010 0000 0005", "terms": call("/api/mobile/welcome")["terms_version"]})
    for who in ("nour", "sami"):
        token = call("/api/mobile/login", body={"username": who, "password": PASSWORD, "device_name": "samples"})["token"]
        keep(f"{who}-asks", call("/api/debts/asks", token))
        people = call("/api/persons?include_archived=1", token)
        keep(f"{who}-persons-shared", people)
        keep(f"{who}-person-shared", call(f"/api/persons/{next(p['uid'] for p in people if p['user'])}/transactions", token))
        if who == "nour":
            keep("nour-start-number", call("/api/mobile/start", token))
            keep("nour-users-number", call("/api/users", token))
        call("/api/mobile/logout", token, {})


def keep(name, answer):
    (OUT / f"{name}.json").write_text(json.dumps(answer, ensure_ascii=False, indent=1) + "\n", encoding="utf-8", newline="\n")


if __name__ == "__main__":
    OUT.mkdir(parents=True, exist_ok=True)
    if "known" in sys.argv:
        known()
        sys.exit()          # not with the others: their foreign charge has no rate yet
    if "payday" in sys.argv:
        payday()
        sys.exit()
    if "used" in sys.argv:
        used()
        sys.exit()
    if "debts" in sys.argv:
        debts()
        sys.exit()
    if "months" in sys.argv:
        months()
        sys.exit()
    if "paydays" in sys.argv:
        paydays()
        sys.exit()
    if "people" in sys.argv:
        people()
        sys.exit()
    if "wealth" in sys.argv:
        wealth()
        sys.exit()
    if "shared" in sys.argv:
        shared()
        sys.exit()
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
            accounts, loans = call("/api/accounts", login["token"]), call("/api/loans", login["token"])
            first = {"bank": accounts["banks"][0]["id"], "card": accounts["cards"][0]["id"], "loan": loans["summary"]["loans"][0]["id"]}
            for name, path in MORE.items():
                keep(f"{who}-{name}", short(call(path.format(**first), login["token"])))
            for name, (path, body) in ASKED.items():
                keep(f"{who}-{name}", short(call(path, login["token"], body)))
        call("/api/mobile/logout", login["token"], {})
    print(f"{len(list(OUT.glob('*.json')))} answers in {OUT}")
