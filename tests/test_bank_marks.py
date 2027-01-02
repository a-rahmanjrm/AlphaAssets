"""Which bank's icon an account, a card, a certificate and a loan show. Invented accounts and messages."""
import json
import re
from pathlib import Path

import pytest

from features import bank_marks

HERE = Path(__file__).resolve().parent
CASES = json.loads((HERE / "bank_names.json").read_text(encoding="utf-8"))["cases"]


def account(api, kind="bank", **more):
    body = {"kind": kind, "name": "Sample", "balance": 1000, **({"credit_limit": 20000, "cutoff_day": 20} if kind == "card" else {}), **more}
    return api.post("/api/accounts", body)["id"]


def mark(api, account_id):
    seen = api.get("/api/accounts")
    return next(a["mark"] for a in seen["banks"] + seen["cards"] if a["id"] == account_id)


def message(api, account_id, sender="", bank=""):
    api.db._execute("INSERT INTO bank_messages (text_hash, raw_text, sender, account_id, kind, parsed_json, status) VALUES (?, '', ?, ?, 'x', ?, 'ignored')",
                    (f"{account_id}{sender}{bank}", sender, account_id, json.dumps({"bank": bank})))


def certificate(api, **more):
    return api.post("/api/certificates", {"bank": "", "name": "Sample", "principal": 1000, "term_months": 12, "rates": [10], "payout": "monthly",
                                          "started_on": "2026-11-01", **more})["id"]


def loan(api, **more):
    return api.post("/api/loans", {"kind": "bank", "name": "Sample", "principal": 1200, "annual_rate": 10, "months": 12, **more})["id"]


def one(rows, i):
    return next(r for r in rows if r["id"] == i)


# ── the list ──

def test_the_list_is_sound_and_in_order():
    banks = json.loads(bank_marks.FILE.read_text(encoding="utf-8"))["banks"]
    codes = [b["code"] for b in banks]
    assert len(set(codes)) == len(codes) == 139 and "none" not in codes
    for b in banks:
        assert re.fullmatch(r"[a-z0-9_]+", b["code"]) and re.fullmatch(r"[A-Z]{2}", b["country"]), b
        assert b["name"] and b["short"] and re.search(r"[\u0600-\u06ff]", b["ar"]) and b["names"], b["code"]
        assert b.get("type") in (None, "islamic", "wallet") and b.get("icon", b["code"]) in codes, b["code"]
        assert "store" not in b or re.fullmatch(r"[a-z]{2}/\d+", b["store"]), b["code"]
    gulf = ("AE", "SA", "QA", "KW", "BH", "OM")
    places = [0 if b["country"] == "EG" else 1 if b["country"] in gulf else 2 for b in banks]
    assert places == sorted(places) and [places.count(n) for n in (0, 1)] == [39, 52]         # 38 banks and Vodafone Cash
    lands = list(dict.fromkeys(b["country"] for b in banks))
    assert lands[:7] == ["EG", *gulf] and [b["country"] for b in banks[:91]] == sorted((b["country"] for b in banks[:91]), key=lands.index)


def test_every_bank_is_found_by_its_own_names():
    for code, b in bank_marks.banks().items():
        currency = next((c for c, land in bank_marks.COUNTRY.items() if land == b["country"]), "")
        for name in (b["name"], b["ar"], *(n.lstrip("=") for n in b["names"])):
            found = bank_marks.find(name, currency)
            assert found == code or currency == "" and bank_marks.find(name) != "", (name, found, code)


@pytest.mark.parametrize("text, currency, code", CASES)
def test_found_in_what_is_written(text, currency, code):
    assert bank_marks.find(text, currency) == code


@pytest.mark.parametrize("sender, currency, code", [
    ("CIB", "EGP", "cib"), ("BanqueMisr", "EGP", "banque_misr"), ("QNBALAHLI", "EGP", "qnb"), ("AlRajhiBank", "SAR", "alrajhi"), ("SNB-AlAhli", "SAR", "snb"),
    ("EmiratesNBD", "AED", "emirates_nbd"), ("ADCB-EG", "EGP", "adcb_eg"), ("FAB", "AED", "fab"), ("IPN", "EGP", ""), ("19666", "EGP", ""), ("Vodafone", "EGP", ""), ("", "EGP", "")])
def test_found_by_who_sends_the_messages(sender, currency, code):
    assert bank_marks.find_sender(sender, currency) == code


# ── accounts and cards ──

def test_an_account_shows_its_messages_bank_until_one_is_chosen(fresh):
    i = account(fresh)
    assert mark(fresh, i) == ""
    message(fresh, i, bank="CIB")
    assert mark(fresh, i) == "cib"
    message(fresh, i, sender="BanqueMisr")                       # the last one counts
    assert mark(fresh, i) == "banque_misr"
    fresh.put(f"/api/accounts/{i}", {"name": "Sample", "bank_code": "boubyan"})
    seen = one(fresh.get("/api/accounts")["banks"], i)
    assert seen["mark"] == "boubyan" and seen["bank"]["country"] == "KW" and not seen["ask_bank"]
    fresh.put(f"/api/accounts/{i}", {"name": "Sample", "bank_code": "other"})
    assert mark(fresh, i) == ""                                   # none of them, they said
    fresh.put(f"/api/accounts/{i}", {"name": "Sample", "bank_code": "no such bank"}, status=400)


