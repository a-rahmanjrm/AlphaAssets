# loans (branch `loans`)
**Files:** features/loan_math.py (pure Decimal maths), features/loans.py (schema, rules, routes), features/loan_texts.py (religious wording), templates/loans.html, static/features/loans.css, tests/test_loans.py (tests/conftest.py = unchanged copy of tests_draft/conftest.py).
**Hooks:** db_manager get_this_month_loans(), get_discretionary_balance (`monthly_loans`), get_disc_breakdown (`to_pay.loans`, `loans_total`); app.py _dashboard_overview, api_budget `disc.loans`, _next_month_plan (`loans`, `loans_total`), _paycheck_readiness, export_dashboard; small lines in dashboard, budget, next_month, life templates; `.seg-loan` in style.css. MODULE_NAMES has "loans".
**Tables:** `loans` (contract + where it stood when added), `loan_payments` (events: due, extra, settle, balance). Settings: loans_extra, loans_strategy, loans_riba_first.
**Routes:** /loans; GET/POST /api/loans; POST /api/loans/preview; GET/PUT/DELETE /api/loans/<id>; POST /api/loans/<id>/{pay,settle,balance,counting}; DELETE /api/loans/payments/<id>; GET/POST /api/loans/plan; GET /api/export/loans.
**On the page (2027-01-02):** the list, then one loan, the payoff plan and the page about interest each on a page of its own (`?loan=1`, `?payoff=1`, `?interest=1`; `detailPage()` in `static/app.js`).
**Decisions**
- Balances are never stored: replay() works them out from the events, so undo (newest first) is exact.
- Accruing debts (reducing, revolving) save interest when paid early. Fixed totals (flat, murabaha, interest-free) don't; for these `owed` includes the agreed interest or profit.
- card/overdraft: information only, since DISC already has them. Counting on = the month's interest only.
- Only the current budget month counts in DISC. A missed earlier month is flagged on the card, not added (same as installments).
- summary(): riba_total = paid here + still ahead; never-ending debts can't be summed (riba_never_ends).
- Spending: ref_kind 'loan', ref_id = payment id, category "Fees & Obligations" (from categories.py), interest/profit + fees only, never principal.
- Ayat are reference + short meaning + link, no Arabic verse text: missing font marks dropped letters in Chrome here. Needs a bundled Quran font and a check against quran.com first.
**Integrator**
- Bump `style.css?v=` in base.html (left alone to avoid conflicts).
- conftest assert_disc_adds_up doesn't know `loans_total`; add it if a shared test ever has a loan.
**Untested:** real phone, the merged app (features.spending was tried unmerged, in a copy), light themes, a real bank contract.
