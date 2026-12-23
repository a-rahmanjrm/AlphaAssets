# alerts (branch `alerts`)
**What it is.** /alerts (Now, Can I buy?, Limits, History), unread badge in the nav, top alert on the dashboard, alerts sent back to the phone with a bank SMS.

**Files.** New: features/alerts.py, templates/alerts.html, `_alerts_badge.html` (included in base.html before `scripts`), `_alerts_strip.html` (included in dashboard.html after `#cardWarning`), static/features/alerts.css, alerts_badge.js, tests/test_alerts.py. Edited: features/loans.py (`attention(db)`, `_missed`), features/__init__.py, privacy.html (one phrase), tests/test_auth.py (one line: finance.db may not exist yet), Android SmsLink.kt, MainActivity.kt, strings.xml.

**Hook.** One after_request: every successful unsafe /api call, plus the first request of the day. teardown_appcontext covers work outside a request (the SMS reader's thread, which sets g.workspace). Paths under /api/account/, /api/users, /api/invites, /api/workspaces are skipped, so a just-deleted database isn't opened again. Failures are logged; a check that fails leaves its open alerts alone. `WFA_STRICT_ALERTS=1` lets errors through (tests).

**Tables.** alert_limits (kind, target, period, amount, warn_at, is_on), alerts (UNIQUE key + period; level, top_level, read/notified/snoozed/resolved), purchase_waits. Settings: alerts_prefs, alerts_suggestions_dismissed.

**Routes.** GET /alerts, /api/alerts, /api/alerts/unread; POST /api/alerts/<id>/{read,snooze}, read-all, limits, prefs, suggestions/dismiss, can-buy, waits, waits/<id>; PUT/DELETE limits/<id>. Unsafe /api answers carry `X-Alerts-Unread`. tests_draft/test_pages.py lists every GET route: add the three.

**For other agents.** `unread_count(db)`, `open_alerts(db)`, `evaluate(db)`, `can_buy(Snap(db), amount, category)`, `guard(Snap(db))`.

**Decisions**
- Early warning for "below" limits is limit / percent (1,000 at 80% warns under 1,250). The page shows the figure.
- An alert becomes unread again only when it gets worse than it has been, or returns after 24 h solved. Balance alerts repeat monthly while still true; a snooze carries over.
- Week starts Saturday. A pay cycle runs from the last budget reset or paycheck to the day before the next pay day.
- Single purchase: ticked budget items, loan costs and bought goals don't count.
- Card bill: only the closed statement's unpaid part. The bank's last payment day isn't stored. With the card's days without interest it is estimated; otherwise the alert is tied to the pay day and says to check the bank app.
- Missed installment month: only when an earlier month was recorded, else nothing proves it.
- Pace needs 2 whole months and is only a note. Spending isn't counted as wants until sorted.
- "Can I buy" warns when the answer counts on money people owe. It records nothing; nor does "I bought it".
- Ayah 25:67: meaning and link only, with a switch.

**Phone.** Ingest body `alerts`: true = list in the answer (new app), false = none (silent catch-up), missing = first alert added to `summary` (older app, iPhone Shortcut). With the LLM reader, alerts from a message it reads later reach the phone with the next SMS; the app's badge polls every 2 minutes while open.

**Not done / untested**
- Kotlin compiles (2026-12-24), but no APK was made from it yet. No web push (needs a dependency and HTTPS). Nothing reaches a phone when no SMS arrives and the app is closed, so bill reminders need the app opened.
- Trial merge with llm: one conflict (MODULE_NAMES, keep both), then all 416 tests passed. Not tried with core. The background hook was tested with a stand-in for the reader's thread, not a real model.
- /api/alerts/unread needs the sign-in cookie; the SMS token deliberately can't read alerts.
