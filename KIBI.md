# KIBI: AlphaAssets WFA
> Know It, Build It. Read this first; open only what the Code Map points to.

**Last updated:** 2027-01-02   **Last synced commit:** the 2027-01-02 "Icons for 138 banks" commit on `main`   **Branch:** main

## 1. Purpose
WFA ("Web Finance App") is a personal-finance web app for its owner and the people he approves (open sign-up, approval, 3 databases each). Every total is in one main currency per database (EGP unless the person changes it); a bank account can be in another. It shares its main database with the older AlphaAssets desktop app (`../main.py`). Phones reach it through an Android WebView wrapper or as a PWA, over the home network or Tailscale until `deploy/go-public.sh` gives it a public address. A fully native Android app is being built in `native/android/` (steps 1 to 4 of 5 done, 2026-12-25). It reads bank SMS too, and replaces the wrapper once it has proved itself with real messages.

Core flows:
- **DISC (discretionary balance)**: one number for what is free to spend: banks + cash + owed to me − card statements − I owe − unpaid budget, installments and donations. Every change is logged.
- **Credit cards**: the app stores each card's available credit and statement day. Card installments are billed automatically on the statement day. The next bill's installment months are held until pay day or a recorded paycheck.
- **Bank SMS (CIB)**: alerts arrive from the SMS receiver of an Android app (the old one or the native one, one at a time) or an iPhone Shortcut (token, no session), or are pasted. `bank_sms.py` reads every CIB format seen so far (card charge/refund/payment, account debit/credit, debit card purchase/refund, InstaPay out/in) and sorts the rest into ads, notices (no money) and unknown. Almost everything applies on its own, except InstaPay transfers: the user always says whether one is about a debt. While any message waits, no balance is shown. Each SMS records only what it states (a card payment the card side, its account debit the bank side). Anything older than the account's last balance check is recorded as already counted. Bank balances follow the bank's figure, and cards follow CIB's available limit, which catches fees with no SMS. **Card holders:** a number set to someone in Debts (a supplementary card) puts every charge on their debts, and refunds come off. InstaPay's fee (0.1%, EGP 0.50 to 20, sender only) is worked out and taken off. Unknown numbers link themselves when only one account fits CIB's figures. Only InstaPay transfers, account credits (maybe the paycheck), foreign currency, unknown numbers, undated pastes and undone messages wait. Subscription charges mark their budget item paid.
- **Paycheck → budget cycle → Life waterfall**: the user types the paycheck and the real balance after it. The first paycheck of a cycle runs a DISC pre-check, unchecks the budget and opens a donation month. The split runs donation % → Life % (backup up to 3×, then 6× the paycheck, then savings) → expenses. Paychecks can be undone.
- **Life plan is opt-in per user** (Account page switch, `users.life_plan`, off by default). Off: the split is donation → expenses, the backup fund is hidden, and the Life page shows as "Savings" (savings, paychecks, assets, paycheck settings).
- Budget checklist, next-month plan, debts by person, installments, donations, goals (URL still `/bucket-list`), marriage planner (opt-in), logs, CSV exports.
- **Added 2026-12-22, one module each (read `docs/modules/<name>.md` before touching one):** spending ledger and goals, loans with a payoff plan and riba education, bank picker with sourced fees, local LLM bank message reader, alerts with the israf guard and "Can I buy this?", reports with success data.
- Users see DISC as **"Free to spend"** in green ("Short by" in red when it is below zero, no color at zero); code keeps `disc`. Web: `freeTone()` in `app.js`; native app: `shades.left()`.
- **Added 2026-12-25 (read `docs/modules/money.md`):** main currency and accounts in others, savings accounts, cash received in banknotes, budget prices in another currency, certificates, My banks, the full report, riba wording as each person's choice, sender names for any bank, Budget as cards, collapsed or a list. Arabic and Spanish on the web and in the native app (`docs/modules/languages.md`).
- Several workspaces (separate SQLite files) per user, with sharing, colors of their own (the same on the website and in the app) and up to two buttons of their own in the bar.

**Current priorities** (from the user): paycheck and budget cycle correctness; card and installment accuracy; code cleanup (leftover files, splitting the large files, `.gitignore`).

## 2. Tech Stack
| Layer | Tech | Version | Notes |
|---|---|---|---|
| Frontend | Jinja templates + vanilla JS, one CSS file | n/a | Each page template carries its own `<script>`; shared helpers are in `static/app.js` |
| Backend | Flask | 3.1.x (`flask>=3.0`) | Runs locally on Python 3.14 (README says 3.10+). One process, threaded dev server, port 5050 |
| Database | SQLite; SQLCipher (`sqlcipher3` 0.7.0, pinned in `deploy/sqlcipher.txt`) when the machine has a key | n/a | Always open through `vault.connect()` and take errors/Row from `vault.sqlite3`, never `import sqlite3`. One shared connection per DB file, guarded by a lock; schema is created and migrated in code |
| Auth | Werkzeug password hashes + server-side sessions table | n/a | `auth.db`; cookie holds a session id; roles owner/admin/user |
| LLM (optional) | llama.cpp server on 127.0.0.1:8081, Qwen3-0.6B Q4_0 | n/a | Installed by `deploy/llm/install-llm.sh`; the app works without it |
| Android, old | Kotlin WebView shell (`android/`) | AGP 8.7.3, Kotlin 2.0.21, minSdk 24, target 35 | No data stored on the phone |
| Android, native | Kotlin, Jetpack Compose, OkHttp, WorkManager (`native/android/`) | AGP 9.5.3, Kotlin 2.5.0, Gradle 9.7.1, minSdk 26, target 36, compile 37.1 | Keeps an encrypted copy of the signed-in person's data on the phone. Asks for the SMS permission only when bank messages are turned on |
| Fonts | Manrope, served from `static/fonts/` (OFL) | n/a | No request goes to another site |
| Hosting / CI | Home server base-alpha (`/opt/AlphaAssets`, systemd `alphaassets`); the PC is for development | n/a | No CI. Tests: `python3 -m pytest tests -q`. Deploy: `git push`, then `ssh root@100.126.12.39 deploy-alphaassets`; for anything that migrates data use `deploy/go-live.sh` (backup, rehearsal on a copy, deploy, rollback). Code is on GitHub: public repo `a-rahmanjrm/AlphaAssets` (`origin`), MIT licence |

