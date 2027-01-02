"""Accounts and access: sign-up, sign-in, roles, approval, invitations, the
privacy and terms pages, account deletion and export, and the request checks
that protect all of it. The data lives in auth_store.py (auth.db).

Roles: one owner (chosen once by AuthStore.ensure_owner), admins the owner picks,
and users. Nothing a request says about roles is read, except on the owner-only
role route, which also asks for the owner's password.
"""
import csv
import hashlib
import io
import ipaddress
import json
import math
import os
import re
import tempfile
import time
import zipfile
from datetime import datetime
from pathlib import Path
from urllib.parse import urlsplit

from flask import (
    current_app, g, jsonify, redirect, render_template, request, send_file, session, url_for,
)
from itsdangerous import BadSignature, URLSafeSerializer
from werkzeug.serving import WSGIRequestHandler

import palette
import two_step
import vault
from auth_store import TERMS_OPERATOR
from features import phones, shared_debts
from vault import sqlite3

# Change this when privacy.html or terms.html changes in a way people should know
# about: everyone is asked to accept again before they carry on.
TERMS_VERSION = "2026-12-27"
# The company whose network carries visitors to this server (deploy/go-public.sh
# sets it). The privacy page names it, and everyone accepts again once.
CARRIER = os.environ.get("WFA_CARRIER", "").strip()
if CARRIER:
    TERMS_VERSION += f", through {CARRIER}"

DELETED_KEEP_DAYS = 30
OWNER_PHONE_SHOWN = "owner_phone_shown"    # new people see the owner's number, to confirm theirs by WhatsApp
MAX_PENDING = 200               # stops a flood of sign-ups filling the server
PUBLIC_ENDPOINTS = {"login", "login_code", "signup", "forgot", "reset_link", "privacy", "terms",
                    "api_mobile_welcome", "api_mobile_login", "api_mobile_signup", "api_mobile_forgot", "api_mobile_reset"}

MB = 1024 * 1024
MAX_BODY = MB                   # 200 pasted bank SMS are well under half of this
SMALL_BODY = 16 * 1024          # sign-in and account forms
SMS_BODY = 64 * 1024            # one SMS from a phone
MAX_DATABASE = 200 * MB
SMS_PER_10_MIN = 600            # a phone catching up on a month of messages fits

USERNAME_RE = re.compile(r"[a-z0-9_.]{3,30}")
USERNAME_RULES = "Use 3 to 30 characters: small English letters, numbers, dots and underscores"
RESERVED_NAMES = {
    "admin", "administrator", "owner", "root", "system", "support", "help", "security", "staff",
    "moderator", "alphaassets", "alpha_assets", "wfa", "official", "service", "server", "bank",
}
PASSWORD_MIN, PASSWORD_MAX = 10, 200
PASSWORD_RULES = f"At least {PASSWORD_MIN} characters. Not a common password, not only numbers, and without your username."
# Compared after lower-casing and dropping digits and symbols from both ends, so
# "Password2026!" counts as "password".
COMMON_WORDS = {
    "password", "passw0rd", "p@ssword", "p@ssw0rd", "passpass", "passwordpassword", "mypassword",
    "qwerty", "qwertyuiop", "qwertyqwerty", "asdfghjkl", "asdfgh", "zxcvbnm", "qazwsxedc", "qazwsx",
    "1q2w3e4r5t", "q2w3e4r5t", "q1w2e3r4t5y", "abcdefghij", "abcdef", "abcd", "abc", "iloveyou",
    "letmein", "welcome", "welcomewelcome", "admin", "administrator", "changeme", "secret", "football",
    "monkey", "dragon", "sunshine", "princess", "superman", "batman", "trustno", "whatever", "computer",
    "internet", "master", "login", "test", "testtest", "alphaassets", "finance", "money", "egypt",
    "cairo", "alahly", "ahly", "zamalek", "mohamed", "ahmed", "mahmoud", "mostafa", "habibi", "bismillah",
    "alhamdulillah", "allah", "allahuakbar", "mypasswordis", "facebook", "samsung", "liverpool",
}


def _on(name: str) -> bool:
    return os.environ.get(name, "").strip().lower() in ("1", "true", "yes", "on")


# ── Set-up and server ────────────────────────────────────────────────────────

def configure(app) -> None:
    """Called once by app.py, before anything else uses the app."""
    app.config["MAX_CONTENT_LENGTH"] = MAX_BODY
    if _on("WFA_HTTPS"):
        # A proxy on this machine (cloudflared, Caddy, nginx) handles HTTPS and
        # says who the visitor is. Only trusted when this is set.
        from werkzeug.middleware.proxy_fix import ProxyFix
        app.wsgi_app = ProxyFix(app.wsgi_app, x_for=1, x_proto=1, x_host=1)
        app.config["SESSION_COOKIE_SECURE"] = True
    app.after_request(_security_headers)


class _QuietHandler(WSGIRequestHandler):
    server_version, sys_version = "AlphaAssets", ""


def serve(app) -> None:
    """Run the server: one process (locks and open databases are per process).

    WFA_HOST, WFA_PORT and WFA_HTTPS=1 are optional; without them it listens on
    0.0.0.0:5050 over plain HTTP. With WFA_HTTPS only this machine can connect
    unless WFA_HOST says otherwise, because the proxy's headers are trusted.
    """
    https = _on("WFA_HTTPS")
    host = os.environ.get("WFA_HOST", "").strip() or ("127.0.0.1" if https else "0.0.0.0")
    port = int(os.environ.get("WFA_PORT", "").strip() or 5050)
    try:
        import waitress
    except ImportError:
        app.run(host=host, port=port, debug=False, request_handler=_QuietHandler)
        return
    print(f"[WFA] Serving on http://{host}:{port} (waitress)", flush=True)
    waitress.serve(app, host=host, port=port, threads=8, ident="AlphaAssets",
                   max_request_body_size=2 * MB, clear_untrusted_proxy_headers=not https)


# Inline scripts and onclick= are used on every page, hence 'unsafe-inline'. The
# rest still stops scripts from, and data going to, any other site.
CSP = "; ".join((
    "default-src 'self'", "script-src 'self' 'unsafe-inline'",
    "style-src 'self' 'unsafe-inline'", "font-src 'self'",
    "img-src 'self' data: blob:", "connect-src 'self'", "object-src 'none'", "base-uri 'none'",
    "form-action 'self'", "frame-ancestors 'none'",
))


