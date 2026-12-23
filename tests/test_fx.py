"""Exchange rates and foreign charges. The page below has the Central Bank's layout with invented figures."""
import json
from datetime import date, timedelta

import pytest

from conftest import assert_disc_adds_up
from test_bank_sms import charge, debit_card, ingest, newest, paste, payment, ready  # noqa: F401

ROW = '<tr class="r"><td class="c">\n {} </td><td class="c"> {} </td><td> {} </td></tr>'


def page(day="23 Dec 2026", usd=("50.0000", "50.1000")):
    rows = [("US Dollar", *usd), ("Euro", "55.00", "55.50"), ("Japanese Yen 100", "33.00", "33.40"), ("Broken", "x", "y")]
    return (f"<html><script>var a='<tr><td>US Dollar</td><td>1</td><td>1</td></tr>'</script><h2>Average Market Rate in EGP <b>{day}</b>"
            "</h2><table><thead><tr><th>Currency</th><th>Buy</th><th>Sell</th></tr></thead>"
            + "".join(ROW.format(*r) for r in rows) + "</table></html>")


@pytest.fixture
def fx(wfa, monkeypatch, tmp_path):
    from features import fx
    monkeypatch.setattr(fx, "_path", str(tmp_path / "fx.json"))
    monkeypatch.setattr(fx, "_cache", None)
    return fx


def test_reads_the_central_bank_page(fx):
    day, rates = fx.parse_cbe(page())
    assert day == "2026-12-23" and rates == {"USD": [50.0, 50.1], "EUR": [55.0, 55.5], "JPY": [0.33, 0.334]}


@pytest.mark.parametrize("bad", ["", "<html>Request Rejected</html>", page().replace("US Dollar", "Dollar"),
                                 page(usd=("60", "50")), page(usd=("nan", "nan")), page(day="99 Dec 2026")])
def test_a_refused_or_changed_page_gives_no_rate(fx, bad):
    with pytest.raises(fx.FxError):
        fx.parse_cbe(bad)


def test_the_second_source(fx):
    body = {"result": "success", "time_last_update_unix": 1798000000, "rates": {"USD": 1, "EGP": 50, "TRY": 40, "bad": 3, "XXX": 0}}
    assert fx.parse_other(json.dumps(body))[1] == {"USD": [50, 50], "TRY": [1.25, 1.25]}
    for broken in ("nope", "{}", json.dumps({**body, "rates": {"USD": 1}}), json.dumps({**body, "result": "error"})):
        with pytest.raises(fx.FxError):
            fx.parse_other(broken)


def test_which_rate_is_used(fx):
    d = date.today()
    ago = lambda n: (d - timedelta(days=n)).isoformat()   # noqa: E731
    fx.store("cbe", ago(3), {"USD": [50, 51]})
    fx.store("cbe", ago(0), {"USD": [60, 61]})
    fx.store("other", ago(0), {"USD": [70, 70], "TRY": [1.25, 1.25]})
    assert fx.rate_for("USD", ago(2))["sell"] == 51          # the weekend uses the day before it
    assert fx.rate_for("USD", ago(0))["source"] == "cbe"
    assert fx.rate_for("TRY", ago(0))["source"] == "other"
    assert not fx.rate_for("USD", ago(60))["near"] and fx.rate_for("ZZZ", ago(0)) is None
    out = fx.convert(10, "USD", ago(0), 3)
    assert (out["egp"], out["fee"], out["total"]) == (610, 18.3, 628.3)
    assert fx.convert(10, "USD", ago(0), 3, incoming=True)["total"] == 600     # a refund: buy rate, no fee


def test_a_wild_jump_needs_the_second_source(fx, monkeypatch):
    fx.store("cbe", date.today().isoformat(), {"USD": [50, 50.1]})
    today = f"{date.today():%d %b %Y}"
    other = {"egp": 50}
    monkeypatch.setattr(fx, "_get", lambda url: page(today, ("500", "501")) if "cbe" in url else json.dumps(
        {"result": "success", "time_last_update_unix": 1798000000 if date.today() > date(2026, 12, 24) else 1766500000,
         "rates": {"USD": 1, "EGP": other["egp"]}}))
    assert "error" in fx.refresh()["cbe"] and fx.rate_for("USD", date.today().isoformat())["sell"] == 50.1
    other["egp"] = 500
    assert "error" not in fx.refresh()["cbe"]


# ── foreign charges in the app (the test clock is at 10 December 2026) ───────

DAY = "2026-12-10"


@pytest.fixture
def a(fx, ready):   # noqa: F811
    fx.store("cbe", DAY, {"USD": [50.0, 50.1]})
    return ready


def fee(api, percent=3):
    card = api.get("/api/accounts")["cards"][0]
    r = api.put(f"/api/accounts/{card['id']}", {
        "name": card["name"], "credit_limit": card["credit_limit"], "cutoff_day": card["cutoff_day"], "sms_digits": "1111",
        "bank_code": "cib", "product_type": "credit_card",
        "terms": {} if percent is None else {"foreign_transaction_fee": {"value": percent, "unit": "percent"}}})
    assert r["ok"]


