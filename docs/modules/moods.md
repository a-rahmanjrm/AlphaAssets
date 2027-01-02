# moods: the figures behind the first page
Until 2027-01-02 the first page had five views to choose from ("moods"). The user dropped them for the plain wallet; the figures stayed.
**Files:** features/moods.py (`figures(db, disc, breakdown)` = `moods` in /api/dashboard, `safe_until_pay_day()` for alerts), tests/test_moods.py. Used by the wallet (`attention`, `bills`), /api/mobile/summary and "Can I buy this?". The table `dashboard_moods` in auth.db is no longer read.

## Rules
- Figures are built once in `figures(db, disc, breakdown)`. The pages only word and show them. If it fails, `moods` is null (logged) and the rest of the page opens; tests set `STRICT`.
- X ("You can enjoy") = Free to spend − money owed to you − card credit − dated treat's share − other dated goals' share − card bill waiting for pay day − loan payments left out of DISC − earlier unpaid months − bank fees expected by then and not budgeted − what next month's plan needs beyond its paycheck − max(bank minimums and own bank/cash limits, own Free to spend limit). Then / days until the next pay day, today included, lowered by the own limit on wants, less wants already bought today, rounded down to a pound. Never below 0 or above Free to spend.
- A goal's share follows an even pace from `plan_from` to its date. If you are ahead, nothing is taken. A date already past takes all that is missing.
- The next pay day follows the budget cycle, so an early paycheck counts to the pay day after.
- "Not covered by what you have now" walks the bills in order against bank + cash only.
- Debt list: "riba" only where the Loans page says so. A card or overdraft tracked as a loan is listed once.

## Limits
- X depends on what is recorded. A paycheck whose split is still pending, undated goals and per-category limits are not in it. Cash bought with but not recounted makes Free to spend too high, as everywhere in the app.
- If next month isn't planned, X can't know that next month is short.
- Not tried: real phone, screen reader, Manrope font, RTL, the real database.