def _security_headers(response):
    h = response.headers
    h.setdefault("Content-Security-Policy", CSP)
    h.setdefault("X-Frame-Options", "DENY")
    h.setdefault("X-Content-Type-Options", "nosniff")
    # Not "no-referrer": browsers would then send "Origin: null" with our own forms.
    h.setdefault("Referrer-Policy", "same-origin")
    h.setdefault("Permissions-Policy", "camera=(), microphone=(), geolocation=()")
    if request.endpoint != "static":
        h["Cache-Control"] = "no-store"
    if request.is_secure and current_app.config["SESSION_COOKIE_SECURE"]:
        h.setdefault("Strict-Transport-Security", "max-age=31536000")
    return response


# ── Checks on every request (called from app.py's before_request) ────────────

def _refuse(message: str, status: int):
    if request.path.startswith("/api/"):
        return jsonify({"ok": False, "error": message}), status
    return render_template("notice.html", title="That didn't work", text=message), status


def too_many(wait: int):
    minutes = math.ceil(wait / 60)
    when = f"{wait} seconds" if wait < 90 else f"{minutes} minutes" if minutes < 90 else f"{math.ceil(minutes / 60)} hours"
    return _refuse(f"Too many tries. Please wait {when} and try again.", 429)


def _same_origin() -> bool:
    """Was this request made by our own page? Browsers say so in these headers and
    pages can't fake them. A client that sends none of them isn't a browser, so
    it holds no one's cookie by accident."""
    site = request.headers.get("Sec-Fetch-Site")
    if site:
        return site in ("same-origin", "none")
    source = request.headers.get("Origin") or request.headers.get("Referer")
    return not source or urlsplit(source).netloc.lower() == request.host.lower()


_sms_seen: dict[int, tuple[float, int]] = {}


def sms_flood(token_id: int) -> bool:
    """More than SMS_PER_10_MIN messages with one token? Kept in memory only.
    Called with the stored token's id once it is known to be good: counting what
    the request says would let extra spaces, or a flood of made-up tokens, start
    the count over."""
    now = time.time()
    start, count = _sms_seen.get(token_id, (now, 0))
    if now - start > 600:
        start, count = now, 0
    _sms_seen[token_id] = (start, count + 1)
    return count >= SMS_PER_10_MIN


def database_full(db_file: str) -> bool:
    """A person's records take a few MB. Past MAX_DATABASE nothing more can be added
    (deleting still works), so one account can't fill the server's disk."""
    try:
        return os.path.getsize(db_file) > MAX_DATABASE
    except OSError:
        return False


def visitor() -> str:
    """The address that limits count. A home or phone gets a whole IPv6 /64, so all
    of it is one visitor."""
    address = request.remote_addr or ""
    try:
        ip = ipaddress.ip_address(address.partition("%")[0])
    except ValueError:
        return address
    if ip.version == 6 and ip.ipv4_mapped is None:
        return str(ipaddress.ip_network((ip, 64), strict=False))
    return address


def check_request():
    """A refusal, or None. Runs before sign-in is looked at."""
    if current_app.config["SESSION_COOKIE_SECURE"] and request.headers.get("X-Forwarded-Proto") == "http":
        # Typed without https. Sign-in can't work there, so move to the safe address.
        return redirect(request.url.replace("http://", "https://", 1), 308)
    if request.method in ("GET", "HEAD", "OPTIONS"):
        return None
    size = request.content_length or 0
    if request.endpoint == "api_bank_sms_ingest":   # a phone with a token, not a browser
        if size > SMS_BODY:
            return _refuse("That message is too long", 413)
        return None
    if not _same_origin():
        return _refuse("This request came from another site, so it was not carried out.", 403)
    small = request.endpoint in PUBLIC_ENDPOINTS or request.path.startswith(
        ("/agree", "/api/account", "/api/users", "/api/invites", "/api/workspaces"))
    if size > (SMALL_BODY if small else MAX_BODY):
        return _refuse("That is too much text to send at once", 413)
    return None


TERMS_FREE_ENDPOINTS = {"agree", "logout", "api_account_delete", "api_account_export", "api_mobile_agree", "api_mobile_logout"}


def terms_gate(user):
    """Send someone who hasn't accepted the current terms to /agree (once per version)."""
    if user["terms_version"] in (TERMS_VERSION, TERMS_OPERATOR) or request.endpoint in TERMS_FREE_ENDPOINTS:
        return None
    if request.path.startswith("/api/"):
        # 409 makes the page's api() go to /account, which lands on /agree.
        return jsonify({"ok": False, "code": "terms",
                        "error": "Please open the app again and accept the updated terms"}), 409
    return redirect(url_for("agree", next=request.full_path.rstrip("?") if request.method == "GET" else None))


TWO_STEP_FREE_ENDPOINTS = TERMS_FREE_ENDPOINTS | {"account_two_step", "api_two_step_start", "api_two_step_confirm"}


def must_use_two_step(user, for_all: bool) -> bool:
    """Admins can reach other people's accounts, so on a public server they need it."""
    return for_all or (user["role"] != "user" and current_app.config["SESSION_COOKIE_SECURE"])


def two_step_gate(user, auth):
    """Send someone who has to set up two-step sign-in, and hasn't, to do so."""
    if user["totp_secret"] or request.endpoint in TWO_STEP_FREE_ENDPOINTS or not must_use_two_step(user, auth.two_step_for_all()):
        return None
    if request.path.startswith("/api/"):
        return jsonify({"ok": False, "code": "two_step_setup",
                        "error": "Please open the app again and set up two-step sign-in"}), 409
    return redirect(url_for("account_two_step"))


PHONE_FREE_ENDPOINTS = TWO_STEP_FREE_ENDPOINTS | {"account_phone"}


def phone_gate(user):
    """Everyone has a phone number: whoever has none yet is asked for it once, on the next page they
    open. Only pages ask. An app that doesn't know the question must go on saving what is entered."""
    if user["phone"] or request.endpoint in PHONE_FREE_ENDPOINTS or request.path.startswith("/api/") or request.method != "GET":
        return None
    return redirect(url_for("account_phone", next=request.full_path.rstrip("?")))


def whatsapp_code(auth, user) -> str:
    """A link that opens WhatsApp at the owner with this person's code written, so that the owner
    sees which number it comes from. "" when there is nothing to confirm, or the owner doesn't
    show their number."""
    if not user["phone"] or user["phone_confirmed"] or auth.get_meta(OWNER_PHONE_SHOWN, "0") != "1":
        return ""
    owner = auth.owner()
    if not owner or not owner["phone"]:
        return ""
    return phones.whatsapp(owner["phone"], f"AlphaAssets: my code is {user['phone_code']} ({user['username']})")