## 3. Architecture
```
Browser / PWA / Android WebView ──HTTP──► Flask app.py (:5050, binds 0.0.0.0)
Native Android app ──HTTP + token───────►   │ before_request: session or token → user → active workspace
                                            │                  → _auto_bill_cards() (once a day per workspace)
                                            ├─ auth_store.AuthStore ──► ../auth.db (users, workspaces, members, themes)
                                            └─ db (LocalProxy) → DatabaseManager(workspace.db_file)
                                                   ├─► ../finance.db       (Main workspace, shared with ../main.py)
                                                   └─► ../workspaces/*.db  (other workspaces)
```
- Pages are thin: a route renders a template, and the template's JS fetches `/api/...` JSON through `api()` or `call()` in `static/app.js`.
- Every finance endpoint acts on `g.workspace` (the user's active database). Without a session the API returns `401`. With no workspace it returns `409`, which redirects to `/account`.
- `DatabaseManager` instances are cached per DB file in `_db_managers`. A new file is created and migrated the first time it is opened.
- **Data directory** = the parent of `WFA/` (`DATA_DIR` in `app.py`). `auth.db` stores **absolute** paths to workspace files. At startup `_relocate_workspace_files()` rewrites any path whose folder doesn't exist on this machine (data copied from Windows to the Linux server) to the same file name in `DATA_DIR`/`workspaces/`.
- Config: env var `WFA_SECRET_KEY` (otherwise `../.wfa_secret_key` is created). `WFA_ADMIN_USER` / `WFA_ADMIN_PASSWORD` are read only on a brand-new install (empty `users` table) to create the first admin; without a password a random one is printed to the console. There are no other env vars. Port and host are hard-coded in `app.py` (`app.run(host="0.0.0.0", port=5050, debug=False)`).
- Settings live as key/value rows in `app_settings`, one set per workspace. Keys include `pay_day`, `cash_denominations`, `cash_verified_at`, `debts_verified_at`, `monthly_donation_target`, `donation_*`, `last_paycheck_amount`, `budget_cycle_period`, `budget_last_paycheck_date`, `budget_auto_reset_day`, `cc_limit` (primary card, used by the desktop app), `cc_autobill_ran_on`, `cc_hold_state`, `sms_people` (bank SMS sender name → person uid), `marriage_*`, `next_month_expected_income`, and the Life plan keys in `LIFE_DEFAULTS`. The Life plan on/off switch is **not** a workspace setting: it is per user in `auth.db` (`users.life_plan`).

## 4. Code Map (where to look)
`app.py` and `db_manager.py` are large (about 5.7k and 3.0k lines). Jump to the section banner or function name; don't read them whole.

| If the task involves… | Open these | Notes |
|---|---|---|
| **Feature modules** | `features/<name>.py` (`migrate(conn)`, `register(app, ctx)`, `NAV`), `features/__init__.py` (`MODULE_NAMES`, order matters), `templates/<name>.html`, `static/features/<name>.css`, `tests/test_<name>.py`, `docs/modules/<name>.md` | New areas go here, never into `app.py`. Modules never import `app.py` |
| Sign-up, approval, roles, sessions, reset, legal pages, export, delete account | `features/accounts_auth.py`, `auth_store.py`; `docs/modules/auth.md` | `TERMS_VERSION` bump asks everyone again |
| Spending ledger, goals | `features/spending.py`, `features/goals.py`; `docs/modules/spending.md` | Hooks use a savepoint inside `db.transaction()`; never commit there |
| **Which bill or subscription a charge pays** | `features/bill_match.py` (pure logic: `fit`, `rank`, `refuse`); used by `app.py` `_sms_match_subscription`, `_sms_find_subscription`, `_sms_not_this_bill` and `features/spending.py` `_bill_fits`, `not_this_bill` | One judge for all; the company's name alone never ticks a bill. Cases: `tests/test_bank_sms.py` "which bill a charge pays" |
| Loans, compounding, payoff, riba wording | `features/loans.py`, `loan_math.py`, `loan_texts.py`; `docs/fiqh.md` | Religious text only from `docs/fiqh.md` |
| **Currencies, savings accounts, cash received, certificates, My banks, full report, riba wording** | `money_words.py` (`CUR`), `features/currency.py`, `certificates.py`, `bank_overview.py`, `full_report.py`; `docs/modules/money.md` | Never write "EGP" for the person's own money: `CUR` everywhere |
| **Arabic and Spanish** | `features/languages.py` (answers to the phone, language of a page), `static/i18n.js` (the pages), `static/i18n/{ar,es}.js` (dictionaries), native: `res/values-{ar,es}/strings.xml`, `Speech.kt`, `Tongue.kt`; `docs/modules/languages.md`; `tests/test_languages.py`, `test_native_languages.py` | Write English in the code. **Every new sentence needs a line in both dictionaries**, else it stays English. Religious and legal texts never without a review |
| Banks, fees, minimum balance, SMS senders | `features/banks.py`, `data/banks_eg.json` | Every figure has a source and date; no source = blank |
| **The banks' icons, which bank something is with** | `static/shared/banks.json` (138 banks and Vodafone Cash in the order they are shown: code, country, names), `features/bank_marks.py` (`find`, `of_account`, `of_entry`: the `mark` in every answer), `static/features/bank_icons.{js,css}` (`BankIcons.tile`, `.pick`, `.button`), app `BankMarks.kt` in `core`, `screens/BankIcons.kt`, `design/Drawn.kt`; pictures `static/shared/banks/*.webp` (never committed); column `bank_icon`; tests `test_bank_marks.py`, `BankMarksTest.kt`, shared cases `tests/bank_names.json` | The matching is written three times (Python, JS, Kotlin): change all, `bank_names.json` compares them. A name that starts with "=" counts only when nothing else is written. One name in two countries: the currency decides, else Egypt. **After adding a bank run `data/fetch_app_icons.py` on this PC and as `dietpi` on the server**; without a picture its letters are shown |
| LLM reader | `llm_reader.py`, `features/sms_reader.py`, `deploy/llm/`; `docs/modules/llm.md` | Model output is only fields, checked against the SMS text |
| Next month's plan around debts, usual spending | `features/debt_plan.py`, `app.py` `_next_month_plan()`, `templates/next_month.html`; table `debt_plans`, setting `next_month_debts`; tests `test_debt_plan.py` | Changes the plan only, never "Free to spend"; the forecast is counted, no AI |
| Credit cards in next month's plan | `features/card_plan.py`, `app.py` `_next_month_plan()` (`cards`), `templates/next_month.html` (`#cardSection`), app `CardPlan.kt` and `Ahead.kt`; table `card_plans`; tests `test_card_plan.py` | In full, the minimum, or installments with flat interest and a fee. Figures from Accounts or the bank's published ones, else asked for. A choice holds for one month |
| Faces of people, brand icons of bills | `features/looks.py` (what may be kept), `static/features/looks.js` + `looks.css` (`Looks.face`, `.mark`, `.editFace`, `.pickIcon`), `static/shared/faces.json` (drawn by hand), `static/shared/brands.json` (made by `data/build_brands.py`), `static/shared/apps/*.webp` (fetched by `data/fetch_app_icons.py`, never committed); app `Looks.kt` in `core` and `screens`, `design/Drawn.kt`; columns `persons.face`, `budget_items.icon`; tests `test_looks.py`, `LooksTest.kt` | The app packs `static/shared/` as its assets, so both draw the same. A bill's brand is found by its name unless one was chosen; the matching is written twice, in `looks.js` and `Looks.kt`; a name that starts with "=" counts only when nothing else is written ("=we", "=rabbit"). Brands that Simple Icons lacks carry their app's store icon (`store`); **after adding one, run `data/fetch_app_icons.py` on this PC (the APK packs the pictures) and as `dietpi` on the server**; without the picture the bill shows its category's icon. Shapes: Simple Icons (CC0), the marks belong to their owners |
| Gold and silver prices, what one's own is worth | `features/metals.py`, `templates/metals.html`; `assets.purity`; prices in `../metal_prices.json`; tests `test_metals.py` | World price from gold-api.com in the main currency; a typed value changes only when the person taps |
| Exchange rates, foreign charges | `features/fx.py`; `app.py` `_sms_fx*`; rates in `../fx_rates.json` | `python3 -m features.fx` tries the sources; `WFA_FX=0` turns fetching off |
| **How the person is paid, where "this month" starts** | `features/paydays.py` (`month_of`, `as_json`, `is_side`, `brief`: the two lines in the menu), `templates/paydays.html`; `docs/modules/paydays.md` | The only place that knows where a month starts. Until the person answers, months are the calendar's |
| Alerts, limits, "Can I buy this?" | `features/alerts.py` | One central hook |
| Reports, score, success data | `features/reports.py`, `features/insights.py`; `docs/success-data.md` | `month_plans` can't be recomputed: never drop it |
| What to pay next, what needs a look, "You can enjoy" | `features/moods.py` (figures only since 2027-01-02; the five dashboard styles are gone) | Also in `/api/mobile/summary` and alerts |
| Categories | `categories.py`, `templates/_category_picker.html` | Unknown name counts as a need |
| Backup, go-live, rehearsal | `backup.py`, `deploy/go-live.sh`, `deploy/rehearse.py` | |
| Encryption, key, locking the server down | `vault.py`, `deploy/secure.sh`, `deploy/sqlcipher.txt`, `tests/test_vault.py` | Suite also runs encrypted: `WFA_KEY_FILE=<key> pytest tests` |
| Two-step sign-in | `two_step.py` (codes, QR), `auth_store.two_step_*`, `features/accounts_auth.py` (`login_code`, `two_step_gate`), `templates/two_step.html`, `tests/test_two_step.py` | Must be on for admins when public, for everyone if the owner says so. Lost phone and codes: `python3 two_step.py off NAME` on the server |
| Public address (internet) | `deploy/go-public.sh <host>` / `--undo` (on the server), `accounts_auth.configure/serve/check_request`, `templates/privacy.html` | Cloudflare Tunnel; systemd drop-in `alphaassets.service.d/public.conf` sets WFA_HTTPS, WFA_HOST=127.0.0.1, WFA_CARRIER, WFA_CONTACT; app is locked down before the tunnel opens |
| Updating the server (all services) | `deploy/update-services.sh` (`update-services [check\|update\|report]` on the server), `deploy/install-updates.sh` (sets it up with a nightly systemd timer, 04:30) | Finds git folders under `/opt`, `/srv`, `/var/www`, `/home`, `/root`; AlphaAssets always goes through `go-live.sh`; reports in `/var/lib/update-services` (DietPi empties `/var/log`) |
| Putting another service on GitHub | `deploy/connect-github.sh <folder or file> owner/repo` (on the server, as root) | For services copied there by hand (`engagement`, `serverdash`). Own deploy key per private repo, lists the files and asks before uploading |
| Startup, paths, per-workspace DB, auth hook | `app.py` top: "Paths", "Flask setup", `_relocate_workspace_files()`, "auth hooks", `load_user_and_workspace()`, `handle_unexpected_error()` (any unhandled error: logged with traceback; `/api/` gets JSON `{"error": "Server error: ..."}`) | `PUBLIC_ENDPOINTS`, `NO_WORKSPACE_PATHS` |
| Login, users, workspaces, sharing, password | `auth_store.py` (first admin: `seed_admin()`); `app.py` end of file: `login()`, `/api/account/*`, `/api/users*`, `/api/workspaces*`, `_require_admin/_require_owner`; `templates/login.html`, `templates/account.html` | Deleted workspaces move to `workspaces/_deleted/`; Main can't be deleted |
| **DISC formula** | `db_manager.get_discretionary_balance()` (the only formula), `get_disc_breakdown()` (must add up to it); `app.py` `api_dashboard()`, `_dashboard_overview()` | Log changes with `log_disc_event(name, old, new, note)` |
| Dashboard (money map, balance edits, add paycheck sheet) | `templates/dashboard.html`, `templates/_paycheck_split.html`; `app.py` "JSON API – DASHBOARD" | |
| Bank balances, cash | `app.py` `_set_bank_balance()`, `api_update_payroll()` (balance mode), `api_update_cash()`; `db_manager` "ACCOUNTS": `set_account_balance()`, `mark_account_verified()` | Cash = denomination counts stored as JSON in the `cash_denominations` setting |
| **Paycheck flow** | `app.py` `api_update_payroll()` (paycheck mode); "PAYCHECK → LIFE PLAN" section: `_paycheck_split()`, `_paycheck_readiness()`, `_apply_precheck()`, `api_paycheck_apply/skip/undo()`; "BUDGET" section: `_paycheck_cycle_period()`, `_cycle_paychecks()`, `_start_budget_cycle()`; `db_manager` `*paycheck_run*` methods | Constants: `PAYCHECK_NEXT_MONTH_DAY`, `PAYCHECK_RESTORE_KEYS`, `LIFE_DEFAULTS` |
| Bills: budget checklist and cycle | `app.py` "JSON API – BUDGET"; `db_manager` "BUDGET ITEMS"; `templates/budget.html` (`byBar`: by date, by category, left to pay); in the app `BillsScreen.kt` with its parts in `Budget.kt` | One page, called Bills everywhere; only code, addresses and tables still say budget. Partial payments use `paid_amount`; auto-reset by day |
| Next month plan | `app.py` "JSON API – NEXT MONTH PLAN" (`_next_month_plan()`); `db_manager` "NEXT MONTH PLAN"; `templates/next_month.html` | Kept apart from `budget_items` so it never moves DISC |
| **Credit cards** | `db_manager` module-level `cc_*` helpers, `get_card_state()`, `_next_bill_hold()`, "TRANSACTIONS"; `app.py` "JSON API – CREDIT CARD", `_set_card_available()`, `_reverse_card_txn()`; `templates/credit_card.html` | Stored balance = **available** credit; `card_id NULL` = primary card |
| Card auto-billing and holds | `app.py` `_auto_bill_cards()`, `_sync_card_hold_log()`, `_rerun_auto_billing()`; `db_manager` `bill_due_cc_installments()`, `undo_early_cc_bills()` | Bump `AUTOBILL_VERSION` to rerun billing today after a logic change |
| **Installments** | `app.py` "JSON API – INSTALLMENTS", `installments_to_list()`, `_cc_billing_status()`; `db_manager` installments block: `apply_statement_payment()`, `undo_statement_payment()`, `get_cc_installments_for_statement()`, `get_cc_billed_unpaid_months()`; `templates/installments.html` | Statement payments: `statement_payments` + `statement_payment_covers` tables |
| Accounts (add, edit or archive banks and cards) | `app.py` "JSON API – ACCOUNTS"; `db_manager` "ACCOUNTS"; `templates/accounts.html` | Primary `Payroll` / `Credit Card` accounts can't be removed |
| **Card holders** (supplementary cards owed by someone) | `app.py` "JSON API – ACCOUNTS": `_parse_card_holders()`, `_holder_unclaimed()`, `_holder_backfill()`, `_save_card_holders()`; BANK SMS: `_sms_apply_holder()`, `_sms_typed_debt()`; `db_manager` "CARD HOLDERS"; `templates/accounts.html` ("Who uses each card?") | Works for any user and any bank: a holder is just (number → person). Deleting a person drops their holders |
| Debts by person | `app.py` "JSON API – DEBTS / PERSONS"; `db_manager` "PERSONS", "DEBT TRANSACTIONS"; `templates/debts.html` | `Gave` = they owe me, `Got` = I owe them; legacy `debts` table is unused |
| **Debts two people keep together, phone numbers, pay-back day** | `features/shared_debts.py`, `features/phones.py`, `static/features/shared_debts.js`, `features/accounts_auth.py` (`phone_gate`, `phone_of`, `whatsapp_code`); `docs/modules/shared_debts.md`; `tests/test_shared_debts.py` | Each person's database is written only in their own request. Add or delete debt rows through `_record_debt()` / `_drop_debt()`, else the other person never hears of it |
| Donations | `app.py` "JSON API – DONATIONS" (`_start_donation_month()`, `_donation_month_defaults()`); `db_manager` "DONATIONS"; `templates/donations.html`, `templates/_donation_month.html` | |
| **What the savings are worth, moving money in and out** | `features/savings.py` (`worth()`, in `GET /api/life` as `worth`; `POST /api/savings/move`); `templates/life.html` `renderWorth`; app `screens/Savings.kt`, `Worth` in `Models.kt`; tests `test_savings.py` | Certificates and goals stand apart; no pocket cash, no other assets |
| Life, savings, backup, assets | `app.py` "PAYCHECK → LIFE PLAN", "SAVINGS & ASSETS"; `db_manager` "SAVINGS AND BACKUP BALANCES", "ASSETS"; `templates/life.html` | The backup fund (`Life_Backup`) is off record: never in DISC |
| Life plan on/off switch | `app.py` `_life_plan_on()`, `_life_percent()`, `_nav_items_for_life_plan()` (next to `inject_account()`), `/api/account/life-plan`; `auth_store.set_life_plan()`; `templates/account.html` ("Life plan" section); `base.html` sets the JS const `LIFE_PLAN`; Jinja templates get `life_plan` | Off = Life share 0, Life tile and backup fund hidden, nav label "Savings" |
| Marriage planner | `app.py` "JSON API – MARRIAGE PLANNER"; `db_manager` `get_marriage_plan()` and the `*marriage*` methods; `marriage_template.py`; `templates/marriage.html` | Standalone: never feeds DISC; seeded once per DB |
| Bucket list | `app.py` "JSON API – BUCKET LIST"; `db_manager` "BUCKET LIST"; `templates/bucket_list.html` | |
| Logs, history, CSV exports | `app.py` "DISC LOG", "LOG ENDPOINTS", `/api/export/*` (`generate_csv_response()`); `templates/disc_log.html` | Tables: `disc_log`, `event_log`, `budget_history` |
| **InstaPay: fee, debt question, suggestion, learning** | `features/instapay.py` (pure rules); `app.py` `_sms_settle`, `_sms_record_settle`, `_sms_suggestion`, `_sms_answers`, `_sms_open_bills`, `_sms_fee`; `templates/bank_sms.html` `aboutBox`; tests `test_instapay.py` | Always asks: a debt, a bill, own accounts, something else |
| **Confirming, one question at a time** | `/confirm` (`confirm_page`) = `templates/bank_sms.html` with `one` (`oneCard`, `renderOne`, `askLater`); the head script of `templates/dashboard.html` goes there by itself (`question` = `db.newest_question()`); app: `screens/Confirm.kt`, `ToConfirm` in `Pages.kt`, `questions()`/`ask()`/`applyBody()` in `core/Messages.kt` | Put off = asked again after an hour or when something newer comes; the balances stay hidden |
| **Hidden balances while messages wait** | `_to_confirm()` in `app.py`; `holdBalance()`, `ifKnown()` in `static/app.js`; `data-balance` in the templates | |
| **Bank SMS (CIB alerts)** | `bank_sms.py` (parser, no DB: `parse()`, `split_messages()`, `text_hash()`, `EVENT_FIELDS`/`KINDS` = the event contract, also in `docs/bank-sms-events.md`); `app.py` "JSON API – BANK SMS": `_ingest_sms()`, `_apply_sms()`, `_undo_sms()`, `_sms_pair()`, `_sms_guess_account()`, `_sms_money_in_plan()` + `_sms_person_for()` (name matching), `_sms_bank_preview()`, `_sms_card_check()` + `_sms_absorb()`/`_sms_unabsorb()` (follow CIB's card figure), `_paste_date_hints()`, `_sms_match_subscription()`, `_sms_view()`, `api_bank_sms_ingest()`; `db_manager` "BANK SMS"; `auth_store` "Bank SMS tokens"; `templates/bank_sms.html`; `_parse_sms_digits()` + `templates/accounts.html` (numbers field) | Uses the shared `_pay_card_statement()`, `_undo_card_txn()` and `_set_card_available()`. All SMS writes hold `_sms_lock`. `_sms_clock()`/`_sms_today()` are the time seam for replay tests |
| **The website's look** | `palette.py` (the app's `Look.kt`/`Tone.kt` in Python: every color from `users.app_look`, by day and night, as CSS variables in the page's head), `static/style.css` (shared pieces; what a field lies on decides its color: `--field`), `templates/account.html` "Colors"; `tests/test_palette.py`, `tests/palettes.json` (also read by `LookTest.kt`) | Change a color rule in both languages, then `python tests/test_palette.py --write`. Use the variables' names, never a hex. Light or dark: cookie `shade`, else as the device. Accent = what can be pressed or needs a look; green and red only for the free-to-spend figure (`--plus`, `--short`). Paper always gets the day colors |
| What the + on the website adds | `data-plus` on a page's own add button, `.nav-add` in `static/app.js`; `?add=` on accounts, life and dashboard | The + presses the first `data-plus` of the open page; a page without one leads to spending. In the app: `Plus()` in `Lists.kt` |
| The five buttons and the menu | `themes.py` (`NAV_ITEMS`, pin rules, `nav_sides()` = what stands left and right of +); `app.py` `_recent_page()` (the page opened last, from a cookie that `app.js` sets); `templates/base.html` (`.main-nav`: at the bottom under 640 px, at the side from there on; `.menu-page`); `/api/account/nav` | The rule is the same in the app: `core/BottomBar.kt`. Wallet right before +, Menu right after, up to 2 of one's own (5 buttons at most, on every screen), an odd one evened out with the page opened last |
| The wallet on the first page | `templates/dashboard.html` (`heldCards`, `renderWallet`, `drawWallet`, `takeOut`), wallet styles in `static/style.css`; app: `screens/CardHolder.kt`, `Lip` and `NextToPay` in `WalletScreen.kt` | "Short by" is said on the wallet only, never in `_attention()` (`features/moods.py`) as well |
| Shared JS helpers | `static/app.js`: `api()`, `call()`, `toast()`, `egp()`, `esc()`, modals, ⋯ flyout menus | |
| **Number keypad and popups** | `static/sheets.js` (loaded after `app.js` in `base.html`); CSS section "App keypad and in-app sheets" at the end of `static/style.css` | Every `<input type="number">` opens the app keypad with a calculator (no system keyboard). `askAmount()`, `askText()` and `confirmAction()` replace `prompt()`/`confirm()`: never use the browser popups |
| Styling | `static/style.css` | Bump the `?v=` query in `base.html` after CSS or JS changes |
| PWA | `static/manifest.webmanifest`, `static/icons/` | |
| Android app | `android/app/src/main/java/com/alphaassets/wfa/MainActivity.kt` (WebView, JS bridge `AlphaAssetsApp`: theme/modal state, and `smsState`/`connectSms`/`disconnectSms`/`catchUp` for Bank SMS; SMS permission; downloads, offline page), `SetupActivity.kt` + `ServerPrefs.kt` (server address); Bank SMS: `SmsLink.kt` (token, queue in SharedPreferences, POST to ingest, inbox catch-up, notifications; senders allow-list `SENDERS` = `CIB`), `SmsReceiver.kt` (SMS_RECEIVED), `SmsSendJob.kt` (JobScheduler retry when back online); `res/xml/network_security_config.xml`, `res/xml/shortcuts.xml`; `assets/offline.html` | |
| **Native apps, server side** | `features/mobile.py` (changes safe to send twice, start and summary answers, legal texts as blocks, app colors), `features/accounts_auth.py` (`/api/mobile/login`, `signup`, `agree`, `forgot`, `reset` next to their web pages), `app.py` `load_user_and_workspace` (token, `X-Workspace`); `tests/test_mobile.py` | `mobile` stays last in `MODULE_NAMES`. Answers to calls in `NOT_KEPT` (account, signing in, keys) aren't stored for repeats: add new ones of that kind there. Read `docs/native/server-part.md` first |
| **Native Android app** | `native/android/README.md` first. `core/` (plain Kotlin, tested on the PC): `Wallet.kt` (everything between the pages and the server: sign-in, last answers, waiting changes, full copy), `Client.kt` (every call), `Keep.kt` (what stays on the phone), `BankLine.kt` + `Sms.kt` (bank SMS: key, queue, finding missed ones, one-time codes), `Reminders.kt` (the bills of the day and new alerts: what was told already), `Look.kt` + `Tone.kt` (colors), `Keypad.kt`, `Models.kt`, `Paths.kt` (every page's address; the full copy fetches these), `Links.kt` (the server's web addresses), `Plans.kt` (previews while typing), `Log.kt` (the seven logs as one kind of line), `AccountForm.kt` (the rules of the account form, as in `static/features/banks.js`), `Loans.kt` (with the rules of the loan form), `Marriage.kt`, `Report.kt` and `People.kt` (accounts, sharing, devices), `Deposits.kt` (currencies, certificates, my banks, full report), `PayDays.kt` (how the person is paid, the form's rules), `Together.kt` (phone numbers, debts two people keep together, WhatsApp links), `Tongue.kt` (languages); `data/`: `PhoneKeep.kt`, `Vault.kt` (encrypted storage), `Background.kt` (what runs while the app is closed); `app/`: `Notes.kt` (every notification), `screens/` (one file per page; `MyAccount.kt` is the person's own account, `AccountPage.kt` a bank account; `Lists.kt` and `Adding.kt` hold what they share, `Pages.kt` every place and link, `Menu.kt` the tiles, `Shared.kt` one thing being done with the server and what was said against it; `CardHolder.kt` the wallet, its slots and how a card comes out; `PhoneMessages.kt` turns bank SMS on and off; `MyNumber.kt` the person's phone number and the contact picker, `Together.kt` the questions about shared debts; `ReportParts.kt` holds what each chapter of a report says, for its page and for the PDF), `Pace.kt` (whether the app moves on a phone whose animations are off), `ReportFile.kt` (the PDF), `Outbox.kt` (files handed to another app), `sms/` (receiver, the phone's list), `design/` | Never works out money. All texts in `strings.xml`. Written down first, shown then. What it says about interest is word for word the web page's: `tests/test_native_texts.py` |
| **Native apps, documents** | `docs/native/`: `ios-prompt.md`, `android-prompt.md`, `api-contract.md` (every call, shape and limit), `server-part.md`, `server/sandbox.py` (practice server with invented data) | Both prompts share sections word for word: change both. When a call or its answer changes, update the contract and record the app's test samples again (`native/android/tools/record_samples.py`) |
| DB schema and migrations | `db_manager.DatabaseManager._initialize_schema()` | Add columns with `PRAGMA table_info` + `ALTER TABLE`, as existing migrations do |
| Tests | `tests/` (pytest; `conftest.py` copies the code to a temp folder with made-up data); real-data checks: sandbox recipe in §10 | Playwright tip: `page.evaluate("window.x = confirmAction(...)")` waits for the sheet forever; wrap it in `() => { ... }` |

**Folder overview**
- `templates/`: one Jinja page per screen, plus partials prefixed `_`.
- `static/`: `app.js` (shared), `sheets.js` (keypad and in-app popups), `style.css`, PWA manifest and icons.
- `android/`: the Kotlin WebView wrapper (Gradle project), until the native app replaces it.
- `native/android/`: the native Android app (Gradle project of its own).
- `docs/bank-sms-events.md`: the event every SMS reader returns (fields, kinds, YAML examples with made-up values); the contract for the planned LLM reader.
- `docs/kibi/screenshots/`: screenshots for this file. **Git-ignored and local only**: they show real balances and people's names, and the repo is public.
- `bank_sms.py`: the CIB SMS parser (stdlib `re` only).
- `__pycache__/`: should be git-ignored (see §11).
- `features/`, `data/`, `deploy/`, `tests/`, `docs/modules/`, `docs/native/`: see the Code Map.

## 5. Data Model
All finance tables are created and migrated in `db_manager._initialize_schema()`. Auth tables are in `auth_store._initialize_schema()`.

**Finance DB (per workspace)**
- `accounts`: banks and cards (`kind`, `name`, `balance_key` unique, `credit_limit`, `cutoff_day` 0 = standard rule of 20/21, `last_verified`, `is_archived`, `currency` + `fx_rate` + `fx_own`, `is_savings` + `counts_in_disc`, `account_number`, `hotline`, `sms_digits` = comma-separated last digits the bank's SMS use; a card can have several, Payroll has its account and debit card numbers).
- `bank_messages`: one row per CIB SMS (`source` shortcut/paste, `raw_text`, `text_hash`, `kind`, `parsed_json`, `event_at` `YYYY-MM-DD[ HH:MM]`, `account_id`, `status` pending/applied/ignored, `result_json` = what applying did, for undo, `balance_set` 1 = set the bank to the SMS figure, `pair_id` = card payment ↔ account debit, `note` `undone` = the user undid it, so it waits). Useful `result_json` keys: `included` (already in the checked balance), `holder` + `holder_debt_txn_id`/`holder_debt_existing`, `person` + `debt_txn_id`/`debt_existing`, `check` (CIB figure: `auto`, `txn_id` of the match, `explained_by`), `explains`, `linked`, `self_transfer`.
- `card_holders`: `digits` (primary key, unique across accounts), `account_id`, `uid` (person), `label` (e.g. "Sara's card"). Every charge on that number is owed by that person.
- `balances`: daily snapshots per `balance_type`: an account's `balance_key`, `Savings_Account` or `Life_Backup`. `set_account_balance()` overwrites the latest row.
- `transactions`: card Debit/Credit rows; `card_id` NULL = primary card.
- `installments`: plans (`total_amount`, `fee_amount`, `months`, `monthly_amount`, `remaining_months`, `is_cc_installment`, `card_id`, `last_paid_month`, `statement_paid_through`, `auto_bill_skip_period`, `status`).
- `statement_payments` (keyed by card txn id) and `statement_payment_covers` (per-installment `prev_paid_through` and `prebilled`, so a payment can be undone exactly).
- `certificates` (`auto_add` = its interest goes into the account by itself, for what is due from `auto_from` on; `donate` = the donation share comes off it) and `certificate_payouts` (`kind` interest/principal/`held` = taken back, never added by itself again; `auto`, `message_id`, `donation`), both in `features/certificates.py`. `certificates.bank_icon` and `loans.bank_icon`: the bank picked for its icon ("" = found by itself, "none" = the general icon).
- `budget_items` (`is_checked`, `paid_amount`, `currency` + `foreign_amount` + `fx_rate` + `fx_own` for a price in another currency, `billing_day`, `last_auto_deducted`, `icon` = the brand chosen for it) and `budget_history`.
- `next_month_items` (`is_included`).
- `pay_sources` (the person's paychecks: day, main, shares) and `pay_cycles` (when each budget month really started). Settings `pay_times`, `pay_since`, `pay_ask`.
- `paycheck_runs` (`source_id`, `is_side`, `status` pending/applied/skipped/undone, `cycle_period`, plus `before_json`, `after_json` and `split_json` with the restore values for undo).
- `persons` (3-letter `uid`, `is_archived`, `phone`, `face` = a drawn one or a small picture) and `debt_transactions` (`Gave`/`Got`, `due_date` = the day to pay it back); `debts` is legacy.
- `donations`, `bucketlist`, `assets`, `draft_transactions`.
- `marriage_purchases`, `marriage_contributions`, `marriage_monthly_savings`.
- `disc_log` (before/after DISC), `event_log` (generic audit), `app_settings` (key/value).
- `sent_changes`: ids of changes the phone apps sent, with the first answer, kept 7 days so that sending twice counts once.

**Auth DB (`../auth.db`)**: `users` (`is_admin`, `active_workspace_id`, `theme`, `nav_pins`, `app_look` = the person's colors, in the app and on the website (`theme` is no longer used), `life_plan` 0/1, default 0, `riba_view` NULL/0/1, `language`, `phone` + `phone_confirmed` + `phone_code`, `findable`), `debt_links` + `debt_entries` (debts two people keep together: who, and what waits for an answer), `workspaces` (`db_file` = absolute path, `owner_id`), `workspace_members` (`owner`/`member`), `user_themes`, `sms_tokens` (one per user + workspace + `device` (`shortcut` = iPhone, `android`), SHA-256 `token_hash` only, `last_used_at`; also `iphone` for the native app).

## 6. API
All JSON lives in `app.py` under the section banner named below. Errors look like `{"error": "..."}` with 400 or 422.

| Method | Path | Purpose | Section in `app.py` |
|---|---|---|---|
| GET | `/`, `/dashboard`, `/confirm`, `/credit-card`, `/accounts`, `/budget`, `/next-month`, `/debts`, `/installments`, `/donations`, `/bucket-list` (Goals), `/life`, `/marriage`, `/disc-log`, `/account` | Render pages (`/savings-assets` and `/net-worth` redirect to `/life`) | PAGE ROUTES |
| GET/POST | `/api/dashboard`, `/api/dashboard/cc-balance`, `/api/dashboard/payroll`, `/api/dashboard/cash` | Dashboard data; set a bank, card or cash balance; add a paycheck | DASHBOARD |
| GET/POST | `/api/paycheck/readiness`, `/api/paycheck/split`, `/api/paycheck/apply`, `/api/paycheck/<id>/skip`, `/api/paycheck/<id>/undo` | Paycheck pre-check, split preview, apply, skip, undo | PAYCHECK → LIFE PLAN |
| GET/PUT/POST | `/api/paydays`, `/api/paydays/later` | How the person is paid; "don't ask now" | `features/paydays.py` |
| GET/PUT | `/api/metals`, `/api/metals/<id>` | Gold and silver prices; purity or value of one's own | `features/metals.py` |
| GET/POST | `/api/life`, `/api/life/backup`, `/api/life/settings` | Life waterfall, backup fund, plan settings | PAYCHECK → LIFE PLAN |
| GET/POST/DELETE | `/api/cc/transactions`, `/api/cc/balance`, `/api/cc/transaction`, `/api/cc/pay-statement`, `/api/cc/transaction/<id>` | Card transactions, pay a statement, undo | CREDIT CARD |
| GET/POST/PUT/DELETE | `/api/accounts[/<id>]` | Bank and card accounts. GET adds `holders` and `unclaimed` (count/total per number) to each account, plus active `persons`. POST/PUT take `holders: [{digits, uid, label, backfill}]` (sent = replace; a number without a uid is the user's own) and return `backfilled: {count, total}` | ACCOUNTS |
| GET/POST/PUT/DELETE | `/api/budget[/<id>]`, `/<id>/check`, `/<id>/pay`, `/api/budget/donation/pay`, `/reset`, `/start-cycle`, `/settings`, `/auto-reset-day`, `/check-auto-reset` | Budget checklist and cycle | BUDGET |
| GET/POST/PUT/DELETE | `/api/next-month[/<id>]`, `/<id>/toggle`, `/copy-budget`, `/expected`, `/debts` (PUT, `features/debt_plan.py`), `/cards` (PUT, `features/card_plan.py`) | Next-month plan | NEXT MONTH PLAN |
| GET/POST/DELETE | `/api/persons[/<uid>]`, `/transactions`, `/archive`, `/pay`, `/settle`; `/api/debt-transaction[/<id>]` | People and debt ledger; a debt needs a `description` | DEBTS / PERSONS |
| GET/POST/PUT/DELETE | `/api/people/find`, `/api/persons/<uid>/{connect,ask}`, `/api/debt-transaction/<id>/due`, `/api/debts/asks[/<id>]`, `/api/account/{phone,findable,blocked}`, `/api/users/<id>/phone` | Keeping a debt together: finding someone, asking, answering, the pay-back day, one's own number | `features/shared_debts.py`, `features/accounts_auth.py` |
| GET/POST/DELETE | `/api/installments[/<id>]`, `/note`, `/settle`, `/pay-month`, `/unpay-month` | Installment plans | INSTALLMENTS |
| GET/POST/DELETE | `/api/donations[/<id>]`, `/start-month`, `/target` | Donations and monthly target | DONATIONS |
| GET/POST/DELETE | `/api/bucketlist[/<id>]`, `/toggle` | Bucket list | BUCKET LIST |
| GET/POST/PUT/DELETE | `/api/marriage`, `/settings`, `/purchases[/<id>]`, `/purchase`, `/unpurchase`, `/contributions[/<id>]`, `/toggle`, `/savings/<month>` | Marriage planner | MARRIAGE PLANNER |
| GET/POST/DELETE | `/api/savings`, `/api/assets[/<id>]` | Savings balance and assets | SAVINGS & ASSETS |
| POST | `/api/savings/move` | From an account into the savings or the backup fund, or back | `features/savings.py` |
| GET | `/api/disc-log`, `/api/log/{disc,cc,budget,debts,donations,savings,events}` | History feeds | DISC LOG / LOG ENDPOINTS |
| GET | `/api/export/{dashboard,cc,budget,debts,donations,bucketlist,savings,disclog}` | CSV downloads | LOG ENDPOINTS |
| POST | `/api/bank-sms/ingest` | iPhone Shortcut or Android app: `Authorization: Bearer <token>` (or JSON `token`), JSON `{"text"}`; an `android` token may add `received_at` (epoch ms, the SMS arrival; used when within 60 days back and not in the future). Returns `status` + a one-line `summary`. In `PUBLIC_ENDPOINTS`: no session | BANK SMS |
| GET/POST | `/login`, `/logout` | Session | end of file |
| GET/POST/PUT | `/api/mobile/{welcome,signup,login,forgot,reset}` (no session), `/{logout,agree,start,summary,look}` | The native apps: accounts without a browser, a token instead of a cookie (`Authorization: Bearer`), what the first screen needs, the app's colors | `features/mobile.py`, `features/accounts_auth.py` |
| GET/POST/DELETE | `/api/account/password`, `/api/account/nav`, `/api/account/life-plan`, `/api/account/riba-view`, `/api/account/language` | Password, own buttons in the bar, Life plan and riba wording switches (`{"enabled": bool}`), language of the web pages (`{"language": "en"\|"ar"\|"es"}`) | end of file, `features/languages.py` |
| GET/POST/PUT/DELETE | `/api/users[/<id>]` (admin), `/api/workspaces[/<id>]`, `/<id>/switch`, `/<id>/members[/<user_id>]` | Users, databases, sharing | end of file |

Feature module routes are listed in `docs/modules/*.md`. `X-Language: ar` or `es` on any call has the sentences in the answer said in that language.

**External APIs:** the Central Bank's exchange rate page and exchangerate-api.com, from the server, a few times a day at most (`features/fx.py`). Nothing else leaves; fonts are local (before 2026-12-23: Google Fonts CSS and font files loaded by `base.html`.

## 7. UI
Screens were captured on 2026-11-22 at phone size (412 px wide) from a sandbox copy of the real data. The images are git-ignored (real data, public repo), so they only render locally, not on GitHub. In full-page shots the fixed bottom nav shows mid-page.

### Login
![Login](docs/kibi/screenshots/login.png)
Username and password sign-in; rendered by `templates/login.html`.

### Wallet (the first page, before 2027-01-02 "Dashboard")
![Dashboard](docs/kibi/screenshots/dashboard.png)
(The screenshot is older.) A wallet with every bank, card, cash and savings in a slot of its own; on the leather under them "Free to spend" or "Short by", what is set aside, and an icon to next month (red when short). A tap takes a card out, with its facts and buttons; another trades the two. A tap on the figure says how it adds up. Under it what needs a look and the next three bills; the bell leads to the alerts. Also hosts the "Add paycheck" sheet; its "Edit or add" opens the list of paychecks (`/paydays?from=paycheck`) and comes back with what was typed. Rendered by `templates/dashboard.html` and `_paycheck_split.html`.

### Credit Cards
![Credit Cards](docs/kibi/screenshots/credit-card.png)
One card at a time: available balance, expected statement (purchases + installment months), Pay statement, outstanding, and transaction history with undo. Rendered by `templates/credit_card.html`.

### Accounts
![Accounts](docs/kibi/screenshots/accounts.png)
Add, edit or archive bank accounts and cards (limit, statement day, the numbers their SMS use). "Who uses each card?" lists every typed number with Me or a person from Debts plus a card name. Picking a person offers to put the earlier recorded charges on their debts (ticked by default). The account card then shows "•nnnn <card name> · charges owed by <person>". Rendered by `templates/accounts.html` (screenshot 2026-12-20, sandbox copy of real data).

### Bills (address `/budget`)
![Bills](docs/kibi/screenshots/budget.png)
(The screenshot is older.) The one page of what is paid every month: what is left this month, needs next to wants, New month, how Free to spend adds up; then the bills by date, by category (cards or collapsed, with a filter) or only what is left to pay, kept per browser (`bills-by`); then card statements, installments, donation and coming interest. Partial payments, prices in another currency, reset settings. Rendered by `templates/budget.html`.

### Next Month
![Next Month](docs/kibi/screenshots/next-month.png)
Planning copy of the budget: include or skip items, upcoming installments, and the paycheck needed versus expected income. Rendered by `templates/next_month.html`.

### Debts
![Debts](docs/kibi/screenshots/debts.png)
Whoever has something open stands on top ("Outstanding debts"), the others below. People with net balances, Gave/Got transactions (each says what it is for), pay or settle, archive, a phone number and a day to pay back. Someone who has an account here can be connected; then what they wrote waits at the top for an answer. Rendered by `templates/debts.html` and `static/features/shared_debts.js`.

### Installments
![Installments](docs/kibi/screenshots/installments.png)
Plans with progress, card billing stage, pay or unpay month, notes, settle. Rendered by `templates/installments.html`.

### Donations
![Donations](docs/kibi/screenshots/donations.png)
Monthly target (fixed or % of paycheck), start-month flow, history. Rendered by `templates/donations.html` and `_donation_month.html`.

### Bucket List
![Bucket List](docs/kibi/screenshots/bucket-list.png)
Goals with cost and acquired toggle. Rendered by `templates/bucket_list.html`.

### Life
![Life](docs/kibi/screenshots/life.png)
On top "Your savings are worth": cash put aside (with the backup fund while the plan is on), gold and silver at today's price (at the typed value where weight or purity isn't known), and savings accounts that Free to spend leaves out; "Move money"; certificates and goals apart. Then the paycheck waterfall (backup 3× → 6× → savings target), off-record backup fund, savings balance and history, paycheck runs, assets, plan settings. With the user's Life plan off (the default) it is titled "Savings" and shows only savings, paycheck runs, assets and "Paycheck settings" (donation %, freshness, a link to `/paydays`); the screenshot shows the Life plan on. Rendered by `templates/life.html`.

### Marriage Planner
![Marriage](docs/kibi/screenshots/marriage.png)
Purchase checklist by category and room, contributions, monthly savings, projection to the target month. Rendered by `templates/marriage.html`.

### Log & History
![Log](docs/kibi/screenshots/disc-log.png)
DISC change log and per-area histories; this shot is cropped to screen height. Rendered by `templates/disc_log.html`.

### Bank SMS
![Bank SMS](docs/kibi/screenshots/bank-sms.png)
Tabs Waiting / Recorded / Ignored. Waiting cards say why they wait and offer the fix: pick the account for an unknown number (remembered), the EGP amount for a foreign charge, for InstaPay "What was it for?" (a debt with someone, a bill, between own accounts, or something else in a few words; the likely answer is picked already, with why) and what the rest is when it was more than the debt, and an "{account} already shows this" box with a preview (bank before → after, or the card's limit). Waiting holder charges say whose debts they go on. "Ignore these N" clears messages older than the last balance check. Recorded cards say what changed: balances, "Added to <person>'s debts (<card>)", "already included this, so nothing moved", linked numbers, repayments, own transfers, "Set to CIB's available limit" (a fee with no SMS), "Update {subscription}", and Undo. "Paste messages" and "iPhone Shortcut" (token, address, setup steps) sit on top. Also linked from the dashboard ("Bank SMS · N waiting") and the All pages sheet. **Please confirm** (`/confirm`): what waits, one at a time ("1 of 2"), opened by the home page itself; "I don't know yet, ask me later" goes on with the balances hidden. Rendered by `templates/bank_sms.html` (screenshot 2026-12-20, sandbox copy of real data).

### Account
![Account](docs/kibi/screenshots/account.png)
Databases (open, start fresh, share, rename, delete), password, colors (shared with the app) and light or dark, own buttons in the bar, the Life plan switch, and users (admins only). Rendered by `templates/account.html`.

### Native Android app
The bar: Wallet, + and Menu always, + in the middle, and up to two of one's own (at first Bills and Messages; with only one, the page opened last stands in the other place). Wallet (a wallet with every account in a slot; on it what is free to spend or missing and the icon to next month; a tap takes a card out with its buttons and movements; under it what needs a look and the next three bills; the bell for the alerts), + (add spending; its title leads to money with someone, a donation, a paycheck and a cash count), Reports (month or paycheck cycle, a page for each chapter, sharing as PDF, CSV or JSON); the menu starts with the person's account (people for the owner and admins; databases and who they are shared with; password, two-step sign-in, recovery codes, devices, deleting it), then has the other pages as tiles in the web's groups (Accounts, My banks, Certificates, Cards, Debts, Installments, Loans; Budget, Next month, Life or Savings, Goals, Donations, Marriage planner; Full report, Spending, Alerts, Log), then databases, bank messages from this phone, colors, language, main currency, the bottom buttons (which, and in what order), riba wording, app lock, unsent changes, the full copy with the lists for a spreadsheet, and signing out. A new database shows its first steps on the Wallet, and people who wait for approval and invitations show there too. Colors: blue and gold (default), green and gold, black, white and orange, or two or three of one's own. Pictures with invented data, outside the repo: `../android-designs/app-1-pages.png`, `app-2-colors.png`, `app-3-bank-messages.png`.

## 8. Conventions
- **Domain rules (important):**
  - DISC has one formula, `get_discretionary_balance()`. Never compute it elsewhere, and keep `get_disc_breakdown()` adding up to it.
  - Any action that moves DISC logs it: take `old_disc`, make the change, then call `log_disc_event(entity, old, new, note)`. Use `log_event(...)` for the general audit trail.
  - **The user enters real amounts.** Never derive money from balance differences (for example, paycheck = new balance − old). Ask for the figure and show calculations only as suggestions. Support several paychecks per cycle. Time rules follow the paycheck (`features/paydays.py`), not fixed calendar days.
  - Card installment months are counted once, in their card's statement, never in Active Expenses.
  - The Life backup fund is off record and must stay out of DISC and all totals.
  - **Bank SMS:** the bank's figures are real, so messages apply without asking. On 2026-12-20 the user said: "auto apply, don't wait for my approvals". **InstaPay is the exception since 2027-01-01** ("Make confirmation a required condition"). Rules:
    - An InstaPay transfer, in or out, never applies before the user said what it is about (`_sms_settle`; pure rules in `features/instapay.py`). More than the open debt: they also say what the rest is. Earlier answers only pick the likely one; counting, no model. An older app gets a 422. Choosing a bill marks it paid, also when the amount differs, and undoing opens it again.
    - While any message waits (`count_pending_bank_messages`, `to_confirm`), no bank balance, no Free to spend and nothing worked out from them is shown: mark it `data-balance`, or use `ifKnown()` in JS. New pages with a balance must do the same.
    - The fee of a sent transfer is worked out, not read: off the bank and a spend of its own (`ref_kind` `sms_fee`).
    - Each SMS records only what it states. A card payment moves the card, and its account debit moves the bank (they pair up for the record).
    - Older than the account's `last_verified`, or than a bank figure already applied (`latest_bank_figure_at`): recorded as `included`, and the balance doesn't move. Debts are still recorded.
    - Banks follow the bank's balance in the SMS. Cards follow CIB's available limit when the check is fair (`_sms_card_check`), since the gap is something with no SMS, e.g. CIB's 3% foreign-transaction fee. If an SMS arrives after a figure that already counted it (a payment SMS a minute late), it takes over that match (`_sms_absorb`), so nothing counts twice.
    - Card holders: a charge on a holder's number is `Gave`, and a refund is `Got`. A debt the user already typed for it (same person, type and amount, ±3 days, unclaimed) is reused, never doubled. The same applies to repayments.
    - An InstaPay in with the same reference as an InstaPay out is suggested as the user's own transfer.
    - Waits only for: InstaPay transfers, unreadable text, a number no account fits, foreign currency, account credits (maybe the paycheck), an undated paste with nothing dated next to it, and anything the user undid (`note` = `undone`).
    - Never use an undated pasted SMS's balance (it may be days old). Never derive amounts: copy the bank's figures.
  - The Life plan is opt-in per user. Paycheck math must use `_life_percent(settings)` (0 while off), never `settings["paycheck_life_percent"]` directly; keep the stored Life % untouched so turning it back on restores it. UI that mentions Life, backup or the waterfall checks `life_plan` (Jinja) / `LIFE_PLAN` (JS) or the API's `life_plan` flag. Old paycheck runs carry their own split, so show their Backup/Savings lines when `split.life > 0`.
- **API style:** `@app.route` + `jsonify`. Validation errors return `{"error": msg}` with **400 or 422, never 409**: `api()` in `app.js` redirects every 409 to `/account`. Front-end code uses `call()` when it should show the server's error message.
- **Money:** round to 2 dp with `round(x, 2)`; check input with `math.isfinite`; show amounts with `fmt()` in Python and `egp()` / `fmtAmount()` in JS.
- **Months** are `YYYY-MM` strings (`MONTH_RE`, `next_period()`, `prev_period()`); dates are ISO `YYYY-MM-DD`.
- **Schema changes** go in `_initialize_schema()` as idempotent migrations (`PRAGMA table_info` check, then `ALTER TABLE`). Keep the desktop app's columns and keys working (`Payroll`, `Credit Card`, `cc_limit`).
- **Code style:** section banners (`# ═══ JSON API – X ═══` in `app.py`, `# === X ===` in `db_manager.py`); type hints; docstrings that explain the *why*; user-facing text in plain, friendly English.
- **Languages:** a sentence for people is written in English and gets a line in `static/i18n/ar.js` and `es.js` (native: the three `strings.xml`). Build it so that figures and names are the only holes. Digits stay 0 to 9 in every language (the user's rule).
- **Front end:** each page's JS lives inline in its template; shared helpers go in `static/app.js`. Bump the `?v=` cache-buster in `base.html` when `style.css`, `app.js` or `sheets.js` changes (the Android WebView caches them).
- **Number fields and popups:** keep money and number fields `type="number"`; `static/sheets.js` gives them the app keypad and reads its rules from the input: `step` missing or whole = whole numbers, no `min` = negatives allowed (± chip), `min`/`max` checked on Save, `required` = can't be left empty. Add `data-unit="%"` / `"days"` / `"months"` / `"×"` for non-money fields, `data-unit=""` for plain counts and days of the month (no attribute = EGP), and `data-numpad="off"` to keep the normal keyboard. Ask for amounts with `await askAmount({title, subtitle, value, max, maxMsg, chips, hint, confirmText})`, text with `await askText({...})`, and Yes/No with `await confirmAction(msg, {confirmText, danger})` (first line of `msg` = title; pass `danger: true` for delete/remove/reverse).
- **Commit messages:** a short imperative summary line, then a short body explaining why.

## 9. Working Preferences (from the user)
- **Plan vs auto:** always show a plan and wait for approval before changing code. For the Bank SMS automations (2026-12-20) the user said "don't wait for my approvals, you have everything you need to design your automations". Live-DB writes still need their OK.
- **Questions vs assumptions:** ask when anything is unclear.
- **Explanations:** brief summary of what changed.
- **Commits:** commit after each task with a clear message, KIBI.md update included.
- **Push + deploy (2026-12-20):** after every commit or change, run `git push` then `ssh root@100.126.12.39 deploy-alphaassets`. Standing approval; no need to ask. Since 2026-12-22 the server also updates itself from `main` every night; to update at once, run `update-services` on it.
- **Branching:** work on the current branch (`main`).
- **Tests:** check every change in an isolated sandbox, UI changes included (recipe in §10). The automated suite is in `tests/` (command in §10).
- **New dependencies:** avoid unless essential (stdlib first); ask if one is needed.
- **Off-limits:** desktop app files in the parent folder (`../main.py`, the older `../db_manager.py`). Don't edit them unless asked.
- **Other:** never write to the live databases (`../finance.db`, `../auth.db`, `../workspaces/*.db`) while testing. Session Log entries are short paragraphs.

## 10. Commands
```powershell
# install and run (from WFA/)
python -m venv .venv; .\.venv\Scripts\Activate.ps1; python -m pip install -r requirements.txt
python app.py                                  # http://localhost:5050 (the live server usually runs already)

# tests (pip install pytest); each works on a throwaway copy. On Windows 4 in test_auth.py fail (they check Linux file permissions) and 7 in test_two_step.py can't clean up
python -m pytest -q

# native Android app; JDK 17 or newer, the first build downloads the SDK platform 37.1
cd native\android; .\gradlew.bat :core:test   # with $env:SANDBOX = "http://127.0.0.1:5099" also against the practice server
.\gradlew.bat :app:assembleTrial               # → app\build\outputs\apk\trial\app-trial.apk ("AlphaAssets new", next to the old app)
python docs\native\server\sandbox.py           # practice server with invented data, from WFA\
adb emu sms send CIB "Your credit card ending with#1111 was charged for EGP 120.00 at SAMPLE CAFE on 24/12/26 at 11:30."   # a bank message for the emulator

# old Android app
cd android; .\gradlew.bat assembleDebug        # → app\build\outputs\apk\debug\app-debug.apk
adb install -r app\build\outputs\apk\debug\app-debug.apk
```
**Sandbox check (the testing method).** Copying the folder alone is not enough: `auth.db` holds absolute paths to the live databases.
1. Fingerprint the live DBs: per table, the row count and a hash of the rows, through read-only `file:...?mode=ro` connections.
2. Lay out `<sandbox>/AlphaAssets/` with a copy of `WFA/` (code, templates, static). Copy `finance.db`, `auth.db` and `workspaces/*.db` next to it with the sqlite backup API (a consistent copy even while the live server writes).
3. Rewrite every `workspaces.db_file` in the sandbox `auth.db` to its sandbox path, and assert all of them are inside the sandbox.
4. Launch with a small launcher. It sets `WFA_SECRET_KEY` to a throwaway value, puts the sandbox `WFA/` first on `sys.path`, imports `app`, asserts that `DATA_DIR`, `AUTH_DB_PATH` and every workspace path are inside the sandbox, then calls `app.app.run(host="127.0.0.1", port=5051)`.
5. Skip the login by signing a cookie: `Flask` app with the same key → `session_interface.get_signing_serializer(app).dumps({"user_id": 1})` → cookie `session`.
6. Drive it with Python Playwright, `chromium.launch(channel="msedge")` (Node isn't installed). Restart the sandbox server after template edits, because templates are cached with debug off.
7. Re-fingerprint the live DBs and confirm nothing changed.

**Bank SMS replays:** import the sandbox `app` in-process, replace `app._sms_clock` with a fake clock (`_sms_today()` follows it), and post each message to `/api/bank-sms/ingest` with a token at its real arrival time; check balances, debts and pairs after. The 2026-12-20 replay scripts and the real message list live only in the user's temp folder (`%TEMP%\wfa_vid_scripts\`): real data, never in the repo.

There are no lint, build or migrate commands for the web app: schema migrations run automatically when a DB is opened.

## 11. Known Issues & Gotchas
- **One web process only:** the write locks, the SMS worker thread and cached connections live in the process.
- **Public access needs HTTPS** (`WFA_HTTPS=1` behind a proxy) and a lawyer's look at `/privacy` and `/terms` (Law 151/2020).
- **LLM on the server:** about 20 s per message. Its accuracy on real messages from other banks is unknown.
- **Try things only in the `.test` app.** `com.alphaassets.wfa.dev` (the trial build) is the app people really use, signed in to the live server. A debug build is `com.alphaassets.wfa.test` ("AlphaAssets test"), for invented data and the practice server (`adb reverse tcp:5099 tcp:5099`); remove it afterwards.
- **Two Android apps for now,** the old one (`com.alphaassets.wfa`) and the new trial (`com.alphaassets.wfa.dev`, "AlphaAssets new"). Only one sends the bank SMS: the server keeps one Android key per person and database, so turning it on in one ends the other's. The old app then says it was disconnected, which is right.
- **SMS permission on Android 15 and newer:** refused to apps installed from a file until "Allow restricted settings" is picked in the app's settings (three dots). The new app shows the steps. Makers such as Realme also stop apps in the background: allow "Auto launch" and background use.
- **Android, old app:** the 1.1 APK reads only CIB. The new sender list and alert notifications need a rebuilt APK; the current code compiles (tried in a copy, 2026-12-24). Before building, add `RECEIVE_BOOT_COMPLETED` to the manifest: `SmsLink.scheduleRetry()` uses `setPersisted(true)`, which throws without it, so the app closes when the server can't be reached (the SMS stays queued). Also in the 1.1 APK; lint reports it; not tried on a phone.
- **Server file ownership:** the service runs as `dietpi` (`/opt/AlphaAssets`, systemd unit `alphaassets`). Files copied in as root must be `chown`ed to `dietpi`, or opening the DB fails with HTTP 500.
- **Every request opens the active workspace DB** (`_auto_bill_cards()` in `before_request`). If it can't open, all pages fail except the account paths (`NO_WORKSPACE_PATHS`), which log it and carry on, so the user can switch or start a new database.
- **Live-DB risk:** `auth.db` stores absolute DB paths, so a copied folder still writes to the live `finance.db`. On 2026-10-30 a test did exactly this. Always use the sandbox recipe.
- **Shared with the desktop app:** `../main.py` uses its own older `../db_manager.py` (July) on the same `finance.db`. WFA's migrations add tables and columns the desktop app doesn't know about. Avoid both apps writing at the same time, and keep the primary-account keys and `cc_limit` intact.
- **Templates cached:** with `debug=False` a running server serves stale templates. Restart it after template edits.
- **409 = redirect:** `api()` sends any 409 to `/account`. Return 422 for validation errors.
- **Auto-billing runs inside a request:** `_auto_bill_cards()` runs in `before_request` on the first request of the day. It is guarded by the `cc_autobill_ran_on` setting plus `AUTOBILL_VERSION`.
- **Git hygiene:** the GitHub repo `a-rahmanjrm/AlphaAssets` is **public** and is `origin`; The old private repo `a-rahmanjrm/alphaassists` was deleted by the user on 2026-11-22 and its remote removed, so the pre-squash history (`a8a7381` "Version 1", `9dff549`) now exists only on the local tag `backup/before-public-squash`. That tag contains the old screenshots and the old admin password hash: **never push tags** (`git push --tags`) to the public repo. On 2026-11-22 the history was squashed into one root commit and force-pushed over AlphaAssets (which held an older July upload). Never commit real data: `*.db`, backups, screenshots of real data, secrets. The root `.gitignore` excludes `__pycache__/`, `*.db`, `*.db.bak*`, venvs and `docs/kibi/screenshots/`.
- **Bank SMS ingest is public:** `/api/bank-sms/ingest` skips the session check (it is in `PUBLIC_ENDPOINTS`) and authenticates with the SMS token instead. Any new public endpoint must do its own auth like this one.
- **Bank SMS ordering:** auto-apply assumes messages arrive in real time (a phone). Date-only alerts (card payment, account debit) take the phone's arrival time: the Shortcut's post time, or the Android app's `received_at` (it may send late from its offline queue or a catch-up). Pasted ones take their date, and an undated pasted one takes the date of the SMS pasted next to it. "Older than the check" compares dates only, so a same-day message always moves money.
- **Bank SMS duplicates:** the same text twice is one alert only when it names its own time or reference (or moves no money). CIB really does send identical untimed texts (two equal refunds on the same day), so a Shortcut that fired twice for an untimed alert would record it twice. A paste only adds copies beyond those already stored. An Android copy (it carries its arrival time) is the same SMS as a stored `shortcut`/`android` copy received within 3 minutes of it (`_sms_same_arrival`), so retries, catch-ups and both phones on one number don't double it.
- **CIB fees have no SMS:** international card charges cost 3% more, charged later. That shows up as a gap at the next card figure, and the card follows CIB. A fee on a supplementary card's charge stays the user's (no SMS says which card it belongs to).
- **Live finance.db migration pending (2026-12-20):** the next start of the live server creates `card_holders` (idempotent `CREATE TABLE IF NOT EXISTS`). Take dated backups first.
- **Big files:** `app.py` (about 5.7k lines) and `db_manager.py` (about 3.0k) hold nearly all the logic; splitting them is on the cleanup list.
- **Security posture:** without set-up the app is plain HTTP on `0.0.0.0` with unencrypted files (development, trusted LAN). On the server: `deploy/secure.sh` (encryption, systemd limits, nightly backups), then `deploy/go-public.sh` (HTTPS). The key is in `/etc/alphaassets/key`; lose it and data and backups are gone. The operator, and code running as the app, can still read the data. CSP keeps 'unsafe-inline'. No credentials are in the code: the first admin comes from env vars or a printed random password.
- Backups: the user keeps dated copies such as `../finance.db.bak-YYYY-MM-DD-<reason>` before risky data fixes. Do the same before any migration or data repair on the live DB, and only with the user's approval.

## 12. Session Log (newest first)

### 2027-01-02: Icons for 138 banks, debts in two groups, the + on the website (web and app 2.14)
- **Request:** icons for a list of 138 banks on My banks, accounts, cards, loans and certificates, found by the SMS sender, changeable, a general icon when nothing fits, Egypt first, then the Gulf, then the rest, searchable in English and Arabic. Open debts on top; what a debt is for is required; the + on the website opens the form of the open page. Drawn first, waiting for a choice: a debt report for WhatsApp (3) and a new debt form (6).
- **Changed:** see "The banks' icons" and "What the + on the website adds" in the Code Map. An account shows the bank that was chosen, else the one its messages come from, else what its name says, and asks whether that is right. A certificate or a loan shows the one picked for it, else the bank written in it, else that of its account. My banks groups by bank, no longer by how the name is written.
- **Decided by me:** one list for all: the banks with published figures are part of it. Banks with one brand share a picture but stay apart by country (saib in Egypt, SAIB in Saudi Arabia). A loan from a person shows a person. Only onebank and Nasser Social Bank have no picture: letters. Older apps that send a debt without words get "Write what it is for".
- **Tested:** the Python suite, `:core:test`, 823 names with the same answer in Python and JS; + on all 18 pages in Chrome and WebKit; the pages at 320 px, phone and wide, dark, Arabic; on the S8 in `.test` with invented data: all pages, the list, search, a bank chosen and saved, a debt without words, Arabic and dark.
- **Open TODOs:** build the report and the debt form once one of each is chosen. Steps 2 to 4 of tablet, desktop and iPhone.

### 2027-01-02: The website looks like the app (step 1 of 4 of tablet, desktop and iPhone)
- **Request:** the tablet mode, used in desktop browsers too, and a mobile web app that works on the iPhone until there is an iOS app. Drawn first; the user said yes to: five buttons on wide screens too, the app's look and colors on the website (pink and the old themes go), a home page without its five styles, and this order: (1) the look, (2) iPhone pages like the app's, (3) list left and details right in desktop browsers, (4) the same in the tablet app.
- **Changed:** see "The website's look" and "The five buttons and the menu" in the Code Map. Home is the wallet, what needs a look and the next three bills; rings, installments, goals and people stay on their pages. The theme and mood addresses are gone; the `theme` of `/api/mobile/start` and `/summary` is now made of the person's colors, so older apps still get one. Selects draw their own arrow (an iPhone paints them gray otherwise).
- **Why / decisions:** colors are worked out on the server, so a page never flashes in others. Tables `user_themes` and `dashboard_moods` stay as they are, unused.
- **Tested:** the Python suite (only the known Windows failures), `LookTest.kt`; every page in Chrome at 320 px and, in Arabic, at 360 px, and in WebKit (Safari's engine) at 375 px without anything sticking out; light, dark, 1280 px, paper.
- **Open TODOs:** step 2 to 4. Bank messages on the iPhone stay with the Shortcut; notifications and opening offline need https. The screenshots in section 7 are older.

### 2027-01-02: Icons for 100 apps and games (web and app 2.13)
- **Request:** a list of 100 apps and games for Budget: found by the bill's name, the user can choose another, the category's icon when nothing fits, and general Google Play and App Store icons. Next from the same message: the tablet mode (also for desktop browsers), and the mobile web rebuilt for the iPhone.
- **Changed:** see "Faces of people, brand icons of bills" in the Code Map. 75 of them have no free mark (Shahid, WE, Talabat, ChatGPT, Free Fire...), so they show the app's own icon from the App Store or Google Play.
- **Decided by me:** those pictures belong to their owners and stay out of the public repo (`.gitignore`); `data/fetch_app_icons.py` gets them. Words that mean other things, too, match only when alone ("Rabbit food" is not Rabbit).
- **Tested:** `test_looks.py`, `LooksTest.kt`, the Python suite; all 102 names in Chrome; Bills and the picker at 320 px and on the S8 in `.test`.

### 2027-01-02: Five buttons at the bottom at most (web and app 2.12)
- **Request:** "The total number of buttons should be up to 5 only. As it is now, it's not user-friendly." It replaces the 7 of the same day's point 2.
- **Changed:** `NAV_PINS_MAX` in `themes.py`, `MOST` in `BottomBar.kt`, the texts; the smaller labels that seven needed are gone. The rest of the rule stays: Wallet, + and Menu always, + in the middle, the page opened last fills an empty place.
- **Decided by me:** whoever had chosen more keeps the first two; the others stay in the Menu.
- **Tested:** `test_core.py`, `test_pages.py`, `BottomBarTest.kt`; the web at 320 and 390 px; the S8 in `.test`.

### 2027-01-02: Faces for people in Debts, brand icons for bills (web and app 2.11)
- **Request:** point 7 of the seven: "In Debts, you can add a Memoji for the person linked to each debt. In Budget or Bills, you can add brand icons, such as Spotify, Uber, and so on." Step 6 of 6; 2.11 also brings step 5 (cards in next month's plan) to the app.
- **Changed:** see "Faces of people, brand icons of bills" in the Code Map. A face is put together in the app or is any picture; it stands in Debts, on the person's page, in "Money with someone" and next month's debts. 130 brands.
- **Decided by me:** Apple lets nobody else make Memoji, so the faces are our own, and a Memoji saved as a picture works, too. A group of bills shows icons only when one of its bills has a brand, because the category's icon is over them already. Amazon, Disney+, Microsoft, LinkedIn, OpenAI, Adobe and others asked Simple Icons to take their marks out, and Shahid, WE, Etisalat, Talabat, noon and Careem were never in it: they show their category's icon.
- **Found on the way:** Compose's path reader goes on from the wrong place after a closed shape on Android 9, so `Drawn.kt` uses AndroidX's; `build_brands.py` writes the flags of arcs apart.
- **Tested:** `test_looks.py`, `LooksTest.kt`, the Python suite, the core tests against the practice server; web dark and light, Arabic at 320 px; the S8 in `.test`, Arabic: all 130 marks against Chrome's, another icon for a bill, a face, a picture from the phone.

### 2027-01-02: Credit cards in next month's plan (web; the app with 2.11)
- **Request:** point 1 of the seven: card purchases "whether paid in full or in installments. Don't forget the late fees, the installment options, and their interest." Step 5 of 6.
- **Changed:** see "Credit cards in next month's plan" in the Code Map. Each card shows what next month pays, what waits, the interest, and the day after which the late fee comes.
- **Decided by me:** the statement is off "Free to spend" already, so paying less gives money back instead of adding a debt twice; the interest after a minimum payment is shown but not in next month's sum, because the bank puts it on the statement after; installment interest is counted on the whole amount every month, as Egyptian banks quote it; "late" is only said when the card's days without interest are known.
- **Tested:** `test_card_plan.py`, the Python suite, the core tests; web in light; the S8 in `.test`, Arabic: minimum with the bank's figures, installments with a typed rate.

### 2027-01-02: One Bills page instead of Bills and Budget (web and app 2.10)
- **Request:** point 5 of the seven: "The Bills page and the Budget page look the same, so keep one and remove the other." Step 4 of 6.
- **Changed:** Bills stays and has all that Budget had. Web: `templates/budget.html` is titled Bills, three orders; the menu, the log, next month, pay days and the reports say Bills. App: `BudgetPage`, `Place.Budget` and `Tab.BUDGET` are gone, `BillsScreen.kt` has the three orders (`Settings.billsBy`), `NeedsLine` in `ReportScreen.kt`. Whoever had Budget as a button at the bottom has Bills there.
- **Decided by me:** by date is the first order in the app, by category on the web, as each was; the app's row of kinds (loans, cards, …) gave way to the three orders; "Still to pay" is no longer red, that color is only for Free to spend.
- **Tested:** the Python suite (only the known failures), the core tests, page and language tests; web in light and dark; the S8 in `.test`, Arabic: all three orders, the sum, a bill opened and ticked.

### 2027-01-02: What the savings are worth (web and app 2.10)
- **Request:** point 4 of the seven: gold and silver in Savings, a grand total, a breakdown like the one in the wallet. Step 3 of 6.
- **Changed:** see "What the savings are worth" in the Code Map. `parse_amount()` refuses true and false.
- **Decided:** by the user: certificates apart, no cash from the pocket. By me: a savings account that counts in Free to spend isn't in it; while a bank message waits the total is hidden only when a savings account is part of it; money can't be taken out that is set aside for a goal; cash is counted in banknotes, so "Move money" offers bank accounts only.
- **Tested:** `test_savings.py`, the Python suite, the core tests; web in dark, Arabic, Spanish at 320 px; the S8 in `.test`, light and Arabic, with the plan on.

### 2027-01-02: Straight to what has to be confirmed (web and app 2.9)
- **Request:** point 3 of the seven: "take the user directly to the confirmation page, so they don't have to search for what is missing". Step 2 of 6.
- **Changed:** see "Confirming, one question at a time" in the Code Map. `apply` takes `about: "bill"` with `bill_id`, and `words` with `none` (they name the spending); `suggest` has `bills` and `bill`; messages have `plain`. In the app the Messages page shows a short card with Answer instead of the whole form, a tap on "Hidden" opens the question, and a bank's Arabic text runs from right to left.
- **Decided:** only an InstaPay transfer out can be a bill chosen by hand, and not one from before the last "New month". An older app that gets a bill suggestion still sees an empty `about`, so it can't send a wrong answer.
- **Tested:** the Python suite, core tests with the practice server, lint; the S8 in `.test` with invented data: unknown card, foreign charge, bill, debt, own words with the keyboard open, ask later, hidden wallet, Arabic and dark; the web at 320 px, dark, Arabic.
- **Learned:** `uiautomator dump` gives the places from before the keyboard opened; tap by the picture then.

### 2027-01-02: A wallet that holds the cards, and buttons of one's own (web and app 2.8)
- **Request:** seven points (card debts in next month, menu button and own buttons, straight to confirming, gold and silver in Savings, Bills or Budget, a wallet that looks like one, faces and brand icons). Mockups first; the user chose idea 3, the card holder. This is step 1 of 6.
- **Changed:** see "The wallet on the first page" and "Themes, bottom nav" in the Code Map. App: `CardHolder.kt` instead of `CardStack.kt`, `BarPage` in `MainSettings.kt`, `BottomBar.kt`, leather colors in `Look.kt`, `Settings.buttons` and `recent`. Web: the "On hand" and "Credit cards" blocks are gone (the wallet holds them), + opens the sheet of `/spending?add=1`.
- **Decided for the next steps:** (2) a message is confirmed on a page of its own, one question at a time, with "I don't know yet, ask me later", and balances stay hidden then; (3) "Your savings are worth": cash put aside + gold + silver + savings accounts that don't count in Free to spend; certificates stand apart, cash in the pocket isn't in it; (4) Bills stays and takes in what Budget has; (5) card debts in next month: in full, minimum or installments, with the bank's interest and late fees; (6) faces for people, real brand icons for bills.
- **Tested:** the Python suite, core tests with the practice server, lint (nothing on the new files); on the S8 in the `.test` app with invented data: 8 cards and one, short, hidden, dark and light, English and Arabic, 5 and 7 buttons, a picture every 17 ms while a card moves; the web at 320 px, phone and wide.
- **Learned:** to measure smoothness build the trial with the `.test` id for a moment: the debug build is slower.

### 2027-01-02: Gold, silver and next month's debts in the app (2.7)
- **Changed:** `core/Ahead.kt` (`Owing`, `Owed`, `payBack`, `Forecast`, `Metals`, `OwnMetal`), `screens/DebtPlan.kt`, `screens/MetalsPage.kt`, `NextMonth.kt`, `Life.kt` (purity in Add asset, worth now), a menu tile, strings in three languages; version 2.7 (109). Debug builds are now `com.alphaassets.wfa.test`.
- **Tested:** 214 core tests with the practice server; on a Galaxy S8 in the `.test` app with invented data: InstaPay out (fee, more than owed) and in (name matched), balances hidden until all was confirmed, gold with purity, both ways to pay debts, interest, a month that falls short. English only on the phone.
- **Learned:** the trial build was installed over the app in real use on the S8 by mistake, before the server had 2.7. Nothing was entered there. The rule is now in the Conventions above.

### 2027-01-02: Next month around your debts (server and web; the app comes with 2.7)
- **Asked:** pay all debts at once or in installments, with their fees and interest; predict spending and rework the plan around the installments. Decided: the forecast is counted from the person's own past months, not by an AI.
- **Changed:** Next Month has "Debts you pay back" (both ways side by side; per person months or an amount, a fee on each payment, interest in % a month) and "What you usually spend" (the median of up to six closed months; where to spend less on wants, at most half; over how many months the debts would fit). Bank loans and installment plans stay automatic, with the interest and fees they had.
- **Notes:** "Free to spend" still takes off everything owed. A debt without a plan counts as six months. Both parts are hidden while bank messages wait.

### 2027-01-02: Gold and silver prices (server and web; the app comes with 2.7)
- **Asked:** gold and silver prices in the main currency; Isagha or the converted world price with the note "Egyptian shop prices may differ slightly", after comparing the two.
- **Compared on 2027-01-01:** gold-api.com turned into EGP matches the world price Isagha itself works from, to the pound. Isagha's shop sells gold 4.5% and buys it 3.5% above that (silver about 6% and 2%). So the world price is used, with the note; Isagha isn't read.
- **Changed:** page `/metals`, `GET /api/metals`, `PUT /api/metals/{id}`; gold and silver in Assets can say how pure they are and show what they are worth now. Asked every 3 hours, kept in `metal_prices.json`; a jump over 20% waits for a second answer.

### 2027-01-02: InstaPay asks about the debt, adds its fee, and balances wait (server and web; the app comes with 2.7)
- **Asked:** match InstaPay transfers with people's debts, also when more was sent than owed, nothing without confirmation; the fee (0.1%, 0.5 to 20, sent only); "Hide the balance until the user confirms"; learn from earlier answers.
- **Changed:** `features/instapay.py` (new: fee, split, suggestion), the bank branch of `_apply_sms`, the guard (`_sms_still_asked`) counts transfers the bank has already counted but the user hasn't confirmed, `to_confirm` in `/api/dashboard` and `/api/mobile/summary`, hidden balances on fourteen pages, can-buy answers 422 while something waits.
- **Decided:** every waiting message hides the balance, not only InstaPay. CIB names no recipient for money out, so the user picks the person: an exact open debt or the same earlier amount is suggested. Transfers recorded before today keep no fee.
- **Tests:** `test_instapay.py`; the fake clock now covers `features/spending.py`, since tests that mixed it with the real one broke when the year changed. By hand in Chrome in three languages. `test_a_long_strange_text_is_given_up_soon` takes 2.2 to 2.6 s here against its limit of 2, also before this change.

### 2027-01-02: A cash count is there from the first time on (app, comes with 2.7)
- **Asked:** "the amount only updates after the third count, when it should update after the first".
- **Cause:** `CountCash` filled its fields once, from what the phone had kept, and ignored the server's answer that came a moment later. A saved count was seen two openings later, and saving from the old fields could take away cash that was received in between.
- **Changed:** `recount()` in `core/Deposits.kt`: every note the person didn't touch follows the newest answer; Save waits until the server has answered since the page was opened. The web page was right already.
- **Tested:** `WealthTest`, and a new case in `PracticeServerTest` (three counts, then cash received). Not by hand on a phone.

### 2026-12-27: Paychecks can be edited where they are used (web, and the app with 2.6.1)
- **Asked:** "want edit for the multiple paychecks, or to add more". Both existed, but only behind the plan settings.
- **Changed:** "Edit or add" next to "Which paycheck is it?" (web and app), and back to the paycheck with what was typed; `/paydays` has its own menu entry "Paychecks" with how many there are and the main one (`paydays.brief`, `_nav_facts` in `app.py`, a menu tile in the app); a pencil on every paycheck in the app's list; "Paid more than once a month?" also shows for someone who answered "once". App 2.6.1 (108).
- **Rules:** what was typed waits in `sessionStorage` (`paycheck-waits`) and is used once: after "Back to the paycheck", Save or the browser's Back, never later. If the picked paycheck was removed, the likeliest one is picked again. Opened from the menu, Save stays on the page. A paycheck's name is never translated.
- **Not changed:** paychecks already added keep their amounts; there is still no way to correct one, only Undo. No migration.
- **Tests:** `test_the_menu_says_how_many_paychecks_and_which_is_the_main_one`; whole suite with only the known failures; 206 core tests against the practice server; by hand in the browser and on a Galaxy S8 in three languages.

### 2026-12-27: A debt two people keep together, in the native app (2.6)
- **Changed:** `native/android/`: `core/Together.kt`, `screens/Together.kt`, `screens/MyNumber.kt` (new); Debts (questions on top, day to pay back, number, contacts, "Ask them to confirm", "Remind by WhatsApp"), sign-up with a number, "Your phone number" once for everyone who has none, Account and People (confirming numbers), the look every six hours also when only bills are on. Version 2.6 (107), 89 new sentences in three languages. No server change.
- **Why / decisions:** the contact picker is the phone's own: the app gets the one number that is tapped and needs no permission. The app sends no WhatsApp message itself; it opens WhatsApp with the words already written.
- **Fixed on the way:** a list that was at its top stayed with its first line when something new came above it, so the questions were out of sight; every list page now stays at the top. Two Spanish buttons on the person's card were cut off.
- **Tested:** `:core:test` (206, also against the practice server), language and text tests, `lintDebug` (nothing on new lines); by hand on the Galaxy S8 in a separate test app with invented data: sign-up, the code link, approving and confirming, the one-time number page, questions with yes and no, connecting by name and by number, a new person with a number and a day, the offer when that number is here, blocking and unblocking, the other person's side in Arabic, a look in Spanish. Not tried: choosing a contact (it would have been a real one; the picker opens and closes), a real WhatsApp message.
- **Known, not part of this:** a bill whose day falls between the pay day and the end of the month is dated a month too late once the paycheck opened the next month (`_day_in` in `features/moods.py` and `features/alerts.py`), so it isn't told on its day. Suggested as a task of its own.

### 2026-12-27: A debt two people keep together (web and server)
- **Request:** if the other person of a debt has an account too, they get a message to confirm the amount; if not, they are easy to add from the contacts. People find each other by phone number or username. A debt has a day to be paid back, and both are reminded.
- **Changed:** `features/shared_debts.py`, `features/phones.py` and their pages (new); the debt routes in `app.py`; phone number at sign-up and once for everyone else; People (confirming numbers), Account (number, "People can find me", blocked people); alerts; privacy policy and terms (`TERMS_VERSION` 2026-12-27, so everyone accepts them again); both dictionaries. Rules: `docs/modules/shared_debts.md`; calls: `docs/native/api-contract.md` sections 3, 9, 17, 20.
- **Why / decisions (user, 2026-12-27):** the number is required. WhatsApp only by link, which is free: the person sends the owner a code that is already written, and the owner confirms the number; reminders open WhatsApp the same way. No paid codes, no Firebase: the app looks every 6 hours and when it opens. The number is not the account's internal id, because people change numbers. What I write counts for me at once and for the other after their yes.
- **For the owner after the update:** type the own number once; the tick there shows it to new people, so they can confirm theirs. Then Confirm on People when a code comes.
- **Tested:** 58 new tests; the whole suite (only the known failures: 4 + 7 on Windows, 2 timing tests); every new page in three languages in the browser at 412 px with two people who share debts. Not tried: choosing a contact in Chrome on a phone, a real WhatsApp message.
- **Learned:** `docs/native/server/sandbox.py` runs a copy of the code: restart it to see a change. A question typed by another person goes to the app as `description`, never `note`, or the server translates it.

### 2026-12-27: A month from one paycheck to the next (web, and the app with 2.6)
- **Request:** count spending from one paycheck to the next, for people paid once a month and for people paid several times. Ask how often and from where, and decide from that what each paycheck does to donations, the Life plan, the budget list and spending.
- **Changed:** new page `/paydays` ("How you're paid") and `features/paydays.py`; Spending, limits and pace follow the person's month; "Which paycheck is it?" when one is added; the first step "Set your pay day" became "Say how you're paid". Details and rules: `docs/modules/paydays.md`; the calls: `docs/native/api-contract.md`.
- **Why / decisions (user, 2026-12-27):** with several paychecks only the main one starts the month and unticks the bills, the others add their donation and Life shares, and Spending shows "Since your last paycheck". Without a main one the month starts on a chosen day. Nothing changes for anyone before they answer; Spending asks once.
- **Fixed on the way:** a second paycheck in the middle of a month opened the next month when the pay day was from the 15th on. A paycheck within 20 days of the one that opened the month now joins it.
- **Tested:** 40 new tests; the whole suite (only the known failures: 4 + 7 on Windows, 2 timing tests); in the browser in three languages: once, several with a main one, a chosen day, a late paycheck, a second paycheck with its split, an empty database.
- **App:** `PayDaysPage.kt` and `core/PayDays.kt` (new); Spending turns through the person's months (`mine.months`, kept on the phone under `?at=`), says when a paycheck is late and what went out since the last one; "Which paycheck is it?" on Add paycheck; Life settings and the first steps lead to the new page. Core tests (199) and by hand on the Galaxy S8 with invented data: two paychecks, a late one, a second one with its split. Not tried by hand there: once a month, a chosen day, Arabic and Spanish.
- **Learned:** `LIFE_PLAN` is already declared in `base.html`; a second `const` stops the page's whole script. A chosen day has to decide alone, else the month after a paycheck is 44 days long.

### 2026-12-27: The plus adds what the open page is about (app, comes with 2.6)
- **Request:** the + in the middle of the bar should act as the + of the page that is open: on Donations a donation, not the general adding page.
- **Changed:** `Pages.kt`: the bar moved from the main screens to above all pages and stays on every page with a list (`Place.listed`), also when it was opened from the menu. `Plus(says, onClick)` in `Lists.kt` draws nothing any more: it tells the bar what its + does while that page is open (`Pluses`, `LocalPlus`). Bills, Life, Accounts and My banks got one; Alerts has it on every tab. Also `Line.asks` in `Messages.kt`: a bill that was simply marked paid no longer says "Something here needs a look".
- **Why / decisions:** Wallet, Messages, Reports, Full report and Log have nothing of their own to add, so there it adds spending. Pages about one thing (a person, a loan, a card) and forms have no bar: their own buttons stand there.
- **Tested:** `:core:test`; on the Galaxy S8 in a separate test app with invented data: the + on Bills, Debts, Donations, Goals, Life, Marriage, Alerts, Spending, Budget and Next month, tabs tapped from inside a page, the end of a list above the bar, the three views of Bills, both Uber cases. Not tried by hand: Loans, Installments, Certificates, Accounts, My banks, Full report.
- **Learned:** a page that adds things needs a `Plus` and a line in `Place.listed`, else its + adds spending. The S8's screen goes off after 15 seconds; `KEYCODE_WAKEUP` every few seconds keeps it on without changing a setting.

### 2026-12-27: One button for the ways to show the bills (web; the app part comes with 2.6)
- **Request:** on Bills, one icon that switches the view, instead of the three buttons Cards, Compact and List.
- **Changed:** `templates/budget.html` (`#viewBtn`, `VIEWS`, `nextView`), `static/style.css` (`.bg-tools`, `.bg-view`); in the app `BillView` (icon, title, `next`) and the icon beside the pencil in `BillsScreen.kt`, three icons in `Icons.kt`. The icon shows the view that is on; screen readers hear that one and the next.
- **Tested:** all three views in three languages at 412 px and one at 1200 px in the browser; budget, page and language tests (the two known timing tests fail as before); the app builds. Not seen on a phone yet.

### 2026-12-27: A ride is not a subscription (web; the app part comes with 2.6)
- **Request:** a ride with Uber was counted as the Uber One subscription. First of five wishes; next: one view icon on Bills, the middle +, spending from paycheck to paycheck, debts shared between users.
- **Cause:** the language model had no part in it. The app itself matched by name in both directions, so "UBER TRIP" fitted "Uber One". Same for Amazon Prime, Google One, Careem Plus and Talabat Pro.
- **Changed:** `features/bill_match.py` (new, one judge for the three places that guessed), `app.py` BANK SMS, `features/spending.py`, `POST /api/bank-sms/<id>/subscription`, the Bank SMS page, both dictionaries, the contract; in the app `Messages.kt` and `MessagesScreen.kt`. The rule: `docs/modules/spending.md`.
- **Why / decisions:** past ticks are not changed by themselves: they are the person's records. A past one that doesn't fit gets "Is this really Uber One?" with a button that takes it back.
- **Tested:** 25 new cases, the whole suite (only the known Windows failures, and two timing tests of the translations that also fail on the commit before while the laptop is in its silent power plan), the page in three languages in the browser, `:core:test` for the models and the app's build. The app's part was not seen on a phone yet.
- **Learned:** timing tests fail when the suite runs in parallel; run those alone before believing them.

### 2026-12-27: Bank messages missing on the Realme (app 2.5.1)
- **Request:** the Realme didn't have the bank SMS feature, the Galaxy S8 did.
- **Cause:** on Android 13 and later the app asked only for `FEATURE_TELEPHONY_MESSAGING`. The Realme 10 (Android 14, two SIMs) gets messages but doesn't declare it, so the app took it for a tablet without a SIM and hid the feature. The S8 has Android 9, where the older feature is asked for.
- **Changed:** `PhoneInbox.possible()` in `app/sms/Phone.kt`: when that feature is missing, the phone is asked whether it can do SMS (`isSmsCapable`). A device without telephony still gets no offer.
- **Tested:** `:core:test` and the two tests of the app's texts pass. On the Realme, updated in place over 2.4 with its data kept: the offer, the button on Messages and the set-up page are there. It was not turned on, that is for the owner to do, so no real message has gone through it yet. `:app:lintDebug` fails with 73 errors, none in the changed file: missing translations and plural forms, and one in `Theme.kt`.
- **Learned:** a phone may leave out a feature it has. Try what depends on the device on the Realme too, not only on the S8 and the virtual phone.

### 2026-12-26: Interest from certificates in the balance and the plans (web and app 2.5)
- **Request:** the certificates "should reflect on the balance", the budget should say how much interest comes on which day, and each certificate and all together should say what they bring this month and this year. The owner's answers: automatically on the day it was bought, each month; a day the month doesn't have is the 1st; wait one day for a bank message; Free to spend now and later; the donation share only if they agree; a message one month before the end, to renew it, invest it or keep it.
- **Changed:** `features/certificates.py` (`settle`, `match`, `coming`, `take_back`), `app.py` (`_add_interest`, `_sms_interest`, `_bank_has_interest`, `_coming_in`), `features/alerts.py`; the dashboard, budget, next month, certificates and Bank SMS pages; both dictionaries; in the app `ComingIn.kt` (new), `Certificates.kt`, `Budget.kt`, `NextMonth.kt`, `WalletScreen.kt`, `Coming` and `Brings` in `Deposits.kt`. How it works: `docs/modules/money.md`; the answers: contract section 22.
- **Why / decisions:** this is the one amount that goes in by itself, by the owner's wish. What was due before the update is never added by itself: it may be in the balance already. A bank balance that has the interest, or a message about it, replaces the app's own entry, so it counts once. Free to spend stays what is there now; the later figure stands under it. The money that comes back at the end is shown, not counted. Interest takes no Life share, and a donation share only where it is switched on.
- **Tested:** about 40 new server tests with a fake clock (29 February, the day of waiting, message before, after and instead, undo, donation, other currencies); the whole suite (only the known Windows failures); `:core:test`; every changed page in English, Arabic and Spanish in the browser and on a Galaxy S8 in the separate test app with invented data.
- **Learned:** names that people type keep `translate="no"` around them on the web, or a comma in one lets half of it be translated. On a Samsung phone `input keyevent 0` types a zero; `KEYCODE_WAKEUP` keeps it awake without typing.

### 2026-12-25: "Short by" in red, a surplus in green (web and app 2.4)
- **Request:** "if the amount is short by, highlight it with red, if it is a surplus green".
- **Changed:** web: `freeTone()` in `static/app.js` gives the class, `--free-plus` and `--free-short` in `style.css` the color; used by the dashboard, budget, next month, month report and full report (also printed). Native app: `plus` and `short` in `Palette` (`Look.kt`), `shades.left(amount)` in `Theme.kt`; used by the Wallet's figure and its bar, "How it adds up", budget, next month, the reports and their PDF. Both prompts.
- **Why / decisions:** the design said "no red for bad, green for good"; the owner wants it for this one figure, so it is the exception. The words stay ("Short by", "Free to spend"), and zero has no color. The month report on the web showed a "Short" amount in green; fixed.
- **Tested:** the web pages with a surplus, a shortfall and zero on a dark and a light theme; the app's colors are readable (4.5) and really green and red in all ready sets and 3,000 picked ones (`LookTest`). The whole suite: only the known Windows failures.
- **Learned:** `tests/test_languages.py` loads `features` from the real folder, and when it ran before `test_money.py` in one go, the app under test kept those modules and the fake clock missed them (two failures). `conftest.py` now forgets them first.

### 2026-12-25: Smoother card changes on the Wallet (app 2.2 and 2.3)
- **Request:** after trying 2.1 on the phone: everything passed except "Transitions between the cards need to be smoother".
- **Changed:** `native/android/`: `CardStack.kt` (new, out of `WalletScreen.kt`), `Pace.kt` (new), `movingCard` and one shared shadow picture in `Cards.kt`, a switch under Colors, `Settings.moves` in `Keep.kt`, two texts in three languages. No server change.
- **Why / decisions:** the Galaxy S8 has "Remove animations" on in its accessibility settings, so the cards jumped there. 2.2 asked once on the Wallet before it moved on such a phone; the question went unanswered and the cards still jumped for the user, so since 2.3 the app glides by default and the switch turns it off. The phone's own setting is never touched. The movement itself is new too: the tapped card glides over the open one, whose words fade, and its strip comes out where it belongs. A card takes no taps until it has arrived.
- **Tested:** on the S8 in the separate test app with invented data, filmed and measured: slowest picture right after a tap 124 -> 74 ms; while the cards glide a picture every 17 ms, with single ones a little late; what is still slow comes before the start or after the landing. Quick taps back and forth, double tap, dark, Arabic, large text, the switch off. `:core:test`, `tests/test_native_texts.py`, `tests/test_native_languages.py`.
- **Learned:** when the user asked for something, don't hide it behind a question in the app. Pressing Back once too often leaves the test app, and the real one lies behind it. A script must ask which app is in front before every tap.

### 2026-12-25: Fourteen wishes, native app, Arabic and Spanish
- **Request:** the same list as the entry below, now in the native Android app, and both languages on the web and in the app.
- **Changed:** `native/android/` (certificates, my banks, cash received, full report with a one-page PDF, currencies, budget prices in another currency, Bills in three views, two bottom buttons of one's own, riba wording as a choice, sender names, "Short by" for a minus, cards over their limit, smoother cards, `values-ar`, `values-es`); `features/languages.py`, `static/i18n.js`, `static/i18n/{ar,es}.js`, `users.language`; `features/alerts.py` (an over-limit card says by how much); documents and both prompts.
- **Why / decisions:** English stays the only language in the code and the database, so old data, the desktop app and the category rules are untouched; it is said in the person's language at the very end. A sentence that isn't known stays English as a whole. Religious texts, privacy policy and terms wait for a reviewed translation. The app's language is chosen on the phone, the web's follows the person. The Wallet's cards are only drawn anew while they move: on a Galaxy S8 the slowest tenth of pictures went from 38-44 ms to 26-32 ms.
- **Tested:** the whole suite (only the known Windows failures; one hostile-input test fails when the suite runs in the background without a console, and passes alone), `:core:test`, every new page on a Galaxy S8 in a separate test app with invented data, in English, Arabic and Spanish, dark, and with large text; the web pages by clicking.
- **Commit:** `ce06cf2` and the five before it. App version 2.1. Live on the server since 2026-12-25 19:00 (backup, rehearsal, health check passed); on the Galaxy S8, not yet on the Realme.
- **Learned:** as root on the server a plain `git` stops with "dubious ownership"; start `deploy/go-live.sh` with the line at its top.
- **Open TODOs:** someone who knows the matter reviews an Arabic and Spanish translation of `docs/fiqh.md`'s texts, the privacy policy and the terms; the user reads the Arabic once; "Your average of 2" in Arabic lacks the word for months.

### 2026-12-25: Fourteen wishes, web and server part
- **Request:** The user's list of 14: no "Free to spend" over a minus, cash received, savings accounts, currencies, Arabic and Spanish, tidier Bills, own bottom bar, subscriptions ticked by a charge, prices in dollars, certificates, banks overview, cards over their limit, a one-page report. Their answers: certificates ask for everything, riba wording is optional, the + stays, digits stay 0-9 in Arabic, the web gets all of it too, and bank messages must work for every bank, with sender names people add.
- **Changed:** see `docs/modules/money.md`. Dashboard and Budget always stay in the bottom bar. A charge in another currency finds its budget item by its foreign price.
- **Why / decisions:** exchange rates are stored on the account and renewed daily, so Free to spend stays a pure function of the database. Nothing is converted when the main currency changes. ~~Interest from a certificate never enters a balance by itself.~~ (Changed 2026-12-26, entry above.) An uncle's interest-free loan is a person's, not a bank's.
- **Tested:** the whole suite (only the Windows failures known before), every new page and form on a phone-sized screen in the practice server (`--more` fills it with savings, dollars, certificates and an over-limit card).
- **Commit:** this commit.
- **Open TODOs:** ~~the same in the native Android app, Arabic and Spanish on both~~ (done the same day, entry above).

### 2026-12-24: More pages in the native Android app
- **Request:** Step 4 of the approved plan: every other page of the web app, in parts. This entry grows with each part.
- **Changed:** `native/android/`: debts (people, both ways, part or all paid back, archive with Undo), donations (target, new month), installments (pay a month with Undo, settle, note, add on a card or not); accounts (list, one bank account, add and change with the bank's published fees, who uses each number, expected bank fees) and credit cards (statement, used limit, transactions with Undo, what the card can cost, another currency); budget (items by category, own categories, part payments, new month by hand or on a day), next month (what to plan, copy from the budget, try another salary), "Add paycheck" (bank, amount, balance after it, the checks before a month's first paycheck, the split, skip, undo), Life or Savings (backup fund, savings, paychecks, assets, plan settings); goals (set aside, buy with Undo, emergency fund), spending (by need and category, earlier months, sort, not counted, one with a card charge), alerts (now, can I buy, limits, history) and the log (all seven, with a search); loans (every kind, payments with Undo, a month that was missed, settle early, payments ahead, the way out with extra money, about interest) and the wedding planner (plan, checklist, schedule, what family gives); the whole report (month or paycheck cycle, compared with before, what to do next with Undo, every chapter of the web page on its own page, sharing as a PDF made on the phone, a table or all data); the person's account (password, two-step sign-in, recovery codes, devices, deleting it), people for the owner and admins, sharing databases with invitations, the first steps of a new database and nine lists for a spreadsheet; paying in another currency when adding spending; reminders (the bills of the day at nine with "I paid it" on them, new alerts about every six hours); the menu's tiles; the page that additions share; the full copy now holds these pages too. `docs/native/server/sandbox.py` (`--rates`, `--payday`, `--months`) and `record_samples.py` (`known`, `payday`, `used`, `debts`, `months`, `people`) are for the tests; `tests/test_native_texts.py` (new); a few answers in `api-contract.md` and the two prompts were corrected. No server code changed.
- **Why / decisions:** additions (money with someone, a donation) work without a connection and are sent once; payments, settling, undo and delete need the server. A page that isn't built yet is left out of the menu. Short notices appear at the bottom on pages whose buttons are at the top. The app is in English only, so on a phone set to Arabic its digits and direction stay English too. A form with something filled in asks before it is left. A paycheck's checks and split are the server's own (`/api/paycheck/readiness`, `/split`, `/apply`); the app only suggests "balance now + paycheck", and nothing is taken over until the person says so. What the server says against something always comes into sight, also on a long page. An amount in another currency only fills in the EGP amount as a suggestion. "Can I buy this?" asks the server and records nothing. The way out of the loans is only tried until "Use this plan"; the web page saves every change at once. In an English line the figures behind an Arabic word keep their order (`Money.inOrder`). A report's chapters are written once and used for the page and the PDF; the PDF needs no server, the table and all data do. A file handed to another app goes through the cache folder and is gone after half an hour. Answers about people and devices are shown but never kept on the phone. Recovery codes, the two-step key and a reset link live in memory only: they survive turning the phone, not closing the app. Cash that was never counted shows a dash, not zero. What the phone kept is read by newer versions of the app too, so an update signs nobody out. Reminders come from the phone itself, because the server pushes nothing; they are off until the person turns them on, say everything once, and go away when the bill was paid or the alert read elsewhere. "I paid it" is there for budget items only, and not while the app's own lock is on; a locked phone asks for its code first. With large text no word is torn and no amount is cut, and the amount stays above the keys while it is typed. Turning on bank messages asks first when the phone got none from the bank in the last 30 days, because it would take them away from the phone that does.
- **Tested:** 176 tests on the PC (13 of them against the practice server) and lint; a whole pay day done, undone and done again with the web's figures; every button on a virtual phone with invented data, also without a connection, on the screen size of a Galaxy S8 and smaller, with large text, dark, on its side, with the phone's language set to Arabic, and with an empty database; reminders with the app closed, locked, without a connection, after the sign-in ended, in a new month and after a change of database. A script opened every page and sheet, on a small phone with 200% text and at normal size, and in the shrunk trial build on Android 9 and 16.
- **Commit:** this commit.
- **Open TODOs:** the user tries the app on their own phone (new version 2026-12-25); then step 5 (tablet layout, widgets, watch).

### 2026-12-24: The native Android app reads bank SMS
- **Request:** Step 3 of the approved plan: the new app gets the bank's messages on the phone, so that the old app can go.
- **Changed:** `native/android/` (`BankLine.kt` and `Sms.kt` in `core/`, `sms/` and `screens/PhoneMessages.kt` in `app/`, a daily look in `Background.kt`, notices on the Wallet, Messages and menu pages), `features/mobile.py` (`NOT_KEPT`: a repeated account, sign-in or key call runs again instead of giving a stored answer), `docs/native/`, `README.md`, tests.
- **Why / decisions:** One app sends at a time, because the server keeps one Android key per person and database. Every message is written down on the phone before it goes out. It has a queue and a key of its own, so it never holds up what the person does, and it goes out even after the sign-in has ended. At every opening and once a day the app compares the phone's list with fingerprints of what it dealt with. What the phone's battery saving held back still arrives, and the app says which setting to change. It starts after the newest message the server has, at most 30 days back. It doesn't test its key at an opening, since the web page would show that as a message. One-time codes never leave the phone. There is no "Undo" on a notification: an undo changes money, so it belongs where the figures are.
- **Tested:** 99 tests on the PC (6 of them against the practice server) and lint; the web tests (1,067 passed, on Windows the same 4 failures and 7 clean-up errors as before). On a virtual phone with Android 16 and invented messages, also with the trial build: app closed, phone restarted, deep sleep, no connection, long messages in parts, the same message twice, permission refused or taken away, the key taken over by another phone, another database, app lock, lock screen, large text. Not on a real phone.
- **Commit:** this commit.
- **Open TODOs:** the user installs it, picks "Allow restricted settings", turns the messages on, and checks for a week that none is missing; then ask before removing `android/`. Step 4 is all the other screens, bill reminders and the check for new alerts; ask whether the five dashboard moods belong in the app. Before the app is given to people: the privacy page has to say that it keeps an encrypted copy on the phone and reads bank SMS, raise `TERMS_VERSION`, and the owner makes the release key. The watch needs the public address (2026-12-23 entries).

### 2026-12-24: First native Android app
- **Request:** Step 2 of the approved plan: the app itself, with the "Wallet" design, colors each person chooses, everything native, and a full copy of each person's data on their phone.
- **Changed:** `native/android/` (new; modules `core`, `data`, `app`; start with its README), both prompts in `docs/native/` (the Wallet design, the color sets and the five steps are in them now; the Android one also says where the app differs), `README.md`, `.gitattributes` (`gradlew` keeps its line endings). No server code changed.
- **Why / decisions:** the phone keeps sealed rows in Android's own SQLite instead of Room and DataStore, because nothing in them can be queried anyway. One `Wallet` object serves the pages and the background work, so all logic is tested on the PC. The design's "Money in" and "Move" have no call on the server; a bank's card offers Spend, New balance and Pay a card. Plain http is allowed only to private addresses. A phone that can't save says so and shows nothing as saved; a lost key or a damaged database starts the app over, and it says that too.
- **Tested:** 71 tests on the PC (5 of them against the practice server) and lint. On a virtual phone with invented data: accounts, two-step, every page, the three color sets and own colors, small and narrow screens, landscape, 200% text, screen reader texts, no connection, restarts, a session ended elsewhere, a second person signing in, full storage, lost key, damaged database. Not on a real phone; "Use the bank's figure" only in the tests.
- **Commit:** this commit.
- **Open TODOs:** ~~step 3, reading bank SMS on the phone~~ (done the same day; the rest moved to that entry).

### 2026-12-24: Server part for the native apps
- **Request:** Start the native Android app: fully native with no web pages, a full copy of each person's data on their phone, the "Wallet" design, and each person choosing their own colors (one of three sets, or two to three of their own). This is step 1 of the approved plan (server, first five screens, bank SMS, the other screens, tablet and watch).
- **Changed:** `features/mobile.py` (new), `features/accounts_auth.py` (token sign-in; sign-up, accepting the terms, forgotten password and reset link for the app, on the same helpers as the web pages), `app.py` (token, `X-Workspace`, `to` on three switches, the real amount of a foreign charge takes its locks in the usual order), `auth_store.py` (`users.app_look`, `iphone` SMS key), `templates/bank_sms.html`, tests, `docs/native/` (patch file removed: it is in the code now; no more web pages inside the apps).
- **Why / decisions:** the app shows the legal pages' own words, read out of the templates, so there is one text to keep. The whole copy is the existing account export; every screen's answer has an `ETag`, so refreshing the copies costs little mobile data. The app's colors are a setting of their own; the web theme stays as it is. Every test now also checks the lock order.
- **Tested:** 23 tests in `tests/test_mobile.py`, plain and encrypted; the full suite in parallel parts with the same 4 failures and 7 clean-up errors on Windows as before; the new calls over HTTP against the practice server.
- **Commit:** this commit.
- **Open TODOs:** ~~build the app in `native/android/`~~ (first version the same day; the rest moved to that entry).

### 2026-12-24: Prompts for native iPhone, iPad, watch and Android apps
- **Request:** Reverse engineer the whole app, then make three things: suggestions that help it, a detailed prompt to build it from scratch for iPhone, iPad and Apple Watch, and a new Android build for phones, tablets and watches.
- **Changed (documents only, no app code):** `docs/native/` (new, see the Code Map); `.gitattributes` (`*.patch` keeps its line endings); outdated facts here and in `docs/modules/alerts.md` and `banks.md`. The suggestions are private: `../wfa-suggestions.md`, not in this repo.
- **Why / decisions:** the native apps are clients of this server, and only the server works out money. Offline they show the last answers and queue simple additions, each with an id so that a repeat counts once. The watches ask the server themselves over the public address; the phone only hands them the sign-in. No push messages in version 1. The Android part is a prompt and plan first; the app itself waits for the user's OK.
- **Tested:** `server.patch` in throwaway clones of `2fa44ad`: its 14 tests, plain and encrypted, and the full suite with the same results as without it. The app's sign-in asks for the two-step code too. Every call the prompts name exists. The Android versions and modules in the prompt compiled for phone and watch. Every web page opened at phone and tablet size. Nothing native is built, and the iPhone part can't be tried on Windows. Live DB fingerprints unchanged.
- **Commit:** this commit.
- **Open TODOs:** ~~the user decides on building the Android app and applying `server.patch`~~ (decided the same day). The native apps need the public address (2026-12-23 entries). Build a new APK with the missing permission before that address goes live: when the old one stops, the 1.1 app closes at every bank SMS.

### 2026-12-23: Encryption, two-step sign-in, server lock-down
- **Request:** before going public: encrypt data, add 2FA, secure the app, traffic and data on the server.
- **Changed:** `vault.py`, `two_step.py`, `deploy/secure.sh`, `deploy/sqlcipher.txt`, `static/fonts/`, `templates/two_step.html` (new); every module that opened a database; `backup.py`, `deploy/go-live.sh`, `deploy/rehearse.py` (work on encrypted files); `deploy/go-public.sh` (refuses until secured and the owner has two-step); privacy page; two new test files.
- **Why / decisions:** SQLCipher, because the standard library can't encrypt and backups come out encrypted too. One key per server, given to the app by systemd. By default it stays on the disk so the app survives power cuts; `--ask-after-restart` keeps it off. Nightly backups are included. Tested encrypted and plain, and on a fake server; the systemd limits were only syntax-checked, so secure.sh falls back to encryption alone if the app won't start under them.
- **Commit:** this one.
- **Open TODOs:** the user runs secure.sh, saves the key, sets up two-step, then go-public.sh. Lawyer (Law 151/2020); CSP without 'unsafe-inline'; backups to another disk.

### 2026-12-23: Public address without Tailscale
- **Request:** "I don't want the idea of tailscale": public DNS, opens in any browser.
- **Changed:** `deploy/go-public.sh` (new), `deploy/update-services.sh` (keeps cloudflared updated), `features/accounts_auth.py` (http to https redirect, WFA_CARRIER), `templates/privacy.html`, `templates/bank_sms.html`, Android address box (uncompiled), README, tests.
- **Why / decisions:** Cloudflare Tunnel, because it needs no public IP or router ports; the cost is that Cloudflare can read the traffic, so the privacy page names it and everyone accepts again. Tested with the real app behind a stand-in for Cloudflare, not the real one. SSH stays private (Tailscale or home network).
- **Commit:** this one.
- **Open TODOs:** the user buys a domain, makes the tunnel, runs the script; then change the address in the iPhone Shortcut / Android app. Nightly backups still waiting for a yes. Lawyer (Law 151/2020), database encryption, second sign-in step.

### 2026-12-23: Connect the other services to GitHub
- **Request:** make `engagement.service` and `serverdash.service` update every night too.
- **Changed:** `deploy/connect-github.sh` (new), `README.md`.
- **Why / decisions:** neither ran from git, so there was nothing to pull. A single file (`/opt/serverdash.py`) moves to its own folder and its unit follows; it is put back if the service doesn't start. Tested on a fake server with a real terminal, not against GitHub itself.
- **Commit:** this one.
- **Open TODOs:** the user makes two empty private repos and runs it; nightly backups (offered, waiting for a yes).

### 2026-12-23: Foreign charges in EGP with the bank's fee
- **Request:** When a charge is in another currency, convert it with the Central Bank of Egypt's rates, add the foreign transaction fee, and update the manual tests.
- **Changed:** `features/fx.py` (rates, `/api/fx`, `/api/fx/convert`), `app.py` BANK SMS (`_sms_fx`, `_sms_egp`, `_sms_fx_open`, `_fx_arrived`, `/api/bank-sms/<id>/real-amount`), `features/banks.py` `foreign_fee()`, CIB 3% in `data/banks_eg.json`, Bank SMS, Spending and Credit Cards pages, `tests/test_fx.py`.
- **Why / decisions:** money out = sell rate + the card's fee, as one card transaction; refund = buy rate, no fee. Always marked an estimate, since banks convert at the settlement day's rate; "Enter the real amount" replaces it. The bank's fee has no SMS, so a gap no bigger than the open fee + 3% is left alone for 10 days; anything else still follows the bank's figure. Rates within 7 days are used by themselves, older ones ask. Currencies the Central Bank doesn't list, or a refused page, use exchangerate-api.com (attribution link required). The app says who it is when it asks; never disguise it as a browser if the page refuses.
- **Tested:** the real page's layout (read in a browser), made-up pages, 19 tests, Chrome 412 px. Fetching from the server is untested: run `python3 -m features.fx` there.
- **Commit:** this commit.
- **Open TODOs:** CIB's own tariff to confirm the 3% (source is a news report).

### 2026-12-23: LLM reader measured on the server; one slip no longer loses a message
- **Request:** The self-test on base-alpha (Core 2 Duo E7400, Qwen3-0.6B Q4_0): 6 of 25 right, 19 left for the user, 0 wrong, about 20 s per message, 65 s for the first. The test said not good enough.
- **Changed:** `llm_reader.py`: `settle()` and `wording_kind()` put right what the message itself settles (one amount, one card number, one balance, clear words); a kind the words contradict is marked unsure. `llm_selftest.py --show` prints the model's own answers. `tests/test_reader_settle.py` (new).
- **Tested:** imitated bad models on 43 invented messages: no wrong money. Even a model that knows nothing gives 22 of the 25. Not yet rerun with the real model.
- **Why / decisions:** the first message of each wording still waits for one tap.
- **Commit:** this commit.
- **Open TODOs:** rerun the self-test on the server; real messages from other banks are the real test.

### 2026-12-23: LLM install continues after a power cut
- **Request:** The power went off half-way through the LLM install on base-alpha; how to resume.
- **Changed:** `deploy/llm/install-llm.sh`: keeps the build folder, continues it (also one left by the older script), remakes empty and last-written files, continues the model download.
- **Tested:** real build killed half-way with the older script, then continued to working programs. Not on base-alpha.
- **Commit:** this commit.
- **Open TODOs:** the self-test result on the server (accuracy and seconds per message).

### 2026-12-22: Nightly updates on the server
- **Request:** Update every service on the server automatically each day, from the server itself. The user: the laptop is only for development from now on; everything runs on base-alpha (Debian/DietPi, 192.168.7.171, Tailscale 100.126.12.39).
- **Changed:** `deploy/update-services.sh`, `deploy/install-updates.sh` (new), `.gitattributes` (LF for `.sh`). Windows .bat versions were made first and removed the same day.
- **Why / decisions:** what is on GitHub `main` goes live the next night, so push only what is ready. Projects with local edits, new dependencies or Docker and no `deploy-*` script are reported, never touched. A version that won't run is rolled back. No system packages. The script updates itself.
- **Tested:** on a fake server: install, check, update, rollback, dropped connection, folder owned by another user, self-update, remove. Not yet on the real server.
- **Commit:** this commit.
- **Open TODOs:** see whether the engagement site runs from a git folder; if not, put it on GitHub or give it a deploy script.

### 2026-12-22: Go-live build (sign-up, security, categories, spending, loans, banks, LLM reader, alerts, reports, moods)
- **Request:** Find what is missing to go live and build it with several agents: own username/password sign-up with approval, privacy and terms, no self-made admins, a database limit, any bank's SMS through a tiny local LLM, no Drafts, tailored goals and savings, more categories, limits and alerts (israf), bank picker with fees, loans and compounding with the riba message, dashboard moods, reports, structured success data.
- **Changed:** new `features/` modules, `categories.py`, `llm_reader.py`, `backup.py`, `deploy/`, `data/`, `tests/`; Drafts and the old contact-form leftovers removed. One page per area in `docs/modules/`.
- **User's choices:** open sign-up with his approval; 3 databases per user; the LLM reads every message (CIB rules still record known formats at once); commit, push and deploy with backups.
- **Why / decisions:** modules own their routes and schema, so `app.py` stops growing. Money actions are all-or-nothing. Bank fees only with a source. Verses are linked, not shown in Arabic, until a Quran font is bundled and checked.
- **Tested:** `tests/` (see the count in the commit), randomised money test, access test over every route, Chrome at 412 and 1280 px, upgrade from 1640ed9 with made-up data, go-live script incl. rollback. All with made-up data.
- **"Free to spend" can drop on upgrade:** overpaying one budget item no longer hides another unpaid one, and a bank-paid plan with months left still counts after its end date.
- **Open TODOs:** run `deploy/go-live.sh --check` then live on the server; install the LLM and run its self-test; rebuild the APK (Kotlin not compiled); lawyer for Law 151/2020 and a scholar for `docs/fiqh.md`; CIB tariff; HTTPS before the public; decide whether every missed installment/loan month should count in DISC (today one); encrypt databases at rest; shorten Reports.

### 2026-12-22: New user got HTTP 500 on every action, including "Start fresh database"
- **Request:** On the server, a newly added user couldn't start a new database or use their current one (HTTP 500).
- **Cause (confirmed in the server log):** on the server, `/opt/AlphaAssets/workspaces/` and its files belonged to `root`, but the service runs as `dietpi`, so creating a database there failed with `sqlite3.OperationalError: unable to open database file`. Every request opens the active workspace DB in `before_request`, so one DB that won't open breaks every page. Fixed on the server with `chown -R dietpi:dietpi /opt/AlphaAssets/workspaces`. The code changes guard against the next failure of this kind (paths copied from Windows are also remapped).
- **Changed:** `app.py`: `_relocate_workspace_files()` at startup (prints each rewrite), `before_request` lets the account paths through when the DB fails to open, `handle_unexpected_error()` (traceback in the log, JSON error with the cause for `/api/`, which the toast shows). `auth_store.py`: `list_all_workspaces()`, `set_workspace_file()`.
- **Tested:** fresh sandbox, test client: a broken DB now gives `/account` 200, `/api/workspaces` 200, POST new database 200 and then the dashboard 200; `/api/dashboard` on the broken DB returns the readable cause. Linux- and Windows-style foreign paths are remapped to the sandbox files. Local live paths exist, so nothing changes here.
- **Commit:** this commit.
- **Open TODOs:** `seif.magdy` (user 4) has no database; the old `81438266….db` in `workspaces/` isn't linked to any workspace (probably their earlier data). Ask the user before linking it.

### 2026-12-22: Android app reads CIB SMS itself
- **Request:** The user asked whether the APK was ready and whether the SMS automation works on Android (it didn't: only the iPhone Shortcut sent SMS). They chose to build an SMS receiver into the APK. Their Realme gets CIB alerts from the sender `CIB` (checked over adb, sender column only).
- **Changed:** Android: `SmsLink.kt`, `SmsReceiver.kt`, `SmsSendJob.kt` (new), `MainActivity.kt` (bridge methods, permission prompt, a notification tap opens Bank SMS, queue flush on resume), manifest (`RECEIVE_SMS`, `READ_SMS`, `POST_NOTIFICATIONS`, receiver, job service), strings, `ic_stat_sms`, version 1.1 (code 2). Server: `auth_store.py` (`sms_tokens.device`, token methods take `device`), `app.py` (`SMS_LIVE_SOURCES`, `_sms_same_arrival`, `_sms_arrival`, `_ingest_sms(at=)`, source `android`, token endpoints take `device`, list adds `phone_token`/`newest_event_at`), `db_manager.py` (`newest_bank_message_event_at()`), `templates/bank_sms.html` ("This phone" panel, shown only inside the app; "· Android" tag), `static/style.css` (`.btn[hidden]`, which also fixes the Shortcut panel's Disconnect button always showing), `base.html` cache-buster.
- **Why / decisions:** One token per device kind, so linking the Android phone doesn't cut off the iPhone Shortcut. The app sends only the `CIB` sender's messages and nothing else. It queues and retries when offline and sends the real arrival time, so late messages keep their order and date-only alerts get the right day. "Send missed messages" reads the inbox (last 30 days at most) after the server's newest SMS. Duplicates are caught by the 3-minute same-arrival rule. No new dependencies (JobScheduler, `HttpURLConnection`, `org.json`).
- **Tested:** sandbox API 22/22 (both tokens live together, arrival time used for event and received times, resend = duplicate, same text 10 min later = new, future/garbage times fall back to now, 401s, deleting one device keeps the other). Playwright (msedge, 412 px) with a fake bridge 13/13, no console errors; the plain browser shows no "This phone" button. APK builds clean. The live DB fingerprint was unchanged.
- **Commit:** this commit.
- **Open TODOs:** on the phone, Bank SMS → This phone → Start, allow SMS, set battery to allow background activity, then "Send missed messages" once. Receiving a real SMS on the phone hasn't been tested yet (adb can't fake an SMS on a real phone).

### 2026-12-20: Supplementary cards owed by others, full auto-apply, parser fixes
- **Request:** From a screen recording of the CIB SMS thread (77 messages), the user mapped their card numbers: a main card with two supplementary cards, each used by a family member, so every transaction on those cards is that person's debt. The debit card and the second card are separate accounts. They asked for this as a general rule for any user, with everything auto-applied and no waiting for approvals. Next plan: a PocketFlow LLM reader that returns each SMS as YAML, so it works with any bank.
- **Changed:**
  - `bank_sms.py`: dashed dates are disambiguated by year range (card payments are DD-MM-YY; they were read as 2014). InstaPay dates DD-MM-YYYY were missed. New kinds: `debit_card_refund`, `notice`. The debit card wording with "مبلغ" is read. Every event has `direction`. `EVENT_FIELDS`/`KINDS` are the contract.
  - `db_manager.py`: `card_holders` table and methods, `find_bank_messages_by_ref()`, `bank_message_debt_ids()`, `find_debt_transactions()`, `mark_account_verified(day=)`.
  - `app.py`: BANK SMS section rewritten around the rules in §8. Holder setup, backfill and listing on the Accounts endpoints. `_set_card_available()` returns its txn and can skip verifying. Deleting a person drops their holders.
  - Templates: `accounts.html` ("Who uses each card?"), `bank_sms.html` (new effect lines, card "already shows this" box, holder hints).
  - Docs: `docs/bank-sms-events.md` (new), `README.md`.
- **Why / decisions:**
  - A holder is just number → person, so it fits any user or bank. Debit card numbers can have holders too.
  - Backfill is offered (ticked) when someone is picked, for charges already recorded. Typed debts are reused, not doubled.
  - Older messages count as already in the checked balance, so a catch-up paste is safe.
  - Cards now follow CIB's figure, because the video showed CIB's 3% foreign fee has no SMS. A late SMS takes over the match, after the video showed a payment SMS a minute after a figure that already had it.
  - Undated pastes take a neighbour's date, because an undated refund pasted later had set Payroll to an old balance in the test.
- **Tested:** parser on all 77 messages, 0 failures. Fresh-workspace Shortcut replay at the real arrival times, 53/53:
  - Payroll and both cards end at the bank's figures.
  - Debts match the card charges.
  - balance- and limit-based number linking, pairs, undo/re-apply of each kind, late-charge takeover, duplicates and holder edits all pass.
  
  Catch-up on a sandbox copy of the live data, 10/10: backfill adds 10 stored charges, the paste adds 58 messages and 0 wait, and Payroll doesn't move. Playwright (msedge, 412 px), 21/21, with no console errors. The live DB fingerprint is unchanged.
- **Commit:** this commit (not pushed).
- **Open TODOs:**
  - Back up `finance.db` and `auth.db`, then restart the live server (it creates `card_holders`).
  - Set the two supplementary numbers' holders on Accounts (with backfill).
  - Paste the messages the Shortcut missed: none arrived after 2026-12-19 00:47, so check the iPhone automation and Tailscale.
  - Build the PocketFlow LLM reader against `docs/bank-sms-events.md`.

### 2026-12-14: Bank SMS (CIB alerts) inbox, iPhone Shortcut, auto-apply
- **Request:** The user sent 11 screenshots of CIB SMS (credit cards, Payroll account, InstaPay in and out, debit card, a Netflix subscription) and asked the app to handle them. Choices made in a question round: iPhone Shortcut + paste; auto-apply clear ones; always use the bank's figure for Payroll; match subscription charges to their budget item.
- **Changed:** `bank_sms.py` (new parser), `app.py` (BANK SMS section; `_pay_card_statement()` and `_undo_card_txn()` extracted from the card endpoints; `_parse_sms_digits()` on account add/edit; `bank_sms_waiting` in the dashboard overview; ingest in `PUBLIC_ENDPOINTS`), `db_manager.py` (`accounts.sms_digits`, `bank_messages` table and methods, `get_all_accounts()`, `get_card_txn_ids_after()`), `auth_store.py` (`sms_tokens`), `themes.py` (nav item), templates `bank_sms.html` (new), `accounts.html` (numbers field), `dashboard.html` (link), `base.html` (`?v=20261214-banksms`), `style.css` (Bank SMS section), `README.md`.
- **Why / decisions:** From the screenshots, three card numbers share one limit (CIB Noon), a fourth is CIB Bonus, and the debit card and account number are both Payroll, so one account can list several numbers. InstaPay out costs EGP 0.50 that no SMS states; the next bank figure picks it up. A card payment pairs with its account debit (same amount, ±1 day) and applies as one statement payment. The card "CIB says / app has" check is computed live and only on the newest card SMS, and is skipped when a later manual card entry would make it misleading. Repo examples use made-up digits (the repo is public).
- **Tested:** parser on all 29 real messages (0 unread). In-process API test on a sandbox with a fake clock that replays the messages at their real arrival times: 73/73 (Payroll ends at the bank's figure, CIB Bonus matches CIB; pairs, undo of each kind, person/debt link, subscription match + update, unknown number + remember, USD charge, duplicates, older-than-check, token auth and revoke). Playwright (msedge, 412 px, touch) on a sandbox of the real data: 35/35 (the only console entry is the expected 400 from the duplicate-number test). Live DB fingerprint (77 tables) unchanged.
- **Commit:** this commit (not pushed).
- **Open TODOs:** restart the live server (migrations add `accounts.sms_digits`, `bank_messages` and `auth.db` `sms_tokens`; take dated backups of `finance.db` and `auth.db` first). Then set each account's SMS numbers on the Accounts page, make a token on Bank SMS and set up the iPhone automation. Check the CIB Noon difference the first card SMS will flag (a charge with no SMS, maybe a foreign-currency fee), and accept the Netflix budget update it offers. Earlier TODOs below still stand.

### 2026-11-28: App number keypad with calculator, in-app popups
- **Request:** Replace the partial-pay `prompt()` and every other browser popup. Number fields should show the app's own keypad (not the phone keyboard), with a simple calculator to add up figures and save the total. The user picked design A, "Flat minimal" style, out of 5 clickable mockups, then asked for brackets (`(2+5)/3`), and chose keypad on every device (PC too) and phone key order.
- **Changed:** `static/sheets.js` (new): the keypad sheet (recursive-descent calculator, no `eval`; brackets with auto-close and implicit ×), auto-attached to every `input[type=number]` incl. JS-rendered ones; `askAmount()`, `askText()`, `confirmAction()` (moved from `static/app.js`). `static/style.css` (new section at the end; the toast moves to the top while a sheet is open). `templates/base.html` (loads `sheets.js`, `?v=20261128-keypad`). Budget and Debts partial pay → `askAmount` (preloaded with what's left, "Pay all" chip, "left after this" hint; Debts capped at the balance). Installment note → `askText` (2000 chars). Drafts `confirm()` → `confirmAction`. Every confirm now names its action ("Delete", "Remove", "Reverse" in red; "Settle", "Undo", "Replace"…). `data-unit` on the non-money fields (%, days, months, ×, none), and a label for the cash denomination counts.
- **Why / decisions:** Fields stay `type="number"`, so page code (`.value`, `oninput` previews, `required`) is untouched; the keypad writes only the final number and fires `input` + `change`. `inputmode="none"` keeps the phone keyboard away (Android WebView is Chromium, so no APK change). Rules come from the input's `step`/`min`/`max`/`required` (see §8). The calculator only helps the user type their own figure, in line with "the user enters real amounts". `account.html` keeps its own `askConfirm` modal.
- **Tested:** sandbox, Playwright (msedge) at 412 px with touch and at 1280 px: Budget 35/35, all other pages 57/57 (every number field on 14 pages opens the keypad with a real title and the right unit; debts cap and payment; note save/cancel/clear; drafts negatives and `required`; card previews; cash counts; confirm sheets; toast position; no console errors), desktop keys 9/9. The live DBs' only changes during testing were the user's own entries (checked row by row; no test data there).
- **Commit:** this commit (keypad + popups), pushed to `origin/main` with the earlier unpushed KIBI note commit.
- **Open TODOs:** restart the live server so it serves the new templates with the new `app.js`/`sheets.js` (until then a fresh `app.js` can meet old cached templates). The earlier TODOs below still stand.

### 2026-11-22: Publish to GitHub (public), README, MIT licence
- **Request:** Push the project to `github.com/a-rahmanjrm/AlphaAssets`, overwriting the whole repo; create a README and an MIT licence.
- **Changed:** `README.md` (rewritten: current features, pages, API, first sign-in, data files, Android, security notes), `LICENSE` (new, MIT, © 2026 AbdelRahman Maged), `auth_store.py` (the hard-coded seed admin username and password hash are gone; `seed_admin()` uses `WFA_ADMIN_USER`/`WFA_ADMIN_PASSWORD` or prints a random password), `.gitignore` (+`docs/kibi/screenshots/`; the 15 screenshots were untracked but kept on disk), `KIBI.md`.
- **Why / decisions:** The repo is public. The user chose to keep the screenshots private (real balances and debtor names) and to remove the seed credentials, because the hash was still the live admin password. Both were in the local history, so main was squashed into one root commit (old history on local tag `backup/before-public-squash`). `origin` now points to AlphaAssets. The old origin `alphaassists` was later deleted by the user, and its remote removed. Existing installs are unaffected: the seed runs only when `users` is empty.
- **Tested:** fresh-install sandbox with no DBs: the generated password and the env-var credentials both log in, a wrong password is rejected, and the new admin has `life_plan` 0. The live DB fingerprint was unchanged.
- **Commit:** the squashed root commit on `origin/main`.
- **Open TODOs:** the user should change the admin password (its hash is now only in the local backup tag; it was never pushed to the public repo); remove or replace `QUICKSTART.md` and the other leftovers in §4.

### 2026-11-22: Life plan on/off switch
- **Request:** Make the Life plan (backup and savings waterfall) a per-account on/off preference, since not everyone wants to save that way and it may conflict with the Islamic way of spending money. The user chose per person (not per database), off by default for everyone, including themselves.
- **Changed:** `auth_store.py` (`users.life_plan` column, default 0; `set_life_plan()`); `app.py` (`_life_plan_on()`, `_life_percent()`, `_nav_items_for_life_plan()`, `life_plan` in the template context, `/api/account/life-plan`, `life_plan` flags on `/api/life`, the paycheck split and `/api/next-month`; the dashboard `life` summary is null while off; the paycheck DISC-log note drops "Life" while off); templates `account.html` (switch), `base.html` (`LIFE_PLAN` const), `dashboard.html`, `_paycheck_split.html`, `next_month.html`, `life.html` (waterfall, backup fund and Life-only settings render only while on; page and nav read "Savings" while off).
- **Why / decisions:** Off sets the Life share to 0 (paycheck = donation + expenses) without touching the stored Life % or the backup and savings balances, so switching back restores everything. The Life page stays because it also holds paycheck runs (apply/skip/undo), savings, assets, donation %, pay day and freshness. Undo of a run made while on still returns its Life share. Shared databases: the split follows the person who applies the paycheck.
- **Tested:** sandbox (24 API checks, 28 Playwright UI checks at 412 px, no console errors); the live DB fingerprint was unchanged.
- **Commit:** `9dff549` locally, later squashed into the public root commit (see the next entry).
- **Open TODOs:** restart the live server to apply the change (it adds the `life_plan` column to the live `auth.db`; take a dated `auth.db` backup first); the earlier TODOs below still stand, except the initial commit, which is done.

### 2026-11-22: Initial KIBI
- **Request:** Build KIBI for WFA (full scan, interview, screenshots).
- **Changed:** `KIBI.md` (new), `CLAUDE.md` (new, KIBI pointer block), `docs/kibi/screenshots/*.png` (15 phone-size page captures from a sandbox copy of the real data; the live DB fingerprint was unchanged afterwards), `.gitignore` (new). Git index: `__pycache__/` and `test_draft.db` unstaged, everything else staged for the initial commit.
- **Why / decisions:** The user confirmed the app summary. Preferences recorded in §9: always plan, ask when unclear, brief summaries, commit after each task on `main`, sandbox-check everything, avoid new dependencies, desktop files off-limits. Screenshots use real data at the user's choice, so they contain real balances.
- **Commit:** uncommitted. The initial commit (whole project + KIBI) is staged and waits for the user to configure a git identity; fill in its hash as "Last synced commit" on the next Load.
- **Open TODOs:** make the initial commit once git is configured; remove or archive the leftover contact-form files and `append_*.py`; fix the README Pages table and replace `QUICKSTART.md`; consider keeping the sandbox launcher scripts in the repo (they currently live only in a temporary folder).