def test_a_foreign_charge_records_itself_with_the_fee(a):
    fee(a)
    free = a.disc
    assert ingest(a, charge(10, "STREAMING", cur="USD")) == "applied"
    m = newest(a)
    assert m["fx"]["egp"] == 501 and m["fx"]["fee"] == 15.03 and m["result"]["amount"] == 516.03
    assert a.card()["available"] == 10000 - 516.03 and round(free - a.disc, 2) == 516.03
    assert_disc_adds_up(a)
    spent = a.get("/api/spending?month=2026-12")["items"]
    assert [i["amount"] for i in spent if "STREAMING" in i["label"].upper()] == [516.03]
    a.post(f"/api/bank-sms/{m['id']}/undo")
    assert a.card()["available"] == 10000 and a.disc == free


def test_cib_cards_use_the_published_fee_and_unknown_banks_none(a):
    ingest(a, charge(10, cur="USD"))
    assert newest(a)["fx"]["fee_percent"] is None and newest(a)["result"]["amount"] == 501
    fee(a, None)
    ingest(a, charge(10, at="10/12/26 at 11:31", cur="USD"))
    assert newest(a)["fx"]["fee_percent"] == 3


def test_the_real_amount_replaces_the_estimate(a):
    fee(a)
    ingest(a, charge(10, cur="USD"))
    m = newest(a)
    a.post(f"/api/bank-sms/{m['id']}/real-amount", {"amount": 520})
    m = newest(a)
    assert m["result"]["amount"] == 520 and not m["fx"]["estimated"] and a.card()["available"] == 9480
    for bad in (0, -5, "x", None, 1e12):
        assert a.http.post(f"/api/bank-sms/{m['id']}/real-amount", json={"amount": bad}).status_code in (400, 422)
    assert a.card()["available"] == 9480


def test_a_refund_uses_the_buy_rate_and_no_fee(a):
    fee(a)
    ingest(a, charge(10, cur="USD"))
    text = "Your credit card ending with#1111 was credited with USD 10.00 on 10/12/26 at 11:40."
    assert ingest(a, text) == "applied" and newest(a)["result"]["amount"] == 500


def test_no_rate_waits_then_records_itself(a, wfa, fx):
    assert ingest(a, charge(10, cur="TRY")) == "pending"
    m = newest(a, "pending")
    assert "no exchange rate" in m["reason"] and a.card()["available"] == 10000
    fx.store("other", DAY, {"TRY": [1.25, 1.25]})
    wfa._fx_arrived()
    assert newest(a)["result"]["amount"] == 12.5


def test_an_old_rate_asks_first(a):
    paste(a, charge(10, at="10/10/26 at 11:30", cur="USD"))
    m = newest(a, "pending")
    assert "2026-12-10" in m["reason"] and m["fx"]["total"] == 501
    a.post(f"/api/bank-sms/{m['id']}/apply", {"amount": 480, "already": False})
    assert newest(a)["result"]["amount"] == 480


def test_the_banks_limit_before_its_fee_changes_nothing_and_later_settles_it(a, clock):
    """USD 10: the bank first takes 502 (its own rate), and its fee days later with no SMS."""
    fee(a)
    ingest(a, charge(10, available=9498, cur="USD"))
    m = newest(a)
    assert m["check"]["fx_open"] and a.card()["available"] == 10000 - 516.03
    ingest(a, charge(100, at="10/12/26 at 12:30", available=9398))
    assert a.card()["available"] == round(10000 - 516.03 - 100, 2)            # still only the open fee
    ingest(a, charge(100, at="10/12/26 at 12:40", available=9000))            # far more than a fee
    assert a.card()["available"] == 9000
    assert_disc_adds_up(a)


def test_a_supplementary_cards_foreign_charge_is_owed_with_its_fee(a):
    fee(a)
    a.post("/api/persons", {"full_name": "Omar Test", "uid": "OMR"})
    card = a.get("/api/accounts")["cards"][0]
    a.put(f"/api/accounts/{card['id']}", {"name": card["name"], "credit_limit": 10000, "cutoff_day": card["cutoff_day"],
                                          "sms_digits": "1111,2222", "holders": [{"digits": "2222", "uid": "OMR", "label": ""}]})
    ingest(a, charge(10, digits="2222", cur="USD"))
    owed = next(p for p in a.get("/api/persons") if p["uid"] == "OMR")
    assert 516.03 in owed.values()


def test_the_converter(a, fx):
    today = date.today().isoformat()
    fx.store("cbe", today, {"USD": [50.0, 50.1]})
    fee(a)
    card = a.get("/api/accounts")["cards"][0]["id"]
    r = a.get(f"/api/fx/convert?amount=10&currency=usd&card_id={card}")
    assert r["total"] == 516.03 and r["fee_known"]
    assert a.get("/api/fx")["rates"][0]["code"] == "USD"
    assert a.http.get("/api/fx/convert?amount=nan&currency=USD").status_code == 400
    assert a.http.get("/api/fx/convert?amount=5&currency=<b>").status_code == 422