def phone_of(auth, user) -> dict:
    """What a page or the app needs to know about this person's own number. *shown* is only the owner's:
    whether new people see it."""
    return {"phone": phones.show(user["phone"]), "confirmed": bool(user["phone_confirmed"]), "findable": bool(user["findable"]),
            "whatsapp": whatsapp_code(auth, user),
            "shown": auth.get_meta(OWNER_PHONE_SHOWN, "0") == "1" if user["role"] == "owner" else None}


# ── Small helpers ────────────────────────────────────────────────────────────

def safe_next(target: str | None) -> str:
    """*target* if it is a page of this app, else the dashboard. Browsers drop tabs
    and newlines and read "\\" as "/", so any of those could lead elsewhere."""
    if (target and target.startswith("/") and not target.startswith("//")
            and "\\" not in target and target.isprintable()):
        parts = urlsplit(target)
        if not parts.scheme and not parts.netloc:
            return target
    return url_for("dashboard")


def username_problem(username: str) -> str | None:
    """Rules for new usernames. Existing ones keep working as they are."""
    if not USERNAME_RE.fullmatch(username):
        return USERNAME_RULES
    return None


def password_problem(password: str, username: str) -> str | None:
    """Rules for new passwords. Existing ones keep working as they are."""
    if len(password) < PASSWORD_MIN:
        return f"Use at least {PASSWORD_MIN} characters"
    if len(password) > PASSWORD_MAX:
        return f"Use at most {PASSWORD_MAX} characters"
    lowered = password.lower()
    if password.isdigit():
        return "Use more than numbers: add some letters or words"
    if len(set(lowered)) < 5:
        return "That password repeats itself too much"
    if len(username) >= 3 and username.lower() in lowered:
        return "Don't put your username in your password"
    core = re.sub(r"^[\W\d_]+|[\W\d_]+$", "", lowered)
    if core in COMMON_WORDS or lowered in COMMON_WORDS:
        return "That is one of the most common passwords. Try three or four random words"
    return None


def device_name(user_agent: str) -> str:
    """"Chrome on Android": enough to recognise a device, without keeping the full text."""
    system = next((name for mark, name in (
        ("iPhone", "iPhone"), ("iPad", "iPad"), ("Android", "Android"), ("Windows", "Windows"),
        ("Mac OS", "Mac"), ("Linux", "Linux")) if mark in user_agent), "")
    browser = next((name for mark, name in (
        ("AlphaAssetsAndroid", "AlphaAssets app"), ("Edg", "Edge"), ("OPR", "Opera"),
        ("SamsungBrowser", "Samsung browser"), ("Firefox", "Firefox"), ("FxiOS", "Firefox"),
        ("Chrome", "Chrome"), ("CriOS", "Chrome"), ("Safari", "Safari")) if mark in user_agent), "")
    return " on ".join(x for x in (browser or ("Browser" if system else ""), system) if x) or "Unknown device"


def _body() -> dict:
    data = request.get_json(silent=True)
    return data if isinstance(data, dict) else {}


def _text(source, key: str) -> str:
    value = source.get(key)
    return value if isinstance(value, str) else ""


def _error(message: str, status: int = 400):
    return jsonify({"ok": False, "error": message}), status


def _csv_safe(value):
    """Spreadsheets run text that starts with one of these as a formula."""
    if isinstance(value, bytes):
        value = value.hex()
    return "'" + value if isinstance(value, str) and value[:1] in ("=", "+", "-", "@", "\t", "\r") else value


def _add_database(archive: zipfile.ZipFile, folder: str, db_file: str) -> None:
    """One database: a copy of the file, and every table as CSV."""
    with tempfile.TemporaryDirectory() as tmp:
        copy_path = os.path.join(tmp, "data.db")
        vault.copy_as(db_file, copy_path, encrypted=False)   # theirs to read anywhere
        copy = vault.connect(copy_path)
        try:
            tables = [r[0] for r in copy.execute(
                "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name")]
            for table in tables:
                quoted = table.replace('"', '""')
                rows = copy.execute(f'SELECT * FROM "{quoted}"')
                out = io.StringIO()
                writer = csv.writer(out)
                writer.writerow([c[0] for c in rows.description])
                writer.writerows([_csv_safe(v) for v in row] for row in rows)
                # The BOM makes Excel read Arabic correctly.
                archive.writestr(f"{folder}/{table}.csv", "\ufeff" + out.getvalue())
        finally:
            copy.close()
        archive.write(copy_path, f"{folder}/data.db")


def purge_deleted(folder: str, not_before: float, now: float | None = None) -> list[str]:
    """Erase deleted databases older than DELETED_KEEP_DAYS and return their names.

    Only files named by _discard_workspace_file() ("20261222-101500_<file>") are
    touched. Files that were already there when this version first ran count from
    that day (*not_before*), so an update never erases old ones straight away."""
    now = time.time() if now is None else now
    gone = []
    if not os.path.isdir(folder):
        return gone
    for name in sorted(os.listdir(folder)):
        try:
            stamp = datetime.strptime(name[:16], "%Y%m%d-%H%M%S_").timestamp()
        except ValueError:
            continue
        path = os.path.join(folder, name)
        if os.path.isfile(path) and now - max(stamp, not_before) > DELETED_KEEP_DAYS * 86400:
            os.remove(path)
            gone.append(name)
    return gone


def lock_down(files) -> None:
    """Make existing data readable by the app's own OS user only (new files get
    this from the umask). Files another OS user owns are left as they are."""
    paths = [(files.secret_key, 0o600), (files.auth_db, 0o600), (files.main_db, 0o600),
             (files.workspaces_dir, 0o700), (files.deleted_dir, 0o700)]
    for folder in (files.workspaces_dir, files.deleted_dir):
        if os.path.isdir(folder):
            paths += [(entry.path, 0o600) for entry in os.scandir(folder) if entry.is_file()]
    for path, mode in paths:
        try:
            os.chmod(path, mode)
        except OSError as exc:
            if os.path.exists(path):
                print(f"[WFA] Could not protect {path}: {exc}", flush=True)


# ── Routes ───────────────────────────────────────────────────────────────────

