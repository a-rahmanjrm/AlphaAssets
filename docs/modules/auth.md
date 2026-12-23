# auth: accounts, access, privacy (branch `auth`)

## What changed
- Open sign-up (/signup), created `pending`, no database until approved. Role in the request is never read.
- Roles owner/admin/user. Owner = owner of Main if an admin, else lowest-id admin (`AuthStore.ensure_owner`, every start, only if there is none). A unique index allows one owner. `is_admin` stays in step with `role`.
- /account/people (admins): approve, reject, pause, resume, limit, one-time 24 h reset link, delete. Owner also: make/remove admin, action log. Role, reset link and delete ask for the password again.
- Sessions table: device list, log out one or everywhere. Password change ends other sessions AND SMS tokens.
- Recovery codes (8, hashed, shown once), /forgot, /reset/<token>.
- Database limit (default 3) checked in one transaction with the insert. Sharing = invitation (14 days), neutral reply.
- Throttling (`auth_store.throttle`), same-origin check, body limits, headers + CSP, safe `next`, generic 500 with a reference.
- Account deletion, export zip, purge of `_deleted` after 30 days, 0600 files, `backup.py`.
- /privacy, /terms, /agree. Bump `TERMS_VERSION` in features/accounts_auth.py to ask everyone again.

## Files
auth_store.py; app.py (top hooks, error handler, ACCOUNT section); features/accounts_auth.py; backup.py; templates login, signup, forgot, notice, agree, privacy, terms, people, account, `_auth_base`, `_new_password`, `_password_sheet`, `_code_list`, `_delete_account_js`; static/features/accounts.css, .js; tests/test_auth.py, tests/conftest.py.

## Tables (auth.db)
users + role, status, max_workspaces, terms_version, terms_accepted_at; new: sessions, recovery_codes, reset_links, workspace_invites, throttle, auth_log, auth_meta.

## Routes
New: /signup /agree /privacy /terms /forgot /reset/<token> /account/people; /api/account/{sessions, sessions/<id>, recovery-codes, export, delete}; /api/invites, /api/invites/<id>/{accept,decline}; DELETE /api/workspaces/<ws>/invites/<id>; /api/users/<id>/{approve,reject,suspend,restore,limit,reset-link,role}; /api/users/log.
Changed: POST /api/workspaces/<id>/members invites instead of adding; DELETE /api/users/<id> needs {password}. Removed: POST /api/users.

## Environment (all optional)
WFA_HOST, WFA_PORT, WFA_HTTPS=1 (Secure cookies, HSTS, trusts ONE proxy's headers, listens on 127.0.0.1 unless WFA_HOST is set), WFA_CARRIER (company that carries the traffic, e.g. Cloudflare: named on /privacy, asks everyone to accept again), WFA_CONTACT (shown on legal pages), WFA_BACKUP_DIR.

## Before and after deploying
- Everyone is signed out once and asked to accept the terms once (owner too). Old passwords work.
- After upgrading, check on /account/people that the right person is owner, then make recovery codes for the owner. Without codes an owner who forgets the password must be reset on the server:
  `python3 -c "from auth_store import AuthStore; a=AuthStore('../auth.db'); print(a.new_recovery_codes(a.get_user_by_name('NAME')['id']))"` then use /forgot.
- Files already in workspaces/_deleted are erased 30 days after the first start of this version. Move out anything worth keeping.
- backup.py must be scheduled (cron line in its header). Default folder is on the same disk; a different disk is better. Copies are not encrypted.
- Behind a proxy WITHOUT WFA_HTTPS=1, all visitors share one address and one sign-in limit.

## Legal: a lawyer must check
privacy.html and terms.html were written from the code, not by a lawyer. Have them checked against Egypt's Law 151/2020 and its executive regulations, especially: financial data as sensitive data and the form of consent, licence/registration duties for the server operator, breach notice, data about third parties (names in debts), storing data abroad, minors, and the liability wording. The Arabic is a summary only.

## Not done / untested
- Not tried on a real Android phone. MainActivity.kt was read: normal cookies, http, GET download with the cookie; nothing used here conflicts. Its privacy/terms links probably open in the same WebView, so a half-filled sign-up form may be lost on Back.
- HTTPS tested with forwarded headers, not a real Caddy/nginx/Tailscale proxy.
- CSP keeps 'unsafe-inline' (every page uses inline handlers), so it doesn't stop injected scripts by itself. Audit #1 still depends on esc() in the other pages.
- Google Fonts is still loaded (disclosed in the policy). Self-hosting Manrope would remove it.
- No read-only sharing role; databases on disk are not encrypted; open databases are not closed when idle.
- Existing weak passwords are not forced to change. The sign-up page does reveal that a name is taken (rate limited).
