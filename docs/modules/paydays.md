# paydays: how the person is paid
**What it is.** /paydays asks how often the person is paid, once or several times a month. From the answer follows what "this month" is: Spending, the monthly limits and the pace run from one paycheck to the next. It also decides which paycheck opens a budget month and which ones only add their donation and Life shares.

**Files.** New: features/paydays.py, templates/paydays.html, static/features/paydays.css, tests/test_paydays.py. Edited: app.py (readiness, payroll, split, apply, undo, life, the start on a chosen day), db_manager.py (`source_id`, `is_side`), features/alerts.py, insights.py, spending.py, setup.py, static/features/moods.js, templates dashboard, `_paycheck_split`, life, spending.

**Tables.** `pay_sources` (id, name, day, is_main, shares, is_gone), `pay_cycles` (period, how run|day, started_on, run_id): when each budget month really started. New columns on `paycheck_runs`: `source_id`, `is_side`. The migration fills `pay_cycles` from the paychecks applied before. Settings: `pay_times` ('' = never answered), `pay_since`, `pay_ask`; the day itself is the old `pay_day`.

**The three ways**

| | Once a month | Several, one is the main one | Several, none is |
|---|---|---|---|
| The month starts | when the paycheck is added | when the main one is added | on the day the person chose |
| Budget list unticked | then | then | then, at the first visit |
| Donation month | opened by the paycheck | opened by the main one, the others add to it | opened on that day at 0, each paycheck adds to it |

**Rules**
- Until the person answers, everything stays the calendar month. Nobody's figures change by updating.
- `month_of(db, day, today)` is the only place that knows where a month starts. What was recorded counts. A pay day fills in where nothing was recorded: before the first paycheck, or where one was forgotten. A recorded start within 15 days of a pay day is that pay day's.
- A late paycheck is waited for, up to 45 days after the last start: spending goes on in the same month and the page says so (`due`). After that the pay days count.
- With a chosen day only that day counts, whatever was recorded. Otherwise someone who chooses the 10th two weeks after a paycheck would get a month of 44 days.
- A second paycheck within 20 days of the one that opened the month joins that month, unless it comes at most 7 days before the pay day (`_paycheck_cycle_period` in app.py). Before this, a bonus in the middle of December opened January.
- A chosen day starts nothing backwards: `pay_since` holds the day of the answer.
- A paycheck without shares moves no money to donation or Life. Its split says `shares: false`.
- An app that doesn't send `source` still works: `guess()` takes the paycheck that came to this account before, then the one with the nearest day.
- With a donation percentage of 0, a target that was set by hand goes on when the month starts by itself.

**Where to change it.** The menu ("Paychecks", with `brief(db)` under it), the plan settings, and "Edit or add" on "Add paycheck". `?from=` says where Save goes back to: `life`, `spending`, `dashboard`, `paycheck`; without it the page stays. With `paycheck`, the dashboard kept what was typed in `sessionStorage` and opens the sheet again (`resumeAfterPaydays` in dashboard.html). Changing the list never touches paychecks already recorded.

**API.** docs/native/api-contract.md, sections 6 and 14. `GET /api/spending?month=` stays the calendar month, for older apps, links from alerts and reports, and the category lists of a report. `?at=` is the person's month.

**For other agents.** Ask `paydays.month_of`, `months_before` or alerts' `span("month")`; don't work out a month from the 1st. Reports still have both kinds, month and cycle.
