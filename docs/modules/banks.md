# banks (branch `banks`)

**What changed.** Accounts know their bank, account type and tier. The form is prefilled from a sourced catalog; there is a below-minimum warning, a fee calendar, a card cost panel, and SMS senders per bank.

**Files.** New: `features/banks.py`, `data/banks_eg.json` (generated), `data/build_banks.py` (cleans `audit/banks_eg.json`; rerun after new research: `python3 data/build_banks.py <file>`), `static/features/banks.{js,css}`, `templates/_bank_picker.html`, `_card_costs.html`, `_sms_senders.html`, `tests/test_banks.py`, `tests/conftest.py` (copy of tests_draft).
Edited: `app.py` ACCOUNTS (parse/save/view hooks, NaN and infinity refused for limit and balance), `accounts.html`, one include each in `credit_card.html` and `bank_sms.html`, Android `SmsLink.kt`, `SmsReceiver.kt`, `MainActivity.kt`, manifest comment. `db_manager.py` is not touched.

**Routes.** GET `/api/banks`, `/api/banks/terms?bank&kind&product&tier`, `/api/bank-sms/senders`, `/api/bank-fees`, `/api/accounts/<id>/costs?balance&foreign`; POST `/api/bank-fees/budget`, `/api/bank-fees/charge`; DELETE `/api/bank-fees/<id>`. `tests_draft/test_pages.py` lists every GET route: add these five.

**Schema.** `accounts` + `bank_code` (NULL = never asked, '' = skipped, 'other'), `product_type`, `terms_json` ({figures:{field:{value,unit,origin,source_url,as_of,confidence,...}}, tier, annual_fee_month, sms_sender}), `min_balance`. Tables `bank_fees` (recorded), `bank_fee_budget` (fee -> budget item).

**For other agents.** `get_bank(code)`, `senders_for(code)`, `account_senders(db)`, `low_balances(db)` (alerts), `expected_fees(db)`, `card_costs(card, balance, foreign)`.

**Icons (2027-01-02).** `static/shared/banks.json` is the list of every bank that can be picked; `data/banks_eg.json` adds figures and senders to some of them. `features/bank_marks.py` says which bank something is with, and every answer that names an account, a card, a loan or a certificate carries it as `mark` (a code of the list, "" = none known). For an account: the bank that was chosen; else the one whose messages it gets (its sender, or the sender of a message with its digits); else its name. "other" shows the general icon. Certificates and loans: `bank_icon` if it was picked, else the bank or lender written there, else the account's. The pictures are fetched by `data/fetch_app_icons.py` and are not in the repo.

**Decisions**
- A figure depending on tier or account type is blank until that is picked. Payroll, wallet and prepaid have no sourced figures, so they are blank.
- Source and date are attached by the server from the catalog; the form can't claim them. A changed number becomes "Your figure".
- Dropped: HSBC yearly card fee (0 only above a spend level), Credit Agricole minimum (it is for opening). NBE figures are from a comparison site and labelled so.
- (2026-12-25: people can add any sender themselves, see `money.md`.) Only CIB and HSBC senders are known (HSBC's exact Egyptian name is unverified). For other banks the user can type the sender; a phone number is refused.
- If no account has a bank, or an account without a bank has SMS numbers, CIB stays in the list, so today's phones keep working.
- Quarterly and yearly fees go to the budget "this time only": recording the charge deletes that item, undo restores it. If the user ticks it in Budget instead, it repeats until they delete it. Monthly fees tick their item.
- Spending: a card fee is recorded as ref `card_txn`/txn id (the ledger's own key), a bank fee as `bank_fee`/id, and nothing when a budget item is ticked (the ledger's budget hook has it).

**Gotchas**
- `_card_costs.html` reads the page's `_card` and redraws when `#ccOutstanding` changes. If core renames either, update it.
- `/loans` links 404 until the loans branch is merged.
- Fee dates are period ends, not the bank's real day.
- `bank_sms.html` still says "CIB" in its text (llm's file). With a new APK the phone reads the listed senders.

**Not tested.** Kotlin compiles (2026-12-24) but was never run on a phone. The spending link was tested with a stand-in, not the real module. Catalog figures were re-read by machine for 3 banks only.