def register(app, ctx) -> None:
    auth, files = ctx.auth, ctx.files
    lock_down(files)
    purge_from = float(auth.get_meta("purge_from", str(time.time())))
    cleaned = {"day": None}

    @app.before_request
    def daily_clean_up():
        today = time.strftime("%Y-%m-%d")
        if cleaned["day"] == today:
            return
        cleaned["day"] = today
        try:
            auth.clean_up()
            gone = purge_deleted(files.deleted_dir, purge_from)
            if gone:
                app.logger.info("Erased %d deleted database(s)", len(gone))
        except Exception:   # housekeeping must never stop someone's request
            app.logger.exception("Daily clean-up failed")

    @app.context_processor
    def inject():
        return {"contact": os.environ.get("WFA_CONTACT", "").strip(), "password_rules": PASSWORD_RULES,
                "password_min": PASSWORD_MIN, "deleted_keep_days": DELETED_KEEP_DAYS, "carrier": CARRIER, "encrypted": vault.KEY is not None}

    # ── signing in and out ──

    def signer():
        return URLSafeSerializer(app.secret_key, salt="known-device")

    def known_mark(username: str) -> str:
        """What a device keeps after signing in: browsers in a cookie, the phone app next to its token."""
        return signer().dumps(hashlib.sha256(username.lower()[:64].encode()).hexdigest())

    def login_rules(username: str, mark: str | None = None) -> tuple[list, str]:
        """Limits for this attempt. Someone else guessing a name from many addresses
        slows that name down for strangers, but not on a device that has signed
        in to it before, so nobody can lock a person out of their own account."""
        name, ip = username.lower()[:64], visitor()
        cookie = request.cookies.get("wfa_known", "") if mark is None else mark
        try:
            known = signer().loads(cookie) == hashlib.sha256(name.encode()).hexdigest()
        except BadSignature:
            known = False
        if known:
            # By name, not by cookie: a signature can be written in many ways that all
            # check out, and each would start a new count.
            return [(f"login:known:{name}", 5, 30, 900, 3600)], name
        return [(f"login:{ip}:{name}", 5, 30, 900, 3600), (f"login:name:{name}", 20, 30, 300, 3600),
                (f"login:ip:{ip}", 40, 60, 900, 3600)], name

    def sign_in(user):
        if session.get("sid"):
            auth.end_session(session["sid"])
        session.clear()
        session["user_id"] = user["id"]
        session["sid"] = auth.start_session(user["id"], device_name(request.headers.get("User-Agent", "")))
        session.permanent = True

    DONE = {
        "reset": "Your password is changed. Sign in with the new one.",
        "deleted": f"Your account is deleted. Your databases are erased for good after {DELETED_KEEP_DAYS} days.",
        "everywhere": "You are signed out on every device.",
    }

    @app.route("/login", methods=["GET", "POST"])
    def login():
        def page(status=200, **values):
            return render_template("login.html", done=DONE.get(request.args.get("done", "")), **values), status

        if request.method == "GET":
            return page()
        username = _text(request.form, "username").strip()
        password = _text(request.form, "password")
        rules, name = login_rules(username)
        wait = auth.throttle(rules)
        if wait:
            return too_many(wait)
        user = auth.verify_login(username, password)
        if not user:
            app.logger.warning("Failed sign-in from %s", request.remote_addr)
            return page(error="Wrong username or password")
        auth.throttle_success([rules[0][0]], [key for key, *_ in rules[1:]])
        if user["status"] != "active":   # only said after the right password
            return page(waiting=user["status"], whatsapp=whatsapp_code(auth, user) if user["status"] == "pending" else "")
        if user["totp_secret"]:
            session.clear()
            session["half"] = [user["id"], int(time.time()), half_mark(user)]
            return redirect(url_for("login_code", next=request.args.get("next")))
        return finish(user)

    def half_mark(user) -> str:
        """Changes with the password, so a half-done sign-in ends when it does."""
        return hashlib.sha256(user["password_hash"].encode()).hexdigest()[:16]

    def finish(user):
        sign_in(user)
        response = redirect(safe_next(request.args.get("next")))
        response.set_cookie("wfa_known", known_mark(user["username"]),
                            max_age=365 * 86400, httponly=True, samesite="Lax",
                            secure=app.config["SESSION_COOKIE_SECURE"])
        return response

    @app.route("/login/code", methods=["GET", "POST"])
    def login_code():
        """The second step. Only someone who just gave the right password gets here."""
        user_id, at, mark = session.get("half") or (0, 0, "")
        user = auth.get_user(user_id) if time.time() - at < 600 else None
        if not user or user["status"] != "active" or not user["totp_secret"] or mark != half_mark(user):
            session.pop("half", None)
            return redirect(url_for("login", next=request.args.get("next")))
        error = None
        if request.method == "POST":
            key = f"code:{user_id}"
            wait = auth.throttle([(key, 5, 60, 3600, 86400)])
            if wait:
                return too_many(wait)
            if auth.two_step_check(user_id, _text(request.form, "code")[:40]):
                auth.throttle_success([key])
                return finish(user)
            app.logger.warning("Right password but wrong code from %s", request.remote_addr)
            error = "That code didn't work. Wait for the next one in your app and try again"
        return render_template("login.html", step="code", error=error)

    @app.route("/api/mobile/login", methods=["POST"])
    def api_mobile_login():
        """The phone app signs in once and keeps the session's token instead of a cookie.
        With two-step sign-in it asks for the code and sends everything again with it."""
        data = _body()
        username, password = _text(data, "username").strip(), _text(data, "password")
        rules, _name = login_rules(username, _text(data, "known"))
        wait = auth.throttle(rules)
        if wait:
            return too_many(wait)
        user = auth.verify_login(username, password)
        if not user:
            app.logger.warning("Failed app sign-in from %s", request.remote_addr)
            return _error("Wrong username or password", 401)
        auth.throttle_success([rules[0][0]], [key for key, *_ in rules[1:]])
        if user["status"] != "active":
            return jsonify({"ok": False, "error": "This account isn't active yet", "code": user["status"],
                            "whatsapp": whatsapp_code(auth, user) if user["status"] == "pending" else ""}), 403
        if user["totp_secret"]:
            code, key = _text(data, "code")[:40].strip(), f"code:{user['id']}"   # the web page's count too
            if not code:
                return jsonify({"ok": False, "code": "two_step", "error": "Enter the code from your authenticator app"}), 401
            wait = auth.throttle([(key, 5, 60, 3600, 86400)])
            if wait:
                return too_many(wait)
            if not auth.two_step_check(user["id"], code):
                app.logger.warning("Right password but wrong code from %s", request.remote_addr)
                return jsonify({"ok": False, "code": "two_step",
                                "error": "That code didn't work. Wait for the next one in your authenticator app and try again"}), 401
            auth.throttle_success([key])
        name = " ".join(_text(data, "device_name").split())[:40] or "Phone"
        return jsonify({"ok": True, "token": auth.start_session(user["id"], f"AlphaAssets app on {name}"),
                        "known": known_mark(user["username"])})

    @app.route("/api/mobile/logout", methods=["POST"])
    def api_mobile_logout():
        auth.end_session(g.sid)
        return jsonify({"ok": True})

    @app.route("/logout", methods=["POST"])
    def logout():
        auth.end_session(session.get("sid", ""))
        session.clear()
        return redirect(url_for("login"))

    # ── getting an account ──

    def ask_for_account(username: str, password: str, again: str, agreed: bool, phone: str):
        """Sign-up, for the page and the app: (recovery codes, None), or (None, what is
        wrong: a sentence, or a ready answer for too many tries)."""
        problem = username_problem(username) or new_password_problem(username, password, again)
        number = phones.parse(phone)
        if not problem and not number:
            problem = phones.RULE if phone.strip() else "Your phone number is needed"
        if not problem and not agreed:
            problem = "Please read and accept the privacy policy and terms to continue"
        if problem:
            return None, problem
        # From here an answer tells whether a name exists, so it is limited.
        wait = auth.throttle([(f"signup:{visitor()}", 20, 1800, 3600, 3600)])
        if wait:
            return None, too_many(wait)
        if auth.pending_count() >= MAX_PENDING:
            return None, "Sign-up is paused because many people are waiting. Please try again later."
        try:
            if username in RESERVED_NAMES:
                raise sqlite3.IntegrityError
            user_id = auth.create_user(username, password, status="pending", terms_version=TERMS_VERSION, phone=number)
        except sqlite3.IntegrityError:
            return None, "That username isn't available. Please choose another one."
        auth.log(username, "signed up")
        return auth.new_recovery_codes(user_id), None

    @app.route("/signup", methods=["GET", "POST"])
    def signup():
        if request.method == "GET":
            return render_template("signup.html")
        form = request.form
        username = _text(form, "username").strip().lower()
        codes, problem = ask_for_account(username, _text(form, "password"), _text(form, "confirm"), form.get("agree") == "yes",
                                         _text(form, "phone"))
        if problem and not isinstance(problem, str):
            return problem
        return render_template("signup.html", error=problem, created=username if codes else None, codes=codes,
                               whatsapp=whatsapp_code(auth, auth.get_user_by_name(username)) if codes else "")

    def other_terms_shown():
        """The app sends the version it showed. None if that is the current one."""
        if _text(_body(), "terms") == TERMS_VERSION:
            return None
        return jsonify({"ok": False, "code": "terms", "error": "The privacy policy and terms have changed. "
                                                               "Please read them again."}), 409

    @app.route("/api/mobile/signup", methods=["POST"])
    def api_mobile_signup():
        data = _body()
        username, password = _text(data, "username").strip().lower(), _text(data, "password")
        accepted = bool(data.get("terms"))
        refused = other_terms_shown() if accepted else None
        if refused:
            return refused
        codes, problem = ask_for_account(username, password, password, accepted, _text(data, "phone"))
        if problem:
            return _error(problem) if isinstance(problem, str) else problem
        return jsonify({"ok": True, "username": username, "codes": codes,
                        "whatsapp": whatsapp_code(auth, auth.get_user_by_name(username))})

    @app.route("/api/mobile/agree", methods=["POST"])
    def api_mobile_agree():
        refused = other_terms_shown()
        if refused:
            return refused
        auth.accept_terms(g.user["id"], TERMS_VERSION)
        return jsonify({"ok": True})

    @app.route("/agree", methods=["GET", "POST"])
    def agree():
        error = None
        if request.method == "POST":
            if request.form.get("agree") == "yes":
                auth.accept_terms(g.user["id"], TERMS_VERSION)
                return redirect(safe_next(request.args.get("next")))
            error = "Please tick the box to continue"
        return render_template("agree.html", error=error, updated=bool(g.user["terms_version"]))

    @app.route("/privacy")
    def privacy():
        # The page must say so if the SMS reader isn't on this machine.
        host = urlsplit(os.environ.get("WFA_LLM_URL", "")).hostname
        outside = host not in (None, "localhost", "127.0.0.1", "::1")
        return render_template("privacy.html", version=TERMS_VERSION, reader="elsewhere" if outside else "here")

    @app.route("/terms")
    def terms():
        return render_template("terms.html", version=TERMS_VERSION)

    # ── forgotten passwords ──

    def new_password_problem(username: str, password: str, again: str) -> str | None:
        return password_problem(password, username) or (
            "The two passwords are not the same" if password != again else None)

    def reset_with_code(username: str, password: str, again: str, code: str):
        """A new password with a recovery code, for the page and the app: None when it
        is done, else what is wrong (a sentence, or a ready answer for too many tries)."""
        problem = new_password_problem(username, password, again)
        if problem:
            return problem
        name, ip = username.lower()[:64], visitor()
        rules = [(f"forgot:{ip}:{name}", 5, 60, 3600, 86400), (f"forgot:{ip}", 20, 60, 3600, 86400)]
        wait = auth.throttle(rules)
        if wait:
            return too_many(wait)
        user_id = auth.use_recovery_code(username, code)
        if not user_id:
            return "That username and recovery code don't go together, or the code was already used"
        auth.throttle_success([rules[0][0]], [rules[1][0]])
        auth.set_password(user_id, password)
        auth.log(auth.get_user(user_id)["username"], "used a recovery code")
        return None

    @app.route("/forgot", methods=["GET", "POST"])
    def forgot():
        error = None
        if request.method == "POST":
            form = request.form
            error = reset_with_code(_text(form, "username").strip(), _text(form, "password"), _text(form, "confirm"),
                                    _text(form, "code"))
            if error is None:
                return redirect(url_for("login", done="reset"))
            if not isinstance(error, str):
                return error
        return render_template("forgot.html", error=error, token=None)

    @app.route("/api/mobile/forgot", methods=["POST"])
    def api_mobile_forgot():
        data = _body()
        password = _text(data, "password")
        problem = reset_with_code(_text(data, "username").strip(), password, password, _text(data, "code"))
        if problem:
            return _error(problem) if isinstance(problem, str) else problem
        return jsonify({"ok": True})

    def reset_with_link(user, token: str, password: str, again: str) -> str | None:
        """None when the password is changed, else what is wrong."""
        problem = new_password_problem(user["username"], password, again)
        if problem:
            return problem
        if not auth.take_reset_link(token):   # someone else was a moment faster
            return "This link no longer works. Ask for a new one."
        auth.set_password(user["id"], password)
        auth.log(user["username"], "used a reset link")
        return None

    @app.route("/reset/<token>", methods=["GET", "POST"])
    def reset_link(token):
        user = auth.reset_link_user(token)
        if not user:
            return render_template("notice.html", title="This link no longer works",
                                   text="Reset links work once and for one day. Ask for a new one."), 404
        error = None
        if request.method == "POST":
            error = reset_with_link(user, token, _text(request.form, "password"), _text(request.form, "confirm"))
            if error is None:
                return redirect(url_for("login", done="reset"))
        return render_template("forgot.html", error=error, token=token, reset_name=user["username"])

    @app.route("/api/mobile/reset", methods=["POST"])
    def api_mobile_reset():
        """The reset link someone was sent, pasted into the app. Without a password it
        only says whose account it is for."""
        data = _body()
        token = _text(data, "link").strip().rstrip("/").rpartition("/")[2]
        user = auth.reset_link_user(token)
        if not user:
            return _error("This link no longer works. Reset links work once and for one day. Ask for a new one.", 404)
        if "password" in data:
            password = _text(data, "password")
            problem = reset_with_link(user, token, password, password)
            if problem:
                return _error(problem)
        return jsonify({"ok": True, "username": user["username"]})

    # ── my account ──

    def confirm_password():
        """None if the body's password is the signed-in person's own; else a refusal."""
        key = f"password:{g.user['id']}"
        wait = auth.throttle([(key, 5, 30, 900, 3600)])
        if wait:
            return too_many(wait)
        if not auth.verify_login(g.user["username"], _text(_body(), "password")):
            return _error("That password is not right")
        auth.throttle_success([key])
        return None

    @app.route("/account")
    def account():
        limit = auth.workspace_limit(g.user)
        return render_template(
            "account.html", look_samples=palette.samples(request.cookies.get("shade")), ws_owned=len(auth.workspaces_owned_by(g.user["id"])), ws_limit=limit,
            recovery_left=auth.recovery_codes_left(g.user["id"]), phone=phones.show(g.user["phone"]), whatsapp=whatsapp_code(auth, g.user),
            pending_users=auth.pending_count() if g.user["is_admin"] else 0)

    # ── my phone number ──

    def save_phone(text: str, shown=None):
        """None when the number is saved, else what is wrong: a sentence, or a ready answer for too many tries."""
        number = phones.parse(text, g.user["phone"] or "")
        if not number:
            return phones.RULE
        wait = auth.throttle([(f"phone:{g.user['id']}", 10, 60, 3600, 3600)])
        if wait:
            return too_many(wait)
        auth.set_phone(g.user["id"], number)
        if g.user["role"] == "owner":        # runs the server: there is nobody who could check it
            other = auth.confirm_phone(g.user["id"])
            if other:
                return f"This number is already confirmed for {other}"
            if isinstance(shown, bool):
                auth.set_meta(OWNER_PHONE_SHOWN, str(int(shown)))
        return None

    @app.route("/account/phone", methods=["GET", "POST"])
    def account_phone():
        error = None
        if request.method == "POST":
            error = save_phone(_text(request.form, "phone"), request.form.get("show") == "yes")
            if error is None:
                user = auth.get_user(g.user["id"])
                link = whatsapp_code(auth, user)
                if not link:
                    return redirect(safe_next(request.args.get("next")))
                return render_template("phone.html", saved=phones.show(user["phone"]), whatsapp=link,
                                       next=safe_next(request.args.get("next")))
            if not isinstance(error, str):
                return error
        return render_template("phone.html", error=error, phone=phones.show(g.user["phone"]),
                               shown=auth.get_meta(OWNER_PHONE_SHOWN, "0") == "1" or not g.user["phone"])

    @app.route("/api/account/phone", methods=["PUT"])
    def api_account_phone():
        data = _body()
        problem = save_phone(_text(data, "phone"), data.get("show"))
        if problem:
            return _error(problem) if isinstance(problem, str) else problem
        user = auth.get_user(g.user["id"])
        return jsonify({"ok": True, **phone_of(auth, user)})

    @app.route("/api/account/phone")
    def api_account_phone_get():
        """For the app, and for the owner's switch: whether new people see the number."""
        return jsonify(phone_of(auth, g.user))

    @app.route("/api/account/findable", methods=["PUT"])
    def api_account_findable():
        on = _body().get("on")
        if not isinstance(on, bool):
            return _error("Choose yes or no")
        auth.set_findable(g.user["id"], on)
        return jsonify({"ok": True})

    @app.route("/api/account/password", methods=["POST"])
    def api_account_password():
        data = _body()
        key = f"password:{g.user['id']}"
        wait = auth.throttle([(key, 5, 30, 900, 3600)])
        if wait:
            return too_many(wait)
        if not auth.verify_login(g.user["username"], _text(data, "current")):
            return _error("Current password is wrong")
        auth.throttle_success([key])
        problem = password_problem(_text(data, "new"), g.user["username"])
        if problem:
            return _error(problem)
        auth.set_password(g.user["id"], _text(data, "new"), keep_session=g.sid)
        return jsonify({"ok": True})

    @app.route("/api/account/sessions")
    def api_account_sessions():
        return jsonify(auth.list_sessions(g.user["id"], g.sid))

    @app.route("/api/account/sessions/<int:session_id>", methods=["DELETE"])
    def api_account_session_end(session_id):
        auth.end_session_by_id(g.user["id"], session_id)
        return jsonify({"ok": True})

    @app.route("/api/account/sessions", methods=["DELETE"])
    def api_account_sessions_end_all():
        auth.end_all_sessions(g.user["id"])
        session.clear()
        return jsonify({"ok": True, "next": url_for("login", done="everywhere")})

    @app.route("/api/account/recovery-codes", methods=["POST"])
    def api_account_recovery_codes():
        return confirm_password() or jsonify({"ok": True, "codes": auth.new_recovery_codes(g.user["id"])})

    @app.route("/account/two-step")
    def account_two_step():
        return render_template("two_step.html", on=bool(g.user["totp_secret"]),
                               must=must_use_two_step(g.user, auth.two_step_for_all()))

    @app.route("/api/account/two-step/start", methods=["POST"])
    def api_two_step_start():
        if g.user["totp_secret"]:
            return _error("It is already on")
        refused = confirm_password()
        if refused:
            return refused
        secret = auth.two_step_start(g.user["id"])
        link = two_step.address(secret, g.user["username"])
        return jsonify({"ok": True, "secret": " ".join(re.findall("....", secret)), "link": link, "qr": two_step.qr_svg(link)})

    @app.route("/api/account/two-step/confirm", methods=["POST"])
    def api_two_step_confirm():
        key = f"code:{g.user['id']}"
        wait = auth.throttle([(key, 10, 60, 900, 3600)])
        if wait:
            return too_many(wait)
        if not auth.two_step_confirm(g.user["id"], _text(_body(), "code")[:40], g.sid):
            return _error("That code didn't work. Check that your phone's clock is right, and try the next code")
        auth.throttle_success([key])
        auth.log(g.user["username"], "turned on two-step sign-in")
        return jsonify({"ok": True, "codes": auth.new_recovery_codes(g.user["id"])})

    @app.route("/api/account/two-step/off", methods=["POST"])
    def api_two_step_off():
        refused = confirm_password()
        if refused:
            return refused
        key = f"code:{g.user['id']}"
        wait = auth.throttle([(key, 5, 60, 3600, 86400)])
        if wait:
            return too_many(wait)
        if not auth.two_step_check(g.user["id"], _text(_body(), "code")[:40]):
            return _error("That code didn't work. Wait for the next one, or use a recovery code")
        auth.throttle_success([key])
        auth.two_step_off(g.user["id"])
        auth.log(g.user["username"], "turned off two-step sign-in")
        return jsonify({"ok": True})

    @app.route("/api/account/export")
    def api_account_export():
        """Everything this person owns, as a zip. A plain GET, because the Android
        app downloads by address with the session cookie."""
        wait = auth.throttle([(f"export:{g.user['id']}", 10, 600, 3600, 3600)])
        if wait:
            return too_many(wait)
        user = g.user
        owned = auth.workspaces_owned_by(user["id"])
        about = {
            "username": user["username"], "role": user["role"], "joined": user["created_at"],
            "phone": user["phone"], "phone_confirmed": bool(user["phone_confirmed"]), "can_be_found": bool(user["findable"]),
            "shared_debts": shared_debts.everything(auth, user["id"]),
            "terms_version": user["terms_version"], "terms_accepted_at": user["terms_accepted_at"],
            "theme": user["theme"], "bottom_bar": json.loads(user["nav_pins"] or "null"),
            "app_colors": json.loads(user["app_look"] or "null"),
            "life_plan": bool(user["life_plan"]),
            "interest_is_riba": None if user["riba_view"] is None else bool(user["riba_view"]),
            "language": user["language"],
            "own_themes": ctx.helpers.rows_to_list(auth.list_user_themes(user["id"])),
            "signed_in_devices": [{**s, **{k: datetime.fromtimestamp(s[k]).isoformat(" ")
                                          for k in ("created_at", "last_seen")}}
                                  for s in auth.list_sessions(user["id"], g.sid)],
            "databases": [{"name": w["name"], "created": w["created_at"],
                           "shared_with": [m["username"] for m in auth.list_members(w["id"]) if m["role"] == "member"]}
                          for w in owned],
            "shared_with_me": [w["name"] for w in auth.list_workspaces_for(user["id"]) if w["owner_id"] != user["id"]],
        }
        out = tempfile.TemporaryFile()
        with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as archive:
            archive.writestr("account.json", json.dumps(about, ensure_ascii=False, indent=2))
            for number, ws in enumerate(owned, 1):
                name = re.sub(r"[^\w\- ]", "_", ws["name"]).strip()[:40] or "database"
                if os.path.exists(ws["db_file"]):
                    _add_database(archive, f"{number} {name}", ws["db_file"])
        out.seek(0)
        return send_file(out, mimetype="application/zip", as_attachment=True,
                         download_name=f"AlphaAssets_{time.strftime('%Y-%m-%d')}.zip")

    def owns_main(user_id: int) -> bool:
        return any(os.path.abspath(ws["db_file"]) == os.path.abspath(files.main_db)
                   for ws in auth.workspaces_owned_by(user_id))

    def erase_user(user_id: int) -> None:
        for ws in auth.workspaces_owned_by(user_id):
            auth.delete_workspace(ws["id"])
            files.discard(ws["db_file"])
        auth.delete_user(user_id)

    @app.route("/api/account/delete", methods=["POST"])
    def api_account_delete():
        if g.user["role"] == "owner" or owns_main(g.user["id"]):
            return _error("The owner's account runs this server, so it can't be deleted here")
        refused = confirm_password()
        if refused:
            return refused
        erase_user(g.user["id"])
        auth.log(g.user["username"], "deleted their account")
        session.clear()
        return jsonify({"ok": True, "next": url_for("login", done="deleted")})

    # ── invitations ──

    @app.route("/api/workspaces/<int:ws_id>/members", methods=["POST"])
    def api_workspaces_share(ws_id):
        ws, error = files.require_owner(ws_id)
        if error:
            return error
        username = _text(_body(), "username").strip()
        if not 1 <= len(username) <= 64:
            return _error("Type their username")
        if username.lower() == g.user["username"].lower():
            return _error("You already own this database")
        if any(m["username"].lower() == username.lower() for m in auth.list_members(ws_id)):
            return _error(f"{username} already has access")
        wait = auth.throttle([(f"invite:{g.user['id']}", 20, 1800, 3600, 3600)])
        if wait:
            return too_many(wait)
        auth.invite(ws_id, username, g.user["id"])
        # The same answer whether or not that person exists.
        return jsonify({"ok": True, "message": f"If {username} has an account here, they will see your "
                                               "invitation on their Account page"})

    @app.route("/api/workspaces/<int:ws_id>/invites/<int:invite_id>", methods=["DELETE"])
    def api_workspaces_invite_cancel(ws_id, invite_id):
        ws, error = files.require_owner(ws_id)
        if error:
            return error
        auth.cancel_invite(ws_id, invite_id)
        return jsonify({"ok": True})

    @app.route("/api/invites")
    def api_invites():
        return jsonify(ctx.helpers.rows_to_list(auth.invites_for(g.user["id"])))

    @app.route("/api/invites/<int:invite_id>/<answer>", methods=["POST"])
    def api_invites_answer(invite_id, answer):
        if answer not in ("accept", "decline"):
            return _error("Not found", 404)
        ws_id = auth.answer_invite(invite_id, g.user["id"], answer == "accept")
        if ws_id is None:
            return _error("This invitation is no longer open", 404)
        return jsonify({"ok": True})

    # ── people (owner and admins) ──

    def may_manage(target) -> bool:
        """Admins manage users; only the owner manages admins; nobody manages the
        owner or themselves here."""
        if target["role"] == "owner" or target["id"] == g.user["id"]:
            return False
        return g.user["role"] == "owner" or (g.user["role"] == "admin" and target["role"] == "user")

    def managed(user_id: int):
        """(target, None), or (None, refusal)."""
        if g.user["role"] not in ("owner", "admin"):
            return None, _error("Admin only", 403)
        target = auth.get_user(user_id)
        if not target:
            return None, _error("Not found", 404)
        if not may_manage(target):
            return None, _error("Only the owner can do this to an admin, and nobody can do it to the owner", 403)
        return target, None

    @app.route("/account/people")
    def people():
        if not g.user["is_admin"]:
            return redirect(url_for("account"))
        return render_template("people.html", two_step_for_all=auth.two_step_for_all())

    @app.route("/api/users")
    def api_users():
        if g.user["role"] not in ("owner", "admin"):
            return _error("Admin only", 403)
        users = [{**dict(u), "phone": phones.show(u["phone"]), "limit": auth.workspace_limit(u), "can_manage": may_manage(u)}
                 for u in auth.list_users()]
        return jsonify(users)

    def confirm_number(target):
        """None when the number is confirmed, else a refusal."""
        if not target["phone"]:
            return _error("They haven't given a number yet")
        other = auth.confirm_phone(target["id"])
        if other:
            return _error(f"This number is already confirmed for {other}")
        auth.log(g.user["username"], "confirmed the number of", target["username"])
        return None

    @app.route("/api/users/<int:user_id>/phone", methods=["POST"])
    def api_users_phone(user_id):
        """The person's WhatsApp message with their code came from the number they typed."""
        target, refused = managed(user_id)
        return refused or confirm_number(target) or jsonify({"ok": True})

    @app.route("/api/users/<int:user_id>/approve", methods=["POST"])
    def api_users_approve(user_id):
        """phone_confirmed: true when their code came by WhatsApp from their number."""
        target, refused = managed(user_id)
        if not refused and _body().get("phone_confirmed") is True:
            refused = confirm_number(target)
        if refused:
            return refused
        if not auth.set_status(user_id, "pending", "active"):
            return _error("This person is not waiting for approval any more")
        if not auth.list_workspaces_for(user_id):
            auth.set_active_workspace(user_id, files.new_workspace(user_id, "My Finances"))
        auth.log(g.user["username"], "approved", target["username"])
        return jsonify({"ok": True})

    @app.route("/api/users/<int:user_id>/reject", methods=["POST"])
    def api_users_reject(user_id):
        target, refused = managed(user_id)
        if refused:
            return refused
        # Suspending first makes sure nobody approves them in between.
        if not auth.set_status(user_id, "pending", "suspended"):
            return _error("This person is not waiting for approval any more")
        auth.delete_user(user_id)
        auth.log(g.user["username"], "rejected", target["username"])
        return jsonify({"ok": True})

    @app.route("/api/users/<int:user_id>/<change>", methods=["POST"])
    def api_users_status(user_id, change):
        steps = {"suspend": ("active", "suspended"), "restore": ("suspended", "active")}
        if change not in steps:
            return _error("Not found", 404)
        target, refused = managed(user_id)
        if refused:
            return refused
        if not auth.set_status(user_id, *steps[change]):
            return _error("Their account has changed. Reload the page and try again.")
        auth.log(g.user["username"], "suspended" if change == "suspend" else "restored", target["username"])
        return jsonify({"ok": True})

    @app.route("/api/users/<int:user_id>/limit", methods=["PUT"])
    def api_users_limit(user_id):
        target, refused = managed(user_id)
        if refused:
            return refused
        limit = _body().get("max_workspaces")
        if isinstance(limit, bool) or not isinstance(limit, int) or not 1 <= limit <= 50:
            return _error("Choose a whole number from 1 to 50")
        auth.set_max_workspaces(user_id, limit)
        auth.log(g.user["username"], f"set the database limit to {limit}", target["username"])
        return jsonify({"ok": True})

    @app.route("/api/users/<int:user_id>/reset-link", methods=["POST"])
    def api_users_reset_link(user_id):
        target, refused = managed(user_id)
        refused = refused or confirm_password()
        if refused:
            return refused
        url = url_for("reset_link", token=auth.create_reset_link(user_id), _external=True)
        auth.log(g.user["username"], "made a reset link", target["username"])
        return jsonify({"ok": True, "url": url})

    @app.route("/api/users/<int:user_id>/two-step-off", methods=["POST"])
    def api_users_two_step_off(user_id):
        """For someone who lost their phone and their recovery codes."""
        target, refused = managed(user_id)
        refused = refused or confirm_password()
        if refused:
            return refused
        auth.two_step_off(user_id)
        auth.end_all_sessions(user_id)
        auth.log(g.user["username"], "turned off two-step sign-in for", target["username"])
        return jsonify({"ok": True})

    @app.route("/api/users/two-step", methods=["PUT"])
    def api_users_two_step_for_all():
        if g.user["role"] != "owner":
            return _error("Only the owner can change this", 403)
        on = _body().get("on")
        if not isinstance(on, bool):
            return _error("Choose on or off")
        auth.set_two_step_for_all(on)
        auth.log(g.user["username"], f"two-step sign-in for everyone: {'on' if on else 'off'}")
        return jsonify({"ok": True})

    @app.route("/api/users/<int:user_id>/role", methods=["POST"])
    def api_users_role(user_id):
        if g.user["role"] != "owner":
            return _error("Only the owner chooses admins", 403)
        target, refused = managed(user_id)
        if refused:
            return refused
        role = _body().get("role")
        if role not in ("admin", "user"):
            return _error("Choose admin or user")
        if role == "admin" and target["status"] != "active":
            return _error("Approve this person first")
        refused = confirm_password()
        if refused:
            return refused
        auth.set_role(user_id, role)
        auth.log(g.user["username"], "made admin" if role == "admin" else "removed admin", target["username"])
        return jsonify({"ok": True})

    @app.route("/api/users/<int:user_id>", methods=["DELETE"])
    def api_users_delete(user_id):
        target, refused = managed(user_id)
        if refused:
            return refused
        if owns_main(user_id):
            return _error("This user owns the Main database")
        refused = confirm_password()
        if refused:
            return refused
        erase_user(user_id)
        auth.log(g.user["username"], "deleted", target["username"])
        return jsonify({"ok": True})

    @app.route("/api/users/log")
    def api_users_log():
        if g.user["role"] != "owner":
            return _error("Only the owner can see this", 403)
        return jsonify(ctx.helpers.rows_to_list(auth.list_log()))