def test_a_card_and_a_typed_sender(fresh):
    assert mark(fresh, account(fresh, "card", name="QNB Visa")) == "qnb"
    i = account(fresh, "card", name="Gold", bank_code="", sms_sender="HSBC")
    assert mark(fresh, i) == "hsbc_eg"
    assert mark(fresh, account(fresh, name="QNB", currency="QAR", fx_rate=13)) == "qnb_qa"


def test_new_banks_have_no_figures_but_can_be_picked(fresh):
    banks = fresh.get("/api/banks")["banks"]
    assert [b["code"] for b in banks] == list(bank_marks.banks())
    assert {"country", "icon", "names"} <= set(banks[0])
    terms = fresh.get("/api/banks/terms?bank=nbk&kind=card&product=credit_card")
    assert terms["products"] == ["credit_card", "islamic_card"] and terms["figures"] == {} and terms["tiers"] == []
    assert fresh.get("/api/banks/terms?bank=alrajhi&kind=card")["products"] == ["islamic_card"]


# ── certificates and loans ──

def test_a_certificates_bank(fresh):
    i, seen = certificate(fresh, bank="Banque Misr"), lambda: one(fresh.get("/api/certificates")["certificates"], i)
    assert (seen()["bank_icon"], seen()["mark"]) == ("", "banque_misr")
    fresh.put(f"/api/certificates/{i}", {"bank_icon": "nbe"})
    fresh.put(f"/api/certificates/{i}", {"note": "Other changes leave it"})
    assert (seen()["bank_icon"], seen()["mark"], seen()["bank"]) == ("nbe", "nbe", "Banque Misr")
    fresh.put(f"/api/certificates/{i}", {"bank_icon": "none"})
    assert seen()["mark"] == ""
    for bad in ("no such bank", 5, ["cib"], "<b>"):
        fresh.put(f"/api/certificates/{i}", {"bank_icon": bad}, status=422)
    fresh.put(f"/api/certificates/{i}", {"bank_icon": ""})
    assert seen()["mark"] == "banque_misr"


def test_a_certificate_with_no_bank_written_takes_its_accounts(fresh):
    a = account(fresh, bank_code="hdb")
    first, second = certificate(fresh, account_id=a), certificate(fresh, account_id=a, bank="A bank nobody knows")
    seen = fresh.get("/api/certificates")["certificates"]
    assert [one(seen, i)["mark"] for i in (first, second)] == ["hdb", ""]


def test_a_loans_bank(fresh):
    a = account(fresh, name="Everyday", bank_code="cib")
    marks = lambda: {v["name"]: v["mark"] for v in fresh.get("/api/loans")["summary"]["loans"]}
    first = loan(fresh, name="lender", lender="AlexBank", account_id=a)
    loan(fresh, name="account", account_id=a)
    loan(fresh, name="lender is an account", lender="everyday")
    loan(fresh, name="unknown lender", lender="Some company", account_id=a)
    loan(fresh, name="a shop's", kind="consumer", account_id=a)
    loan(fresh, name="from a person", kind="qard", annual_rate=0, lender="CIB friend", account_id=a)
    assert marks() == {"lender": "alexbank", "account": "cib", "lender is an account": "cib", "unknown lender": "", "a shop's": "", "from a person": ""}
    body = {"kind": "bank", "name": "lender", "lender": "AlexBank", "principal": 1200, "annual_rate": 10, "months": 12}
    fresh.put(f"/api/loans/{first}", {**body, "bank_icon": "adib"})
    fresh.put(f"/api/loans/{first}", body)                        # not sent: it stays
    assert marks()["lender"] == "adib" and fresh.get(f"/api/loans/{first}")["loan"]["mark"] == "adib"
    fresh.put(f"/api/loans/{first}", {**body, "bank_icon": "no such bank"}, status=422)


# ── My banks ──

def test_my_banks_keeps_one_brand_in_two_countries_apart(fresh):
    account(fresh, name="Here", bank_code="saib")
    account(fresh, name="There", bank_code="saib_sa")
    certificate(fresh, bank="saib")
    loan(fresh, lender="Some company")
    groups = {g["mark"] or g["name"]: g for g in fresh.get("/api/overview/banks")["banks"]}
    assert set(groups) == {"saib", "saib_sa", "Some company"}
    assert [len(groups["saib"][k]) for k in ("accounts", "certificates")] == [1, 1] and groups["saib_sa"]["country"] == "SA"


def test_pages_have_the_icons(fresh):
    http = fresh.http
    for page in ("banks", "accounts", "credit-card", "loans", "certificates"):
        assert b"/static/features/bank_icons.js" in http.get(f"/{page}").data, page
