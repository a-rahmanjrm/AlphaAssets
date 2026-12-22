# qamoney: attack on the money (branch `qamoney`)
**Tests.** tests/test_money.py: random actions with every page, the log, the ledger and each undo checked; the real threaded server; atomicity; calendar. More by hand: `MONEY_SEEDS=50 MONEY_STEPS=70 MONEY_FROM=500 python3 -m pytest tests/test_money.py -k anything -q`.
**Locks.** app.py `_money_change()` (used by `@atomic`). Order everywhere: write lock, SMS lock, billing lock, module locks taken in loans/banks, database. Never ask for an earlier one inside a later one. `@one_view`: a page's figures from one moment. Feature modules: `db.transaction()`, or `@all_or_nothing(db)` under `@json_errors`.
**db.transaction()** nests with savepoints: a failed inner part undoes only itself.
**Log.** `_auto_bill_cards()` logs what the date changed from the last logged figure ("New month", "Installment Auto-Billed", "Catching up"), so disc_log is one unbroken line. `log_disc=False` when the caller logs the whole change. On the first day after an upgrade "Catching up" shows the F-04/F-06 corrections.
**Bank SMS.** One transaction per message. If recording fails, it is stored waiting, not lost and not resent for ever.
**Ledger.** `spending_links.gave_json`: what a charge had before a second record gave it its category. A card's first known balance (also from an SMS or the pre-check) is "owed before", not spending; a gap up to EGP 50 or 10% of the charge is still a fee.
**Reports.** Budget ticks made on pay day before the paycheck count in the old cycle (`cycle_day`); months use the real day.
**Decided, not bugs.** Undoing a paycheck can put a card bill back on hold. Undoing the debit of a card payment undoes both.
