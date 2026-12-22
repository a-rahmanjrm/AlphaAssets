# moods: five dashboard views (branch `moods`, go-live with alerts + reports merged in)
**New:** features/moods.py, templates/_mood_blocks.html, _mood_picker.html (`picker_style` "bar" | "list"), static/features/moods.js, moods.css, tests/test_moods.py.
**Edited:** app.py (import; `breakdown` variable and `"moods"` in /api/dashboard; two helpers in ctx), dashboard.html (head_extra, one include, one script, `moods.render(d)`, `moods.question()`), account.html (section "Dashboard view"), privacy.html (a few words), MODULE_NAMES ("moods" last).
**Table (auth.db):** `dashboard_moods(user_id, mood, layout_json)`. Everyone in `users` when it is made gets 'full'. No row = new person: Bills first, and the question in the first steps card. A fresh install's seeded admin counts as existing.
**Routes:** GET/POST /api/account/moods {mood}; PUT /api/account/moods/<mood>/layout {order, hidden}; DELETE = reset. In `order`, "fold" is the line under which blocks are folded.

## Rules
- Figures are built once in `figures(db, disc, breakdown)`, whatever the mood. moods.js only orders, words and shows them. If it fails, `moods` is null (logged) and the rest of the dashboard opens; tests set `STRICT`.
- New dashboard block: give it `data-block="key"` and add the key to `BLOCKS` and the presets. A block without that still shows, just above "Everything else".
- Always on top, never hideable: first steps, shortfall, late payments, earlier months without a payment, bank minimum, the alert strip, card warnings. In Full map they come after the first block. The strip steps aside when a note already says the same (`told`).
- moods.js moves the nodes (no CSS order), so keyboard order = what is seen. Load it before the dashboard's own script.
- X ("You can enjoy") = Free to spend − money owed to you − card credit − dated treat's share − other dated goals' share − card bill waiting for pay day − loan payments left out of DISC − earlier unpaid months − bank fees expected by then and not budgeted − what next month's plan needs beyond its paycheck − max(bank minimums and own bank/cash limits, own Free to spend limit). Then / days until the next pay day, today included, lowered by the own limit on wants, less wants already bought today, rounded down to a pound. Never below 0 or above Free to spend.
- A goal's share follows an even pace from `plan_from` to its date. If you are ahead, nothing is taken. A date already past takes all that is missing.
- The next pay day follows the budget cycle, so an early paycheck counts to the pay day after.
- "Not covered by what you have now" walks the bills in order against bank + cash only.
- Debt list: "riba" only where the Loans page says so. A card or overdraft tracked as a loan is listed once.

## Why these views (from general knowledge, papers not re-checked; for us, not for the UI)
- Labelled money (mental accounting, Thaler): well documented that labels change spending; that it always helps is not. Used for "promised", "set aside".
- When/where plans (implementation intentions, Gollwitzer): good support across many behaviours, modest and mixed for money. Used for "finish this one next" with its day.
- Finishing small things first: some field evidence with debts (people keep going), but it can cost more interest. So dates come first, then needs, then size; for debts the Loans plan decides.
- A planned treat: looking forward to it is pleasant, and strict bans can backfire, but evidence that it improves savings is thin. A sensible design guess.
- One number (Calm): less to read is less to avoid. Avoiding bad financial news ("ostrich effect") is documented; that this screen cures it is our guess.
- Nothing in the UI claims to be proven. The real test is the reports' success data, per mood, once there are months of it.

## Limits
- X depends on what is recorded. A paycheck whose split is still pending, undated goals and per-category limits are not in it. Cash bought with but not recounted makes Free to spend too high, as everywhere in the app.
- If next month isn't planned, X can't know that next month is short.
- Not tried: real phone, screen reader, Manrope font, RTL, the real database.
