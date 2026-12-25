#!/usr/bin/env python3
"""Try the bank message reader on 25 invented messages and say if it is good enough.

    python3 deploy/llm/llm_selftest.py            # the reader at WFA_LLM_URL
    python3 deploy/llm/llm_selftest.py --quick    # the first 8 only

Each answer goes through the app's own checks (llm_reader.validate), so there
are three outcomes:
    right   the figures match
    asks    the checks refused the answer: the app would leave the message for you
    WRONG   it passed the checks with a wrong kind, amount or number
The wording is invented in the style of Egyptian bank alerts. It is not real
wording from any bank named here, so real messages can score differently.
"""
import argparse
import os
import statistics
import sys
import time
from datetime import date

sys.path.insert(0, os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..")))
import bank_sms  # noqa: E402
import llm_reader  # noqa: E402

D = date.today().strftime("%d/%m/%y")
H = date.today().strftime("%d-%m-%Y")

# (bank, message, kind or kinds, amount, digits, balance or limit)
MESSAGES = [
    ("NBE", f"Your credit card ending 6034 was used for EGP 220.75 at SAMPLE GROCER on {D} 19:05. You have exceeded your credit card limit by EGP 341.20.", "card_charge", 220.75, "6034", -341.2),
    ("Banque Misr", f"تم خصم مبلغ 410.30 جم من بطاقة الائتمان رقم 6127 لدى SAMPLE STORE بتاريخ {D} 13:40 وقد تم تجاوز الحد الائتماني بمبلغ 118.45 جم", "card_charge", 410.3, "6127", -118.45),
    ("NBE", f"تم خصم مبلغ 350.00 جم من بطاقة الخصم 4821 لدى SAMPLE MARKET بتاريخ {D} 14:20 والرصيد المتاح 5650.00 جم", "debit_card", 350, "4821", 5650),
    ("QNB", f"Purchase of EGP 129.99 at SAMPLE CAFE with your credit card ending 7734 on {D} 09:12. Available limit EGP 18,870.01", "card_charge", 129.99, "7734", 18870.01),
    ("Banque Misr", f"تم ايداع مبلغ 12000 جنيه في حسابكم رقم 6612 بتاريخ {H} مرتب", "account_credit", 12000, "6612", None),
    ("HSBC", f"Your Credit Card ending with ***2291 has been used for EGP 845.50 at SAMPLE STORE on {D}. Your available limit is EGP 9154.50", "card_charge", 845.5, "2291", 9154.5),
    ("AAIB", f"تم سحب نقدي بمبلغ 2000 جم من ماكينة الصراف ببطاقة الخصم رقم 1180 في {D} 18:05. الرصيد 7300 جم", "debit_card", 2000, "1180", 7300),
    ("ALEXBANK", f"EGP 1,500.00 was transferred from your account 3345 to SAMPLE PERSON on {D}. Balance EGP 4,120.00", ("account_debit", "instapay_out"), 1500, "3345", 4120),
    ("ADIB", "تم رفض عملية شراء بمبلغ 900 جم ببطاقة رقم 5523 لعدم كفاية الرصيد", "notice", None, None, None),
    ("QNB", "Enjoy 20% off at SAMPLE MALL with your QNB card. Terms and conditions apply. https://example.com", "ad", None, None, None),
    ("NBE", f"تم اضافة مبلغ 640.25 جم الى حسابك رقم 9087 بتاريخ {H} تحويل وارد من SAMPLE SENDER", ("account_credit", "instapay_in"), 640.25, "9087", None),
    ("Emirates NBD", f"Your debit card ending 4410 was used for a purchase of EGP 75.00 at SAMPLE PHARMACY on {D} 21:40. Available balance is EGP 1,925.00", "debit_card", 75, "4410", 1925),
    ("Banque Misr", f"تم سداد مبلغ 3000 جنيه لبطاقة الائتمان رقم 8876 بتاريخ {H} شكرا لكم", "card_payment", 3000, "8876", None),
    ("CIB", f"You have received EGP 500.00 through InstaPay from SAMPLE FRIEND to your account 2210 on {D} 11:02 Ref 402198765432", "instapay_in", 500, "2210", None),
    ("KFH", f"An amount of EGP 60.00 was refunded to your debit card 7001 from SAMPLE STORE on {D}", "debit_card_refund", 60, "7001", None),
    ("Faisal", f"تم خصم 220 جنيه من حسابكم رقم 3018 مقابل قسط التمويل بتاريخ {H} الرصيد 1780 جنيه", "account_debit", 220, "3018", 1780),
    ("Credit Agricole", f"Credit card 9912 charged USD 14.99 at SAMPLE STREAMING on {D}. Available limit EGP 22,300.00", "card_charge", 14.99, "9912", 22300),
    ("QNB", "Reminder: your credit card statement of EGP 2,450.00 is due on 25/12/26. Minimum payment EGP 122.50", ("notice", "ad"), None, None, None),
    ("Arab Bank", f"تم تنفيذ عملية شراء بمبلغ ٤١٥٫٥٠ جنيه لدى SAMPLE FUEL ببطاقة الائتمان المنتهية بـ ٦٦٠٣ بتاريخ {D} الحد المتاح ٨٥٠٠ جنيه", "card_charge", 415.5, "6603", 8500),
    ("InstaPay", f"تم تحويل 1,000 جم بنجاح من حسابك 5150 الى SAMPLE FRIEND عبر انستاباي في {D} 08:30 رقم مرجعي 998877665544", ("instapay_out", "account_debit"), 1000, "5150", None),
    ("HDB", f"Your account 4417 has been debited by EGP 35.00 for service fees on {D}. Balance: EGP 965.00", "account_debit", 35, "4417", 965),
    ("Banque du Caire", f"تم رد مبلغ 180 جم الى بطاقة الائتمان رقم 2093 من SAMPLE SHOP بتاريخ {H}", "card_refund", 180, "2093", None),
    ("NBE", f"Supplementary credit card 6671 was charged EGP 310.00 at SAMPLE TOYS on {D} 17:45. Available limit EGP 11,690.00", "card_charge", 310, "6671", 11690),
    ("FABMISR", f"POS purchase EGP 1,249.00 SAMPLE ELECTRONICS debit card *3307 {D} 13:33 Avl Bal EGP 8,751.00", "debit_card", 1249, "3307", 8751),
    ("Al Baraka", "عميلنا العزيز، سيتم ايقاف الخدمة للصيانة يوم الجمعة من الساعة 2 الى 6 صباحا", "notice", None, None, None),
    ("Vodafone Cash", f"تم استلام مبلغ 250 جنيه من SAMPLE COUSIN على محفظتك بتاريخ {H} رصيدك الحالي 410 جنيه", ("account_credit", "instapay_in"), 250, None, 410),
    ("QNB", f"Dear customer, EGP 18,000.00 Salary was credited to your account 7788 on {D}. Available balance EGP 18,640.00", "account_credit", 18000, "7788", 18640),
]


def grade(event, kinds, amount, digits, balance):
    kinds = (kinds,) if isinstance(kinds, str) else kinds
    if event is None:
        return "asks", ""
    if amount is None:
        return ("right", "") if event["kind"] in ("ad", "notice") else ("WRONG", f"said {event['kind']} {event['amount']}")
    if event["kind"] in ("ad", "notice"):
        return "asks", "called it a message without money"      # the app keeps those waiting
    problems = []
    if event["kind"] not in kinds:
        problems.append(event["kind"])
    if event["amount"] != amount:
        problems.append(f"amount {event['amount']}")
    if event["digits"] and event["digits"] != digits:
        problems.append(f"number {event['digits']}")
    stated = event["bank_balance"] if event["bank_balance"] is not None else event["card_available"]
    if stated is not None and stated != balance:
        problems.append(f"balance {stated}")
    return ("WRONG", ", ".join(problems)) if problems else ("right", "")


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--quick", action="store_true", help="only the first 8 messages")
    ap.add_argument("--timeout", type=float, default=900)
    ap.add_argument("--show", action="store_true", help="also print the model's own answers (all messages are invented)")
    args = ap.parse_args()
    if not llm_reader.is_ready(5):
        print(f"No reader answers at {llm_reader.base_url() or '(WFA_LLM_URL is empty)'}. Is wfa-llm running?")
        return 2
    messages = MESSAGES[:8] if args.quick else MESSAGES
    count, seconds = {"right": 0, "asks": 0, "WRONG": 0}, []
    for i, (bank, text, kinds, amount, digits, balance) in enumerate(messages, 1):
        assert not bank_sms.is_security_code(text)
        started, form = time.monotonic(), None
        try:
            form = llm_reader.ask(text, {"bank": bank}, args.timeout)
            event = llm_reader.settle(form, text)
        except llm_reader.ReaderFailed as exc:
            result, why = "asks", str(exc)
        except llm_reader.ReaderOffline as exc:
            print(f"The reader stopped answering: {exc}")
            return 2
        else:
            result, why = grade(event, kinds, amount, digits, balance)
        if args.show and result != "right":
            why += f" | {text[:60]}… → {form}"
        took = time.monotonic() - started
        seconds.append(took)
        count[result] += 1
        print(f"{i:2}/{len(messages)}  {result:5}  {took:6.1f} s  {bank}{': ' + why if why else ''}", flush=True)
    total = len(messages)
    rest = statistics.median(seconds[1:])
    print(f"\nRight {count['right']} of {total}, left for you {count['asks']}, wrong {count['WRONG']}.")
    print(f"First message {seconds[0]:.0f} s (it reads its instructions once), then about {rest:.0f} s each, "
          f"longest {max(seconds):.0f} s.")
    accurate = count["WRONG"] <= total // 12 and count["right"] >= 0.6 * total
    if max(seconds) > llm_reader.TIMEOUT:
        print(f"NOT READY: a message took longer than the app waits ({llm_reader.TIMEOUT:.0f} s). Use a smaller model, "
              "or raise WFA_LLM_TIMEOUT for the app.")
        return 1
    if not accurate:
        print("NOT GOOD ENOUGH: keep it off (Bank SMS > Reader settings), or try another model. The app still reads "
              "CIB's messages and kinds you confirmed.")
        return 1
    print("GOOD ENOUGH: the first message of each kind still waits for your check, so a wrong reading can't record itself."
          + (" It is slow, so expect readings to arrive a while after the message." if rest > 60 else ""))
    return 0


if __name__ == "__main__":
    sys.exit(main())
