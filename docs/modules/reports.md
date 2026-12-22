# reports (branch `reports`)
**Files.** New: features/insights.py (facts, score, advice memory), features/reports.py (comparisons, advice, page, CSV), templates/reports.html, static/features/reports.{js,css}, tests/test_reports.py, docs/success-data.md. Edited: MODULE_NAMES (+ "insights", "reports", in that order, after loans and banks), one bullet in privacy.html (TERMS_VERSION not raised). app.py, db_manager.py and shared css/js are untouched.
**Routes.** /reports; GET /api/reports?kind=month|cycle&period=YYYY-MM, /api/export/reports (CSV, same query), /api/insights/export (JSON); POST /api/insights/recompute, /api/insights/coach/<id> {status: accepted|dismissed|shown}.
**Tables.** month_facts (closed periods, recomputable), month_plans (budget per period, NOT recomputable: never drop it), coach_actions. Fields: docs/success-data.md.
**Hooks.** before_request once a day per database: insights.tick() keeps today's budget in month_plans. Errors are logged, never shown.
**For other agents**
- alerts: insights reads the `alerts` table (created_at, key `limit:*`, top_level `exceeded`) as it stood in the alerts worktree on 22 Dec, unmerged. If those columns change, alerts_exceeded goes back to NULL: update Data._alerts.
- Another place that wants the score: `insights.refresh(db)["month"|"cycle"]`, oldest first, last one open; `f["score"]`, `f["json_score"]`.
**Decisions**
- Opens on paycheck cycles once two are closed, else months. An open period is compared with the same number of days of earlier ones.
- "Your average": 2 to 6 earlier closed periods with spending recorded from their first week.
- Income = recorded paychecks not undone. Saved = change of the savings balance; gold and the off-record backup fund are left out.
- Advice shows only on the current and last closed period. Its outcome is read from the first closed period that began after it was shown.
- Score weights (25/25/20/15/15) and the full marks at 20% saved and 3 months of needs are this app's choices.
**Gotchas**
- Bills never ticked count as not on time ("Not recorded"). Card statements aren't bills here: their due day isn't stored.
- No planned-vs-paid for periods before this version. A plan change made after the last visit of a period isn't kept.
- Budget item paid by a charge that the ledger didn't link shows as not paid (same limit as spending.md).
- Installment history comes from event_log by product name: two plans with one name mix.
- A new GET route list test needs the four GET routes above.
**Colours.** Theme tokens, so not every preset passes the palette validator (needs/wants/not sorted in Royal, wants/not sorted in Neon). Relief: values beside swatches, gaps, legends, tables.
**Untested.** Real phone and the Android download of CSV/JSON; the merged core branch (new categories); a copy of the real database; speed on the Core Duo. Print was checked as a Chrome PDF; the button is hidden in the Android app.
