"""llm_reader.settle(): what a tiny model gets wrong is put right from the message
itself, or the message waits. It must never turn into wrong money. The messages
are invented."""
import sys
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parent.parent
sys.path[:0] = [str(ROOT), str(ROOT / "deploy" / "llm")]
import llm_reader as L  # noqa: E402
import llm_selftest as T  # noqa: E402

D = T.D
HELD = [
("CIB","Your account no. **4471 was debited with EGP 750.00 on "+D+". Available balance EGP 3,250.00","account_debit",750,"4471",3250),
("NBE",f"تم إيداع 5,500 جم بحسابكم رقم 3321 يوم {D}. رصيدكم 9,120.50 جم","account_credit",5500,"3321",9120.5),
("QNB",f"EGP 45.00 fees were deducted from account 8812 on {D}","account_debit",45,"8812",None),
("X",f"Withdrawal of EGP 3000 from ATM SAMPLE using debit card **2210 {D} 10:10. Fees EGP 5.00. Bal EGP 1,995.00","debit_card",3000,"2210",1995),
("X",f"تمت عملية شراء بقيمة 89.90 جنيه من SAMPLE BAKERY ببطاقتك الائتمانية المنتهية ب 5567 في {D}. الحد المتاح 4,310.10 جنيه","card_charge",89.9,"5567",4310.1),
("X",f"Your card **9090 was used for EGP 210 at SAMPLE GYM on {D}","card_charge debit_card".split(),210,"9090",None),
("X",f"Payment of EGP 1,000.00 was received for your credit card 3434 on {D}. Available limit EGP 12,000.00","card_payment",1000,"3434",12000),
("X","Get up to EGP 500 cashback when you use your credit card at SAMPLE STORES. T&C apply",("ad","notice"),None,None,None),
("X","عزيزي العميل، قسط القرض بمبلغ 1,850 جم يستحق يوم 28/12/26",("ad","notice"),None,None,None),
("X",f"لم تتم عملية السحب بمبلغ 500 جم من بطاقتك 7788","notice",None,None,None),
("X",f"تم تحويل 640 جنيه من حسابك 1212 إلى SAMPLE NAME عبر انستاباي {D} 12:01","instapay_out",640,"1212",None),
("X",f"You received EGP 2,000 from SAMPLE NAME via InstaPay on {D}. Account 1212","instapay_in",2000,"1212",None),
("X",f"Transaction of EGP 99.00 at SAMPLE APP on credit card 4141 was reversed on {D}","card_refund",99,"4141",None),
("X","You are eligible for a loan up to EGP 200,000. Visit your branch today",("ad","notice"),None,None,None),
("X","Your credit card limit has been increased to EGP 40,000","notice ad".split(),None,None,None),
("X",f"You sent EGP 300.00 to SAMPLE NAME. Wallet balance EGP 120.00. {D}",("account_debit","instapay_out"),300,None,120),
("X","تم زيادة حد السحب اليومي الى 20000 جنيه",("notice","ad"),None,None,None),
("X",f"Your cheque no. 000451 for EGP 7,000.00 has been deposited in account 6161 on {D}","account_credit",7000,"6161",None),
]

EMPTY = dict.fromkeys(L.FIELDS)
MODELS = {
    "knows nothing": lambda m: {**EMPTY, "kind": "unknown"},
    "right kind, wrong details": lambda m: {**EMPTY, "kind": m[2] if isinstance(m[2], str) else m[2][0],
                                            "amount": "1", "digits": "99", "name": "NOT THERE", "balance": "5"},
    "always a transfer out": lambda m: {**EMPTY, "kind": "transfer_out", "amount": str(m[3] or 5), "digits": m[4]},
    "balance as amount": lambda m: {**EMPTY, "kind": "transfer_in", "amount": str(m[5] or 5)},
    "always a notice": lambda m: {**EMPTY, "kind": "notice"},
}


@pytest.mark.parametrize("model", MODELS)
def test_a_bad_model_never_gives_wrong_money(model):
    grades = [T.grade(L.settle(MODELS[model](m), m[1]), *m[2:]) for m in HELD + T.MESSAGES]
    assert not [g for g in grades if g[0] == "WRONG"]
    assert sum(g[0] == "right" for g in grades) >= 0.7 * len(grades)


def test_two_amounts_or_no_amount_stay_for_the_user():
    empty = {**EMPTY, "kind": "debit_purchase", "amount": "7"}
    assert L.settle(empty, "Purchase EGP 50.00 and EGP 70.00 with debit card 1234") is None
    assert L.settle(empty, "Purchase with debit card 1234 was made") is None


def test_a_kind_the_words_contradict_is_marked_unsure():
    m = next(x for x in HELD if x[4] == "3434")
    event = L.settle({**EMPTY, "kind": "card_purchase", "amount": "1000"}, m[1])
    assert event["kind"] == "card_payment" and event["unsure"]
