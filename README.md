# AlphaAssets WFA

A self-hosted personal finance web app. It answers one question at a glance: **how much can I actually spend right now?** It runs on your own PC with Flask and SQLite. Phones reach it through a small Android app or as a PWA, ideally over [Tailscale](https://tailscale.com). Amounts are shown in Egyptian pounds (EGP).

WFA can share its main database (`finance.db`) with the older AlphaAssets desktop app.

## Features

- **Free to spend (DISC in the code):** one number for what is free to spend. It is your banks, cash and money owed to you, minus card statements, money you owe, and unpaid budget items, installments and donations. Every change is logged with before and after values.
- **Paycheck flow:** type the paycheck and your real balance after it. The month's first paycheck runs a quick check that every balance is up to date, starts a new budget month and opens a donation month. More than one paycheck per month is supported, and any split can be undone.
- **Donations:** a monthly target, either a fixed amount or a percentage of the paycheck, with history.
- **Life plan (optional, off by default):** each person can switch it on from the Account page. When on, a share of each paycheck (after the donation) fills a backup fund up to 3× your paycheck, then 6×, then savings. When off, a paycheck goes to the donation and then your expenses.
- **Credit cards:** several cards, each with its own limit and statement day. Card installments are billed automatically on the statement day.
- **Bank SMS (CIB):** paste CIB alerts, or let an iPhone Shortcut send each one as it arrives. Clear alerts are recorded on their own: card charges, refunds and payments, debit card payments and refunds, InstaPay in and out, transfers out. Bank balances follow the bank's figure in the SMS, and cards follow its available limit (this catches fees that never get an SMS). Anything older than your last balance check counts as already in it. A card number someone else uses, such as a supplementary card, puts every charge on that person's debts. Money in from someone who owes you pays their debt. Only money in that may be your paycheck, foreign-currency charges and unknown card numbers wait for you. Subscription charges mark their budget item paid.
- **Budget** checklist with partial payments, plus a **Next month** plan that shows the paycheck you'll need.
- **Debts by person** (who owes you and whom you owe, with a report to send by WhatsApp), **installment plans**, **goals** with treats and an emergency fund, an optional **marriage planner**, savings and an assets inventory.
- **Any bank's messages:** a very small language model on your own server reads what the CIB rules can't. Every figure must appear in the message itself, and nothing leaves the server.
- **Banks:** pick your bank and its published fees and minimum balance are filled in, with source and date. 138 banks of Egypt, the Gulf and the world show their own icon, found by who sends their messages.
- **Loans and financing:** what a loan really costs, compounding, a payoff plan, and why interest is ربا.
- **Spending, reports and a progress score**, with suggestions from your own figures.
- **Alerts:** limits you set yourself, bills due, an إسراف guard, and "Can I buy this?".
- **The wallet** first: every account and card in its slot, what is free to spend, what needs a look and what to pay next.
- Activity logs and CSV exports.
- Open sign-up with approval by the owner, up to 3 databases per person, sharing by invitation, colours of your own (the same on the website and in the app) and up to two buttons of your own in the bar.
- Works on phones and desktops, and installs as a PWA. An Android app (a Kotlin WebView wrapper) is included, and a fully native one is being built in [`native/android/`](native/android/README.md).
- Speaks English, Arabic (right to left) and Spanish. Each person picks their own; digits stay 0 to 9.

## Requirements

- Python 3.10 or later (developed on 3.14)
- pip

The only Python dependency is Flask.

## Setup and run

```powershell
python -m venv .venv
.\.venv\Scripts\Activate.ps1          # macOS / Linux: source .venv/bin/activate
python -m pip install -r requirements.txt
python app.py
```

Open **http://localhost:5050**. The server listens on port `5050` on all network interfaces, with debug mode off.

### First sign-in

On a brand-new install the app creates one admin account:

- Username: the `WFA_ADMIN_USER` environment variable, or `admin`.
- Password: the `WFA_ADMIN_PASSWORD` environment variable. If it isn't set, the app generates a random password and **prints it once in the console**.

Sign in and change the password on the **Account** page. Both variables are only read when no users exist yet.

| Environment variable | Purpose |
| --- | --- |
| `WFA_SECRET_KEY` | Session signing key. If unset, a key is generated and saved to `../.wfa_secret_key`. |
| `WFA_ADMIN_USER`, `WFA_ADMIN_PASSWORD` | First admin account (first run only). |

## Data files

The app keeps its data in the **parent** folder of this one (for example `AlphaAssets/` when the code is in `AlphaAssets/WFA/`), so the code folder never holds personal data:

| File | Contents |
| --- | --- |
| `finance.db` | The **Main** database (shared with the desktop app) |
| `auth.db` | Users, databases, sharing and colours |
| `workspaces/*.db` | Other databases, created with **Start fresh database** or for new users |
| `workspaces/_deleted/` | Deleted databases (erased 30 days after deletion) |
| `.wfa_secret_key` | Session signing key, unless `WFA_SECRET_KEY` is set |

Each database is created and migrated automatically the first time it is opened. Back up `finance.db` regularly. If you also use the desktop app, avoid writing from both apps at the same time.

## Users and databases

Every page requires a login. Each database ("workspace") is a separate SQLite file. On the **Account** page you can:

- **Start fresh database:** create an empty database and switch to it. Older ones are kept.
- **Open:** switch the database the whole app works on.
- **Share:** give another user full access to one of your databases. They can leave it later, or you can remove them.
- **Rename / Delete:** owner only. The Main database can't be deleted.
- **Life plan:** turn the backup and savings waterfall on or off for yourself.
- **Colors** and **the five buttons:** choose colours, light or dark, and up to 2 pages of your own next to Wallet, + and Menu.
- **People** (admins only): approve, pause or remove people and set their database limit. Only the owner can make someone an admin; nobody can sign up as one.

## Pages

| Page | URL | Purpose |
| --- | --- | --- |
| Dashboard | `/dashboard` | DISC, balances, cards, budget/donation/next-month rings, goals; add a paycheck |
| Credit Cards | `/credit-card` | Card balance, expected statement, pay statement, transactions |
| Accounts | `/accounts` | Add, edit or archive bank accounts and cards; the numbers their SMS use, and who uses each card |
| Budget | `/budget` | Monthly checklist with partial payments and cycle settings |
| Next Month | `/next-month` | Plan next month and see the paycheck you'll need |
| Debts | `/debts` | People, what they owe you and what you owe them |
| Installments | `/installments` | Installment plans, card billing and payments |
| Donations | `/donations` | Monthly donation target and history |
| Goals | `/bucket-list` | Goals, treats and the emergency fund |
| Life / Savings | `/life` | Paycheck history, savings and assets; with the Life plan on, also the waterfall and backup fund |
| Marriage | `/marriage` | Marriage planner: purchases, contributions, monthly savings |
| Log | `/disc-log` | DISC change log and per-area histories |
| Spending | `/spending` | Everything you spent, by category |
| Loans | `/loans` | Loans, real cost, payoff plan |
| Alerts | `/alerts` | Alerts, limits, Can I buy this? |
| Reports | `/reports` | Reports, suggestions, progress score |
| Bank SMS | `/bank-sms` | CIB alerts: waiting, recorded and ignored; paste box; iPhone Shortcut setup |
| Account | `/account` | Databases, sharing, Life plan, colours, password, users |

`/` redirects to the dashboard.

## API overview

The pages are thin. Each one loads JSON from `/api/...`:

- `/api/dashboard...`: dashboard data; set bank, card and cash balances; add a paycheck
- `/api/paycheck/...`: pre-check, split preview, apply, skip, undo
- `/api/life...`, `/api/savings`, `/api/assets...`: Life plan, savings and assets
- `/api/cc/...`, `/api/accounts...`: cards, transactions, statements, accounts
- `/api/budget...`, `/api/next-month...`: budget checklist and next-month plan
- `/api/persons...`, `/api/debt-transaction...`: people and the debt ledger
- `/api/installments...`, `/api/donations...`, `/api/bucketlist...`, `/api/marriage...`
- `/api/disc-log`, `/api/log/...`, `/api/export/...`: history and CSV exports
- `/api/bank-sms...`: bank SMS inbox (paste, apply, undo, ignore) and the Shortcut token; `/api/bank-sms/ingest` takes a token instead of a session
- `/api/account/...`, `/api/users...`, `/api/workspaces...`: password, bottom bar, Life plan, users, databases, sharing

Finance endpoints act on the signed-in user's active database. Without a session they return `401`. Validation errors return `{"error": "..."}` with status 400 or 422.

## Android app

`android/` contains a small Kotlin app that opens the web app full screen. It stores no finance data. It connects to the server on your PC, so the phone, the browser and the desktop app all see the same databases, and web changes show up without rebuilding the app.

A fully native app is being built in [`native/android/`](native/android/README.md). It shows no web page, works without a connection, keeps an encrypted copy of your data on the phone, and lets you choose its colors. Ready so far: every page of the web app, reading bank messages on the phone as they arrive, reminders, and English, Arabic and Spanish. It will replace the first app once it has proved itself with real messages. How to build it is in its README.

### Encrypting and locking down a server

`bash deploy/secure.sh` on the server encrypts every database and backup (SQLCipher, AES-256), limits what the app can touch, and backs up every night. It shows a key once: **without it nobody can open your data, so keep a copy off the server.** `--check` lists what is and isn't protected. Each person can add two-step sign-in under Account; admins must have it on a public address.

### Opening it from any browser

`bash deploy/go-public.sh app.example.com` on the server puts the app at your own address with HTTPS, through a Cloudflare Tunnel: no router ports, no VPN for visitors. It needs a domain on Cloudflare and a tunnel's token. `--undo` goes back to the home network. Cloudflare can technically read the traffic, and the privacy page says so.

For private use only, keep it on your own network or a VPN such as Tailscale, at `http://<server>:5050`.

### Build and install the first app

Requirements: JDK 17 and the Android SDK (Android Studio installs it; the build finds it through `android/local.properties` or `ANDROID_HOME`).

```powershell
cd android
.\gradlew.bat assembleDebug
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

Or open `android/` in Android Studio and press **Run**.

### Using the first app

- On first launch, enter the server address, for example `https://app.example.com` or `my-pc:5050`.
- To change the server later, long-press the app icon and choose **Server settings**, or tap **Change server** on the "Can't reach AlphaAssets" screen.
- Sessions last 31 days. Pull down to refresh. CSV exports go to **Downloads**. The status bar follows your colours.

The web app also installs as a PWA: in Chrome on the phone, choose **⋮ → Add to Home screen**.

## Project layout

```text
WFA/
├── app.py                 # Flask pages, JSON API, paycheck flow, CSV exports
├── db_manager.py          # SQLite schema, migrations and data operations (one DB per workspace)
├── auth_store.py          # Users, databases (workspaces), sharing
├── palette.py             # The colours of the website, the same as in the app
├── themes.py              # The pages, the five buttons and the menu
├── bank_sms.py            # Reads CIB SMS alerts (English and Arabic) into fields
├── marriage_template.py   # Starter checklist for the marriage planner
├── requirements.txt
├── templates/             # One Jinja page per screen (each with its own script), partials start with _
├── static/                # app.js (shared helpers), style.css, PWA manifest and icons
├── docs/                  # bank-sms-events.md: the event every SMS reader returns
├── native/android/        # Native Android app (being built)
└── android/               # Android WebView app, until the native one replaces it
```

## Tests, backup and deploy

- Tests: `python3 -m pip install pytest`, then `python3 -m pytest tests -q`.
- Backup: `python3 backup.py` (schedule it; see its header).
- Upgrade a server safely: `deploy/go-live.sh` backs up, tries the new version on a copy, deploys, and rolls back on failure.
- Nightly updates of every service, set up on the server: `deploy/install-updates.sh`. Then `update-services check`, `update-services`, `update-services report`.
- A service that isn't in git yet: make an empty private GitHub repository, then `bash deploy/connect-github.sh /opt/its-folder owner/repo` on the server.
- Bank message reader: `deploy/llm/install-llm.sh`, then `deploy/llm/llm_selftest.py`.

## Security notes

- Passwords are hashed (Werkzeug). Without `WFA_HTTPS=1` the app speaks **plain HTTP** on all interfaces: keep that on a trusted network. For the internet use `deploy/go-public.sh`; never forward port 5050 on the router.
- Personal data lives only in the SQLite files in the parent folder. `*.db` files are git-ignored.
- `/api/bank-sms/ingest` is the one endpoint that works without a session: it needs the Bank SMS token (only a hash is stored; make a new one or disconnect it on the Bank SMS page).

## License

[MIT](LICENSE) © 2026 AbdelRahman Maged
