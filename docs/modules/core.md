# core: finance core, categories, first steps, UX fixes
Branch `core`

## New files
- `categories.py`: 17 categories {key,name,icon,need,presets}; `names()`, `need_of(name, db=None)` (pass db for the user's own), `all_for(db)`, `is_reserved()`, `AUTO_PAID_PRESETS`. Unknown name = "need" (never accuse); "Other" = want.
- `features/setup.py`: first steps card. `templates/_category_picker.html`: shared picker (`catField.get/set`, `pickCategory`, `catOf`, `catIcon`, `NEED_LABELS`; call `loadCategories()` first).
- `tests/`: tests_draft moved in + `test_core.py`. conftest: `Api.__init__` is the only login; `admin` fixture sets donation 15% because new databases now give 0.

## Shared helpers for other modules
- `ctx.helpers`: `body, amount_in, whole_in, text_in, day_in, not_found, InputError (-> 400), csv_cell`. `ctx.db.transaction()`: all or nothing, nestable, holds the DB lock: no network/LLM inside.
- app.py `@atomic`: billing lock then DB transaction. Never take `_sms_lock` inside it (take it first).
- app.js: `rowMenu(name,id,actions)` + `[data-act]`/`data-row`, `recordRow({...})` (escapes), `localToday()`, `shortDay`, `monthLabel`, `pctOf`.
- themes: `NAV_GROUPS`/`group_nav()` for the More sheet (unknown keys go to Plan), `fill_nav_pins()`, `nav_sides(pins, recent)` = the bar left and right of +.
- CSS: `.bg-group .cat-chip .cat-field .choice-row .chip-row .link-btn .row-card .row-pad .top-figures .section-head`, `[hidden]` now always hides.
- dashboard sections have `data-block` (free = the wallet, setup, cycle, installments, goals, people, links) for moods.

## Routes
New: GET/POST /api/categories, DELETE /api/categories/<id>; GET /api/setup, POST /api/setup/hide; POST /api/marriage/plan {enabled}; GET /api/export/drafts, POST /api/export/drafts/hide. `/drafts` redirects to /dashboard; `/api/drafts*` removed.
Changed: /api/debt-transaction accepts `name` instead of `uid`; /api/persons makes the uid; budget add/edit take `is_subscription`; budget pay returns `completed`; dashboard cards have `unused`, plus `paycheck_account_id`; `overview.marriage` is null when off; `overview.drafts` gone. API 404/400/415 are JSON now.

## Schema (additive, idempotent)
`budget_items.is_subscription` (backfilled), `budget_categories`, `paycheck_runs.applied_seq`. Settings: `marriage_plan`, `setup_state`, `donation_start_id`, `budget_auto_reset_since`, `drafts_offer_hidden`; new DBs get `paycheck_donation_percent`=0.

## DISC CAN CHANGE ON UPGRADE (bug fixes on live data; tell the owner)
- F-04: money paid above one budget item no longer cancels another unpaid one -> DISC lower.
- F-06: a plan paid from the bank with months left still counts after its end date -> DISC lower. (Several missed months still count as one; owner decides.)
These shifts have no DISC log row, since nothing was done by the user. Compare DISC before and after on a copy first.

## Decisions
- Part payment that completes an item ticks it. Unticking a fully paid one clears the part payment.
- Auto-reset catches up later in the same month only; day 31 = last day. Existing settings start from the upgrade day, nothing retroactive.
- Overdrafts and over-limit cards may be negative; everything else refuses negatives. Card plan months 1-120, wedding within 20 years.
- Marriage: on only where the list, prices, months or settings were changed. Switch: link in More / bottom of the page.
- CSV: text starting with = + - @ gets an apostrophe; files start with a BOM (Arabic in Excel).
- Subscription = flag OR category "Subscriptions" (the desktop app doesn't write the flag).

## Edits outside my area (merge conflicts likely)
app.py: ACCOUNTS (_parse_account_fields, add, update: unsent card fields stay), BANK SMS (subscription match, @atomic on _apply_sms/_undo_sms, paste text check), workspace name check, error handler. bank_sms.py digits {3,6}. life.html and _paycheck_split.html wording.

## Not done / untested
- F-05 is llm's. README and KIBI still mention Drafts, QUICKSTART and DISC.
- life.html assets table still scrolls sideways; strict CSP needs inline scripts moved; no RTL pass; desktop layout unchanged.
- Not tested on the real database, a real phone, Manrope font, or with the desktop app on the same file.
