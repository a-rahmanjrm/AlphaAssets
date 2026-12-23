# Server part for the native apps

Both native apps ([iOS prompt](ios-prompt.md), [Android prompt](android-prompt.md)) talk to the WFA server that already
runs. It needs a few additions first. They are done **once**, by whichever app is built first. The code is ready in
[server/server.patch](server/server.patch).

**Already done?** If `features/mobile.py` exists, run `python -m pytest tests/test_mobile.py -q` and go back to the prompt.

**State on 2026-12-24:** tried in a copy of commit `2fa44ad`, not on the real server. Its 14 tests pass, also on encrypted
databases, and the rest of the suite gives the same results as without it: on Windows four tests in `test_auth.py` fail
(they check Linux file permissions) and seven in `test_two_step.py` can't clean up after themselves.

## What to do

1. Read `KIBI.md` and follow its working rules: show the owner this plan and get their OK before changing code; never
   touch the live databases while testing.
2. Ask the owner whether the "Fix first" group in their private list of server fixes is done. If not, do that first.
3. Apply the patch from the repository's root:

   ```
   git apply --check docs/native/server/server.patch
   git apply docs/native/server/server.patch
   ```

   If the code has moved on and it doesn't fit, use `git apply --3way` and settle each conflict by the notes below.
4. Run `python -m pytest tests/test_mobile.py tests/test_access.py -q`, then the whole suite.
5. Update `KIBI.md`, commit, push and deploy the way KIBI's Working Preferences say.
6. If the server isn't public yet, go through "The public address" below with the owner. Then check that
   `https://<address>/api/mobile/start` answers 401 with JSON.

## What it adds

| Addition | Why |
|---|---|
| `POST /api/mobile/login`, `/logout` | An app keeps the session's token itself; it doesn't live in a cookie. Same rules as the web sign-in: the code of two-step sign-in, the slowing-down (`known` is the app's form of the `wfa_known` cookie), the list of devices. |
| `Authorization: Bearer <token>` on `/api/` calls | The same session as the web's, so "Signed-in devices" and signing out elsewhere just work. Web pages don't accept it. |
| `X-Workspace` header | The active database is stored per person, on the server. A change that waited on the phone could land in another database after a switch on the web. With the header, every call names its own. |
| `Idempotency-Key` header, table `sent_changes` | A phone can't know whether a change arrived when the connection breaks. With a key, sending again gives the first answer and counts once. Kept for 7 days. |
| `GET /api/mobile/start` | Everything before the first screen: person, databases, theme, navigation, switches. |
| `GET /api/mobile/summary` | About 800 bytes for widgets, tiles and watches, with an `ETag`. |
| `POST /api/mobile/web-link`, `GET /m/<once>` | Opens a web page inside the app, signed in, until that screen is native. |
| `{"to": true\|false}` on three tick calls | "Tick this" sent twice stays ticked. Without `to` they still flip, so the web pages don't change. |
| SMS key for `iphone`, and `iphone_token` in `GET /api/bank-sms` | The iPhone app gets its own key, so the old Shortcut keeps working, and it may say when a message arrived. |
| `code` in some refusals | Apps can tell `terms`, `two_step`, `two_step_setup`, `no_workspace`, `pending` and the retry cases apart without reading sentences. |

## Things to keep when you change it

- `mobile` stays **last** in `MODULE_NAMES`. Its `before_request` then runs after the hook in `app.py` that finds the person
  and takes the write lock. That is what makes "sent twice at the same moment" count once.
- Keep the lock order written in `_money_change()`'s docstring: write lock, SMS lock, billing lock, database.
- A refused change (anything but 2xx) frees its key: nothing was saved, so the same change may be tried again.
- A key whose change never finished answers `503 still_saving` for two minutes, then `422 outcome_unknown`. It is never run
  again by itself: the person looks at the list and decides.
- One-time page links live in memory. That is right while the server is one process. With more than one they need a table.
- `mobile.py` works out no money. The summary uses the same functions as the dashboard, and a test compares the two.
- New public routes must be added to `PUBLIC` in `tests/test_access.py`, or its walk through every route fails.
- Wrong codes from the app and from the web page count together (`code:<user id>`). Keep it that way, or the app becomes a
  second set of tries.
- If another "do this first" page joins the terms and two-step sign-in, give its 409 a `code` too, and let
  `api_mobile_web_link` through.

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

## Left out on purpose

Push messages from the server (the phones check by themselves and use local notifications), refresh tokens (a session
lasts 31 days without use, 180 at most), and any new way to work out a figure.
