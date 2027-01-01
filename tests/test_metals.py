"""Gold and silver prices. Every price here is invented."""
import json

import pytest


def answer(price, symbol="XAU", at="2026-12-10T09:30:00Z", **more):
    return json.dumps({"price": price, "symbol": symbol, "currency": "USD", "updatedAt": at, **more})


@pytest.fixture
def metals(wfa, clock, monkeypatch, tmp_path):
    from features import fx, metals
    monkeypatch.setattr(metals, "_path", str(tmp_path / "metals.json"))
    for module, name, value in ((metals, "_cache", None), (metals, "_held", {}), (fx, "_path", str(tmp_path / "fx.json")), (fx, "_cache", None)):
        monkeypatch.setattr(module, name, value)
    fx.store("cbe", "2026-12-10", {"USD": [49.0, 51.0], "EUR": [58.0, 62.0]})
    metals.store("gold", metals.parse(answer(3110.34768), "gold"))        # 100 dollars a gram
    metals.store("silver", metals.parse(answer(31.1034768, "XAG"), "silver"))      # one
    return metals


def rows(api):
    return {r["purity"]: r["gram"] for r in api.get("/api/metals")["rows"]}


def test_a_gram_in_the_main_currency(fresh, metals):
    assert rows(fresh) == {"24": 5000, "21": 4375, "18": 3750, "999": 49.95, "925": 46.25}
    said = fresh.get("/api/metals")
    assert said["note"] == "Egyptian shop prices may differ slightly" and said["dollar"]["rate"] == 50 and said["at"] == "2026-12-10T09:30:00Z"


def test_in_another_main_currency(fresh, metals):
    fresh.db.set_setting("main_currency", "USD")
    said = fresh.get("/api/metals")
    assert rows(fresh)["24"] == 100 and said["note"] == "Shop prices may differ slightly"


def test_without_prices_or_rates_nothing_is_invented(fresh, metals, monkeypatch):
    monkeypatch.setattr(metals, "_cache", {})
    said = fresh.get("/api/metals")
    assert {r["gram"] for r in said["rows"]} == {None} and said["at"] == ""
    monkeypatch.setattr(metals, "_cache", None)
    monkeypatch.setattr(metals, "_path", "")
    from features import fx
    metals.store("gold", {"usd": 3000, "at": "x"})
    monkeypatch.setattr(fx, "_cache", {"cbe": {}, "other": {}})
    assert set(rows(fresh).values()) == {None}


@pytest.mark.parametrize("bad", ["", "[]", "{}", answer(0), answer(-5), answer(True), answer("NaN"), answer(1e9), answer(3000, "XAG"), answer(3000, at="soon"),
                                 answer(3000, currency="EUR")])
def test_an_answer_that_makes_no_sense_is_refused(metals, bad):
    from features.fx import FxError
    with pytest.raises(FxError):
        metals.parse(bad, "gold")


def test_a_wild_jump_needs_a_second_answer(metals):
    jump, other = metals.parse(answer(6000), "gold"), metals.parse(answer(9000), "gold")
    assert not metals.store("gold", jump) and metals._load()["gold"]["usd"] < 4000
    assert not metals.store("gold", other)            # another jump says something else
    assert metals.store("gold", {**other, "usd": 9100}) and metals._load()["gold"]["usd"] == 9100


def test_they_are_kept_over_a_restart(metals, monkeypatch):
    monkeypatch.setattr(metals, "_cache", None)
    assert metals._load()["gold"]["usd"] == 3110.3477


def mine(api):
    return api.get("/api/metals")["mine"][0]


def test_what_someone_has_is_worth_now_and_their_value_stays(fresh, metals):
    add = lambda **more: fresh.post("/api/assets", {"asset_name": "Gold", "quantity": 10, "unit": "grams", "value": 30000, **more}, status=more.pop("status", 200))
    add()
    gold = mine(fresh)
    assert gold["metal"]["now"] is None and gold["metal"]["purity"] == ""        # nobody said how pure: nothing is guessed
    fresh.put(f"/api/metals/{gold['id']}", {"purity": "21"})
    assert mine(fresh)["metal"]["now"] == 43750 and fresh.get("/api/savings")["total_assets"] == 30000
    assert fresh.get("/api/life")["assets"][0]["metal"]["now"] == 43750
    fresh.put(f"/api/metals/{gold['id']}", {"value": 43750})
    assert fresh.get("/api/savings")["total_assets"] == 43750
    for wrong in ({"purity": "925"}, {"purity": 21}, {"value": 0}, {"value": True}, {"value": "x"}):
        fresh.put(f"/api/metals/{gold['id']}", wrong, status=422)


def test_what_counts_as_gold(fresh, metals):
    def asset(name, unit="grams", **more):
        fresh.post("/api/assets", {"asset_name": name, "quantity": 1, "unit": unit, "value": 1, **more})
        return fresh.get("/api/life")["assets"][0]["metal"]
    assert asset("Gold", purity="24")["now"] == 5000
    assert asset("سبيكة ذهب", "oz", purity="24")["now"] == 155517.38
    assert asset("Silver", "kg", purity="925")["now"] == 46250
    assert asset("Gold", "pieces") is None and asset("Golden Retriever") is None and asset("Car", "pieces") is None
    fresh.post("/api/assets", {"asset_name": "Car", "quantity": 1, "unit": "pieces", "value": 1, "purity": "24"}, status=400)
