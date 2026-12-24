# Server part for the native apps

What the WFA server does for the native apps ([iOS prompt](ios-prompt.md), [Android prompt](android-prompt.md)). In the
code since 2026-12-24. The calls themselves are in [api-contract.md](api-contract.md), sections 2 and 3; the code is in
`features/mobile.py`, `features/accounts_auth.py` (next to the web pages for signing in and up) and `app.py`
(`load_user_and_workspace`); the tests are in `tests/test_mobile.py`.

## What it adds, and why

| Addition | Why |
|---|---|
| `POST /api/mobile/login`, `/logout` | An app keeps the session's token itself; it doesn't live in a cookie. Same rules as the web sign-in: the code of two-step sign-in, the slowing-down (`known` is the app's form of the `wfa_known` cookie), the list of devices. |
| `GET /api/mobile/welcome`, `POST …/signup`, `…/agree`, `…/forgot`, `…/reset` | The apps open no web pages, so the same steps exist without a browser. The rules are shared with the web pages, and the legal texts are read out of `privacy.html` and `terms.html`: there is one text to keep. |
| `Authorization: Bearer <token>` on `/api/` calls | The same session as the web's, so "Signed-in devices" and signing out elsewhere just work. Web pages don't accept it. |
| `X-Workspace` header | The active database is stored per person, on the server. A change that waited on the phone could land in another database after a switch on the web. With the header, every call names its own. |
| `Idempotency-Key` header, table `sent_changes` | A phone can't know whether a change arrived when the connection breaks. With a key, sending again gives the first answer and counts once. Kept for 7 days. Calls about the account, signing in and keys aren't kept (`NOT_KEPT`): a repeat of those runs again. |
| `ETag` on every GET with a token | The apps keep a copy of every screen's answer. One that didn't change comes back as 304 without a body, which saves mobile data. |
| `GET /api/mobile/start` | Everything before the first screen: person, databases, colors, navigation, switches. |
| `GET /api/mobile/summary` | About 800 bytes for widgets, tiles and watches. |
| `PUT /api/mobile/look`, column `users.app_look` | The colors a person chose for the app, so their other devices follow. The web pages keep their own theme. |
| `{"to": true\|false}` on three tick calls | "Tick this" sent twice stays ticked. Without `to` they still flip, so the web pages don't change. |
| SMS key for `iphone`, and `iphone_token` in `GET /api/bank-sms` | The iPhone app gets its own key, so the old Shortcut keeps working, and it may say when a message arrived. |
| `code` in some refusals | Apps can tell `terms`, `two_step`, `two_step_setup`, `no_workspace`, `pending` and the retry cases apart without reading sentences. |

The person's whole data as files, for a copy on the phone, was already there: `GET /api/account/export`.

## Things to keep when you change it

- `mobile` stays **last** in `MODULE_NAMES`. Its `before_request` then runs after the hook in `app.py` that finds the person
  and takes the write lock. That is what makes "sent twice at the same moment" count once.
- Keep the lock order written in `_money_change()`'s docstring: write lock, SMS lock, billing lock, database. Every test
  checks it (`tests/conftest.py`).
- A refused change (anything but 2xx) frees its key: nothing was saved, so the same change may be tried again.
- A key whose change never finished answers `503 still_saving` for two minutes, then `422 outcome_unknown`. It is never run
  again by itself: the person looks at the list and decides.
- `mobile.py` works out no money. The summary uses the same functions as the dashboard, and a test compares the two.
- New public routes must be added to `PUBLIC` in `tests/test_access.py`, or its walk through every route fails.
- Wrong codes, sign-ups and recovery codes from the app and from the web pages count together. Keep it that way, or the app
  becomes a second set of tries.
- `privacy.html` and `terms.html` may use only headings (`h2`), paragraphs, list items, `strong` and links: the app shows
  nothing else. A test compares the app's text with the pages, word for word.
- If another "do this first" page joins the terms and two-step sign-in, give its 409 a `code` too.

## The public address

Phones and watches need `https://`: iOS refuses plain HTTP to an IP address by default, and a sign-in token shouldn't
travel in the open. A public address also lets a watch reach the server by itself, without a VPN app. The scripts for it are
in this repository. The owner runs them once on the server, as root, in this order:

1. `bash deploy/secure.sh` encrypts the databases and backs them up every night. It shows a key once. Without a copy of it
   outside the server, neither the data nor the backups can be opened again. `--check` shows what is already done.
2. In the web app: Account > Two-step sign-in, for the owner. The next script refuses to start without it.
3. `bash deploy/go-public.sh app.example.com`, with the owner's own domain. It needs that domain at Cloudflare and the token
   of a tunnel, and says what to do at each step. `--undo` goes back.
4. In Cloudflare, leave **Bot Fight Mode** off, and put no other challenge on this address. An app can't answer one, and
   that mode can't be told to leave the app alone ([Cloudflare's page](https://developers.cloudflare.com/bots/get-started/bot-fight-mode/)).

**What changes that day:** the old `http://…:5050` address stops working on other devices. Change it in the iPhone Shortcut
and in the old Android app (there with `https://` in front), and sign in again in the browsers. Everyone is asked once to
accept the terms again, because Cloudflare now carries the traffic and could read it.

Then check that `https://<address>/api/mobile/welcome` answers with `"app": "AlphaAssets"`.

## Left out on purpose

Push messages from the server (the phones check by themselves and use local notifications), refresh tokens (a session
lasts 31 days without use, 180 at most), and any new way to work out a figure.
