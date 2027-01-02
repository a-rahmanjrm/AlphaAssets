# Spending ledger + Goals (branch `spending`)

## Files
- `features/spending.py` (ledger, category guess, backfill, /spending API), `features/goals.py`
- `static/features/add_spending.js` + `.css` (the form, `/spending?add=1`), `templates/spending.html` (new), `templates/bucket_list.html` (replaced: Goals), `templates/life.html` (one link)
- `static/features/spending.css` (both pages), `tests/test_spending.py`, `tests/test_goals.py`, `tests/conftest.py` (unchanged copy of tests_draft)
- `themes.py`: nav label "Bucket" → "Goals". `features/__init__.py`: MODULE_NAMES "spending", "goals"

## Hooks (keep these when merging)
In `db_manager.py` (imported as `ledger`): `__init__` after migrate_all → `prepare`; `update_budget_item`, `set_budget_item_checked`, `toggle_budget_item_checked` → `sync_budget`; `delete_transaction` → `card_txn_removed`; `add_/delete_debt_transaction`, `apply_/undo_statement_payment` → `sync_transfers`; `update_bank_message` → `sync_sms`.
In `app.py`: `_set_card_available` and `api_cc_add_transaction` → `card_txn_added`, then `sort_charge` when a category was picked with the purchase; `_reset_budget_items` → `new_budget_cycle` **as its first line** (else a reset looks like an undo and deletes spending); `_apply_sms` bank branch → `already_taken_off`; bucket list CSV columns fixed.
Hook errors are logged and never block the money action. Tests set `spending.STRICT = True`.

## Tables
`spending` (contract columns + merchant_key, category_locked, bank_moved; ref_id is TEXT), `spending_links` (second record of a spend already counted, with its row for undo), `spending_skips` (not counted: user / opening card balance), `spending_gaps`, `merchant_rules`. `bucketlist` gains goal_type, planned_date, priority, saved_amount, note, plan_from, plan_from_saved, bought_json. Settings: spending_backfilled, spending_cycle, spending_cycle_started_at.
`SELECT ... FROM spending` never double counts. Refund rows are positive with direction='refund': subtract them, or use totals()/daily().

## Contract functions
- `record(db, day=, amount=, category=, merchant=, source=, ref_kind=, ref_id=, ...)` returns the id of the row that counts it (maybe the matching charge), 0 if not spending. `remove(db, ref_kind, ref_id)`.
- `totals(db, start, end)`: inclusive, net. by_need keys: need, want, unsorted. `daily()`: [{day, total}] for every day.
- `goals.next_treat(db)` → {name, planned_date ('' if none is coming), cost, saved} or None. `goals.emergency_suggestion(db)`.
- InstaPay: only the part that is no debt counts (`result.spent`); the fee is its own row, `ref_kind` `sms_fee`, category Fees & Obligations.
- Loans: record payments with source='loan' and a stable ref; the bank SMS for the same amount within 3 days then joins it.

## Routes
/spending; GET/POST /api/spending; PUT/DELETE /api/spending/<id>; POST /<id>/skip, /<id>/same-as, /restore, /separate; GET /<id>/charges. GET/POST /api/goals; PUT/DELETE /api/goals/<id>; POST /<id>/set-aside, /buy, /unbuy. Old /api/bucketlist routes still work (the toggle records no spending).

## Rules decided
- Same money = same amount within 3 days on an account that fits, or a ticked bill whose name matches the charge within 25% and 10 days. The charge counts; the user can split or join by hand.
- Transfers out aren't spending when they match a card payment, own transfer (same reference, or same-day-ish account credit elsewhere), a "Gave" debt, or a ticked Savings item.
- Card Credits typed by hand count as refunds only if the text says refund/return/استرداد. The first balance typed on a card is "owed before", offered but not counted.
- Unexplained card balance differences count as spending without a merchant; a later SMS "already in the balance" comes off them.
- Deleting a budget item or a bought goal keeps its spending.

- **Which bill a charge pays** (`features/bill_match.py`, one judge for bank messages, the ledger and the reader; no database in it): the bill's full name at the shop ("Uber One" at UBER *ONE), or a part of it with the bill's price within 3 days of its day. A company that also sells everyday things (Uber, Careem, Talabat, Amazon, Google Play, Apple) is never enough by its name. Close but unsure = the app asks; "It isn't X" unticks the bill, gives the tick to the real payment if there is one, and is remembered per shop and bill (setting `not_these_bills`).

## Known limits
- A budget envelope (Food 900) ticked as a whole AND spent in several card charges is counted twice until joined with "Same as a card charge", which joins one charge only.
- Not in the ledger: installment months, donations, bank balance edits typed by hand, rows the desktop app writes after the backfill.
- Backfill can't recover part payments from past budget cycles (never stored), only the current cycle's.
- An untick in old history counts as a new-month reset if a reset was logged then, 3+ items were unticked together, or 20+ days passed; else as an undo.
- The backfill runs when a database is first opened (not later: a first call mid-SMS would read half-saved data).
