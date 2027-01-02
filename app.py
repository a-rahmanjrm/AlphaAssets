"""
app.py  –  WFA (Web Finance App)
Flask web front-end for the AlphaAssets personal-finance database.
Runs on port 5050.  Uses the same finance.db as the desktop app.
"""

import calendar
import functools
import json
import math
import ntpath
import os
import traceback
import re
import secrets
import shutil
import sys
import csv
import io
import threading
import time
import uuid
from contextlib import contextmanager
from types import SimpleNamespace
from datetime import date, datetime, timedelta

from flask import (
    Flask, Response, abort, g, jsonify, redirect, render_template, request, session, url_for,
)
from werkzeug.local import LocalProxy

# Allow importing WFA/db_manager from either the WFA folder or the project root
sys.path.insert(0, os.path.dirname(__file__))
from db_manager import (  # noqa: E402
    PRIMARY_BANK_KEY, PRIMARY_CARD_KEY, DatabaseManager, cc_last_statement_period, cc_latest_closed_period,
    cc_month_amount, cc_next_cutoff, cc_remaining_balance, cc_statement_period, next_period,
    prev_period,
)
from auth_store import AuthStore, WorkspaceLimitReached  # noqa: E402
import categories  # noqa: E402
import bank_sms  # noqa: E402
import features  # noqa: E402
import llm_reader  # noqa: E402
from features import spending as ledger  # noqa: E402
from features import bill_match  # noqa: E402
from features import instapay  # noqa: E402
from features import loans as feature_loans  # noqa: E402
from features import banks as bank_terms  # noqa: E402
from features import accounts_auth  # noqa: E402
from features import moods as feature_moods  # noqa: E402
import themes  # noqa: E402
from features import sms_reader  # noqa: E402
from features import sms_guard  # noqa: E402
from features import fx  # noqa: E402
from features import card_plan as feature_card_plan  # noqa: E402
from features import debt_plan as feature_debt_plan  # noqa: E402
from features import looks as feature_looks  # noqa: E402
from features import metals  # noqa: E402
from features import savings as feature_savings  # noqa: E402
from features import currency as feature_currency  # noqa: E402
from features import certificates as feature_certificates  # noqa: E402
from features import paydays as feature_paydays  # noqa: E402
from features import shared_debts  # noqa: E402
from features import languages  # noqa: E402
from features.spending import InputError as _FeatureInputError, in_main  # noqa: E402
from money_words import CUR  # noqa: E402

MONTH_RE = re.compile(r"\d{4}-(0[1-9]|1[0-2])")

# ── Paths ────────────────────────────────────────────────────────────────────
DATA_DIR = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
DB_PATH = os.path.join(DATA_DIR, "finance.db")          # shared with the desktop app
AUTH_DB_PATH = os.path.join(DATA_DIR, "auth.db")
WORKSPACES_DIR = os.path.join(DATA_DIR, "workspaces")
DELETED_DIR = os.path.join(WORKSPACES_DIR, "_deleted")
SECRET_KEY_PATH = os.path.join(DATA_DIR, ".wfa_secret_key")


def _load_secret_key() -> str:
    key = os.environ.get("WFA_SECRET_KEY")
    if key:
        return key
    if os.path.exists(SECRET_KEY_PATH):
        with open(SECRET_KEY_PATH, encoding="utf-8") as fh:
            return fh.read().strip()
    key = secrets.token_hex(32)
    fd = os.open(SECRET_KEY_PATH, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w", encoding="utf-8") as fh:
        fh.write(key)
    return key


os.umask(0o077)   # everything the app creates (databases, key) is for its own OS user only


# ── Flask setup ──────────────────────────────────────────────────────────────
app = Flask(__name__)
app.secret_key = _load_secret_key()
app.config.update(SESSION_COOKIE_HTTPONLY=True, SESSION_COOKIE_SAMESITE="Lax")
accounts_auth.configure(app)   # HTTPS behind a proxy, size limit, security headers

auth = AuthStore(AUTH_DB_PATH)


def _relocate_workspace_files() -> None:
    """Point workspace paths at this machine's data folder when they don't fit it.

    auth.db stores absolute paths, so data copied from another machine (e.g. from
    Windows to the Linux server) still names the old folder, and opening it fails
    with HTTP 500 on every request. A path whose folder doesn't exist here is
    rewritten to the same file name in DATA_DIR (finance.db) or WORKSPACES_DIR.
    """
    for ws in auth.list_all_workspaces():
        stored = ws["db_file"]
        # A Windows path isn't absolute on Linux ("C:\..." has no "/" for dirname).
        if os.path.exists(stored) or (os.path.isabs(stored) and os.path.isdir(os.path.dirname(stored))):
            continue
        name = ntpath.basename(stored)   # splits on both "\" and "/"
        target = DB_PATH if name == os.path.basename(DB_PATH) else os.path.join(WORKSPACES_DIR, name)
        if auth.get_workspace_by_file(target):
            print(f"[WFA] Workspace {ws['id']}: {stored!r} doesn't exist here and "
                  f"{target!r} belongs to another workspace; left as is.", flush=True)
            continue
        os.makedirs(os.path.dirname(target), exist_ok=True)
        note = "" if os.path.exists(target) else " (file not found: a new empty database will be created)"
        print(f"[WFA] Workspace {ws['id']}: {stored!r} -> {target!r}{note}", flush=True)
        auth.set_workspace_file(ws["id"], target)


_relocate_workspace_files()
auth.seed_admin(DB_PATH)
auth.ensure_owner(DB_PATH)

# One DatabaseManager per workspace file, created on first use.
_db_managers: dict[str, DatabaseManager] = {}
_db_lock = threading.Lock()


def _manager_for(db_file: str) -> DatabaseManager:
    with _db_lock:
        manager = _db_managers.get(db_file)
        if manager is None:
            manager = DatabaseManager(db_file)
            _db_managers[db_file] = manager
        return manager


def _close_manager(db_file: str) -> None:
    with _db_lock:
        manager = _db_managers.pop(db_file, None)
    if manager:
        manager.close()


def get_db() -> DatabaseManager:
    """Finance database of the current user's active workspace."""
    return _manager_for(g.workspace["db_file"])


db = LocalProxy(get_db)


def _main_code() -> str:
    """The open database's main currency; before one is open, the usual one."""
    try:
        return db.main_currency()
    except Exception:       # no request, or no database chosen yet
        return "EGP"


CUR.current = _main_code


# ── auth hooks ───────────────────────────────────────────────────────────────
PUBLIC_ENDPOINTS = {"static", "api_bank_sms_ingest",   # the SMS Shortcut sends a token
                    *accounts_auth.PUBLIC_ENDPOINTS}
NO_WORKSPACE_PATHS = ("/account", "/logout", "/agree", "/api/account", "/api/users", "/api/workspaces",
                      "/api/invites", "/api/mobile/")


@app.before_request
def load_user_and_workspace():
    g.user = None
    g.workspace = None
    refused = accounts_auth.check_request()   # too big, or sent by another site
    if refused:
        return refused
    if request.endpoint in PUBLIC_ENDPOINTS:
        return None

    g.sid = session.get("sid") or ""
    bearer = request.headers.get("Authorization", "")
    if not g.sid and bearer.startswith("Bearer ") and request.path.startswith("/api/"):
        g.sid = bearer[7:].strip()   # the phone app: the same session, without a cookie
    user = auth.session_user(g.sid) if g.sid else None
    if user is None:
        if session:   # leave a request that came without a cookie alone
            session.clear()
        if request.path.startswith("/api/"):
            return jsonify({"ok": False, "error": "login_required"}), 401
        return redirect(url_for("login", next=request.full_path.rstrip("?")))
    g.user = user
    unagreed = accounts_auth.terms_gate(user)
    if unagreed:
        return unagreed
    unset = accounts_auth.two_step_gate(user, auth) or accounts_auth.phone_gate(user)
    if unset:
        return unset

    ws_id = user["active_workspace_id"]
    named = request.headers.get("X-Workspace", "")
    if named:   # an app says which database it means, so a queued change can't land in another
        ws_id = int(named) if named.isdigit() and len(named) < 10 else 0
        if not auth.is_member(ws_id, user["id"]):
            return jsonify({"ok": False, "error": "no_workspace", "code": "no_workspace"}), 409
    if ws_id and auth.is_member(ws_id, user["id"]):
        g.workspace = auth.get_workspace(ws_id)
    else:
        # Active one was deleted or unshared: fall back to any database the user can open.
        available = auth.list_workspaces_for(user["id"])
        if available:
            auth.set_active_workspace(user["id"], available[0]["id"])
            g.workspace = auth.get_workspace(available[0]["id"])

    if g.workspace is None and not request.path.startswith(NO_WORKSPACE_PATHS):
        if request.path.startswith("/api/"):
            return jsonify({"ok": False, "error": "no_workspace", "code": "no_workspace"}), 409
        return redirect(url_for("account"))
    if g.workspace is not None:
        if (request.method in ("POST", "PUT") and not request.path.startswith(NO_WORKSPACE_PATHS)
                and accounts_auth.database_full(g.workspace["db_file"])):
            return jsonify({"ok": False, "error": "This database is full. Delete something first."}), 413
        if not _lock_for_write():
            return jsonify({"ok": False, "error": "Another change is still being saved. Try again."}), 503
        try:
            _auto_bill_cards()   # opens the workspace database
            _start_month_on_its_day()
            _renew_rates()
            _add_interest()
        except Exception:
            # A database that won't open must not lock the user out of the account
            # page, where they can switch to another database or start a new one.
            if not request.path.startswith(NO_WORKSPACE_PATHS):
                raise
            app.logger.exception("Workspace %s (%s) failed to open",
                                 g.workspace["id"], g.workspace["db_file"])
    return None


_write_locks: dict[str, threading.RLock] = {}
WRITE_LOCK_SECONDS = 30


def _lock_for_write() -> bool:
    """One change at a time per database. Most actions read a balance and write it
    back, so two at once would lose one. Bank SMS has its own lock (_sms_lock), as
    reading a message can take a while. False if another change won't finish."""
    if request.method in ("GET", "HEAD", "OPTIONS") or request.path.startswith("/api/bank-sms"):
        return True
    with _db_lock:
        lock = _write_locks.setdefault(g.workspace["db_file"], threading.RLock())
    if not lock.acquire(timeout=WRITE_LOCK_SECONDS):
        return False
    g.write_lock = lock
    return True


@app.teardown_request
def _release_write_lock(_error=None):
    lock = g.pop("write_lock", None)
    if lock:
        lock.release()


@app.errorhandler(Exception)
def handle_unexpected_error(error):
    """Log the traceback and give the person a reference to quote; the cause may
    name tables or files, so it stays in the log. API callers always get JSON."""
    from werkzeug.exceptions import HTTPException
    is_api = request.path.startswith("/api/")
    if isinstance(error, HTTPException):
        if is_api and error.code and error.code >= 400:
            return jsonify({"ok": False, "error": error.description}), error.code
        return error
    if is_api and isinstance(error, (UnicodeEncodeError, RecursionError)):
        # Half a character (a lone surrogate), or lists nested thousands deep.
        return jsonify({"ok": False, "error": "That text has characters that can't be saved"}), 400
    if is_api and isinstance(error, OverflowError):
        return jsonify({"ok": False, "error": "That number is too large"}), 400
    ref = secrets.token_hex(3).upper()
    app.logger.error("Unhandled error %s on %s %s\n%s", ref, request.method, request.path,
                     "".join(traceback.format_exception(error)))
    message = f"Something went wrong on the server. Please try again. Reference: {ref}"
    if is_api:
        return jsonify({"ok": False, "error": message}), 500
    return message, 500


# ── automatic CC installment billing ─────────────────────────────────────────
_autobill_lock = threading.RLock()
AUTOBILL_SETTING = "cc_autobill_ran_on"
AUTOBILL_VERSION = "4"   # bump to rerun billing today after a logic change


_rates_seen: dict[int, str] = {}      # database id → the day its foreign accounts took that day's rates


def _renew_rates() -> None:
    """Foreign accounts and budget items follow the published rate, once a day per database."""
    day, key = date.today().isoformat(), g.workspace["id"]
    if _rates_seen.get(key) == day:
        return
    with _money_change():
        feature_currency.renew_rates(db)
    _rates_seen[key] = day


INTEREST_SETTING = "certificate_interest_ran_on"


def _add_interest() -> None:
    """Interest from certificates goes into its account on its day, once a day per database."""
    day = date.today().isoformat()
    if db.get_setting(INTEREST_SETTING, "") == day:
        return
    with _money_change():
        if db.get_setting(INTEREST_SETTING, "") != day:
            feature_certificates.settle(db, _bank_has_interest)
            db.set_setting(INTEREST_SETTING, day)


def _auto_bill_cards(log_disc: bool = True) -> None:
    """Bill CC installment months whose statement day has arrived, like the bank.

    Runs on the first request of each day per workspace (and again after anything
    that changes the result clears the marker); missed statement days are caught up.
    What the date alone changed since the last visit (a statement day, a new month's
    installments, a pay day) is logged from the last logged figure, so the log stays
    one unbroken line. *log_disc* False: the caller logs the whole change itself.
    """
    today_str = f"{date.today().isoformat()}|{AUTOBILL_VERSION}"
    if db.get_setting(AUTOBILL_SETTING, "") == today_str:
        return
    with _money_change():
        ran_on = db.get_setting(AUTOBILL_SETTING, "")
        if ran_on == today_str:
            return
        old_disc = disc_now()
        undone = db.undo_early_cc_bills()
        billed = db.bill_due_cc_installments()
        db.set_setting(AUTOBILL_SETTING, today_str)
        for month in undone:
            db.log_event("Installment", "unbilled_early_month", entity_name=month["product"],
                         description=f"{month['period']} (marked billed before its statement day)",
                         amount=month["amount"])
        for month in billed:
            db.log_event("Installment", "auto_billed_month", entity_name=month["product"],
                         description=month["period"], amount=month["amount"])
        if not log_disc:
            _save_card_hold_state()
            return
        last = db.get_disc_log(1)
        flips, cards = _card_hold_flips()
        notes = [f"{len(undone)} CC installment month(s) back on hold"] if undone else []
        notes += [f"{len(billed)} CC installment month(s) billed"] if billed else []
        if ran_on and ran_on[:7] < today_str[:7]:
            notes.append("a new month: its installments and loan payments count now")
        db.log_disc_event("Installment Auto-Billed" if billed else "Installment Early Bill Undone" if undone
                          else "New month" if notes else "Catching up",
                          last[0]["balance_after"] if last else old_disc, disc_now() - sum(e for _, e in flips),
                          ", ".join(notes) or "Since the last visit: a date passed, an update corrected a figure, "
                          "or something changed outside this app")
        # A statement day starts a hold and a pay day ends it: log the DISC change.
        _log_card_hold(flips, cards)


@contextmanager
def _money_change():
    """Everything written inside is kept, or none of it, and no other thread's change
    lands in between: a balance is read, worked on and written back.

    Lock order, everywhere: write lock, SMS lock, billing lock, database. Taking one
    that comes earlier while holding a later one can make two requests wait for each
    other for ever, so never ask for _sms_lock in here, and do nothing slow."""
    with _autobill_lock, db.transaction():
        yield


def atomic(action):
    """Decorator: *action* runs as one _money_change()."""
    @functools.wraps(action)
    def run(*args, **kwargs):
        with _money_change():
            return action(*args, **kwargs)
    return run


def one_view(action):
    """Decorator for a page's figures: all read at the same moment, so a bank SMS that
    lands half-way can't make a total differ from its own parts."""
    @functools.wraps(action)
    def run(*args, **kwargs):
        with db.transaction():
            return action(*args, **kwargs)
    return run


# ── next card bill waiting for payday ────────────────────────────────────────
# Which cards' next-bill installment months were held when last checked, so a
# change that only the date causes (statement day, pay day) still reaches the
# DISC log. Flows that log their own DISC change save the state without logging.
CARD_HOLD_SETTING = "cc_hold_state"


def _save_card_hold_state(cards: list[dict] | None = None) -> None:
    cards = card_summaries() if cards is None else cards
    db.set_setting(CARD_HOLD_SETTING,
                   json.dumps({str(c["id"]): bool(c["installments_held"]) for c in cards}))


def _sync_card_hold_log() -> None:
    """Log the DISC change when a card's next-bill installments start or stop
    waiting for payday, then save the new state."""
    _log_card_hold(*_card_hold_flips())


def _card_hold_flips() -> tuple[list[tuple[dict, float]], list[dict]]:
    """The cards whose hold differs from the saved state, each with its DISC effect
    (held → DISC goes up, counted → it goes down), and every card."""
    try:
        saved = json.loads(db.get_setting(CARD_HOLD_SETTING, "") or "{}")
    except ValueError:
        saved = {}
    cards = card_summaries()
    flips = []
    for card in cards:
        was_held = bool(saved.get(str(card["id"]), False))
        amount = card["statement_installments_total"]
        if was_held != card["installments_held"] and amount > 0:
            flips.append((card, amount if card["installments_held"] else -amount))
    return flips, cards


def _log_card_hold(flips: list[tuple[dict, float]], cards: list[dict]) -> None:
    if flips:
        running = db.get_discretionary_balance()["discretionary"] - sum(e for _, e in flips)
        for card, effect in flips:
            if effect > 0:
                until = date.fromisoformat(card["held_until"])
                note = (f"{card['name']}: next bill's installments {CUR} {effect:,.2f} wait for "
                        f"your paycheck (or {until.day} {until:%b})")
            else:
                note = f"{card['name']}: next bill's installments {CUR} {-effect:,.2f} now counted (pay day)"
            db.log_disc_event("Card Bill Hold", running, running + effect, note)
            running += effect
    _save_card_hold_state(cards)


def _rerun_auto_billing(log_disc: bool = True) -> None:
    """Something changed what is due: bill again now instead of waiting for tomorrow.
    *log_disc* False: in the middle of an action that logs its whole change itself."""
    db.set_setting(AUTOBILL_SETTING, "")
    _auto_bill_cards(log_disc)


@app.context_processor
def inject_account():
    workspace = g.get("workspace")
    user = g.get("user")
    if user:
        theme = themes.resolve(user["theme"], auth.list_user_themes(user["id"]))
    else:
        theme = themes.resolve(None)
    items, pins = _nav_items_for_user(), _nav_pins_for(user)
    return {
        "current_user": user,
        "current_workspace": workspace,
        "CUR": str(CUR) if workspace else "EGP",
        "shared_by": _shared_by(user, workspace),
        "is_main_workspace": bool(workspace)
        and os.path.abspath(workspace["db_file"]) == os.path.abspath(DB_PATH),
        "theme": theme,
        "nav_items": items,
        "nav_groups": themes.group_nav(items),
        "nav_pins": pins,
        "nav_sides": themes.nav_sides(pins, _recent_page(), [item[0] for item in items]),
        "nav_facts": _nav_facts,
        "life_plan": _life_plan_on(),
        "marriage_plan": _marriage_plan_on(),
        "to_confirm": _to_confirm(),
        "riba_view": feature_loans.riba_view(),
        "riba_asked": bool(user) and user["riba_view"] is not None,
    }


def _shared_by(user, workspace) -> str:
    """Whose database is open, when it isn't the person's own: most are called "My Finances"."""
    if not user or not workspace or workspace["owner_id"] in (None, user["id"]):
        return ""
    owner = auth.get_user(workspace["owner_id"])
    return owner["username"] if owner else ""


def _to_confirm() -> int:
    """How many bank messages wait for the person. Balances stay hidden until there are none."""
    try:
        return db.count_pending_bank_messages() if g.get("workspace") is not None else 0
    except Exception:   # the account page must open even when the database won't
        app.logger.exception("Could not count the waiting messages")
        return 0


def _marriage_plan_on() -> bool:
    """The marriage planner's switch for this database (off unless it was used)."""
    if g.get("workspace") is None:
        return False
    try:
        return db.get_setting("marriage_plan", "0") == "1"
    except Exception:   # the account page must open even when the database won't
        app.logger.exception("Could not read the marriage plan switch")
        return False


def _life_plan_on() -> bool:
    """The signed-in person's Life plan switch (Account page). Off by default:
    not everyone wants a backup and savings waterfall taken from each paycheck.
    Off, the paycheck goes donation → expenses and the backup fund is hidden."""
    user = g.get("user")
    return bool(user and user["life_plan"])


def _nav_items_for_user() -> list[tuple]:
    """The pages this person sees. With the Life plan off, the Life page keeps
    savings, paychecks and assets only, so its nav entry reads "Savings". The
    marriage planner is listed only where it is turned on."""
    life, marriage = _life_plan_on(), _marriage_plan_on()
    return [(key, href, "Savings" if key == "life" and not life else label, icon)
            for key, href, label, icon in themes.NAV_ITEMS
            if key != "marriage" or marriage]


def _nav_facts(key: str) -> list[tuple[str, str]]:
    """What the menu says under a page's name. Asked by the menu itself, so a page without one reads nothing."""
    return feature_paydays.brief(db) if key == "paydays" and g.get("workspace") else []


def _recent_page() -> str:
    """The page opened last that isn't in the bar by choice: this one, or what app.js wrote down."""
    here = next((i[0] for i in themes.NAV_ITEMS if i[1] == request.path), "")
    return here if here and here not in (*themes.NAV_ALWAYS, *_nav_pins_for(g.get("user"))) else request.cookies.get("recent_page", "")


def _nav_pins_for(user) -> list[str]:
    pins = _stored_nav_pins(user)
    if "marriage" in pins and not _marriage_plan_on():
        pins = themes.fill_nav_pins([p for p in pins if p != "marriage"])
    return pins


def _stored_nav_pins(user) -> list[str]:
    if user and user["nav_pins"]:
        try:
            pins = themes.valid_nav_pins(themes.migrate_nav_pins(json.loads(user["nav_pins"])))
        except ValueError:
            pins = None
        if pins:
            return pins
    return list(themes.DEFAULT_NAV_PINS)


# ── helpers ──────────────────────────────────────────────────────────────────
def row_to_dict(row):
    """Convert a sqlite3.Row (or None) to a plain dict."""
    if row is None:
        return None
    return dict(row)


def rows_to_list(rows):
    return [dict(r) for r in rows]


def today() -> str:
    return date.today().isoformat()


# ── checking what the user sent ──────────────────────────────────────────────
MAX_AMOUNT = 1e9
TEXT_NAME, TEXT_DESCRIPTION, TEXT_NOTE = 80, 200, 500


class InputError(ValueError):
    """A field failed its check; answered with a 400 and this message."""


@app.errorhandler(InputError)
def handle_input_error(error):
    return jsonify({"ok": False, "error": str(error)}), 400


def body() -> dict:
    """The request's JSON object ({} for any other JSON)."""
    data = request.get_json()
    return data if isinstance(data, dict) else {}


def amount_in(value, label: str = "amount", zero: bool = False, negative: bool = False) -> float:
    """A money figure rounded to the piaster. *zero* / *negative* allow those too."""
    try:
        if isinstance(value, bool):
            raise ValueError
        amount = float(value)
        if not math.isfinite(amount):
            raise ValueError
    except (TypeError, ValueError, OverflowError):
        raise InputError(f"Enter a valid {label}") from None
    if abs(amount) > MAX_AMOUNT:
        raise InputError(f"This {label} is too large")
    amount = round(amount, 2)
    if (amount < 0 and not negative) or (amount == 0 and not (zero or negative)):
        raise InputError(f"The {label} can't be negative" if zero else f"Enter {_a(label)} above zero")
    return amount + 0.0   # never −0


def _a(label: str) -> str:
    return ("an " if label[:1] in "aeiou" else "a ") + label


def whole_in(value, label: str, low: int, high: int) -> int:
    try:
        number = float(value)
        if isinstance(value, bool) or not math.isfinite(number) or number != int(number):
            raise ValueError
    except (TypeError, ValueError, OverflowError):
        raise InputError(f"The {label} must be a whole number") from None
    if not low <= number <= high:
        raise InputError(f"The {label} must be between {low} and {high}")
    return int(number)


def text_in(value, label: str, limit: int = TEXT_DESCRIPTION, required: bool = False) -> str:
    if value is None:
        value = ""
    if not isinstance(value, str):
        raise InputError(f"The {label} must be text")
    value = value.strip()
    if required and not value:
        raise InputError(f"Enter {_a(label)}")
    if len(value) > limit:
        raise InputError(f"The {label} can have up to {limit} characters")
    return value


def day_in(value, label: str = "date") -> str:
    """An ISO date; today when empty."""
    if value in (None, ""):
        return today()
    try:
        return date.fromisoformat(value).isoformat()
    except (TypeError, ValueError):
        raise InputError(f"Enter a valid {label}") from None


def _from_feature(check, *args):
    """A feature module's check, with its refusal answered like the ones here."""
    try:
        return check(*args)
    except _FeatureInputError as exc:
        raise InputError(str(exc)) from None


def not_found(what: str = "This item"):
    return jsonify({"ok": False, "error": f"{what} no longer exists"}), 404


def disc_now() -> float:
    return db.get_discretionary_balance()["discretionary"]


def get_account_or_404(account_id, kind: str, archived_ok: bool = False) -> dict:
    """Return the given account, or the primary one when *account_id* is empty. A
    removed account takes no new money: its balance counts nowhere."""
    if not account_id:
        return db.get_primary_account(kind)
    try:
        account = db.get_account(int(account_id))
    except (TypeError, ValueError, OverflowError):
        account = None
    if account is None or account["kind"] != kind or (account["is_archived"] and not archived_ok):
        abort(404)
    return account


def installment_card(inst) -> dict:
    """The card a CC installment is charged to."""
    return db.get_installment_card(inst)


def first_statement_period(inst) -> str:
    """First statement month (YYYY-MM) of a CC installment; '' for non-CC plans."""
    if not inst["is_cc_installment"]:
        return ""
    return cc_statement_period(inst["start_date"], installment_card(inst)["cutoff_day"])


def _cc_billing_status(inst, card: dict) -> dict:
    """Where a CC installment's latest month stands, for display.

    stage: 'upcoming' (bills on next_billing_date), 'billed' (on the card, waiting
    for a statement payment) or 'paid' (paid with a statement on paid_on).
    """
    if not inst["last_paid_month"] or inst["last_paid_month"] <= inst["statement_paid_through"]:
        stage = "paid" if inst["last_paid_month"] else "upcoming"
    else:
        stage = "billed"
    billed = inst["months"] - inst["remaining_months"]
    left = inst["remaining_months"] > 0 and inst["status"] == "active"
    return {
        "billing_stage": stage,
        "next_billing_date": cc_next_cutoff(date.today(), card["cutoff_day"]).isoformat() if left else "",
        "statement_paid_on": db.get_last_statement_payment_date(inst["id"]) if stage == "paid" else "",
        # Where the plan stands at the bank: months billed so far, the next one, what
        # the card still holds, and the statement that bills the last month.
        "billed_count": billed,
        "next_month_no": billed + 1 if left else 0,
        "next_amount": cc_month_amount(inst, billed + 1) if left else 0.0,
        "final_amount": cc_month_amount(inst, inst["months"]),
        "held_balance": cc_remaining_balance(inst) if left else 0.0,
        "last_statement_period": cc_last_statement_period(
            inst["start_date"], inst["months"], card["cutoff_day"]),
    }


def installments_to_list(rows):
    result = []
    for r in rows:
        item = {**dict(r), "first_statement_period": first_statement_period(r), "card_name": ""}
        if r["is_cc_installment"]:
            card = installment_card(r)
            item["card_name"] = card["name"]
            item.update(_cc_billing_status(r, card))
        result.append(item)
    return result


def bank_summaries() -> list[dict]:
    """Every bank account. *balance* is in the account's own currency; *in_main* is what that
    comes to in the main one (None without a rate), *counted* its part of Free to spend."""
    out = []
    for a in db.get_accounts("bank"):
        balance, rate = db.get_account_balance(a), db.account_rate(a)
        out.append({**a, "balance": balance, "unused": _bank_unused(a, balance), "is_savings": bool(a["is_savings"]),
                    "counts_in_disc": bool(a["counts_in_disc"]), "fx_own": bool(a["fx_own"]), "fx_rate": rate,
                    "in_main": None if rate is None else round(balance * rate, 2),
                    "counted": db.counted_bank_amount(a)})
    return out


def _savings_apart(banks: list[dict]) -> float:
    """Money in savings accounts that Free to spend leaves out: it goes with the savings."""
    return round(sum(b["in_main"] or 0 for b in banks if not b["counts_in_disc"]), 2)


def _bank_unused(bank: dict, balance: float) -> bool:
    """The "Payroll" row every database starts with, never touched: adding the first
    bank account fills it in, so nobody is left with an empty account beside theirs."""
    return (bank["balance_key"] == bank["name"] == PRIMARY_BANK_KEY and not balance
            and not (bank["last_verified"] or bank.get("bank_code") or bank.get("sms_digits")))


def card_summaries() -> list[dict]:
    return [{**db.get_card_state(c), "unused": _card_unused(c)} for c in db.get_accounts("card")]


def _card_unused(card: dict) -> bool:
    """The "Credit Card" row every database starts with, never touched: pages leave
    it out so a new user isn't warned about a card they don't have."""
    if (card["balance_key"] != PRIMARY_CARD_KEY or card["name"] != PRIMARY_CARD_KEY
            or card["credit_limit"] or card["last_verified"] or card.get("sms_digits")
            or card.get("bank_code")):
        return False
    row = db._execute(
        "SELECT EXISTS(SELECT 1 FROM transactions WHERE card_id IS NULL OR card_id = ?)"
        " OR EXISTS(SELECT 1 FROM installments WHERE is_cc_installment = 1"
        "           AND (card_id IS NULL OR card_id = ?))"
        " OR EXISTS(SELECT 1 FROM balances WHERE balance_type = ? AND amount != 0) AS used",
        (card["id"], card["id"], card["balance_key"]), fetch="one")
    return not row["used"]


def fmt(amount) -> str:
    return f"{CUR} {amount:,.2f}"


# ═══════════════════════════════════════════════════════════════════════════════
#  PAGE ROUTES
# ═══════════════════════════════════════════════════════════════════════════════

@app.route("/")
def index():
    return redirect(url_for("dashboard"))


@app.route("/dashboard")
def dashboard():
    is_admin = g.user["role"] in ("owner", "admin")
    return render_template("dashboard.html", question=db.newest_question(), invites=auth.invites_for(g.user["id"]),
                           waiting=auth.pending_count() if is_admin else 0)


@app.route("/credit-card")
def credit_card():
    return render_template("credit_card.html")


@app.route("/accounts")
def accounts():
    return render_template("accounts.html")


@app.route("/budget")
def budget():
    return render_template("budget.html")


@app.route("/next-month")
def next_month():
    return render_template("next_month.html")


@app.route("/debts")
def debts():
    return render_template("debts.html")


@app.route("/installments")
def installments():
    return render_template("installments.html")


@app.route("/donations")
def donations():
    return render_template("donations.html")


@app.route("/bucket-list")
def bucket_list():
    return render_template("bucket_list.html")


@app.route("/life")
def life():
    return render_template("life.html")


# Savings & Assets moved into the Life page, and Net Worth was retired.
@app.route("/savings-assets")
@app.route("/net-worth")
def legacy_life_pages():
    return redirect(url_for("life"))


@app.route("/marriage")
def marriage():
    return render_template("marriage.html")


@app.route("/disc-log")
def disc_log():
    return render_template("disc_log.html", old_drafts=_drafts_to_offer())


# ═══════════════════════════════════════════════════════════════════════════════
#  JSON API – DASHBOARD
# ═══════════════════════════════════════════════════════════════════════════════

@app.route("/api/dashboard")
@one_view
def api_dashboard():
    # Single source of truth: get_discretionary_balance() owns the formula.
    disc = db.get_discretionary_balance()
    active_debt_net = round(
        sum(float(person["balance"]) for person in db.get_all_person_balances()),
        2,
    )

    savings      = db.get_latest_savings_balance()
    assets_total = db.get_total_asset_value()
    breakdown = db.get_disc_breakdown()
    banks = bank_summaries()
    apart = _savings_apart(banks)
    certificates = feature_certificates.money_in(db)

    return jsonify({
        "banks":               banks,
        "main_currency":       db.main_currency(),
        "cards":               card_summaries(),
        "cash":                disc["cash_balance"],
        "assets":              round(savings + apart + certificates + assets_total, 2),
        "savings_accounts":    apart,
        "certificates":        certificates,
        "cc_spent":            disc["card_statements"],
        "recv":                disc["total_receivables"],
        "pay":                 disc["total_payables"],
        "active_debt_net":     active_debt_net,
        "savings":             savings,
        "active_expenses":     disc["amount_left_necessities"],
        "disc":                disc["discretionary"],
        "disc_breakdown":      breakdown,
        "coming":              _coming_in(disc["discretionary"]),
        "moods":               feature_moods.figures(db, disc, breakdown),
        "life":                _life_summary() if _life_plan_on() else None,
        "paycheck_account_id": _paycheck_account_id(),
        "overview":            _dashboard_overview(disc),
        # While a bank message waits for the person, the pages show no balance and no Free to spend.
        "to_confirm":          db.count_pending_bank_messages(),
    })


def _paycheck_account_id() -> int:
    """The bank account "Add paycheck" opens: the one the last paycheck went to."""
    runs = db.get_paycheck_runs(limit=1)
    last = db.get_account(runs[0]["account_id"]) if runs and runs[0]["account_id"] else None
    if last and not last["is_archived"]:
        return last["id"]
    return db.get_primary_account("bank")["id"]


def _dashboard_overview(disc: dict) -> dict:
    """The dashboard's money map: each page's headline, from the numbers the pages use."""
    banks = bank_summaries()
    cards = card_summaries()
    people = [float(p["balance"]) for p in db.get_all_person_balances(include_archived=True)]
    owed_to_me = [b for b in people if b > 0.005]
    i_owe = [-b for b in people if b < -0.005]

    # The DISC formula as two bars: what you have and are owed, and what goes out.
    # in − out == DISC (people are netted per person, which nets to the same total).
    flow_in = [{"name": b["name"], "amount": b["counted"], "kind": "bank"} for b in banks]
    flow_in.append({"name": "Cash", "amount": disc["cash_balance"], "kind": "cash"})
    flow_in.append({"name": "Owed to you", "amount": round(sum(owed_to_me), 2), "kind": "owed"})
    flow_in += [{"name": f"{c['name']} credit", "amount": round(-c["statement_owed"], 2), "kind": "credit"}
                for c in cards if c["statement_owed"] < 0]
    flow_out = [{"name": "You owe people", "amount": round(sum(i_owe), 2), "kind": "owe"}]
    flow_out += [{"name": f"{c['name']} statement", "amount": c["statement_owed"], "kind": "card"}
                 for c in cards if c["statement_owed"] > 0]
    flow_out += [
        {"name": "Budget items", "amount": disc["unpaid_budget"], "kind": "budget"},
        {"name": "Installments", "amount": disc["monthly_installments"], "kind": "installments"},
        {"name": "Loan payments", "amount": disc["monthly_loans"], "kind": "loan"},
        {"name": "Donation", "amount": disc["donation_remaining"], "kind": "donation"},
    ]
    flow_in = [f for f in flow_in if f["amount"] > 0.005]
    flow_out = [f for f in flow_out if f["amount"] > 0.005]

    items = db.get_all_budget_items()
    paid_items = sum(1 for i in items if i["is_checked"] or float(i["paid_amount"] or 0) >= float(i["amount"]))
    donation_target = _float_setting("monthly_donation_target")
    plan = _next_month_plan()

    plans = []
    for inst in installments_to_list(db.get_all_installments()):
        if inst["status"] != "active" or inst["remaining_months"] <= 0:
            continue
        done = inst["months"] - inst["remaining_months"]
        plans.append({
            "id": inst["id"],
            "name": inst["product"],
            "done": done,
            "months": inst["months"],
            "ends": inst["last_statement_period"] if inst["is_cc_installment"] else inst["end_date"][:7],
            "amount": inst["next_amount"] if inst["is_cc_installment"] else round(inst["monthly_amount"], 2),
            "card_name": inst["card_name"],
        })

    marriage = db.get_marriage_plan()["summary"] if _marriage_plan_on() else None
    bucket = db.get_all_bucketlist_items()
    log_today = db._execute("SELECT COUNT(*) AS n FROM disc_log WHERE logged_at LIKE ?",
                            (f"{today()}%",), fetch="one")["n"]
    return {
        "flow_in": flow_in,
        "flow_out": flow_out,
        "budget": {"paid": paid_items, "total": len(items), "unpaid": disc["unpaid_budget"]},
        "donation": {"target": round(donation_target, 2),
                     "given": round(db.get_current_period_donations_total(), 2)},
        "next_month": {"needed": plan["needed"], "expected": plan["expected"], "period": plan["period"],
                       "planned": bool(plan["items"] or plan["installments"] or plan["expected"])},
        "installments": {
            "plans": plans,
            "monthly": round(sum(p["amount"] for p in plans), 2),
            "held": round(sum(c["amount_on_hold"] for c in cards), 2),
        },
        "marriage": marriage and {
            "target": db.get_setting("marriage_target_month", ""),
            "fund": marriage["current_fund"],
            "monthly": _float_setting("marriage_monthly_saving"),
            "projected": marriage["projected_funds"],
            "planned": marriage["total_planned"],
            "gap": marriage["funding_gap"],
            "bought": marriage["items_bought"],
            "items": marriage["items_total"],
        },
        "bucket": {
            "done": sum(1 for b in bucket if b["is_acquired"]),
            "total": len(bucket),
            "left_cost": round(sum(b["cost"] or 0 for b in bucket if not b["is_acquired"]), 2),
            "spent": round(sum(b["cost"] or 0 for b in bucket if b["is_acquired"]), 2),
        },
        "people": {"owed_to_me": round(sum(owed_to_me), 2), "owed_to_me_count": len(owed_to_me),
                   "i_owe": round(sum(i_owe), 2), "i_owe_count": len(i_owe)},
        "bank_sms_waiting": db.count_pending_bank_messages(),
        "log_today": log_today,
    }


def _set_card_available(card: dict, new_balance: float, description: str,
                        txn_date: str | None = None, verify: bool = True) -> int | None:
    """Set a card's available balance, logging the difference as a Debit (spent)
    or Credit (payment/refund) transaction, and mark the balance verified.
    Returns the difference's transaction id (None when nothing changed)."""
    diff = round(new_balance - db.get_card_state(card)["available"], 2)   # positive = credit/payment; negative = debit/spent
    txn_id = None
    if diff != 0:
        txn_type = "Credit" if diff > 0 else "Debit"
        amount   = abs(diff)
        old_disc = db.get_discretionary_balance()["discretionary"]
        db.set_account_balance(card, new_balance)
        txn_id = db.add_transaction(amount=amount, txn_type=txn_type,
                                    description=description, txn_date=txn_date or today(),
                                    card_id=card["id"])
        ledger.card_txn_added(db, txn_id, balance_update=True)
        new_disc = db.get_discretionary_balance()["discretionary"]
        db.log_disc_event("CC Balance Update", old_disc, new_disc, description)
        db.log_event("CreditCard", "balance_updated",
                     entity_name=card["name"],
                     description=description or f"{txn_type} {CUR} {amount:,.2f}",
                     amount=amount)
    if verify:
        db.mark_account_verified(card["id"])
    return txn_id


@app.route("/api/dashboard/cc-balance", methods=["POST"])
@atomic
def api_update_cc_balance():
    """Update CC available balance directly (e.g. after reviewing statement)."""
    data = body()
    card = get_account_or_404(data.get("card_id"), "card")
    balance = amount_in(data.get("balance"), "balance", negative=True)   # over the limit is real
    _set_card_available(card, balance, text_in(data.get("description"), "description"),
                        day_in(data.get("date")))
    return jsonify({"ok": True})


def _set_bank_balance(account: dict, amount: float, description: str = "") -> None:
    """Set a bank account's balance, log it, and mark it verified today."""
    old_disc = db.get_discretionary_balance()["discretionary"]
    db.set_account_balance(account, amount)
    new_disc = db.get_discretionary_balance()["discretionary"]
    db.log_disc_event(account["name"], old_disc, new_disc, description)
    db.log_event("Payroll", "updated", entity_name=account["name"],
                 description=description or f"Set to {CUR} {amount:,.2f}", amount=amount)
    db.mark_account_verified(account["id"])


@app.route("/api/dashboard/payroll", methods=["POST"])
@atomic
def api_update_payroll():
    """Update a bank balance, or add a paycheck.

    mode "balance" (default): set the balance to *amount*, whatever moved it.
    mode "paycheck": the user types the paycheck and the real balance after it.
    Nothing is derived from the two: the paycheck alone is the base of the
    donation and Life split, and the balance is saved as typed (it may also
    reflect spending that was never logged).
    """
    data = body()
    account = get_account_or_404(data.get("account_id"), "bank")
    description = text_in(data.get("description"), "description")
    if data.get("mode") != "paycheck":
        amount = amount_in(data.get("amount"), "balance", negative=True)   # overdrafts are real
        _set_bank_balance(account, amount, description)
        return jsonify({"ok": True, "paycheck_detected": False})

    try:
        paycheck_amount = round(float(data.get("paycheck_amount")), 2)
        balance_after = round(float(data.get("balance_after")), 2)
        if (not math.isfinite(paycheck_amount) or not math.isfinite(balance_after)
                or not 0 < paycheck_amount <= MAX_AMOUNT or not 0 <= balance_after <= MAX_AMOUNT):
            raise ValueError
    except (TypeError, ValueError, OverflowError):
        return jsonify({"error": "Enter the paycheck amount and the balance after it"}), 400
    _from_feature(in_main, db, account)
    source = _pay_source(data.get("source"), account)
    if db.has_paycheck_recorded_on(account["id"], today()) and not data.get("confirm_same_day"):
        return jsonify({"error": "A paycheck was already added today.", "same_day": True}), 422

    side = feature_paydays.is_side(db, source)
    cycle = _cycle_paychecks(side)
    if cycle["first"]:
        # The cycle's first paycheck: every DISC input must be current first, so
        # the "before" snapshot is a true picture of what was left from last month.
        try:
            confirmed = _apply_precheck(account, data.get("precheck") or {})
        except (TypeError, ValueError, AttributeError):
            return jsonify({"error": "Invalid pre-check values"}), 400
        blockers = _readiness_blockers(account, confirmed)
        if blockers:
            return jsonify({
                "error": "A few figures still need checking before the paycheck.",
                "blockers": blockers,
            }), 422

    disc_before = db.get_discretionary_balance()
    before = db.get_disc_breakdown()
    run_id = db.add_paycheck_run(account["id"], paycheck_amount, before["disc"], before,
                                 source["id"] if source else None, side)
    db.set_account_balance(account, balance_after)
    db.mark_account_verified(account["id"])

    # Recording the paycheck also releases a card bill that was waiting for it.
    disc_after = db.get_discretionary_balance()
    released = round(disc_before["card_installments_held"] - disc_after["card_installments_held"], 2)
    note = f"Paycheck {CUR} {paycheck_amount:,.2f} added · balance {CUR} {balance_after:,.2f}"
    if released > 0:
        note += f" · next card bill {CUR} {released:,.2f} now counted"
    if description:
        note = f"{description} · {note}"
    if source:
        note = f"{source['name']} · {note}"
    db.log_disc_event(account["name"], disc_before["discretionary"], disc_after["discretionary"], note)
    db.log_event("Paycheck", "added", entity_name=account["name"], description=note,
                 amount=paycheck_amount)
    _save_card_hold_state()
    return jsonify({
        "ok": True,
        "paycheck_detected": True,
        "run_id": run_id,
        "paycheck_amount": paycheck_amount,
        "split": _paycheck_split_preview(paycheck_amount, cycle, not source or source["shares"]),
        "source": source["id"] if source else None,
    })


@app.route("/api/dashboard/cash", methods=["POST"])
@atomic
def api_update_cash():
    """Save the banknotes counted. Counting always sets the whole wallet."""
    sent = body().get("denominations")
    if not isinstance(sent, dict):
        raise InputError("Enter how many of each banknote you have")
    counts = _from_feature(feature_currency.parse_notes, db, sent)
    before = db.get_discretionary_balance()
    db.set_setting("cash_denominations", json.dumps(counts))
    db.set_setting("cash_verified_at", today())
    after = db.get_discretionary_balance()
    old_cash, new_cash = before["cash_balance"], after["cash_balance"]
    note = f"Counted: {CUR} {old_cash:,.2f} → {CUR} {new_cash:,.2f}"
    db.log_disc_event("Cash", before["discretionary"], after["discretionary"], note)
    if old_cash != new_cash:
        db.log_event("Cash", "counted", entity_name="Cash", description=note, amount=new_cash)
    return jsonify({"ok": True, "cash": new_cash})


@app.route("/api/dashboard/cash")
def api_get_cash():
    raw = db.get_setting("cash_denominations", "")
    try:
        counts = json.loads(raw or "{}")
    except ValueError:
        counts = {}
    return jsonify(counts if isinstance(counts, dict) else {})


# ═══════════════════════════════════════════════════════════════════════════════
#  JSON API – MARRIAGE PLANNER
# ═══════════════════════════════════════════════════════════════════════════════

class MarriageInputError(ValueError):
    """A marriage planner field failed validation; answered with a 400."""


@app.errorhandler(MarriageInputError)
def handle_marriage_input_error(error):
    return jsonify({"ok": False, "error": str(error)}), 400


def _marriage_amount(value) -> float:
    if isinstance(value, bool):
        raise MarriageInputError("Amounts must be numbers")
    try:
        amount = float(value)
    except (TypeError, ValueError):
        raise MarriageInputError("Amounts must be numbers") from None
    if not math.isfinite(amount) or not 0 <= amount <= MAX_AMOUNT:
        raise MarriageInputError("Amounts must be zero or more")
    return round(amount, 2)


def _marriage_month(value, required=False) -> str:
    month = str(value or "").strip()
    if month and not MONTH_RE.fullmatch(month):
        raise MarriageInputError("Month must be YYYY-MM")
    if month and abs(int(month[:4]) - date.today().year) > 20:
        raise MarriageInputError("Choose a month within the next 20 years")
    if required and not month:
        raise MarriageInputError("Month required")
    return month


def _marriage_text(value, label) -> str:
    text = str(value or "").strip()
    if not text:
        raise MarriageInputError(f"{label} required")
    if len(text) > TEXT_NAME:
        raise MarriageInputError(f"{label} can have up to {TEXT_NAME} characters")
    return text


def _marriage_purchase_fields(data: dict) -> dict:
    """Validated purchase fields, for the keys present in *data*."""
    parsers = {
        "category": lambda v: languages.wedding_name(_marriage_text(v, "Category")),
        "room": lambda v: languages.wedding_name(str(v or "").strip()[:TEXT_NAME]),
        "name": lambda v: languages.wedding_name(_marriage_text(v, "Name")),
        "estimate": lambda v: _marriage_amount(v or 0),
        "actual": lambda v: None if v in (None, "") else _marriage_amount(v),
        "planned_month": _marriage_month,
    }
    return {key: parse(data[key]) for key, parse in parsers.items() if key in data}


def _marriage_contribution_fields(data: dict) -> dict:
    """Validated contribution fields, for the keys present in *data*."""
    parsers = {
        "name": lambda v: _marriage_text(v, "Name"),
        "amount": lambda v: _marriage_amount(v or 0),
        "expected_month": lambda v: _marriage_month(v, required=True),
    }
    return {key: parse(data[key]) for key, parse in parsers.items() if key in data}


@app.route("/api/marriage")
def api_marriage():
    return jsonify(db.get_marriage_plan())


@app.route("/api/marriage/plan", methods=["POST"])
def api_marriage_plan():
    """Show or hide the marriage planner in this database. Nothing is deleted."""
    enabled = body().get("enabled")
    if not isinstance(enabled, bool):
        raise InputError("enabled must be true or false")
    db.set_setting("marriage_plan", "1" if enabled else "0")
    db.log_event("Marriage", "turned_on" if enabled else "turned_off", entity_name="Marriage plan")
    return jsonify({"ok": True, "enabled": enabled})


@app.route("/api/marriage/settings", methods=["POST"])
def api_marriage_settings():
    data = body()
    settings = {}
    if "target" in data:
        settings["marriage_target_month"] = _marriage_month(data["target"])
    for key, setting in (("budget", "marriage_total_budget"),
                         ("fund_balance", "marriage_fund_balance"),
                         ("monthly_saving", "marriage_monthly_saving")):
        if key in data:
            settings[setting] = str(_marriage_amount(data[key] or 0))
    for setting, value in settings.items():
        db.set_setting(setting, value)
    return jsonify({"ok": True})


@app.route("/api/marriage/purchases", methods=["POST"])
def api_marriage_add_purchase():
    data = body()
    fields = _marriage_purchase_fields({
        "category": data.get("category"), "room": data.get("room"), "name": data.get("name"),
        "estimate": data.get("estimate"), "planned_month": data.get("planned_month"),
    })
    db.add_marriage_purchase(
        fields["category"], fields["room"], fields["name"],
        fields["estimate"], fields["planned_month"],
    )
    return jsonify({"ok": True})


@app.route("/api/marriage/purchases/<int:item_id>", methods=["PUT"])
def api_marriage_update_purchase(item_id):
    fields = _marriage_purchase_fields(body())
    if not fields:
        return jsonify({"ok": False, "error": "No changes"}), 400
    db.update_marriage_purchase(item_id, **fields)
    return jsonify({"ok": True})


@app.route("/api/marriage/purchases/<int:item_id>/purchase", methods=["POST"])
def api_marriage_purchase(item_id):
    data = body()
    db.set_marriage_purchased(item_id, _marriage_amount(data.get("actual")))
    return jsonify({"ok": True})


@app.route("/api/marriage/purchases/<int:item_id>/unpurchase", methods=["POST"])
def api_marriage_unpurchase(item_id):
    db.set_marriage_purchased(item_id, None)
    return jsonify({"ok": True})


@app.route("/api/marriage/purchases/<int:item_id>", methods=["DELETE"])
def api_marriage_delete_purchase(item_id):
    db.delete_marriage_purchase(item_id)
    return jsonify({"ok": True})


@app.route("/api/marriage/contributions", methods=["POST"])
def api_marriage_add_contribution():
    data = body()
    fields = _marriage_contribution_fields({
        "name": data.get("name"), "amount": data.get("amount"),
        "expected_month": data.get("expected_month"),
    })
    db.add_marriage_contribution(fields["name"], fields["amount"], fields["expected_month"])
    return jsonify({"ok": True})


@app.route("/api/marriage/contributions/<int:contribution_id>", methods=["PUT"])
def api_marriage_update_contribution(contribution_id):
    fields = _marriage_contribution_fields(body())
    if not fields:
        return jsonify({"ok": False, "error": "No changes"}), 400
    db.update_marriage_contribution(contribution_id, **fields)
    return jsonify({"ok": True})


@app.route("/api/marriage/contributions/<int:contribution_id>/toggle", methods=["POST"])
def api_marriage_toggle_contribution(contribution_id):
    to = (request.get_json(silent=True) or {}).get("to")
    now = next((c["is_received"] for c in db.get_marriage_plan()["contributions"] if c["id"] == contribution_id), None)
    if not isinstance(to, bool) or to != bool(now):
        db.toggle_marriage_contribution(contribution_id)
    return jsonify({"ok": True})


@app.route("/api/marriage/contributions/<int:contribution_id>", methods=["DELETE"])
def api_marriage_delete_contribution(contribution_id):
    db.delete_marriage_contribution(contribution_id)
    return jsonify({"ok": True})


@app.route("/api/marriage/savings/<month>", methods=["PUT"])
def api_marriage_month_saving(month):
    month = _marriage_month(month, required=True)
    amount = (body()).get("amount")
    db.set_marriage_month_saving(month, None if amount in (None, "") else _marriage_amount(amount))
    return jsonify({"ok": True})


# ═══════════════════════════════════════════════════════════════════════════════
#  JSON API – CREDIT CARD
# ═══════════════════

@app.route("/api/cc/transactions")
def api_cc_transactions():
    card = get_account_or_404(request.args.get("card_id"), "card")
    return jsonify(rows_to_list(db.get_all_transactions(card)))


@app.route("/api/cc/balance")
def api_cc_balance():
    card = get_account_or_404(request.args.get("card_id"), "card")
    return jsonify(db.get_card_state(card))


@app.route("/api/cc/transaction", methods=["POST"])
@atomic
def api_cc_add_transaction():
    data = body()
    card = get_account_or_404(data.get("card_id"), "card")
    amount = amount_in(data.get("amount"))
    txn_type = data.get("type")
    if txn_type not in ("Debit", "Credit"):
        raise InputError("Choose spent (Debit) or paid back (Credit)")
    description = text_in(data.get("description"), "description")
    txn_date = day_in(data.get("date"))

    old_disc = db.get_discretionary_balance()["discretionary"]
    current_balance = db.get_card_state(card)["available"]

    if txn_type == "Debit":
        new_balance = current_balance - amount
    else:
        new_balance = current_balance + amount

    db.set_account_balance(card, new_balance)
    txn_id = db.add_transaction(amount=amount, txn_type=txn_type,
                                description=description, txn_date=txn_date, card_id=card["id"])
    ledger.card_txn_added(db, txn_id)
    new_disc = db.get_discretionary_balance()["discretionary"]
    db.log_disc_event("CC Transaction", old_disc, new_disc, description)
    db.log_event("CreditCard", txn_type.lower(), entity_name=card["name"],
                 description=description, amount=amount)
    return jsonify({"ok": True})


@app.route("/api/cc/pay-statement", methods=["POST"])
@atomic
def api_cc_pay_statement():
    """Pay the card's statement in one step.

    The statement already includes the billed installment months, so the payment
    covers those first (oldest first), then card spending. The card gets a Credit,
    the bank (if chosen) goes down by the same amount, and DISC does not move.
    """
    data = body()
    card = get_account_or_404(data.get("card_id"), "card")
    amount = amount_in(data.get("amount"), "amount you paid")
    bank = get_account_or_404(data["bank_id"], "bank") if data.get("bank_id") else None
    if bank:
        _from_feature(in_main, db, bank)
    paid = _pay_card_statement(card, amount, bank, day_in(data.get("date")))
    state = db.get_card_state(card)
    return jsonify({
        "ok": True,
        "amount": amount,
        "installments": paid["installments"],
        "spending": paid["spending"],
        "credit": paid["credit"],
        "available": state["available"],
        "still_owed": state["statement_due"]["total"],
        "statement_left": state["statement_estimate"],
    })


def _pay_card_statement(card: dict, amount: float, bank: dict | None, paid_on: str,
                        note: str = "") -> dict:
    """Record a statement payment: a card Credit that covers billed installment
    months first (oldest first), then spending. *bank* (or None to leave every
    bank balance alone) goes down by the same amount, so DISC does not move.
    Returns what the payment covered, plus its card transaction id."""
    _rerun_auto_billing()   # every month on the statement in hand must be billed first
    old_disc = db.get_discretionary_balance()["discretionary"]
    before = db.get_card_state(card)
    db.set_account_balance(card, before["available"] + amount)
    txn_id = db.add_transaction(amount=amount, txn_type="Credit", description="Statement payment",
                                txn_date=paid_on, card_id=card["id"])
    covered = db.apply_statement_payment(card, txn_id, amount, bank["id"] if bank else None,
                                         paid_on, spending_owed=before["statement_due"]["spending"])
    if bank:
        db.set_account_balance(bank, db.get_account_balance(bank) - amount)
        db.log_event("Payroll", "statement_payment", entity_name=bank["name"],
                     description=f"Paid {card['name']} statement", amount=amount)
    new_disc = db.get_discretionary_balance()["discretionary"]
    db.log_disc_event("CC Statement Payment", old_disc, new_disc,
                      f"{card['name']} {CUR} {amount:,.2f}" + (f" from {bank['name']}" if bank else "")
                      + note)
    db.log_event("CreditCard", "statement_paid", entity_name=card["name"],
                 description=", ".join(f"{m['product']} ({m['period']})" for m in covered["installments"]),
                 amount=amount)
    return {**covered, "txn_id": txn_id}


def _reverse_card_txn(card: dict, txn: dict) -> None:
    """Undo a card transaction: restore the available balance and delete the row."""
    current = db.get_card_state(card)["available"]
    if txn["txn_type"] == "Debit":
        new_balance = current + txn["amount"]
    else:
        new_balance = current - txn["amount"]
    db.set_account_balance(card, new_balance)
    db.delete_transaction(txn["id"])


@app.route("/api/cc/transaction/<int:row_id>", methods=["DELETE"])
@atomic
def api_cc_undo_transaction(row_id):
    txn = row_to_dict(db.get_transaction(row_id))
    if not txn:
        return jsonify({"ok": False, "error": "Not found"}), 404
    card = get_account_or_404(txn["card_id"], "card", archived_ok=True)
    _undo_card_txn(card, txn)
    return jsonify({"ok": True})


def _undo_card_txn(card: dict, txn: dict, note: str = "") -> None:
    """Delete a card transaction and restore the available balance. A statement
    payment also puts back the installments it covered and its bank."""
    row_id = txn["id"]
    old_disc = db.get_discretionary_balance()["discretionary"]
    payment = db.get_statement_payment(row_id)
    if payment:
        # A "Pay statement": put the installments it covered and the bank back too.
        db.undo_statement_payment(row_id)
        bank = db.get_account(payment["bank_id"]) if payment["bank_id"] else None
        if bank:
            db.set_account_balance(bank, db.get_account_balance(bank) + payment["amount"])
    _reverse_card_txn(card, txn)
    if payment:
        _rerun_auto_billing(log_disc=False)   # a month paid early whose statement day has passed bills again
    new_disc = db.get_discretionary_balance()["discretionary"]
    note = note or f"Reversed txn #{row_id}: {txn.get('description', '')}"
    db.log_disc_event("CC Undo", old_disc, new_disc, note)
    db.log_event("CreditCard", "transaction_deleted", entity_name=card["name"],
                 description=note, amount=txn["amount"])


# ═══════════════════════════════════════════════════════════════════════════════
#  JSON API – ACCOUNTS (bank accounts and credit cards)
# ═══════════════════════════════════════════════════════════════════════════════

def _parse_account_fields(data: dict) -> tuple[dict | None, str | None]:
    """Validate an account form. Returns (fields, error)."""
    name = text_in(data.get("name"), "name", TEXT_NAME, required=True)
    try:
        credit_limit = amount_in(data.get("credit_limit") or 0, "limit", zero=True)
        cutoff_day = int(data.get("cutoff_day") or 0)
    except InputError:
        raise
    except (TypeError, ValueError, OverflowError):
        return None, "Enter valid numbers"
    if not math.isfinite(credit_limit) or credit_limit > 1e9:
        return None, "Enter valid numbers"
    if credit_limit < 0:
        return None, "Limit can't be negative"
    if not 0 <= cutoff_day <= 31:
        return None, "Cutoff day must be between 1 and 31"
    return {"name": name, "credit_limit": credit_limit, "cutoff_day": cutoff_day}, None


def _parse_sms_digits(raw, account_id: int | None) -> tuple[str | None, str | None]:
    """The bank-SMS numbers typed for an account ("1111, 2222 3333") as
    "1111,2222,3333". Returns (digits, error); digits is None when not sent."""
    if raw is None:
        return None, None
    found = re.findall(r"\d+", str(raw))
    if any(not 3 <= len(d) <= 6 for d in found):
        return None, "Card and account numbers are the last 3 to 6 digits, e.g. 1234"
    digits = list(dict.fromkeys(found))
    for other in db.get_accounts("bank") + db.get_accounts("card"):
        if other["id"] == account_id:
            continue
        taken = set(digits) & set(filter(None, (other.get("sms_digits") or "").split(",")))
        if taken:
            return None, f"{', '.join(sorted(taken))} is already set on {other['name']}"
    return ",".join(digits), None


def _parse_card_holders(raw, digits_csv: str) -> tuple[list[dict] | None, list[str], str | None]:
    """The "who uses each card" list sent with an account form:
    [{"digits", "uid", "label", "backfill"}]. A number without a uid is the
    user's own. Returns (holders or None when not sent, numbers to backfill, error)."""
    if raw is None:
        return None, [], None
    if not isinstance(raw, list):
        return None, [], "Card holders must be a list"
    numbers = [d for d in (digits_csv or "").split(",") if d]
    holders, backfill = [], []
    for item in raw:
        if not isinstance(item, dict):
            return None, [], "Card holders must be a list"
        digits = str(item.get("digits") or "").strip()
        uid = str(item.get("uid") or "").upper().strip()
        if not uid:
            continue
        if digits not in numbers:
            return None, [], f"•{digits} isn't one of this account's numbers"
        person = db.get_person(uid)
        current = db.get_card_holder(digits)
        if person is None or (person["is_archived"] and not (current and current["uid"] == uid)):
            return None, [], "Choose someone from Debts for each card"
        label = str(item.get("label") or "").strip()[:40]
        holders.append({"digits": digits, "uid": uid, "label": label})
        if item.get("backfill"):
            backfill.append(digits)
    return holders, backfill, None


def _holder_unclaimed() -> dict[str, dict]:
    """Recorded card SMS that put nothing on anyone's debts yet, per number:
    what linking a holder can add (charges count up, refunds down)."""
    refunds = tuple(k for k in SMS_HOLDER_KINDS if k not in SMS_HOLDER_CHARGES)
    return {f"{r['account_id']}:{r['digits']}": {"count": r["n"], "total": round(r["total"], 2)}
            for r in db.applied_message_totals(SMS_HOLDER_CHARGES, refunds)}


def _holder_backfill(account: dict, digits: str) -> dict:
    """Put the card SMS already recorded for *digits* on its holder's debts,
    oldest first (each one undoes with its message)."""
    count, total = 0, 0.0
    old_disc = _sms_disc()
    holder = db.get_card_holder(digits)
    for msg in sorted(db.list_bank_messages("applied", limit=-1), key=lambda m: (m["event_at"], m["id"])):
        if (msg["account_id"] != account["id"] or msg["kind"] not in SMS_HOLDER_KINDS
                or (msg["parsed"].get("digits") or "") != digits or msg["result"].get("holder")):
            continue
        amount = msg["result"].get("amount") or msg["parsed"].get("amount") or 0.0
        info = _sms_apply_holder(msg, account, amount, bank_sms.event_date(msg["event_at"]), log=False)
        if info:
            db.update_bank_message(msg["id"], result={**msg["result"], **info})
            count += 1
            total += amount if msg["kind"] in SMS_HOLDER_CHARGES else -amount
    if count and holder:
        db.log_disc_event("Debts", old_disc, _sms_disc(),
                          f"{holder['full_name']}: {count} earlier charges on "
                          f"{holder['label'] or '•' + digits} ({CUR} {total:,.2f}) added to their debts")
    return {"count": count, "total": round(total, 2)}


def _save_card_holders(account: dict, holders: list[dict] | None, backfill: list[str]) -> dict:
    """Store the account's holders (or keep them, dropping numbers it no longer
    has), then add earlier charges for the numbers asked."""
    numbers = [d for d in (db.get_account(account["id"])["sms_digits"] or "").split(",") if d]
    if holders is None:
        db.prune_card_holders(account["id"], numbers)
    else:
        db.set_card_holders(account["id"], holders)
        db.log_event("Account", "card_holders", entity_name=account["name"],
                     description=", ".join(f"•{h['digits']} {h['uid']}" for h in holders) or "none")
    added = {"count": 0, "total": 0.0}
    for digits in backfill:
        got = _holder_backfill(account, digits)
        added = {"count": added["count"] + got["count"], "total": round(added["total"] + got["total"], 2)}
    return added


@app.route("/api/accounts")
@one_view
def api_accounts():
    holders: dict[int, list] = {}
    for h in db.get_card_holders():
        holders.setdefault(h["account_id"], []).append(h)
    unclaimed = _holder_unclaimed()

    def extra(a: dict) -> dict:
        numbers = [d for d in (a.get("sms_digits") or "").split(",") if d]
        return {**bank_terms.view(a),
                "below_min": bank_terms.below_minimum(a, a.get("balance", 0.0)),
                "holders": holders.get(a["id"], []),
                "unclaimed": {d: unclaimed[f"{a['id']}:{d}"] for d in numbers if f"{a['id']}:{d}" in unclaimed}}
    return jsonify({
        "banks": [{**a, **extra(a)} for a in bank_summaries()],
        "cards": [{**c, **extra(c)} for c in card_summaries()],
        "persons": [{"uid": p["uid"], "full_name": p["full_name"]} for p in db.get_all_person_balances(False)],
    })


@app.route("/api/accounts", methods=["POST"])
def api_accounts_add():
    with _sms_lock, _money_change():   # a holder's earlier charges come from the SMS
        return _accounts_add()


def _accounts_add():
    data = request.get_json() or {}
    kind = data.get("kind")
    if kind not in ("bank", "card"):
        return jsonify({"ok": False, "error": "Invalid account type"}), 400
    fields, error = _parse_account_fields(data)
    if not error:
        bank_columns, error = bank_terms.parse_form(data, kind)
    if error:
        return jsonify({"ok": False, "error": error}), 400
    balance = amount_in(data.get("balance") or 0, "balance", negative=True)
    sms_digits, error = _parse_sms_digits(data.get("sms_digits"), None)
    if error:
        return jsonify({"ok": False, "error": error}), 400
    holders, backfill, error = _parse_card_holders(data.get("holders"), sms_digits or "")
    if error:
        return jsonify({"ok": False, "error": error}), 400
    try:
        options = feature_currency.account_options(db, data, None)
    except _FeatureInputError as exc:
        return jsonify({"ok": False, "error": str(exc)}), 400
    old_disc = db.get_discretionary_balance()["discretionary"]
    account_id = db.add_account(kind, **fields)
    db.set_account_options(account_id, **options)
    bank_terms.save(db, account_id, bank_columns)
    if sms_digits:
        db.set_account_sms_digits(account_id, sms_digits)
    if kind == "bank" and balance:
        db.set_account_balance(db.get_account(account_id), balance)
        db.mark_account_verified(account_id)   # typed just now
    new_disc = db.get_discretionary_balance()["discretionary"]
    db.log_disc_event(fields["name"], old_disc, new_disc, "Account added")
    db.log_event("Account", "added", entity_name=fields["name"], amount=balance or None)
    added = None
    if holders:
        added = _save_card_holders(db.get_account(account_id), holders, backfill)
    return jsonify({"ok": True, "id": account_id, "backfilled": added})


@app.route("/api/accounts/<int:account_id>", methods=["PUT"])
def api_accounts_update(account_id):
    with _sms_lock, _money_change():
        return _accounts_update(account_id)


def _accounts_update(account_id):
    account = db.get_account(account_id)
    if account is None:
        return jsonify({"ok": False, "error": "Not found"}), 404
    data = body()
    if account["kind"] == "card":   # a field that wasn't sent stays as it is
        data = {"credit_limit": account["credit_limit"], "cutoff_day": account["cutoff_day"], **data}
    fields, error = _parse_account_fields(data)
    if not error:
        fields["sms_digits"], error = _parse_sms_digits(data.get("sms_digits"), account_id)
    holders, backfill = None, []
    if not error:
        digits_csv = fields["sms_digits"] if fields["sms_digits"] is not None else account["sms_digits"]
        holders, backfill, error = _parse_card_holders(data.get("holders"), digits_csv)
    if not error:
        bank_columns, error = bank_terms.parse_form(data, account["kind"], account)   # not sent = unchanged
    options = None
    if not error:
        try:
            options = feature_currency.account_options(db, data, account)
        except _FeatureInputError as exc:
            error = str(exc)
    if error:
        return jsonify({"ok": False, "error": error}), 400
    old_disc = db.get_discretionary_balance()["discretionary"]
    db.update_account(account, **fields)
    db.set_account_options(account_id, **options)
    bank_terms.save(db, account_id, bank_columns)
    if account["kind"] == "card":
        _rerun_auto_billing(log_disc=False)   # a new statement day can bring a billing forward
    new_disc = db.get_discretionary_balance()["discretionary"]
    db.log_disc_event(fields["name"], old_disc, new_disc, "Account updated")
    db.log_event("Account", "updated", entity_name=fields["name"])
    added = _save_card_holders(db.get_account(account_id), holders, backfill)
    return jsonify({"ok": True, "backfilled": added})


@app.route("/api/accounts/<int:account_id>", methods=["DELETE"])
@atomic
def api_accounts_remove(account_id):
    account = db.get_account(account_id)
    if account is None:
        return jsonify({"ok": False, "error": "Not found"}), 404
    if account["is_primary"]:
        return jsonify({"ok": False, "error": "The main account can't be removed"}), 400
    if account["kind"] == "bank":
        if db.get_account_balance(account):
            return jsonify({"ok": False, "error": "Set the balance to 0 first"}), 400
    else:
        state = db.get_card_state(account)
        if state["raw_outstanding"]:
            return jsonify({"ok": False, "error": "Pay off this card first"}), 400
        if any(r["is_cc_installment"] and r["status"] == "active" and r["card_id"] == account_id
               for r in db.get_all_installments()):
            return jsonify({"ok": False, "error": "This card has active installments"}), 400
    db.archive_account(account_id)
    db.log_event("Account", "removed", entity_name=account["name"])
    return jsonify({"ok": True})


# ═══════════════════════════════════════════════════════════════════════════════
#  JSON API – BANK SMS (alerts from the Android app, the iPhone Shortcut, or pasted)
#
#  Each SMS becomes one event. bank_sms.parse() reads the wordings it knows
#  exactly (CIB); a shape the user confirmed before (features/sms_reader.py)
#  reads the same wording again; llm_reader.py, a tiny language model on this
#  server, reads everything else in the background. The model reads every
#  message: on ones already recorded it only adds tags, and a figure that
#  differs is flagged, never applied. The first message of a new shape waits
#  for one tap. One-time codes are thrown away before anything is stored.
#  An event's account comes from the last digits the bank uses
#  (accounts.sms_digits), or from the bank's own figures when only one account
#  fits (the number is then remembered).
#  Messages apply on their own, and each records only what it states: a card
#  payment the card side, the account debit that paid it the bank side (the
#  two pair up). An InstaPay transfer always waits: the user says whether it is
#  about a debt (features/instapay.py suggests), and until then no balance is
#  shown. A card number someone else uses (card_holders, e.g. a supplementary
#  card) puts every charge on that person's debts; refunds come off.
#  Bank balances follow the bank's own figure when an SMS carries one (the
#  user's choice). Anything older than that figure, or than the account's last
#  balance check, is recorded as already in the balance and moves nothing.
#  Waiting for the user: unreadable messages, numbers no account fits, foreign
#  currency, account credits (a paycheck goes through Add paycheck; interest a
#  certificate pays records itself) and anything the user undid.
# ═══════════════════════════════════════════════════════════════════════════════

class _WorkspaceLock:
    """One lock per database: a long paste in one never holds up another."""

    def __init__(self):
        self._guard = threading.Lock()
        self._locks: dict[int, threading.RLock] = {}
        self._held = threading.local()

    def __enter__(self):
        with self._guard:
            lock = self._locks.setdefault(g.workspace["id"], threading.RLock())
        lock.acquire()
        self._held.stack = getattr(self._held, "stack", []) + [lock]
        return self

    def __exit__(self, *exc):
        self._held.stack.pop().release()
        return False


_sms_lock = _WorkspaceLock()

SMS_CARD_KINDS = ("card_charge", "card_refund", "card_payment")
SMS_BANK_KINDS = ("debit_card", "debit_card_refund", "instapay_out", "instapay_in",
                  "account_debit", "account_credit")
SMS_AUTO_KINDS = ("card_charge", "card_refund", "card_payment", "debit_card", "debit_card_refund",
                  "instapay_out", "instapay_in", "account_debit")
SMS_INSTAPAY = ("instapay_out", "instapay_in")     # never recorded without the user's answer
SMS_MONEY_IN = ("instapay_in", "account_credit", "debit_card_refund")
SMS_HOLDER_KINDS = ("card_charge", "card_refund", "debit_card", "debit_card_refund")
SMS_HOLDER_CHARGES = ("card_charge", "debit_card")      # the other holder kinds are refunds
SMS_NOTHING = ("ad", "notice", "unknown")
SMS_KIND_LABELS = {
    "card_charge": "Card", "card_refund": "Card refund", "card_payment": "Card payment",
    "debit_card": "Debit card", "debit_card_refund": "Refund", "instapay_out": "InstaPay out",
    "instapay_in": "InstaPay in", "account_debit": "Transfer out", "account_credit": "Money in",
    "ad": "Offer", "notice": "Not a bank alert", "unknown": "Not recognised",
}
SMS_PEOPLE_SETTING = "sms_people"     # {"<name as the bank writes it>": "<person uid>"}
SMS_UNDONE = "undone"                 # bank_messages.note: the user undid it, so it waits for them


class SmsError(Exception):
    """A message can't be applied as asked; the text is shown to the user."""


def _sms_clock() -> datetime:
    """Now (one place, so tests can replay messages at their real times)."""
    return datetime.now()


def _sms_now() -> str:
    return _sms_clock().strftime("%Y-%m-%d %H:%M:%S")


def _sms_today() -> str:
    return _sms_clock().strftime("%Y-%m-%d")


def _sms_account_kind(kind: str) -> str:
    return "card" if kind in SMS_CARD_KINDS else "bank"


def _sms_disc() -> float:
    return db.get_discretionary_balance()["discretionary"]


def _sms_account(msg: dict) -> dict | None:
    return db.get_account(msg["account_id"]) if msg.get("account_id") else None


SMS_FX_KINDS = ("card_charge", "card_refund", "debit_card", "debit_card_refund")
FX_SETTLES = 10       # days a bank may take to add its foreign fee and final rate
FX_DRIFT = 0.03       # how far the bank's own rate may be from the published one


def _sms_unit(msg: dict) -> str:
    """The currency its account is kept in: a dollar account's messages move dollars."""
    account = _sms_account(msg)
    return ((account.get("currency") if account and account["kind"] == "bank" else "") or db.main_currency()).upper()


def _sms_foreign(msg: dict) -> bool:
    return (msg["parsed"].get("currency") or "EGP") != _sms_unit(msg)


def _sms_in_main(account: dict, amount: float) -> float:
    """An account's own money in the main currency, for debts and budget items."""
    return round(amount * (db.account_rate(account) or 0), 2)


def _sms_fx(msg: dict) -> dict | None:
    """A foreign charge in its account's currency, at its own day's rate and with the card's fee (features/fx.py).
    None: not foreign, or no rate for it."""
    p, kind = msg["parsed"], msg["kind"]
    if not _sms_foreign(msg) or kind not in SMS_FX_KINDS:
        return None
    account = _sms_account(msg)
    fee = bank_terms.foreign_fee(account) if account and account["kind"] == "card" else None
    return fx.convert(p.get("amount") or 0.0, p["currency"], bank_sms.event_date(msg["event_at"]), fee,
                      incoming=bank_sms.KINDS[kind] == "credit", into=_sms_unit(msg))


def _sms_egp(msg: dict) -> float:
    """The message's amount in its account's currency: what was recorded, else its own figure or the estimate."""
    p = msg["parsed"]
    if not _sms_foreign(msg):
        return p.get("amount") or 0.0
    if msg.get("egp") is not None:
        return msg["egp"]
    if msg["status"] == "applied":
        return msg["result"].get("amount") or 0.0
    return (_sms_fx(msg) or {}).get("total", 0.0)


def _sms_fx_open(msg: dict, card: dict, gap: float) -> bool:
    """Whether the bank's figure differs only by what a foreign purchase of the last days
    still has to settle: its fee comes later with no SMS, and the bank's rate isn't final."""
    day = date.fromisoformat(bank_sms.event_date(msg["event_at"]))
    fees = size = 0.0
    for m in db.list_bank_messages("applied", limit=300):
        rate = m["result"].get("fx") or {}
        if (m["account_id"] == card["id"] and rate.get("estimated") and not m["result"].get("included")
                and 0 <= (day - date.fromisoformat(bank_sms.event_date(m["event_at"]))).days <= FX_SETTLES):
            fees, size = fees + rate["fee"], size + rate["egp"]
    return bool(size) and -size * FX_DRIFT - 0.005 <= gap <= fees + size * FX_DRIFT + 0.005


def _sms_fee(msg: dict) -> float:
    """What InstaPay takes from the sender on top. The SMS doesn't state it. Messages recorded
    before the app worked it out have none."""
    if msg["kind"] != "instapay_out" or (msg["parsed"].get("currency") or "EGP") != "EGP" or _sms_foreign(msg):
        return 0.0
    if msg["status"] == "applied":
        return msg["result"].get("fee") or 0.0
    return instapay.fee(msg["parsed"].get("amount") or 0.0)


def _sms_signed_amount(msg: dict) -> float:
    """What the message does to its bank account: negative = money out."""
    amount = _sms_egp(msg)
    return amount if msg["kind"] in SMS_MONEY_IN else -round(amount + _sms_fee(msg), 2)


def _sms_older_than_check(msg: dict, account: dict | None) -> bool:
    """The account's balance was checked after this happened, so it includes it."""
    verified = (account or {}).get("last_verified") or ""
    return bool(verified) and bank_sms.event_date(msg["event_at"]) < verified


def _sms_interest(msg: dict, account: dict | None, amount: float | None = None) -> dict | None:
    """The certificate's payment this money in is (features/certificates.py), or None."""
    p = msg["parsed"]
    if (msg["kind"] != "account_credit" or not account or account["kind"] != "bank" or p.get("undated")
            or "salary" in p.get("tags", [])):
        return None
    amount = _sms_egp(msg) if amount is None else amount
    return feature_certificates.match(db, account, amount, bank_sms.event_date(msg["event_at"]), msg["raw_text"])


def _bank_figure_since(account: dict, stamp: str) -> bool:
    """The balance follows a figure of the bank's, or one the person checked, from after *stamp*."""
    return (db.latest_bank_figure_at(account["id"]) >= stamp[:16]
            or (account.get("last_verified") or "") > stamp[:10])


def _bank_has_interest(account: dict, day: str, amount: float) -> bool:
    """Whether the balance has the interest of *day* already: it was checked after that day, a bank message
    gave the balance after it, or one of that day gave more than the app could explain, by about that amount."""
    if (account.get("last_verified") or "") > day:
        return True
    for m in db.list_bank_messages("applied", limit=300):
        on, r = bank_sms.event_date(m["event_at"]), m["result"]
        if on < day:
            break                                   # newest first
        if m["account_id"] != account["id"] or not m["balance_set"]:
            continue
        if on > day or round(r.get("after", 0) - r.get("before", 0) - _sms_signed_amount(m), 2) >= amount * 0.9:
            return True
    return False


SMS_WHAT_FOR = "Say what this transfer was for. Nothing is counted before that."


def _sms_waiting_reason(msg: dict) -> str:
    """Why a message can't apply on its own ('' = it can)."""
    kind, p = msg["kind"], msg["parsed"]
    if kind == "unknown":
        if msg.get("reader_state") == sms_reader.QUEUED:
            return "Waiting to be read. You can also record it yourself."
        if (msg.get("reader") or {}).get("suggest") == "ignore":
            return "No money seems to have moved here. Ignore it if that's right, or record it yourself."
        return "The app can't read this message. Record it yourself, and the next one like it is read for you."
    if kind in ("ad", "notice"):
        return "Nothing to apply in this message."
    account = _sms_account(msg)
    if account is None or account["is_archived"]:
        noun = "card" if _sms_account_kind(kind) == "card" else "account or debit card"
        if _sms_asks_whose(p):
            return f"A supplementary card ending in {p['digits']}. Pick the {noun} it belongs to and who uses it."
        return f"Which {noun} ends in {p.get('digits') or '?'}? Pick it once and the app remembers."
    if p.get("reader") in ("llm", "user") and not sms_reader.shape_known(db, p.get("bank", ""), p.get("shape"), kind):
        if p.get("unsure"):
            return "This one has more than one amount, or talks about a later payment. Check it before you record it."
        return (f"The first message like this{' from ' + p['bank'] if p.get('bank') else ''}. "
                "Check it once; the next ones record themselves.")
    if _sms_foreign(msg):
        rate, unit = _sms_fx(msg), _sms_unit(msg)
        if rate is None:
            return f"In {p['currency']}, and there is no exchange rate for it yet. Enter the amount in {unit}."
        if not rate["near"]:
            return (f"In {p['currency']}. The nearest exchange rate is from {rate['rate_day']}, so check the "
                    f"amount in {unit}.")
    if kind == "account_credit" and not _sms_interest(msg, account):
        if "salary" in p.get("tags", []):
            return "This looks like your salary. Use Add paycheck on the dashboard, then ignore this."
        return ("Money in. If it's your paycheck, use Add paycheck on the dashboard instead, "
                "then ignore this. Otherwise apply it.")
    if p.get("undated"):
        return ("This SMS has no date, so the app can't tell whether your balance already has it. "
                "If it does, tick the box below, then apply.")
    if msg.get("note") == SMS_UNDONE:
        return "You undid this. Apply it again when it's right, or ignore it."
    return _sms_unusual(msg, account) or (SMS_WHAT_FOR if kind in SMS_INSTAPAY else "")


def _sms_unusual(msg: dict, account: dict | None) -> str:
    """Why a message a phone sent in should wait for one tap ('' = it fits the
    account). The rules are in features/sms_guard.py. A paste isn't checked: the
    user has just looked at it."""
    p, kind = msg["parsed"], msg["kind"]
    if (msg["source"] not in SMS_LIVE_SOURCES or kind not in SMS_AUTO_KINDS or not account
            or not sms_guard.enabled(db)):
        return ""
    reason = sms_guard.future(bank_sms.event_date(msg["event_at"]), date.fromisoformat(_sms_today()))
    if reason:
        return reason
    amount = _sms_egp(msg)
    signed = amount if bank_sms.KINDS[kind] == "credit" else -amount
    if _sms_older_than_check(msg, account):
        return ""                               # already in the balance: moves nothing
    earlier = db.applied_bank_messages_before(account["id"], msg["id"])
    if _sms_account_kind(kind) == "card":
        has, size, what = db.get_card_state(account)["available"], account["credit_limit"] or 0.0, "available limit"
        figure = p.get("card_available")
        if db.newer_applied_card_message(account["id"], msg["event_at"], msg["id"]):
            figure = None                       # an old figure: later charges are missing from it
        expected, holds = has + signed, has if signed < 0 else size
    else:
        preview = _sms_bank_preview(msg, account)
        if preview["included"]:
            return ""
        has, size, what = preview["before"], preview["before"], "balance"
        figure = p.get("bank_balance") if preview["figure"] else None
        if figure is not None:
            figure = preview["after"]           # with what moved after it, like the balance it's compared to
        expected, holds = has + signed - _sms_fee(msg), has
    # Nothing to compare with yet: the first figure sets the balance.
    known = bool(earlier or account.get("last_verified"))
    if figure is not None:
        due = feature_certificates.not_in_yet(db, account, bank_sms.event_date(msg["event_at"])) if what == "balance" else 0
        if due and abs(figure - expected - due) < abs(figure - expected):
            expected += due                     # interest that came with no message of its own
        asked = _sms_still_asked(account, msg) if what == "balance" else 0
        if asked and abs(figure - expected - asked) < abs(figure - expected):
            expected += asked                   # transfers the bank has counted and the user hasn't confirmed yet
        return sms_guard.gap(figure, expected, size, what) if known else ""
    since = (date.fromisoformat(_sms_today()) - timedelta(days=sms_guard.HISTORY_DAYS)).isoformat()
    same = [_sms_egp(m) for m in earlier
            if bank_sms.KINDS[m["kind"]] == bank_sms.KINDS[kind] and m["event_at"] >= since]
    reason = sms_guard.large(amount, same, holds) if known else ""
    if not reason and msg.get("note") == sms_guard.HELD:
        return "This looked unusual when it arrived. Check it, then apply or ignore it."
    return reason


def _sms_still_asked(account: dict, msg: dict) -> float:
    """What the InstaPay transfers before *msg* that still wait for the user do to this account."""
    return round(sum(_sms_signed_amount(m) for m in db.list_bank_messages("pending", limit=300)
                     if m["kind"] in SMS_INSTAPAY and m["account_id"] == account["id"] and m["id"] != msg["id"]
                     and m["event_at"] <= msg["event_at"] and not _sms_bank_covered(account, m["event_at"], m["id"])
                     and not _sms_older_than_check(m, account)), 2)


def _sms_hold(msg: dict) -> str:
    """Mark a waiting message that only the guard stops, so that later messages
    can't make a large amount look ordinary. Returns the reason, or ''."""
    if msg["status"] != "pending" or msg["kind"] not in SMS_AUTO_KINDS or msg.get("note") == SMS_UNDONE:
        return ""
    reason = _sms_unusual(msg, _sms_account(msg))
    if not reason or _sms_waiting_reason(msg) != reason:
        return ""
    if msg.get("note") != sms_guard.HELD:
        db.update_bank_message(msg["id"], note=sms_guard.HELD)
    return reason


def _sms_release_held(account_id: int | None) -> None:
    """A bank figure that didn't fit can be explained by an SMS that came late (a card
    payment a minute after the next charge). Record the held ones that fit now."""
    for msg in sorted(db.list_bank_messages("pending", limit=500), key=lambda m: (m["event_at"], m["id"])):
        if msg.get("note") == sms_guard.HELD and msg["account_id"] == account_id and _sms_can_apply(msg):
            try:
                _apply_sms(msg, {"auto": True})
            except SmsError:
                pass


def _sms_asks_whose(parsed: dict) -> bool:
    """A supplementary card nobody is set for: the user says whose it is."""
    digits = parsed.get("digits") or ""
    return bool("supplementary" in parsed.get("tags", []) and digits and not db.get_card_holder(digits)
                and not any(digits in (a.get("sms_digits") or "").split(",") for a in db.get_all_accounts()))


# ── who and which account ───────────────────────────────────────────────────

_AR_LATIN, _name_keys = bill_match.AR_LATIN, bill_match.name_keys


def _names_match(person_name: str, sender: str) -> bool:
    """The person's first name, and family name if given, match the sender's
    first two names (the bank cuts long names short, so a prefix counts)."""
    pk, sk = _name_keys(person_name), _name_keys(sender)
    if not pk or len(sk) < min(len(pk), 2):
        return False
    for a, b in zip(pk[:2], sk[:2]):
        short, longer = sorted((a, b), key=len)
        if a != b and not (len(short) >= 3 and longer.startswith(short)):
            return False
    return True


def _sms_people_map() -> dict:
    try:
        return json.loads(db.get_setting(SMS_PEOPLE_SETTING, "") or "{}")
    except ValueError:
        return {}


def _sms_person_for(name: str) -> str:
    """The person in Debts who sent money under *name*: the one the user picked
    for that name before, else the only active person whose name matches."""
    if not name:
        return ""
    remembered = _sms_people_map().get(name)
    if remembered and db.get_person(remembered):
        return remembered
    matches = [p["uid"] for p in db.get_all_person_balances(False) if _names_match(p["full_name"], name)]
    return matches[0] if len(matches) == 1 else ""


def _sms_own_transfer(msg: dict) -> bool:
    """The other side of this transfer is a message of the user's own, with the same reference."""
    other = "instapay_in" if msg["kind"] == "instapay_out" else "instapay_out"
    return bool(msg["parsed"].get("ref")) and any(
        o["id"] != msg["id"] and o["status"] != "ignored" for o in db.find_bank_messages_by_ref(other, msg["parsed"]["ref"]))


def _sms_answers(kind: str) -> list[dict]:
    """What the user said about earlier transfers of this kind, newest first. Before 2027 only
    repayments were noted."""
    out = []
    for m in db.list_bank_messages("applied", limit=1000):
        r = m["result"]
        about = r.get("about") or ("debt" if r.get("person") else "own" if r.get("self_transfer") else "")
        if m["kind"] == kind and about:
            out.append({"name": m["parsed"].get("counterparty", ""), "amount": m["parsed"].get("amount") or 0.0,
                        "about": about, "uid": (r.get("person") or {}).get("uid", ""), "bill": r.get("sub_item_id")})
    return out


def _sms_open_bills(msg: dict) -> list[dict]:
    """The budget items a sent transfer can pay: unpaid, and none for a message from before the month began."""
    reset = db.get_setting("budget_last_reset_date", "")
    if msg["kind"] != "instapay_out" or reset and bank_sms.event_date(msg["event_at"]) < reset:
        return []
    return [{"id": i["id"], "name": i["description"] or i["category"], "category": i["category"],
             "left": round(float(i["amount"]) - float(i["paid_amount"] or 0), 2)}
            for i in db.get_all_budget_items() if not i["is_checked"]]


def _sms_suggestion(msg: dict) -> dict:
    """What an InstaPay transfer is probably about, for the question on its card."""
    p, incoming = msg["parsed"], msg["kind"] == "instapay_in"
    people = [{"uid": r["uid"], "balance": float(r["balance"])} for r in db.get_all_person_balances(False)]
    past, name = _sms_answers(msg["kind"]), p.get("counterparty", "")
    account = _sms_account(msg)
    amount = _sms_in_main(account, _sms_egp(msg)) if account else _sms_egp(msg)
    if _sms_own_transfer(msg):
        found = {"about": "own", "uid": "", "why": "reference"}
    else:
        found = instapay.suggest(amount=amount, name=name, incoming=incoming, people=people,
                                 past=[q for q in past if q["about"] != "bill"], named=_sms_person_for(name))
    day, bills = bank_sms.event_date(msg["event_at"]), _sms_open_bills(msg)
    bill = None if found["about"] in ("debt", "own") else instapay.likely_bill(amount, bills, past)
    if bill:        # "about" stays empty: an app from before the bills would send it back without one
        found = {"about": "", "uid": "", "why": "bill"}
    return {**found, "bills": bills, "bill": bill, "people": instapay.likely_people(amount, incoming, people, past),
            # Already typed in Debts: it is joined with that entry, so nothing is left to ask about a rest.
            "typed": [q["uid"] for q in people if _sms_typed_debt(q["uid"], "Got" if incoming else "Gave", amount, day)]}


def _sms_settle(msg: dict, account: dict, opts: dict, amount: float, when: str) -> dict:
    """What the user said an InstaPay transfer is about, checked: nothing is recorded without it.
    opts: about (debt, bill, none, own; older apps send as: person or money), uid, extra (what is more than
    the debt: debt = now owed the other way, none = no debt), bill_id, words (what "none" was, in short)."""
    about = opts.get("about") or {"person": "debt", "money": "none"}.get(opts.get("as"))
    if about not in instapay.ABOUT:
        raise SmsError("Say first what this transfer was for. If this app doesn't ask, update it or use the web page.")
    out = {"about": about, "person": None, "parts": [], "typed": None, "owed": 0.0, "bill": None, "words": ""}
    if about == "bill":
        bill_id = opts.get("bill_id")
        if bill_id not in [b["id"] for b in _sms_open_bills(msg)]:
            raise SmsError("Choose a bill that isn't paid yet")
        return {**out, "bill": db.get_budget_item(bill_id)}
    if about == "none":
        return {**out, "words": " ".join(str(opts.get("words") or "").split())[:60]}
    if about != "debt":
        return out
    incoming = msg["kind"] == "instapay_in"
    person = row_to_dict(db.get_person(str(opts.get("uid") or "").upper().strip()))
    if not person:
        raise SmsError("Choose the person")
    owed = round(db.get_person_balance(person["uid"]), 2)
    typed = _sms_typed_debt(person["uid"], "Got" if incoming else "Gave", amount, when)
    parts = [] if typed else instapay.split(amount, owed, incoming, str(opts.get("extra") or ""))
    if parts is None:
        more = f"{CUR} {amount - instapay.open_debt(owed, incoming):,.2f}"
        raise SmsError(f"{person['full_name']} sent {more} more than they owe you. Say what the rest is." if incoming
                       else f"You sent {person['full_name']} {more} more than you owe. Say what the rest is.")
    return {**out, "person": person, "parts": parts, "typed": typed, "owed": owed}


def _sms_record_settle(msg: dict, said: dict, when: str) -> dict:
    """Write what _sms_settle() checked into Debts. A connected person is asked to confirm it there, as for
    a typed entry."""
    person, incoming = said["person"], msg["kind"] == "instapay_in"
    name = msg["parsed"].get("counterparty") or person["full_name"]
    note = f"InstaPay {'from' if incoming else 'to'} {name}"
    result = {"person": {"uid": person["uid"], "name": person["full_name"], "auto": False, "owed": said["owed"]}}
    if said["typed"]:
        result["debt_existing"] = said["typed"]        # the user already recorded it in Debts
    for key, (amount, kind) in zip(("debt_txn_id", "debt_extra_id"), said["parts"]):
        result[key] = _record_debt(person["uid"], "Got" if incoming else "Gave", amount, when, note)
        result["debt_paid" if kind == "paid" else "debt_new"] = amount
        shared_debts.after_entry(auth, db, g.workspace["id"], person["uid"], row=result[key], kind=kind,
                                 gave=not incoming, amount=amount, day=when, note=note)
    if msg["parsed"].get("counterparty"):
        people = {**_sms_people_map(), msg["parsed"]["counterparty"]: person["uid"]}
        db.set_setting(SMS_PEOPLE_SETTING, json.dumps(people, ensure_ascii=False))
    return result


def _sms_guess_account(parsed: dict, kind: str) -> tuple[dict | None, str]:
    """For a number no account lists: the one account the bank's own figures fit.
    Returns (account, why) or (None, '')."""
    digits = parsed.get("digits") or ""
    acc_kind = _sms_account_kind(kind)
    if not digits or any(digits in (a.get("sms_digits") or "").split(",") for a in db.get_all_accounts()):
        return None, ""
    candidates = db.get_accounts(acc_kind)
    if len(candidates) == 1:
        return candidates[0], "your only " + ("card" if acc_kind == "card" else "bank account")
    amount = parsed.get("amount") or 0.0
    out = bank_sms.KINDS.get(kind) == "debit"
    if acc_kind == "card" and parsed.get("card_available") is not None:
        figure = parsed["card_available"]
        fits = [c for c in candidates if c["credit_limit"] > 0 and figure <= c["credit_limit"] + 0.01]
        if len(fits) == 1:
            return fits[0], f"the bank's available limit only fits {fits[0]['name']}"
        close = []
        for card in fits:
            have = db.get_card_state(card)["available"]
            if abs((have - amount if out else have + amount) - figure) <= max(50.0, 0.02 * card["credit_limit"]):
                close.append(card)
        if len(close) == 1:
            return close[0], f"the bank's available limit matches {close[0]['name']}"
    if acc_kind == "bank" and parsed.get("bank_balance") is not None:
        figure = parsed["bank_balance"]
        close = [a for a in candidates
                 if abs((db.get_account_balance(a) + (-amount if out else amount)) - figure)
                 <= max(50.0, 0.02 * abs(figure))]
        if len(close) == 1:
            return close[0], f"the bank's balance matches {close[0]['name']}"
    return None, ""


def _sms_link_number(account: dict, digits: str, why: str) -> None:
    have = [d for d in (account.get("sms_digits") or "").split(",") if d]
    if digits not in have:
        db.set_account_sms_digits(account["id"], ",".join(have + [digits]))
        db.log_event("Account", "sms_number_linked", entity_name=account["name"],
                     description=f"•{digits} from a bank SMS ({why})")


# ── effects ─────────────────────────────────────────────────────────────────

def _sms_bank_covered(account: dict, event_at: str, exclude_id: int) -> bool:
    """An applied SMS set this account to the bank's figure at or after *event_at*,
    so this money is already in the balance."""
    latest = db.latest_bank_figure_at(account["id"], exclude_id)
    return bool(latest) and latest >= event_at


def _sms_shift_later_figure(account: dict, msg: dict, amount: float) -> bool:
    """The first bank figure after *msg* keeps the balance undoing it goes back
    to. When *msg* is recorded or undone under that figure, the balance stays
    but that stored balance moves by *amount*, so undoing works in any order."""
    later = min((m for m in db.list_bank_messages("applied", limit=1000)
                 if m["account_id"] == account["id"] and m["balance_set"] and m["id"] != msg["id"]
                 and m["event_at"] >= msg["event_at"]),
                key=lambda m: (m["event_at"], m["id"]), default=None)
    if later is None or later["result"].get("before") is None:
        return False
    db.update_bank_message(later["id"], result={
        **later["result"], "before": round(later["result"]["before"] + amount, 2)})
    return True


def _sms_later_moves(account: dict, event_at: str, exclude_id: int) -> float:
    """Changes made by applied messages after *event_at* that didn't come from a
    bank figure: a bank figure from earlier doesn't include them yet."""
    total = 0.0
    for other in db.list_bank_messages("applied", limit=500):
        r = other["result"]
        if other["id"] == exclude_id or other["event_at"] <= event_at:
            continue
        if (other["account_id"] == account["id"] and not other["balance_set"]
                and "before" in r and "after" in r):
            total += r["after"] - r["before"]
        elif (other["kind"] == "card_payment" and r.get("bank_id") == account["id"] and r.get("bank_moved")
              and r.get("bank_after") is not None):
            total += r["bank_after"] - r["bank_before"]
    return round(total, 2)


def _sms_bank_preview(msg: dict, account: dict, bank_already: bool | None = None) -> dict:
    """What applying would do to the bank account (also used to apply it).
    By default a message already in the balance (a later bank figure, or a
    balance check after it) moves nothing."""
    before = round(db.get_account_balance(account), 2)
    covered = (_sms_bank_covered(account, msg["event_at"], msg["id"])
               or _sms_older_than_check(msg, account))
    if bank_already is None:
        bank_already = covered
    # An undated pasted SMS may be days old, so its balance can't be trusted as today's.
    figure = None if msg["parsed"].get("undated") else msg["parsed"].get("bank_balance")
    if bank_already:
        return {"before": before, "after": before, "included": True, "auto_included": covered,
                "figure": False}
    if figure is not None:
        after = round(figure + _sms_later_moves(account, msg["event_at"], msg["id"]), 2)
        return {"before": before, "after": after, "included": False, "auto_included": covered,
                "figure": True}
    return {"before": before, "after": round(before + _sms_signed_amount(msg), 2),
            "included": False, "auto_included": covered, "figure": False}


def _sms_match_subscription(merchant: str, amount: float, event_at: str, currency: str = "", charged: float = 0.0) -> dict:
    """Find the budget item this charge pays (NETFLIX.COM → Netflix) and mark it paid, so
    DISC doesn't count it twice. *amount* is in the main currency; *charged* is what the
    message says, in *currency*. A charge from before the budget's last reset belongs to an
    earlier cycle and is left alone."""
    reset = db.get_setting("budget_last_reset_date", "")
    if reset and bank_sms.event_date(event_at) < reset:
        return {}

    day = int(bank_sms.event_date(event_at)[8:10])
    best, sure = _sms_find_subscription(merchant, amount, day, currency, charged)
    if sure < bill_match.PRICE:
        asked = best if sure == bill_match.MAYBE and not best["is_checked"] else None
        best = _sms_find_budget_item(merchant, amount, currency, charged)
        if best is None:
            return {"sub_maybe": {"id": asked["id"], "name": asked["description"]}} if asked is not None else {}
    return _sms_pay_bill(best, amount, day, currency, charged)


def _sms_pay_bill(best, amount: float, day: int, currency: str, charged: float) -> dict:
    """Mark the budget item *best* paid by a charge, and offer its new price or day."""
    res = {"sub_item_id": best["id"], "sub_name": best["description"] or "Subscription"}
    if best["is_checked"]:
        res["sub_already_paid"] = True
    else:
        db.set_budget_item_checked(best["id"], True)
        db.log_budget_event(item_id=best["id"], description=best["description"] or "",
                            category=best["category"], amount=best["amount"], action="checked")
        res["sub_checked"] = True
    # An item priced in dollars is an estimate in the main currency: another total is only
    # the rate and the bank's fee, so it isn't a new price.
    same_price = (abs(float(best["amount"]) - amount) <= 0.005 or _sms_item_price(best, currency, charged)
                  or (best["currency"] and best["currency"] != currency))
    if not same_price or (best["billing_day"] and best["billing_day"] != day):
        res["sub_update"] = {"amount_old": float(best["amount"]),
                             "amount_new": float(best["amount"]) if same_price else amount,
                             "day_old": best["billing_day"], "day_new": day}
    return res


def _sms_item_price(item, currency: str, charged: float) -> bool:
    return bool(item["currency"]) and item["currency"] == currency and abs(float(item["foreign_amount"]) - charged) <= 0.005


def _sms_bill_rank(item, merchant: str, amount: float, day: int, currency: str = "", charged: float = 0.0) -> int:
    """How sure it is that this charge pays that subscription (bill_match.NO to NAME)."""
    price, other = float(item["amount"]), bool(currency) and currency != db.main_currency()
    gap = abs(price - amount)
    if item["currency"] and item["currency"] == currency:   # both in dollars: no rate between them
        price, gap = float(item["foreign_amount"]), abs(float(item["foreign_amount"]) - charged)
        other = False
    same = gap <= (max(bill_match.FOREIGN_CLOSE * price, 0.005) if other or (item["currency"] and item["currency"] != currency) else 0.005)
    return bill_match.rank(item["description"] or "", merchant, *ledger.shop_kind(merchant), same=same,
                           close=gap <= bill_match.CLOSE * max(price, price + gap), apart=bill_match.days_apart(item["billing_day"], day))


def _sms_find_budget_item(merchant: str, amount: float, currency: str = "", charged: float = 0.0):
    """An unpaid budget item (not a subscription) that this shop's charge pays: the names fit
    and the charge is the item's full price. Anything less sure is left for the person."""
    best, fit, said = None, 0, ledger.not_these_bills(db)
    for item in db.get_all_budget_items():
        if item["is_subscription"] or item["category"] == categories.SUBSCRIPTIONS or item["is_checked"]:
            continue
        left = float(item["amount"]) - float(item["paid_amount"] or 0)
        if abs(left - amount) > 0.005 and not _sms_item_price(item, currency, charged):
            continue
        score = bill_match.fit(item["description"] or "", merchant, least=4)[0]
        if score and bill_match.refused(said, item["id"], merchant):
            continue
        if score > fit:
            best, fit = item, score
    return best


def _is_subscription_item(item) -> bool:
    return bool(item["is_subscription"]) or item["category"] == categories.SUBSCRIPTIONS


def _sms_find_subscription(merchant: str, amount: float, day: int, currency: str = "", charged: float = 0.0) -> tuple:
    """The Subscriptions budget item this charge belongs to and how sure that is, or
    (None, NO). A ride with Uber isn't Uber One: see features/bill_match.py."""
    best, top, said = None, (bill_match.NO, 0), ledger.not_these_bills(db)
    for item in db.get_all_budget_items():
        if not _is_subscription_item(item):
            continue
        sure = _sms_bill_rank(item, merchant, amount, day, currency, charged)
        if sure <= bill_match.refused(said, item["id"], merchant):
            continue
        here = (sure, bill_match.fit(item["description"] or "", merchant)[0])
        if here > top:
            best, top = item, here
    return best, top[0]


def _sms_charge_facts(msg: dict) -> tuple:
    """What _sms_bill_rank() asks about a recorded charge: shop, amount, day, currency, charged."""
    p, r = msg["parsed"], msg["result"]
    return (p.get("merchant", ""), float(r.get("main_amount") or r.get("amount") or 0),
            int(bank_sms.event_date(msg["event_at"])[8:10]), p.get("currency") or _sms_unit(msg), p.get("amount") or 0.0)


def _sms_not_this_bill(msg: dict) -> None:
    """The user says this charge doesn't pay the bill it was matched with: the bill is unpaid
    again, a new price taken from the charge goes back, and it won't be matched like this again."""
    r = msg["result"]
    item_id = r.get("sub_item_id") or r["sub_maybe"]["id"]
    item, shop = db.get_budget_item(item_id), msg["parsed"].get("merchant", "")
    sure = _sms_bill_rank(item, *_sms_charge_facts(msg)) if item else bill_match.MAYBE
    ledger.not_this_bill(db, item_id, shop, sure)
    left = {k: v for k, v in r.items() if not k.startswith("sub_")}
    offer, old_disc, waiting = r.get("sub_update") or {}, _sms_disc(), None
    if item and offer.get("done") and (abs(float(item["amount"]) - offer["amount_new"]) < 0.005
                                       and item["billing_day"] == offer["day_new"]):
        db.update_budget_item(item_id, amount=offer["amount_old"], billing_day=offer["day_old"] or 0)
    reset = db.get_setting("budget_last_reset_date", "")
    if (item and item["is_checked"] and r.get("sub_checked")
            and not (reset and bank_sms.event_date(msg["event_at"]) < reset)):
        # The real payment may have come later and found the bill already marked.
        item = db.get_budget_item(item_id)
        waiting = next((m for m in db.list_bank_messages("applied", limit=300)
                        if m["id"] != msg["id"] and m["result"].get("sub_item_id") == item_id
                        and m["result"].get("sub_already_paid") and bank_sms.event_date(m["event_at"]) >= reset
                        and _sms_bill_rank(item, *_sms_charge_facts(m)) >= bill_match.PRICE), None)
        if waiting is None:
            db.set_budget_item_checked(item_id, False)
            db.log_budget_event(item_id=item_id, description=item["description"] or "",
                                category=item["category"], amount=item["amount"], action="unchecked")
    db.update_bank_message(msg["id"], result=left)
    ledger.leave_bill(db, msg["id"], item_id)
    if waiting:
        paid = {k: v for k, v in waiting["result"].items() if k != "sub_already_paid"}
        db.update_bank_message(waiting["id"], result={**paid, "sub_checked": True})
    if r.get("sub_item_id"):
        name = r.get("sub_name") or "Subscription"
        db.log_disc_event("Budget", old_disc, _sms_disc(), f"{name}: {shop or 'this charge'} wasn't it (SMS)")
        db.log_event("Budget", "not_this_charge", entity_name=name, description=shop, amount=r.get("amount"))


def _sms_typed_debt(uid: str, txn_type: str, amount: float, when: str) -> int | None:
    """A debt row the user already typed for this money (same person, type and
    amount, within 3 days) that no other message has claimed."""
    day = date.fromisoformat(when)
    claimed = db.bank_message_debt_ids()
    for row in db.find_debt_transactions(uid, txn_type, amount, (day - timedelta(days=3)).isoformat(),
                                         (day + timedelta(days=3)).isoformat()):
        if row["id"] not in claimed:
            return row["id"]
    return None


def _sms_apply_holder(msg: dict, account: dict, amount: float, when: str, log: bool = True) -> dict:
    """A card number someone else uses (a supplementary card): put this charge
    on their debts, or take a refund off. A debt the user already typed for it
    (same person and amount, within 3 days) stays the record instead.
    Returns what to add to the message's result ({} when no one else uses it)."""
    if msg["kind"] not in SMS_HOLDER_KINDS:
        return {}
    holder = db.get_card_holder(msg["parsed"].get("digits") or "")
    if not holder or holder["account_id"] != account["id"] or not holder["full_name"]:
        return {}
    charge = msg["kind"] in SMS_HOLDER_CHARGES
    txn_type = "Gave" if charge else "Got"
    card_label = holder["label"] or f"card •{holder['digits']}"
    what = msg["parsed"].get("merchant") or SMS_KIND_LABELS[msg["kind"]]
    info = {"holder": {"uid": holder["uid"], "name": holder["full_name"], "label": card_label,
                       "digits": holder["digits"], "charge": charge}}
    typed = _sms_typed_debt(holder["uid"], txn_type, amount, when)
    if typed:
        info["holder_debt_existing"] = typed
        return info
    description = f"{what} on {card_label}" if charge else f"Refund: {what} on {card_label}"
    if holder["is_archived"]:
        # They use the card again, so they show in Debts again.
        db.set_person_archived(holder["uid"], False)
        db.log_event("Person", "restored", entity_name=holder["full_name"],
                     description=f"A new charge on {card_label} (SMS)")
    old_disc = _sms_disc()
    info["holder_debt_txn_id"] = db.add_debt_transaction(
        uid=holder["uid"], txn_type=txn_type, amount=amount, txn_date=when,
        description=f"{description} (SMS)")
    if log:
        db.log_disc_event("Debts", old_disc, _sms_disc(),
                          f"{holder['full_name']} {'owes' if charge else 'owes less'} {CUR} {amount:,.2f}: "
                          f"{description} (SMS)")
    db.log_event("Debt", "gave" if charge else "got", entity_name=holder["full_name"],
                 description=f"{description} (SMS)", amount=amount)
    return info


def _sms_absorb(msg: dict, card: dict, delta: float) -> dict:
    """An SMS can come after the bank's figure already counted it (a card payment's SMS
    a minute after the next charge's). If that figure was matched for exactly
    this amount in the 2 days around it, that match is undone and this SMS
    records the money instead, so nothing counts twice.
    *delta*: what this SMS does to the available limit. Returns {"explains": id} or {}."""
    day = date.fromisoformat(bank_sms.event_date(msg["event_at"]))
    for other in db.list_bank_messages("applied", limit=300):
        c = other["result"].get("check") or {}
        if (other["account_id"] != card["id"] or other["id"] == msg["id"] or not c.get("auto")
                or not c.get("txn_id") or c.get("explained_by")
                or abs((date.fromisoformat(bank_sms.event_date(other["event_at"])) - day).days) > 2
                or abs(round(c["bank_says"] - c["app_has"], 2) - delta) > 0.01):
            continue
        match = row_to_dict(db.get_transaction(c["txn_id"]))
        if match:
            old_disc = _sms_disc()
            _reverse_card_txn(card, match)
            db.log_disc_event("CC Transaction", old_disc, _sms_disc(),
                              f"{card['name']}: the bank's figure of {bank_sms.event_date(other['event_at'])} "
                              f"already had {CUR} {abs(delta):,.2f}; its SMS came later and records it (SMS)")
        db.update_bank_message(other["id"], result={**other["result"],
                                                    "check": {**c, "txn_id": None, "explained_by": msg["id"]}})
        return {"explains": other["id"]}
    return {}


def _sms_unabsorb(card: dict, other_id: int) -> None:
    """Undoing an SMS that explained a matched bank figure puts that match back."""
    other = db.get_bank_message(other_id)
    c = (other or {}).get("result", {}).get("check") or {}
    if not other or other["status"] != "applied" or not c.get("explained_by"):
        return
    gap = round(c["bank_says"] - c["app_has"], 2)
    old_disc = _sms_disc()
    db.set_account_balance(card, db.get_card_state(card)["available"] + gap)
    txn_id = db.add_transaction(amount=abs(gap), txn_type="Credit" if gap > 0 else "Debit",
                                description="Matched the bank's available limit (SMS)",
                                txn_date=bank_sms.event_date(other["event_at"]), card_id=card["id"])
    db.log_disc_event("CC Balance Update", old_disc, _sms_disc(),
                      f"{card['name']}: back to the bank's figure of {bank_sms.event_date(other['event_at'])} (SMS undone)")
    db.update_bank_message(other_id, result={**other["result"],
                                             "check": {**c, "txn_id": txn_id, "explained_by": None}})


def _sms_card_check(msg: dict, card: dict) -> dict | None:
    """Compare the bank's available limit in an applied card SMS with the app's figure,
    live. Only fair on the card's newest SMS, and only while every card change
    made since came from an SMS the bank's figure already includes (a statement
    paid by hand afterwards would show as a false difference).
    Returns {"bank_says", "app_has"} when they differ, else None."""
    bank = msg["parsed"].get("card_available")
    txn_id = msg["result"].get("card_txn_id")
    if (bank is None or not txn_id or msg["status"] != "applied" or msg["parsed"].get("undated")
            or (msg["result"].get("check") or {}).get("matched")
            or db.newer_applied_card_message(card["id"], msg["event_at"], msg["id"])):
        return None
    from_sms = {m["result"].get("card_txn_id"): m["event_at"]
                for m in db.list_bank_messages("applied", limit=500)
                if m["account_id"] == card["id"] and m["kind"] in SMS_CARD_KINDS}
    for later in db.get_card_txn_ids_after(card, txn_id):
        if later not in from_sms or from_sms[later] > msg["event_at"]:
            return None
    app_has = round(db.get_card_state(card)["available"], 2)
    if abs(app_has - bank) < 0.005:
        return None
    return {"bank_says": bank, "app_has": app_has}


@atomic
def _apply_sms(msg: dict, opts: dict) -> dict:
    """Do what the message says. Raises SmsError when it can't.
    opts: auto (no one is asked), amount (in the account's currency, for a foreign charge), already
    (its account already includes it; default: a later bank figure or balance
    check says so), about + uid + extra (an InstaPay transfer, see _sms_settle), bank_id + bank_already
    (a card payment applied by hand: the bank it came from), linked (how its
    number was linked, for the record)."""
    kind, p = msg["kind"], msg["parsed"]
    if msg["status"] != "pending":
        raise SmsError("This message isn't waiting any more")
    if kind in SMS_NOTHING:
        raise SmsError("Nothing to apply in this message")
    account = _sms_account(msg)
    if account is None or account["is_archived"]:
        raise SmsError("Choose the account first")
    auto = bool(opts.get("auto"))
    already = opts.get("already")
    amount = p.get("amount") or 0.0
    # Only an SMS with its own date can vouch for "the balance is right today".
    own_date = not (p.get("undated") or p.get("date_from_paste"))
    rate = None
    unit, foreign = _sms_unit(msg), _sms_foreign(msg)
    if foreign:
        rate = _sms_fx(msg)
        if opts.get("amount") not in (None, ""):
            try:
                amount = round(float(opts["amount"]), 2)
                if not math.isfinite(amount) or not 0 < amount <= 1e9:
                    raise ValueError
            except (TypeError, ValueError, OverflowError):
                raise SmsError(f"Enter the amount in {unit}") from None
            if rate is None or abs(amount - rate["total"]) > 0.004:
                rate = {"currency": p["currency"], "amount": p.get("amount"), "estimated": False}   # the real figure
        elif rate is None:
            raise SmsError(f"Enter the amount in {unit}")
        else:
            amount = rate["total"]
        msg = {**msg, "egp": amount}
    when = bank_sms.event_date(msg["event_at"])
    label = p.get("merchant") or SMS_KIND_LABELS[kind]
    result: dict = {"amount": amount}
    if account["kind"] == "bank" and not db.in_main_currency(account):
        result["main_amount"] = _sms_in_main(account, amount)     # what the spending record counts
    if rate:
        result["fx"] = rate
    if opts.get("linked"):
        result["linked"] = opts["linked"]
    balance_set = 0

    if kind in ("card_charge", "card_refund"):
        card = account
        included = _sms_older_than_check(msg, card) if already is None else bool(already)
        description = label + (f" ({p['currency']} {p['amount']:,.2f})" if foreign else "")
        if included:
            result.update(included=True, verified=card.get("last_verified") or "")
        else:
            result.update(_sms_absorb(msg, card, -amount if kind == "card_charge" else amount))
            old_disc = _sms_disc()
            available = db.get_card_state(card)["available"]
            txn_type = "Debit" if kind == "card_charge" else "Credit"
            after = available - amount if txn_type == "Debit" else available + amount
            db.set_account_balance(card, after)
            result["card_txn_id"] = db.add_transaction(amount=amount, txn_type=txn_type,
                                                       description=description, txn_date=when,
                                                       card_id=card["id"])
            result.update(available_before=round(available, 2), available_after=round(after, 2))
            db.log_disc_event("CC Transaction", old_disc, _sms_disc(), f"{card['name']}: {description} (SMS)")
            db.log_event("CreditCard", txn_type.lower(), entity_name=card["name"],
                         description=f"{description} (SMS)", amount=amount)
        if kind == "card_charge":
            old_disc = _sms_disc()
            result.update(_sms_match_subscription(p.get("merchant", ""), amount, msg["event_at"],
                                                  p.get("currency") or unit, p.get("amount") or 0.0))
            db.log_disc_event("Budget", old_disc, _sms_disc(),
                              f"{result.get('sub_name', '')} paid (card SMS)")

    elif kind == "card_payment":
        card = account
        pair = db.get_bank_message(msg["pair_id"]) if msg.get("pair_id") else None
        included = _sms_older_than_check(msg, card) if already is None else bool(already)
        # The bank side belongs to the account debit SMS, which moves its own bank.
        # Only a payment applied by hand with no applied debit takes the money here.
        bank, bank_moved = None, False
        bank_id = pair["account_id"] if pair and pair.get("account_id") else None
        if not auto and not included and not (pair is not None and pair["status"] == "applied"):
            chosen = opts.get("bank_id") or bank_id
            bank = db.get_account(int(chosen)) if chosen else db.get_primary_account("bank")
            if bank is None or bank["kind"] != "bank":
                raise SmsError("Choose the bank account the payment came from")
            if not db.in_main_currency(bank):
                raise SmsError(f"{bank['name']} is in {bank['currency']}. Choose an account in {CUR}.")
            bank_id = bank["id"]
            bank_already = opts.get("bank_already")
            if bank_already is None:
                bank_already = (_sms_bank_covered(bank, min(msg["event_at"], pair["event_at"]) if pair
                                                  else msg["event_at"], msg["id"])
                                or _sms_older_than_check(msg, bank))
            bank_moved = not bank_already
        paying_bank = db.get_account(bank_id) if bank_id else None
        before = round(db.get_account_balance(paying_bank), 2) if paying_bank else None
        if included:
            result.update(included=True, verified=card.get("last_verified") or "")
        else:
            result.update(_sms_absorb(msg, card, amount))
            paid = _pay_card_statement(card, amount, bank if bank_moved else None, when, note=" (SMS)")
            result["card_txn_id"] = paid["txn_id"]
        result.update(bank_id=bank_id, bank_moved=bank_moved, bank_before=before,
                      bank_after=round(db.get_account_balance(paying_bank), 2) if paying_bank else None)
        if bank_moved and pair and pair["status"] == "pending":
            db.update_bank_message(pair["id"], status="applied", applied_at=_sms_now(),
                                   result={"paired_with": msg["id"]}, account_id=bank["id"], note="")

    else:   # bank account messages
        said = None
        if kind in SMS_INSTAPAY:
            theirs = _sms_in_main(account, amount)
            said = _sms_settle(msg, account, opts, theirs, when)
        old_disc = _sms_disc()
        interest = _sms_interest(msg, account, amount)
        if interest and interest["payout"]:
            # It was added before this message came. The message takes its place, so it counts once.
            before = interest["payout"]
            covered = bool(before["account_id"]) and _bank_figure_since(account, before["created_at"])
            feature_certificates.take_back(db, before, moves=not covered)
            if covered and already is None:
                already = True
        fee, fee_alone = _sms_fee(msg), False
        if (already is None and p.get("bank_balance") is None and kind not in SMS_MONEY_IN
                and ledger.already_taken_off(db, account["id"], amount, when)):
            already = True   # typed on the Spending page and taken off the balance there
            fee_alone = not _sms_bank_preview(msg, account)["auto_included"]      # the fee wasn't
        preview = _sms_bank_preview(msg, account, already)
        if fee_alone:
            preview["after"] = round(preview["after"] - fee, 2)
        result.update(bank_id=account["id"], before=preview["before"], after=preview["after"],
                      included=preview["included"], figure=preview["figure"])
        if preview["included"]:
            result["verified"] = account.get("last_verified") or ""
            if (not _sms_older_than_check(msg, account) and _sms_bank_covered(account, msg["event_at"], msg["id"])
                    and _sms_shift_later_figure(account, msg, _sms_signed_amount(msg))):
                result["shifted"] = _sms_signed_amount(msg)
        if preview["after"] != preview["before"]:
            db.set_account_balance(account, preview["after"])
        if preview["figure"]:
            balance_set = 1
            if own_date and bank_sms.event_date(msg["event_at"]) == _sms_today():
                db.mark_account_verified(account["id"], _sms_today())
        notes = [label]
        if interest:
            result["certificate"] = feature_certificates.from_message(db, interest, amount, when, msg["id"])
            notes.append(f"interest from {result['certificate']['name']}")
        if kind == "debit_card":
            result.update(_sms_match_subscription(p.get("merchant", ""), _sms_in_main(account, amount), msg["event_at"],
                                                  p.get("currency") or unit, p.get("amount") or 0.0))
        if fee:
            result.update(fee=fee, main_fee=_sms_in_main(account, fee))
            notes.append(f"with the InstaPay fee of {unit} {fee:,.2f}")
        if said:
            result["about"] = said["about"]
            if said["about"] == "own":
                result["self_transfer"] = True
                notes.append("transfer between your own accounts")
            # What of it is spending: a debt paid back or a loan to someone isn't.
            in_debts = theirs if said["typed"] else sum(part for part, _ in said["parts"])
            result["spent"] = 0.0 if said["about"] == "own" else round(theirs - in_debts, 2)
            if said["words"]:
                result["words"] = said["words"]
            if said["bill"]:        # all of it is paid, also when this was less or more than planned
                bill = said["bill"]
                result.update(_sms_pay_bill(bill, round(theirs + float(bill["paid_amount"] or 0), 2), int(when[8:10]), str(CUR), theirs))
                notes.append(f"{result['sub_name']} paid")
        signed = _sms_signed_amount(msg)
        if preview["included"]:
            notes.append("already in the balance")
        elif preview["figure"]:
            notes.append(f"bank's balance {unit} {preview['after']:,.2f}")
        db.log_disc_event(account["name"], old_disc, _sms_disc(),
                          f"{'+' if signed > 0 else '−'}{unit} {abs(signed):,.2f} " + ", ".join(notes) + " (SMS)")
        db.log_event("Payroll", "sms_" + kind, entity_name=account["name"],
                     description=", ".join(notes), amount=amount)
        if said and said["person"]:
            result.update(_sms_record_settle(msg, said, when))      # with its own line in the log

    result.update(_sms_apply_holder(msg, account, _sms_in_main(account, amount) if account["kind"] == "bank" else amount,
                                    when))
    db.update_bank_message(msg["id"], status="applied", applied_at=_sms_now(), result=result,
                           balance_set=balance_set, note="")
    if (kind in ("card_charge", "card_refund") and p.get("card_available") is not None
            and not result.get("included") and own_date):
        check = _sms_card_check(db.get_bank_message(msg["id"]), account)
        if check and _sms_fx_open(msg, account, round(check["bank_says"] - check["app_has"], 2)):
            return result       # the bank hasn't added its foreign fee yet: a later figure settles it
        if check:
            # The bank's available limit is a real figure too: the gap is something no
            # SMS states (e.g. a foreign-transaction fee), so the card follows the bank.
            txn_id = _set_card_available(account, check["bank_says"],
                                         "Matched the bank's available limit (SMS)", when, verify=False)
            result["check"] = {**check, "matched": True, "auto": True, "txn_id": txn_id}
            db.update_bank_message(msg["id"], result=result)
        if bank_sms.event_date(msg["event_at"]) == _sms_today():
            db.mark_account_verified(account["id"], _sms_today())   # the app agrees with the bank today
    return result


@atomic
def _undo_sms(msg: dict) -> None:
    """Reverse an applied message and put it back in the waiting list, where it
    stays until the user applies it again."""
    if msg["status"] != "applied":
        raise SmsError("Only applied messages can be undone")
    r = msg["result"]
    if r.get("paired_with"):
        partner = db.get_bank_message(r["paired_with"])
        if partner and partner["status"] == "applied":
            _undo_sms(partner)
            return
    if msg["kind"] in SMS_CARD_KINDS:
        txn = row_to_dict(db.get_transaction(r["card_txn_id"])) if r.get("card_txn_id") else None
        card = _sms_account(msg)
        check = r.get("check") or {}
        if check.get("auto") and check.get("txn_id") and card:
            matched = row_to_dict(db.get_transaction(check["txn_id"]))
            if matched:
                _undo_card_txn(card, matched, note="Undid matching the bank's available limit (SMS undone)")
        if txn and card:
            _undo_card_txn(card, txn, note=f"Undid SMS: {msg['parsed'].get('merchant') or SMS_KIND_LABELS[msg['kind']]}")
        if r.get("explains") and card:
            _sms_unabsorb(card, r["explains"])
        if r.get("sub_checked") and r.get("sub_item_id"):
            item = db.get_budget_item(r["sub_item_id"])
            if item and item["is_checked"]:
                old_disc = _sms_disc()
                db.set_budget_item_checked(item["id"], False)
                db.log_budget_event(item_id=item["id"], description=item["description"] or "",
                                    category=item["category"], amount=item["amount"], action="unchecked")
                db.log_disc_event("Budget", old_disc, _sms_disc(),
                                  f"{item['description']} unpaid again (SMS undone)")
        if msg.get("pair_id"):
            pair = db.get_bank_message(msg["pair_id"])
            if pair and pair["status"] == "applied" and pair["result"].get("paired_with") == msg["id"]:
                db.update_bank_message(pair["id"], status="pending", result={}, applied_at=None,
                                       note=SMS_UNDONE)
    else:
        account = _sms_account(msg)
        old_disc = _sms_disc()
        moved = round(r["shifted"] if "shifted" in r else r.get("after", 0) - r.get("before", 0), 2)
        if account and moved and not _sms_bank_covered(account, msg["event_at"], msg["id"]):
            db.set_account_balance(account, round(db.get_account_balance(account) - moved, 2))
        elif account and moved:
            # A later bank figure covers this one, so the balance stays, but undoing
            # that figure must then go back past this message too.
            _sms_shift_later_figure(account, msg, -moved)
        for row in filter(None, (r.get("debt_txn_id"), r.get("debt_extra_id"))):
            db.delete_debt_transaction(row)
            shared_debts.after_delete(auth, g.workspace["id"], row)
        if r.get("certificate"):
            feature_certificates.message_undone(db, r["certificate"]["payout_id"])
        if r.get("sub_checked") and r.get("sub_item_id"):
            item = db.get_budget_item(r["sub_item_id"])
            if item and item["is_checked"]:
                db.set_budget_item_checked(item["id"], False)
        db.log_disc_event(account["name"] if account else "Bank SMS", old_disc, _sms_disc(),
                          f"Undid SMS: {msg['parsed'].get('merchant') or SMS_KIND_LABELS[msg['kind']]}")
    if r.get("holder_debt_txn_id"):
        old_disc = _sms_disc()
        db.delete_debt_transaction(r["holder_debt_txn_id"])
        shared_debts.after_delete(auth, g.workspace["id"], r["holder_debt_txn_id"])
        holder = r.get("holder") or {}
        db.log_disc_event("Debts", old_disc, _sms_disc(),
                          f"Undid {holder.get('name', 'card holder')}'s charge on {holder.get('label', 'their card')} (SMS)")
    db.log_event("BankSMS", "undone", entity_name=SMS_KIND_LABELS[msg["kind"]],
                 amount=msg["parsed"].get("amount"))
    db.update_bank_message(msg["id"], status="pending", result={}, applied_at=None, balance_set=0,
                           note=SMS_UNDONE)


# ── intake ──────────────────────────────────────────────────────────────────

def _sms_pair(msg: dict) -> None:
    """Pair a card payment with the account debit that paid it: same amount, and
    the debit's date (the bank's value date) up to 3 days after the payment's.
    Each still records its own side; a payment applied by hand that already took
    the money from the bank marks its debit as done."""
    if msg["kind"] not in ("card_payment", "account_debit") or msg.get("pair_id"):
        return
    day = date.fromisoformat(bank_sms.event_date(msg["event_at"]))
    if msg["kind"] == "card_payment":
        other_kind, start, end = "account_debit", day - timedelta(days=1), day + timedelta(days=3)
    else:
        other_kind, start, end = "card_payment", day - timedelta(days=3), day + timedelta(days=1)
    matches = db.find_unpaired_bank_messages(other_kind, msg["parsed"].get("amount") or 0,
                                             start.isoformat(), end.isoformat(), msg["id"])
    if not matches:
        return
    other = matches[0]
    db.update_bank_message(msg["id"], pair_id=other["id"])
    db.update_bank_message(other["id"], pair_id=msg["id"])
    debit, payment = (msg, other) if msg["kind"] == "account_debit" else (other, msg)
    if len(debit["event_at"]) == 10 and payment["event_at"] < debit["event_at"]:
        # A pasted debit carries the bank's value date; the money moved with the payment.
        db.update_bank_message(debit["id"], event_at=payment["event_at"])
    if debit["status"] == "pending" and payment["status"] == "applied" and payment["result"].get("bank_moved"):
        db.update_bank_message(debit["id"], status="applied", applied_at=_sms_now(),
                               result={"paired_with": payment["id"]})


SMS_LIVE_SOURCES = ("shortcut", "android", "iphone")   # sent by a phone as each SMS arrives
SMS_SAME_ARRIVAL = timedelta(minutes=3)      # a phone sends an SMS within this of its arrival


def _sms_same_arrival(same: list[dict], at: datetime) -> dict | None:
    """A stored copy of this text that a phone received within SMS_SAME_ARRIVAL
    of *at*: the same SMS sent again (an Android retry or catch-up, or the
    iPhone Shortcut on the same number), not a second alert."""
    for m in same:
        if m["source"] not in SMS_LIVE_SOURCES:
            continue
        try:
            got = datetime.strptime(m["received_at"][:19], "%Y-%m-%d %H:%M:%S")
        except (TypeError, ValueError):
            continue
        if abs(got - at) <= SMS_SAME_ARRIVAL:
            return m
    return None


def _sms_event_at(parsed: dict, source: str, now: datetime, hint: str = "") -> str:
    stamp = parsed.get("event_at") or ""
    if source in SMS_LIVE_SOURCES and (not stamp or not parsed.get("has_time")):
        # A phone sends the SMS with its arrival time, which beats a date-only
        # alert (an account debit can carry a later value date).
        return now.strftime("%Y-%m-%d %H:%M")
    return stamp or hint or now.strftime("%Y-%m-%d %H:%M")


def _paste_date_hints(texts: list[str]) -> list[str]:
    """For each pasted SMS that names no date, the date of the dated SMS pasted
    just before it (else just after): a copied thread is in order."""
    stamps = [bank_sms.parse(t).get("event_at") or "" for t in texts]
    hints = []
    for i, stamp in enumerate(stamps):
        before = next((stamps[j] for j in range(i - 1, -1, -1) if stamps[j]), "")
        after = next((stamps[j] for j in range(i + 1, len(stamps)) if stamps[j]), "")
        hints.append("" if stamp else before or after)
    return hints


def _sms_is_repeat(parsed: dict) -> bool:
    """Whether the same text twice must be the same alert: it names its own time
    or reference (or moves no money). Two equal refunds, or two payments of the
    same amount on one day, have the same text and are both real."""
    if parsed["kind"] == "unknown" and parsed.get("money"):
        return bool(parsed.get("has_time"))      # another bank's alert, not read yet
    return bool(parsed.get("has_time") or parsed.get("ref") or parsed["kind"] in SMS_NOTHING)


def _sms_read_now(text: str, bank: str) -> dict:
    """Read an SMS without the model: a wording bank_sms knows, else a shape the
    user confirmed, else unknown (the model reads it later)."""
    parsed = bank_sms.parse(text)
    if parsed["kind"] in SMS_NOTHING:
        for shape in sms_reader.shapes(db, bank):
            event = llm_reader.match_shape(shape, text)
            if event:
                return {**event, "reader": "learned", "bank": bank or shape["bank"], "shape": shape["hash"],
                        "shape_account": shape["account_id"]}
        # Another bank's alert can carry a link or lack the words the rules
        # know: never file it as an offer when money moved.
        if llm_reader.looks_like_money(text):
            if bank not in ("", "CIB") or (not bank and set(bank_terms.account_senders(db)) - {"CIB"}):
                parsed["kind"] = "unknown"
            parsed["money"] = True
            parsed["has_time"] = llm_reader.has_time(text)
        parsed["bank"] = bank
        return parsed
    return {**parsed, "tags": llm_reader.word_tags(text), "reader": "rules", "bank": "CIB"}


def _sms_find_account(parsed: dict, auto: bool) -> tuple[dict | None, dict | None]:
    """The account an event belongs to, and how its number was linked if it just
    was. May turn a debit card refund into a card refund (see below)."""
    kind, digits = parsed["kind"], parsed.get("digits", "")
    if kind not in SMS_CARD_KINDS + SMS_BANK_KINDS:
        return None, None
    if (kind == "debit_card_refund" and not db.find_account_by_sms_digits(digits, "bank")
            and db.find_account_by_sms_digits(digits, "card")):
        # The refund names no card type, and this number is a credit card's.
        kind = parsed["kind"] = "card_refund"
        parsed["card_available"], parsed["bank_balance"] = parsed.get("bank_balance"), None
    account = db.find_account_by_sms_digits(digits, _sms_account_kind(kind))
    if account is None and not digits and not parsed.get("short_digits") and parsed.get("shape_account"):
        # This wording never names an account; the user picked one for it.
        account = db.get_account(parsed["shape_account"])
        if account and (account["is_archived"] or account["kind"] != _sms_account_kind(kind)):
            account = None
    if account is None and auto and not _sms_asks_whose(parsed):
        account, why = _sms_guess_account(parsed, kind)
        if account:
            _sms_link_number(account, digits, why)
            return account, {"digits": digits, "account": account["name"], "why": why}
    return account, None


def _sms_can_apply(msg: dict) -> bool:
    return (msg["status"] == "pending" and msg["kind"] in (*SMS_AUTO_KINDS, "account_credit")
            and not _sms_waiting_reason(msg))


@atomic   # one save instead of dozens (slow on an old disk); a failure stores nothing, so the phone sends it again
def _ingest_sms(text: str, source: str, auto: bool, copies_here: int | None = None,
                nth: int = 1, date_hint: str = "", at: datetime | None = None, sender: str = "") -> dict:
    """Store one SMS, pair it, and apply it now if nothing needs the user.
    A paste passes how many copies of this text were stored before it
    (*copies_here*), which copy in the paste this is (*nth*), so only copies
    beyond those already here are added, and for an SMS with no date the date
    of its neighbour in the paste (*date_hint*). A phone that sends a message
    late (queued offline, or a catch-up) passes the time the SMS arrived (*at*).
    *sender*: the SMS sender's name, when known. A one-time code is thrown away:
    nothing about it is stored, logged or sent to the reader.
    Returns {"duplicate": bool, "message": the message, "applied": bool}, or
    {"discarded": True} for a one-time code."""
    if bank_sms.is_security_code(text):
        return {"discarded": True}
    text = bank_sms.cut(text)
    now = at or _sms_clock()
    digest = bank_sms.text_hash(text)
    parsed = _sms_read_now(text, llm_reader.bank_name(sender, text))
    same = db.find_bank_messages_by_hash(digest)
    if source == "paste":
        here = len(same) if copies_here is None else copies_here
        if same and nth <= here:
            return {"duplicate": True, "message": same[min(nth, len(same)) - 1], "applied": False}
    elif same and _sms_is_repeat(parsed):
        return {"duplicate": True, "message": same[0], "applied": False}
    elif same and at is not None and (copy := _sms_same_arrival(same, now)):
        return {"duplicate": True, "message": copy, "applied": False}
    if source == "paste" and not parsed.get("event_at") and parsed["kind"] not in ("ad", "notice"):
        if date_hint:
            parsed["date_from_paste"] = True     # placed next to the SMS pasted around it
        else:
            parsed["undated"] = True
    account, linked = _sms_find_account(parsed, auto)
    kind = parsed["kind"]
    msg_id = db.add_bank_message(
        source=source, raw_text=text, text_hash=digest, kind=kind, parsed=parsed,
        event_at=_sms_event_at(parsed, source, now, date_hint if source == "paste" else ""),
        account_id=account["id"] if account else None,
        status="ignored" if kind in ("ad", "notice") else "pending", note="",
        received_at=now.strftime("%Y-%m-%d %H:%M:%S"))
    sms_reader.enqueue(db, msg_id, sender, auto)
    msg = db.get_bank_message(msg_id)
    _sms_pair(msg)
    msg = db.get_bank_message(msg_id)
    applied = False
    if auto and _sms_can_apply(msg):
        _apply_sms(msg, {"auto": True, "linked": linked})
        applied = True
        _sms_release_held(msg["account_id"])
    elif auto:
        _sms_hold(msg)
    db.log_event("BankSMS", "received", entity_name=SMS_KIND_LABELS[kind],
                 description=f"{source}: {parsed.get('merchant') or parsed.get('counterparty') or ''}".strip(" :"),
                 amount=parsed.get("amount"))
    return {"duplicate": False, "message": db.get_bank_message(msg_id), "applied": applied}


def _sms_apply_clear_waiting() -> int:
    """Apply waiting messages that became clear (e.g. a card number was just
    linked), oldest first. Returns how many applied."""
    count = 0
    for msg in sorted(db.list_bank_messages("pending", limit=500), key=lambda m: (m["event_at"], m["id"])):
        if _sms_can_apply(msg):
            try:
                _apply_sms(db.get_bank_message(msg["id"]), {"auto": True})
                count += 1
            except SmsError:
                pass
    return count


def _fx_arrived() -> None:
    """New exchange rates: record the foreign charges that waited for one, in every database.
    Foreign accounts take their new rate when their database is opened (_renew_rates)."""
    _rates_seen.clear()
    for ws in auth.list_all_workspaces():
        if not os.path.exists(ws["db_file"]) or not sms_reader.file_has_foreign(ws["db_file"]):
            continue
        with app.app_context():
            g.user, g.workspace = None, auth.get_workspace(ws["id"])
            with _sms_lock:
                for msg in sorted(db.list_bank_messages("pending", limit=500), key=lambda m: (m["event_at"], m["id"])):
                    if _sms_foreign(msg) and _sms_can_apply(msg):
                        try:
                            _apply_sms(db.get_bank_message(msg["id"]), {"auto": True})
                        except SmsError:
                            pass


# ── the reader (a tiny model on this server) ─────────────────────────────────

def _sms_use_event(msg: dict, event: dict, reader: str) -> dict:
    """Give an unread message what a reading found, and find its account and
    pair. *reader*: "llm", "user" (they filled it in) or "learned" (a shape).
    Moves no money. Returns the updated message."""
    old = msg["parsed"]
    parsed = {**event, "reader": reader, "bank": old.get("bank") or event.get("bank", "")}
    if reader != "learned":
        shape = llm_reader.make_shape(event, msg["raw_text"], by_user=reader == "user")
        parsed["shape"] = shape["hash"] if shape else None
        parsed["shape_data"] = shape
    received = datetime.strptime(msg["received_at"][:19], "%Y-%m-%d %H:%M:%S")
    hint = ""
    if msg["source"] == "paste" and not event.get("event_at"):
        parsed["date_from_paste" if old.get("date_from_paste") else "undated"] = True
        hint = msg["event_at"]
    account, linked = _sms_find_account(parsed, bool(msg.get("reader_auto", 1)))
    if linked:
        parsed["linked"] = linked
    sms_reader.save_reading(db, msg["id"], parsed["kind"], parsed,
                            _sms_event_at(parsed, msg["source"], received, hint),
                            account["id"] if account else None, status="pending")
    _sms_pair(db.get_bank_message(msg["id"]))
    return db.get_bank_message(msg["id"])


@atomic
def _sms_take_reading(msg_id: int, reading: dict | None) -> None:
    """Use the model's checked reading (None = nothing that holds up).
    A message whose figures are known only gains tags, and is flagged when the
    model saw another amount or direction. An unread one becomes that event."""
    msg = db.get_bank_message(msg_id)
    if msg is None or msg.get("reader_state") != sms_reader.QUEUED:
        return
    kind, p = msg["kind"], msg["parsed"]
    if reading is None:
        sms_reader.set_state(db, msg_id, sms_reader.FAILED)
        return
    if kind not in SMS_NOTHING:
        info = {}
        differs = llm_reader.disagreement(p, reading)
        if differs and p.get("reader") != "user" and not reading.get("unsure"):
            info["differs"] = differs
        if reading["kind"] not in SMS_NOTHING:
            tags = list(dict.fromkeys(p.get("tags", []) + reading["tags"]))
            sms_reader.save_tags(db, msg_id, {**p, "tags": tags, "category": p.get("category") or reading["category"]})
            ledger.sync_sms(db, msg_id)
        sms_reader.set_state(db, msg_id, sms_reader.DONE, info)
        return
    if reading["kind"] in ("ad", "notice"):
        if kind == "unknown" and msg["status"] == "pending":
            # Wording with money in it stays for the user, with a suggestion.
            sms_reader.set_state(db, msg_id, sms_reader.DONE, {"suggest": "ignore"})
        else:
            sms_reader.set_state(db, msg_id, sms_reader.DONE)
        return
    sms_reader.set_state(db, msg_id, sms_reader.DONE)
    if msg["status"] == "ignored" and kind == "unknown":
        return                              # the user already dealt with it
    msg = _sms_use_event(msg, reading, "llm")
    if msg.get("reader_auto", 1) and _sms_can_apply(msg):
        try:
            _apply_sms(msg, {"auto": True, "linked": msg["parsed"].get("linked")})
            _sms_release_held(msg["account_id"])
        except SmsError:
            pass                            # it waits, and says why
    else:
        _sms_hold(msg)


def _sms_learn(msg: dict) -> None:
    """The user recorded a message the model (or they) read: the next one with
    this wording is read without asking."""
    p = msg["parsed"]
    if p.get("reader") in ("llm", "user") and p.get("shape_data"):
        remembers_account = not p.get("digits") and not p.get("short_digits")
        sms_reader.save_shape(db, p.get("bank", ""), p["shape_data"], msg["account_id"] if remembers_account else None)


def _sms_reread_waiting() -> None:
    """Try the confirmed shapes on every waiting message nobody could read."""
    for msg in db.list_bank_messages("pending", limit=500):
        if msg["kind"] != "unknown":
            continue
        event = _sms_read_now(msg["raw_text"], msg["parsed"].get("bank", ""))
        if event.get("reader") == "learned":
            _sms_use_event(msg, event, "learned")


class _SmsReader:
    """One background thread that reads queued messages for every database, one
    at a time (the server's CPU is small) and in turns between databases."""
    RESCAN = 600                            # look for queues left by a restart
    BACKOFF = (15, 30, 60, 120, 300)        # seconds between tries while it's offline

    def __init__(self):
        self._lock = threading.Lock()
        self._wake = threading.Event()
        self._thread: threading.Thread | None = None
        self._turns: list[int] = []         # workspace ids with something to read
        self.online: bool | None = None     # None = not checked yet
        self.reading: int | None = None     # the workspace being read
        self.seconds: float | None = None   # how long a message takes, smoothed

    def wake(self, workspace_id: int | None = None) -> None:
        with self._lock:
            if workspace_id is not None and workspace_id not in self._turns:
                self._turns.append(workspace_id)
            alive = self._thread is not None and self._thread.is_alive()
            if not alive and os.environ.get("WFA_SMS_WORKER") != "0" and llm_reader.base_url():
                self._thread = threading.Thread(target=self._run, name="sms-reader", daemon=True)
                self._thread.start()
        self._wake.set()

    def _find_queues(self) -> None:
        for ws in auth.list_all_workspaces():
            if sms_reader.file_has_queue(ws["db_file"]):
                with self._lock:
                    if ws["id"] not in self._turns:
                        self._turns.append(ws["id"])

    def _run(self) -> None:
        misses, scanned = 0, 0.0
        while True:
            try:
                if time.monotonic() - scanned > self.RESCAN or not scanned:
                    self._find_queues()
                    scanned = time.monotonic()
                self.online = llm_reader.is_ready()
                if not self.online:
                    delay = self.BACKOFF[min(misses, len(self.BACKOFF) - 1)]
                    misses += 1
                    time.sleep(delay)
                    continue
                misses = 0
                with self._lock:
                    workspace_id = self._turns.pop(0) if self._turns else None
                if workspace_id is None:
                    self._wake.wait(60)
                    self._wake.clear()
                elif self.read_next(workspace_id):
                    with self._lock:
                        if workspace_id not in self._turns:
                            self._turns.append(workspace_id)
            except Exception as exc:       # never let one message stop the reader
                app.logger.error("Bank SMS reader: %s", type(exc).__name__)
                time.sleep(5)

    def read_next(self, workspace_id: int) -> bool:
        """Read one queued message of a database. Returns whether to come back."""
        workspace = auth.get_workspace(workspace_id)
        if workspace is None or not os.path.exists(workspace["db_file"]):
            return False
        with app.app_context():
            g.user, g.workspace = None, workspace
            msg = sms_reader.next_queued(db)
            if msg is None:
                return False
            if msg["reader_tries"] >= sms_reader.MAX_TRIES:
                sms_reader.set_state(db, msg["id"], sms_reader.FAILED)
                return True
            # Counted before the try, so a message that kills the process isn't
            # tried again for ever.
            sms_reader.count_try(db, msg["id"])
            self.reading, started = workspace_id, time.monotonic()
            try:
                reading = llm_reader.read(msg["raw_text"], {"bank": msg["parsed"].get("bank", "")})
                self.online = True
            except llm_reader.ReaderOffline:
                self.online = False
                sms_reader.count_try(db, msg["id"], -1)
                return True
            except llm_reader.ReaderFailed as exc:
                app.logger.warning("Bank SMS reader: message %s: %s", msg["id"], exc)
                return True
            finally:
                self.reading = None
            took = time.monotonic() - started
            self.seconds = took if self.seconds is None else round(0.7 * self.seconds + 0.3 * took, 1)
            if auth.get_workspace(workspace_id) is None:
                return False                # deleted while the model was reading
            try:
                with _sms_lock:
                    _sms_take_reading(msg["id"], reading)
            except Exception as exc:
                sms_reader.set_state(db, msg["id"], sms_reader.FAILED)
                app.logger.error("Bank SMS reader: message %s: %s", msg["id"], type(exc).__name__)
            return True

    def status(self) -> dict:
        """What the page shows for the current database."""
        queued = sms_reader.queued_count(db)
        if not sms_reader.enabled(db):
            state = "off"
        elif not llm_reader.base_url():
            state = "missing"
        elif self.online is None:
            state = "checking"
        elif not self.online:
            state = "offline"
        else:
            state = "reading" if queued else "ready"
        return {"state": state, "queued": queued, "enabled": sms_reader.enabled(db),
                "learned": sms_reader.shape_count(db),
                "seconds": round(self.seconds) if self.seconds else None}


sms_reader_worker = _SmsReader()


# ── views ───────────────────────────────────────────────────────────────────

def _sms_view(msg: dict, accounts: dict[int, dict]) -> dict:
    kind, p = msg["kind"], msg["parsed"]
    # Kept as the entry's id; told as yes or no, which is what the phones read.
    r = {k: bool(v) if k in ("debt_existing", "holder_debt_existing") else v for k, v in msg["result"].items()}
    account = accounts.get(msg["account_id"])
    amount = p.get("amount")
    title = {
        "card_charge": p.get("merchant"),
        "debit_card": p.get("merchant") or ("Cash withdrawal" if "cash" in p.get("tags", []) else ""),
        "card_refund": f"Refund from {p['merchant']}" if p.get("merchant") else "Refund",
        "debit_card_refund": f"Refund from {p['merchant']}" if p.get("merchant") else "Refund",
        "instapay_out": msg["result"].get("words") or (msg["result"].get("sub_name") if msg["result"].get("about") == "bill" else "") or "InstaPay transfer",
        "instapay_in": msg["result"].get("words") or (f"From {p.get('counterparty')}" if p.get("counterparty") else "InstaPay transfer"),
        "account_debit": (p.get("detail") or "Transfer out").capitalize(),
        "account_credit": (p.get("detail") or "Money in").capitalize(),
        "card_payment": f"Paid {account['name']}" if account else f"Paid card ending {p.get('digits')}",
        "ad": "Bank offer", "notice": "Message", "unknown": "Message",
    }.get(kind) or SMS_KIND_LABELS[kind]
    direction = ("out" if kind in ("card_charge", "debit_card", "instapay_out", "account_debit")
                 else "in" if kind in SMS_MONEY_IN + ("card_refund",) else "none")
    pending = msg["status"] == "pending"
    view = {
        "id": msg["id"], "kind": kind, "kind_label": SMS_KIND_LABELS[kind], "title": title,
        "amount": amount, "currency": p.get("currency") or "EGP", "foreign": _sms_foreign(msg), "unit": _sms_unit(msg),
        "direction": direction,
        "account_id": msg["account_id"], "account_name": account["name"] if account else "",
        "account_kind": _sms_account_kind(kind) if kind in SMS_CARD_KINDS + SMS_BANK_KINDS else "",
        "digits": p.get("digits", ""), "event_at": msg["event_at"], "received_at": msg["received_at"],
        "source": msg["source"], "status": msg["status"], "raw_text": msg["raw_text"],
        "counterparty": p.get("counterparty", ""), "name": p.get("merchant") or p.get("counterparty") or "", "result": r, "pair": None,
        "reason": _sms_waiting_reason(msg) if pending else "",
        "plain": False,     # nothing odd about it: the question itself says it all
        "bank_preview": None, "card_preview": None,
        "suggest_uid": _sms_person_for(p.get("counterparty", "")) if pending and kind == "instapay_in" else "",
        "suggest": _sms_suggestion(msg) if pending and kind in SMS_INSTAPAY else None, "fee": _sms_fee(msg),
        "bank_balance": p.get("bank_balance"), "card_available": p.get("card_available"),
        "check": None, "holder": None, "fx": r.get("fx") if msg["status"] == "applied" else _sms_fx(msg),
        "older": bool(pending and account and _sms_older_than_check(msg, account)),
        # What read it, and what the reader added.
        "bank": p.get("bank", ""), "reader": p.get("reader", ""), "reader_state": msg.get("reader_state", ""),
        "tags": p.get("tags", []), "category": p.get("category", ""), "differs": "",
        "sub_doubt": False,   # matched by its name alone before 2026-12-27: maybe a ride, not the subscription
        "check_reading": False, "choices": [], "digit_choices": [], "ask_whose": bool(pending and _sms_asks_whose(p)),
    }
    view["plain"] = view["reason"] == SMS_WHAT_FOR
    if msg["status"] == "applied":
        view["differs"] = (msg.get("reader") or {}).get("differs", "")
        item = db.get_budget_item(r["sub_item_id"]) if r.get("sub_item_id") else None
        view["sub_doubt"] = bool(item and _is_subscription_item(item)
                                 and _sms_bill_rank(item, *_sms_charge_facts(msg)) < bill_match.PRICE)
    if pending and kind not in ("ad", "notice"):
        view["check_reading"] = (p.get("reader") in ("llm", "user") and not sms_reader.shape_known(
            db, p.get("bank", ""), p.get("shape"), kind))
        if kind == "unknown" or p.get("reader") in ("llm", "user", "learned"):
            view["choices"] = llm_reader.money_choices(msg["raw_text"])
            view["digit_choices"] = llm_reader.digit_choices(msg["raw_text"])
    if pending and account and kind in SMS_HOLDER_KINDS:
        holder = db.get_card_holder(p.get("digits") or "")
        if holder and holder["account_id"] == account["id"] and holder["full_name"]:
            view["holder"] = {"name": holder["full_name"], "label": holder["label"] or f"card •{holder['digits']}",
                              "charge": kind in SMS_HOLDER_CHARGES}
    if msg["status"] == "applied" and kind in ("card_charge", "card_refund") and account:
        view["check"] = _sms_card_check(msg, account)
        if (r.get("check") or {}).get("matched"):
            view["check"] = {"bank_says": r["check"]["bank_says"], "app_has": r["check"].get("app_has"),
                             "auto": bool(r["check"].get("auto")), "matched": True,
                             "explained_by": r["check"].get("explained_by")}
        elif view["check"]:
            view["check"]["fx_open"] = _sms_fx_open(msg, account, round(view["check"]["bank_says"]
                                                                        - view["check"]["app_has"], 2))
            # A card payment or charge still waiting may explain the difference.
            view["check"]["waiting"] = sum(1 for m in db.list_bank_messages("pending", limit=300)
                                           if m["account_id"] == account["id"])
    if msg.get("pair_id"):
        pair = db.get_bank_message(msg["pair_id"])
        if pair:
            pair_account = accounts.get(pair["account_id"])
            view["pair"] = {"id": pair["id"], "kind": pair["kind"], "status": pair["status"],
                            "kind_label": SMS_KIND_LABELS[pair["kind"]],
                            "account_name": pair_account["name"] if pair_account else "",
                            "event_at": pair["event_at"]}
    if pending and account and not account["is_archived"]:
        if kind in SMS_BANK_KINDS:
            view["bank_preview"] = _sms_bank_preview(msg, account)
        elif kind in SMS_CARD_KINDS:
            view["card_preview"] = {"included": view["older"], "verified": account.get("last_verified") or ""}
        if kind == "card_payment" and not (view["pair"] and view["pair"]["status"] == "applied"):
            pair = db.get_bank_message(msg["pair_id"]) if msg.get("pair_id") else None
            bank = (accounts.get(pair["account_id"]) if pair and pair["account_id"] else None) \
                or db.get_primary_account("bank")
            covered = _sms_bank_covered(bank, min(msg["event_at"], pair["event_at"]) if pair else msg["event_at"],
                                        msg["id"]) or _sms_older_than_check(msg, bank)
            before = round(db.get_account_balance(bank), 2)
            view["bank_preview"] = {"bank_id": bank["id"], "bank_name": bank["name"], "before": before,
                                    "after": before if covered else round(before - (amount or 0), 2),
                                    "included": covered, "auto_included": covered, "figure": False}
    return view


def _sms_accounts_by_id() -> dict[int, dict]:
    return {a["id"]: a for a in db.get_all_accounts()}   # archived ones too, for history


@app.route("/confirm")
def confirm_page():
    """The waiting messages one at a time. The wallet leads here by itself."""
    return render_template("bank_sms.html", one=True)


@app.route("/bank-sms")
def bank_sms_page():
    return render_template("bank_sms.html")


@app.route("/api/bank-sms")
def api_bank_sms():
    sms_reader_worker.wake()                # starts it after a restart
    accounts = _sms_accounts_by_id()
    lists = {status: [_sms_view(m, accounts) for m in db.list_bank_messages(status, limit)]
             for status, limit in (("pending", 300), ("applied", 80), ("ignored", 40))}
    token = auth.get_sms_token_info(g.user["id"], g.workspace["id"])
    phone = auth.get_sms_token_info(g.user["id"], g.workspace["id"], "android")
    iphone = auth.get_sms_token_info(g.user["id"], g.workspace["id"], "iphone")
    return jsonify({
        **lists,
        "accounts": [{"id": a["id"], "name": a["name"], "kind": a["kind"], "sms_digits": a["sms_digits"]}
                     for a in accounts.values() if not a["is_archived"]],
        "persons": [{"uid": p["uid"], "full_name": p["full_name"], "balance": round(float(p["balance"]), 2)}
                    for p in db.get_all_person_balances(False)],
        "token": dict(token) if token else None,
        "phone_token": dict(phone) if phone else None,
        "iphone_token": dict(iphone) if iphone else None,
        "reader": sms_reader_worker.status(),
        "hold_unusual": sms_guard.enabled(db),
        "subscriptions": _sms_subscriptions(),
        "banks": llm_reader.BANK_NAMES,
        # The Android app's catch-up sends only SMS from this time on.
        "newest_event_at": db.newest_bank_message_event_at(),
        "ingest_url": request.host_url.rstrip("/") + url_for("api_bank_sms_ingest"),
    })


@app.route("/api/bank-sms/paste", methods=["POST"])
def api_bank_sms_paste():
    data = _json_object()
    text = data.get("text")
    if not isinstance(text, str) or not text.strip():
        return jsonify({"ok": False, "error": "Paste one or more bank messages"}), 400
    if len(text) > 200 * bank_sms.MAX_SMS_CHARS:
        return jsonify({"ok": False, "error": "That's too much text. Paste fewer messages at a time"}), 400
    sender = _sms_sender(data)
    texts = [bank_sms.cut(t) for t in bank_sms.split_messages(text)]
    if len(texts) > 200:
        return jsonify({"ok": False, "error": "Paste up to 200 messages at a time"}), 400
    auto = bool(data.get("auto", True))
    # Oldest first, so bank figures and the transfers around them land in order.
    hints = _paste_date_hints(texts)
    order = sorted(range(len(texts)),
                   key=lambda i: bank_sms.parse(texts[i]).get("event_at") or hints[i] or "9999")
    counts = {"added": 0, "duplicates": 0, "applied": 0, "waiting": 0, "ignored": 0, "codes": 0}
    with _sms_lock:
        here: dict[str, int] = {}
        seen: dict[str, int] = {}
        for i in order:
            text = texts[i]
            digest = bank_sms.text_hash(text)
            if digest not in here:
                here[digest] = len(db.find_bank_messages_by_hash(digest))
            seen[digest] = seen.get(digest, 0) + 1
            out = _ingest_sms(text, "paste", auto, copies_here=here[digest], nth=seen[digest],
                              date_hint=hints[i], sender=sender)
            if out.get("discarded"):
                counts["codes"] += 1
                continue
            if out["duplicate"]:
                counts["duplicates"] += 1
                continue
            counts["added"] += 1
            status = out["message"]["status"]
            counts["applied" if status == "applied" else "ignored" if status == "ignored" else "waiting"] += 1
    sms_reader_worker.wake(g.workspace["id"])
    return jsonify({"ok": True, **counts})


def _json_object() -> dict:
    data = request.get_json(silent=True)
    return data if isinstance(data, dict) else {}


def _sms_sender(data: dict) -> str:
    """The optional sender name (or bank) sent with a message."""
    raw = data.get("sender") or data.get("bank")
    return bank_sms.normalize(raw)[:40] if isinstance(raw, str) else ""


def _sms_or_404(msg_id: int) -> dict:
    msg = db.get_bank_message(msg_id)
    if msg is None:
        abort(404)
    return msg


@app.route("/api/bank-sms/<int:msg_id>/apply", methods=["POST"])
def api_bank_sms_apply(msg_id):
    data = _json_object()
    if "already" not in data and "bank_already" in data and _sms_or_404(msg_id)["kind"] != "card_payment":
        data["already"] = data["bank_already"]   # the older name of the same box
    with _sms_lock:
        msg = _sms_or_404(msg_id)
        also = 0
        if data.get("account_id"):
            account = db.get_account(whole_in(data["account_id"], "account", 1, 2**53))
            if (account is None or account["is_archived"]
                    or account["kind"] != _sms_account_kind(msg["kind"])):
                return jsonify({"ok": False, "error": "Choose a matching account"}), 400
            digits = msg["parsed"].get("digits") or ""
            holder_uid = str(data.get("holder_uid") or "").upper().strip()
            if holder_uid:
                person = db.get_person(holder_uid)
                if not digits or person is None or person["is_archived"]:
                    return jsonify({"ok": False, "error": "Choose someone from Debts for this card"}), 400
                data["remember"] = True
            if data.get("remember") and digits:
                for other in db.get_accounts("bank") + db.get_accounts("card"):
                    have = [d for d in (other.get("sms_digits") or "").split(",") if d]
                    if digits in have and other["id"] != account["id"]:
                        db.set_account_sms_digits(other["id"], ",".join(d for d in have if d != digits))
                        db.prune_card_holders(other["id"], [d for d in have if d != digits])
                have = [d for d in (account.get("sms_digits") or "").split(",") if d]
                if digits not in have:
                    db.set_account_sms_digits(account["id"], ",".join(have + [digits]))
                if holder_uid:
                    keep = [h for h in db.get_card_holders(account["id"]) if h["digits"] != digits]
                    db.set_card_holders(account["id"], keep + [
                        {"digits": digits, "uid": holder_uid, "label": str(data.get("holder_label") or "").strip()[:40]}])
                    db.log_event("Account", "card_holders", entity_name=account["name"], description=f"•{digits} {holder_uid}")
                # Every waiting message with this number now knows its account.
                kinds = SMS_CARD_KINDS if account["kind"] == "card" else SMS_BANK_KINDS
                for other in db.list_bank_messages("pending", limit=500):
                    if other["kind"] in kinds and other["parsed"].get("digits") == digits:
                        db.update_bank_message(other["id"], account_id=account["id"])
            db.update_bank_message(msg_id, account_id=account["id"])
            msg = db.get_bank_message(msg_id)
        held = msg.get("note") == sms_guard.HELD
        try:
            _apply_sms(msg, data)
        except SmsError as exc:
            return jsonify({"ok": False, "error": str(exc)}), 422
        if held:
            _sms_release_held(msg["account_id"])   # ones that didn't fit only because this waited
        learned = msg["parsed"].get("reader") in ("llm", "user")
        if learned:
            _sms_learn(msg)
            _sms_reread_waiting()
        if data.get("remember") or learned:
            also = _sms_apply_clear_waiting()
    return jsonify({"ok": True, "also_applied": also})


@app.route("/api/bank-sms/<int:msg_id>/real-amount", methods=["POST"])
def api_bank_sms_real_amount(msg_id):
    """The statement is here: replace a foreign charge's estimate with what the bank really took."""
    amount = amount_in(_json_object().get("amount"), "amount")
    with _sms_lock, _money_change():
        msg = _sms_or_404(msg_id)
        if msg["status"] != "applied" or not msg["result"].get("fx"):
            return jsonify({"ok": False, "error": "Only a recorded foreign charge has an estimate"}), 422
        included = bool(msg["result"].get("included"))
        _undo_sms(msg)
        try:
            _apply_sms(db.get_bank_message(msg_id), {"amount": amount, **({"already": True} if included else {})})
        except SmsError as exc:
            raise InputError(str(exc)) from None
    return jsonify({"ok": True})


@app.route("/api/bank-sms/<int:msg_id>/undo", methods=["POST"])
def api_bank_sms_undo(msg_id):
    with _sms_lock:
        try:
            _undo_sms(_sms_or_404(msg_id))
        except SmsError as exc:
            return jsonify({"ok": False, "error": str(exc)}), 422
    return jsonify({"ok": True})


@app.route("/api/bank-sms/<int:msg_id>/ignore", methods=["POST"])
def api_bank_sms_ignore(msg_id):
    with _sms_lock:
        msg = _sms_or_404(msg_id)
        if msg["status"] != "pending":
            return jsonify({"ok": False, "error": "Only waiting messages can be ignored"}), 422
        db.update_bank_message(msg_id, status="ignored")
    return jsonify({"ok": True})


@app.route("/api/bank-sms/ignore-older", methods=["POST"])
def api_bank_sms_ignore_older():
    """Ignore every waiting message older than its account's last balance check:
    after catching up by hand, those balances already include them."""
    count = 0
    with _sms_lock:
        for msg in db.list_bank_messages("pending", limit=500):
            if _sms_older_than_check(msg, _sms_account(msg)):
                db.update_bank_message(msg["id"], status="ignored")
                count += 1
    return jsonify({"ok": True, "ignored": count})


@app.route("/api/bank-sms/<int:msg_id>/restore", methods=["POST"])
def api_bank_sms_restore(msg_id):
    with _sms_lock:
        msg = _sms_or_404(msg_id)
        if msg["status"] != "ignored":
            return jsonify({"ok": False, "error": "This message isn't ignored"}), 422
        db.update_bank_message(msg_id, status="pending")
    return jsonify({"ok": True})


@app.route("/api/bank-sms/<int:msg_id>/match-bank", methods=["POST"])
def api_bank_sms_match_bank(msg_id):
    """Set the card's available limit to the figure in the SMS."""
    with _sms_lock, _money_change():
        msg = _sms_or_404(msg_id)
        card = _sms_account(msg)
        check = _sms_card_check(msg, card) if card else None
        if not check:
            return jsonify({"ok": False, "error": "Nothing to match"}), 422
        _set_card_available(card, check["bank_says"], "Matched the bank's available limit (SMS)")
        db.update_bank_message(msg_id, result={**msg["result"], "check": {**check, "matched": True}})
    return jsonify({"ok": True})


@app.route("/api/bank-sms/<int:msg_id>/update-subscription", methods=["POST"])
def api_bank_sms_update_subscription(msg_id):
    """Use the charged amount and day for the subscription's budget item."""
    with _sms_lock, _money_change():
        msg = _sms_or_404(msg_id)
        r = msg["result"]
        offer = r.get("sub_update")
        item = db.get_budget_item(r["sub_item_id"]) if r.get("sub_item_id") else None
        if not offer or item is None:
            return jsonify({"ok": False, "error": "Nothing to update"}), 422
        old_disc = _sms_disc()
        db.update_budget_item(item["id"], amount=offer["amount_new"], billing_day=offer["day_new"])
        db.log_disc_event("Budget Update", old_disc, _sms_disc(),
                          f"{item['description']}: {CUR} {offer['amount_new']:,.2f}, day {offer['day_new']} (SMS)")
        db.log_event("Budget", "subscription_updated", entity_name=item["description"] or "",
                     description=f"Day {offer['day_new']} (from the bank SMS)", amount=offer["amount_new"])
        db.update_bank_message(msg_id, result={**r, "sub_update": {**offer, "done": True}})
    return jsonify({"ok": True})


@app.route("/api/bank-sms/<int:msg_id>/subscription", methods=["POST"])
def api_bank_sms_subscription(msg_id):
    """The user says whether this charge pays the subscription it was matched with, or asked about."""
    yes = _json_object().get("yes")
    if not isinstance(yes, bool):
        return jsonify({"ok": False, "error": "Say yes or no"}), 400
    with _sms_lock, _money_change():
        msg = _sms_or_404(msg_id)
        r = msg["result"]
        if msg["status"] != "applied" or not (r.get("sub_maybe") or (r.get("sub_item_id") and not yes)):
            return jsonify({"ok": False, "error": "There is nothing to answer here any more"}), 422
        if r.get("about") == "bill":
            return jsonify({"ok": False, "error": "You chose this bill yourself. Undo the message to choose again."}), 422
        if not yes:
            _sms_not_this_bill(msg)
            return jsonify({"ok": True})
        item = db.get_budget_item(r["sub_maybe"]["id"])
        left = {k: v for k, v in r.items() if k != "sub_maybe"}
        reset, old_disc, paid = db.get_setting("budget_last_reset_date", ""), _sms_disc(), {}
        if item and not (reset and bank_sms.event_date(msg["event_at"]) < reset):
            _, amount, day, currency, charged = _sms_charge_facts(msg)
            paid = _sms_pay_bill(item, amount, day, currency, charged)
        db.update_bank_message(msg_id, result={**left, **paid})
        if paid:
            db.log_disc_event("Budget", old_disc, _sms_disc(), f"{paid['sub_name']} paid (SMS)")
    return jsonify({"ok": True})


@app.route("/api/bank-sms/<int:msg_id>/reading", methods=["POST"])
def api_bank_sms_reading(msg_id):
    """The user says what a waiting message is: its kind, and which number in it
    is the amount. Figures still have to be in the message. Records nothing yet:
    the card then shows what applying does."""
    data = _json_object()
    kind = data.get("kind")
    if not isinstance(kind, str) or kind not in bank_sms.KINDS or kind == "unknown":
        return jsonify({"ok": False, "error": "Choose what happened"}), 400
    with _sms_lock:
        msg = _sms_or_404(msg_id)
        if msg["status"] != "pending" or msg["parsed"].get("reader") == "rules":
            return jsonify({"ok": False, "error": "This message can't be changed"}), 422
        if kind in ("ad", "notice"):
            db.update_bank_message(msg_id, status="ignored")
            return jsonify({"ok": True, "ignored": True})
        text = msg["raw_text"]
        name = data.get("name")
        form = {"kind": kind, "amount": data.get("amount"), "digits": data.get("digits"),
                "merchant" if kind in SMS_HOLDER_KINDS else "person": name if isinstance(name, str) else ""}
        event = llm_reader.validate(form, text, by_user=True)
        if event is None:
            return jsonify({"ok": False, "error": "The amount, number and name must be written as in the message"}), 422
        balance = llm_reader.stated_balance(text)
        if balance is not None:
            event["card_available" if kind in SMS_CARD_KINDS else "bank_balance"] = balance
        # Shapes that read this message another way were wrong.
        sms_reader.forget_shapes(db, [s["id"] for s in sms_reader.shapes(db, msg["parsed"].get("bank", ""))
                                      if llm_reader.match_shape(s, text)])
        sms_reader.set_state(db, msg_id, sms_reader.DONE)
        _sms_use_event(msg, event, "user")
    return jsonify({"ok": True})


@app.route("/api/bank-sms/<int:msg_id>/checked", methods=["POST"])
def api_bank_sms_checked(msg_id):
    """The user looked at a recorded message the reader saw differently: it's right."""
    with _sms_lock:
        msg = _sms_or_404(msg_id)
        sms_reader.set_state(db, msg["id"], sms_reader.DONE)
    return jsonify({"ok": True})


@app.route("/api/bank-sms/reader", methods=["POST"])
def api_bank_sms_reader():
    """The reader's settings: enabled (true/false), read_again, forget (the
    message shapes it learned), hold_unusual (true/false, features/sms_guard.py)."""
    data = _json_object()
    with _sms_lock:
        if isinstance(data.get("enabled"), bool):
            sms_reader.switch(db, data["enabled"])
        if isinstance(data.get("hold_unusual"), bool):
            sms_guard.switch(db, data["hold_unusual"])
            db.log_event("BankSMS", "hold_unusual", description="on" if data["hold_unusual"] else "off")
        if data.get("forget") is True:
            sms_reader.forget_shapes(db)
        if data.get("read_again") is True and sms_reader.enabled(db):
            sms_reader.requeue_waiting(db)
    sms_reader_worker.wake(g.workspace["id"])
    return jsonify({"ok": True, "reader": sms_reader_worker.status()})


# ── monthly charges ─────────────────────────────────────────────────────────

def _sms_subscriptions() -> list[dict]:
    """Monthly charges found in the messages, without ones the user hid."""
    hidden = set(sms_reader.dismissed(db))
    out = []
    for sub in sms_reader.monthly_charges(db, date.fromisoformat(_sms_today())):
        if sub["key"] in hidden:
            continue
        item, sure = _sms_find_subscription(sub["name"], float(sub["amount"] or 0), sub["day"], sub["currency"], sub["charged"])
        out.append({**sub, "budget_item": item["description"] if sure >= bill_match.PRICE else ""})
    return out


@app.route("/api/bank-sms/subscriptions", methods=["POST"])
def api_bank_sms_subscriptions():
    """Add a monthly charge to the budget as a subscription, or hide it."""
    data = _json_object()
    with _sms_lock, _money_change():
        sub = next((s for s in _sms_subscriptions() if s["key"] == data.get("key")), None)
        if sub is None:
            return jsonify({"ok": False, "error": "That charge isn't in the list any more"}), 422
        if data.get("hide") is True:
            sms_reader.dismiss(db, sub["key"])
            return jsonify({"ok": True})
        if sub["budget_item"]:
            return jsonify({"ok": False, "error": f"{sub['budget_item']} is already in your budget"}), 422
        amount = data.get("amount", sub["amount"])
        try:
            amount = round(float(amount), 2)
        except (TypeError, ValueError):
            amount = 0.0
        if not math.isfinite(amount) or not 0 < amount <= 1e9:
            return jsonify({"ok": False, "error": f"Enter the monthly amount in {CUR}"}), 400
        name = str(data.get("name") or sub["name"]).strip()[:80]
        # Already charged since the budget last started over: that money has left,
        # so it goes in as paid and "Free to spend" doesn't count it twice.
        reset = db.get_setting("budget_last_reset_date", "") or _sms_today()[:8] + "01"
        paid = sub["last_applied"] and sub["last_at"] >= reset
        old_disc = _sms_disc()
        # Charged in another currency: it stays priced in it, and follows the rate.
        price = {}
        if sub["currency"] != str(CUR) and feature_currency.valid_code(sub["currency"]):
            price = {"currency": sub["currency"], "foreign_amount": sub["charged"], "fx_rate": round(amount / sub["charged"], 6)}
        item_id = db.add_budget_item("Subscriptions", amount, name, paid, sub["day"], **price)
        db.log_disc_event("Budget", old_disc, _sms_disc(),
                          f"Added {name}: {CUR} {amount:,.2f} a month, day {sub['day']}"
                          f"{', already paid' if paid else ''} (from bank SMS)")
        db.log_event("Budget", "added", entity_name=name, description="Subscriptions (from bank SMS)", amount=amount)
    return jsonify({"ok": True, "id": item_id, "paid": paid})


def _sms_device() -> str | None:
    """Which phone a token request is for: "shortcut" (iPhone, the default) or "android"."""
    data = _json_object()
    device = str(data.get("device") or request.args.get("device") or "shortcut")
    return device if device in auth.SMS_DEVICES else None


@app.route("/api/bank-sms/token", methods=["POST"])
def api_bank_sms_token_create():
    device = _sms_device()
    if not device:
        return jsonify({"ok": False, "error": "Unknown device"}), 400
    token = auth.create_sms_token(g.user["id"], g.workspace["id"], device)
    return jsonify({"ok": True, "token": token, "device": device})


@app.route("/api/bank-sms/token", methods=["DELETE"])
def api_bank_sms_token_delete():
    device = _sms_device()
    if not device:
        return jsonify({"ok": False, "error": "Unknown device"}), 400
    auth.delete_sms_token(g.user["id"], g.workspace["id"], device)
    return jsonify({"ok": True})


def _sms_arrival(value) -> datetime | None:
    """A phone's arrival time (epoch ms) as server-local time, if believable:
    not in the future and at most 60 days back. Otherwise None (use now)."""
    try:
        at = datetime.fromtimestamp(int(value) / 1000)
    except (TypeError, ValueError, OverflowError, OSError):
        return None
    now = _sms_clock()
    return at.replace(microsecond=0) if now - timedelta(days=60) <= at <= now + timedelta(minutes=5) else None


@app.route("/api/bank-sms/ingest", methods=["POST"])
def api_bank_sms_ingest():
    """The iPhone Shortcut or the Android app posts each bank SMS here with its
    token (no session). *sender* (optional) is the SMS sender's name. The Android app also sends when the SMS arrived
    (*received_at*, epoch milliseconds), since it may send later (offline
    queue, catch-up). Answers with a one-line summary for a notification."""
    if (request.content_length or 0) > 64 * 1024:
        return jsonify({"ok": False, "error": "That message is too long"}), 413
    data = _json_object()
    header = request.headers.get("Authorization", "")
    token = header[7:].strip() if header.lower().startswith("bearer ") else ""
    token = token or str(data.get("token") or "").strip()
    row = auth.use_sms_token(token)
    user = auth.get_user(row["user_id"]) if row else None
    workspace = auth.get_workspace(row["workspace_id"]) if row else None
    if not user or not workspace or not auth.is_member(workspace["id"], user["id"]):
        return jsonify({"ok": False, "error": "Unknown token. Make a new one on the Bank SMS page."}), 401
    g.user, g.workspace = user, workspace
    text = data.get("text")
    if not isinstance(text, str):
        text = "" if request.is_json else request.get_data(as_text=True)
    if not text.strip():
        return jsonify({"ok": False, "error": "No message text"}), 400
    sender = _sms_sender(data)
    if not sender and row["device"] == "android":
        # The Android app reads only these senders, but may not name which one.
        banks = bank_terms.account_senders(db) or ["CIB"]
        sender = banks[0] if len(banks) == 1 else ""
    if accounts_auth.sms_flood(row["id"]) or accounts_auth.database_full(workspace["db_file"]):
        # 503 and not 429: the Android app drops a message on any 4xx, but tries again on 5xx.
        return jsonify({"ok": False, "error": "Too many messages at once. Try again in a few minutes."}), 503
    source = row["device"]
    at = _sms_arrival(data.get("received_at")) if source != "shortcut" else None
    _auto_bill_cards()
    _add_interest()
    with _sms_lock:
        try:
            out = _ingest_sms(text, source, auto=True, at=at, sender=sender)
        except Exception as error:
            # Never lose an alert: keep it waiting for the user. (With an error answer the
            # phone would send it for ever, and nobody would see it.)
            app.logger.error("Bank SMS could not be recorded: %s\n%s", type(error).__name__,
                             "".join(traceback.format_tb(error.__traceback__)))
            out = _ingest_sms(text, source, auto=False, at=at, sender=sender)
    if out.get("discarded"):
        return jsonify({"ok": True, "status": "discarded", "summary": "WFA: a security code, not kept"})
    sms_reader_worker.wake(g.workspace["id"])
    msg = out["message"]
    p, r = msg["parsed"], msg["result"]
    what = p.get("merchant") or p.get("counterparty") or SMS_KIND_LABELS[msg["kind"]]
    money = f" {p.get('currency') or 'EGP'} {p['amount']:,.2f}" if p.get("amount") is not None else ""
    if out["duplicate"]:
        summary = "Already in WFA"
    elif msg["status"] == "applied":
        extra = ""
        if r.get("holder"):
            extra = f", {'owed by' if r['holder']['charge'] else 'taken off'} {r['holder']['name']}"
        elif r.get("person"):
            extra = f", paid back by {r['person']['name']}"
        summary = f"WFA: {what}{money} recorded{extra}"
    elif msg["status"] == "ignored":
        summary = "WFA: not a transaction, ignored"
    elif msg["kind"] == "unknown" and sms_reader_worker.status()["state"] in ("ready", "reading", "checking"):
        summary = "WFA: new message, reading it now"
    else:
        odd = msg.get("note") == sms_guard.HELD
        summary = f"WFA: {what}{money} " + ("looks unusual. Check it in the app" if odd else "waits for you: what was it for?"
                                            if msg["kind"] in SMS_INSTAPAY else "waits for you")
    return jsonify({"ok": True, "status": "duplicate" if out["duplicate"] else msg["status"],
                    "summary": summary})


# ═══════════════════════════════════════════════════════════════════════════════
#  JSON API – BUDGET
# ═══════════════════════════════════════════════════════════════════════════════

@app.route("/api/budget")
@one_view
def api_budget():
    items = rows_to_list(db.get_all_budget_items())
    period = db.get_budget_period()
    donation_target = _float_setting("monthly_donation_target")
    donation_amount = max(
        donation_target - db.get_current_period_donations_total(), 0.0
    )
    installments = [
        item for item in installments_to_list(db.get_all_installments())
        if item["last_paid_month"] == period
        or (
            item["status"] == "active"
            and (item["end_date"] >= today() or not item["is_cc_installment"])
            and item["remaining_months"] > 0
        )
    ]
    total_all, total_checked = db.get_budget_totals()
    total_unchecked = round(total_all - total_checked, 2)
    # Each card's expected statement, as DISC counts it (the only place card
    # installment months are counted).
    cards = [
        {
            "id": c["id"],
            "name": c["name"],
            "next_cutoff": c["next_cutoff"],
            "statement_period": c["statement_period"],
            "billed": c["statement_due"]["installments"],
            "upcoming": c["statement_installments"],
            "purchases": c["statement_due"]["spending"],
            "credit": c["credit"],
            "estimate": c["statement_estimate"],
            "owed": c["statement_owed"],
            "held": c["held_installments_total"],   # upcoming months waiting for payday
            "held_until": c["held_until"],
        }
        for c in card_summaries()
        if c["statement_owed"] or c["statement_estimate"] or c["credit"]
    ]
    disc = db.get_discretionary_balance()
    return jsonify({
        "items": items,
        "installments": installments,
        "installment_period": period,
        "cards": cards,
        "disc": {
            "banks": disc["bank_total"],
            "cash": disc["cash_balance"],
            "owed_to_me": disc["total_receivables"],
            "i_owe": disc["total_payables"],
            "card_statements": disc["card_statements"],
            "budget_unpaid": disc["unpaid_budget"],
            "installments": disc["monthly_installments"],
            "loans": disc["monthly_loans"],
            "donation": disc["donation_remaining"],
            "to_pay": round(disc["card_statements"] + disc["amount_left_necessities"], 2),
            "discretionary": disc["discretionary"],
        },
        "coming": _coming_in(disc["discretionary"]),
        "donation": {
            "amount": round(donation_amount, 2),
            "target": round(donation_target, 2),
            "paid": donation_target > 0 and donation_amount == 0,
        },
        "total_all": total_all,
        "total_checked": total_checked,
        "total_unchecked": total_unchecked,
    })


@app.route("/api/budget/donation/pay", methods=["POST"])
@atomic
def api_budget_donation_pay():
    """Record the remaining donation target from the budget checklist."""
    donation_target = _float_setting("monthly_donation_target")
    amount = round(
        max(donation_target - db.get_current_period_donations_total(), 0.0), 2
    )
    if amount <= 0:
        return jsonify({"ok": True, "recorded": False, "amount": 0.0})

    description = "Monthly donation target payment"
    old_disc = db.get_discretionary_balance()["discretionary"]
    db.add_donation(amount=amount, description=description, donation_date=today())
    new_disc = db.get_discretionary_balance()["discretionary"]
    db.log_disc_event("Donation", old_disc, new_disc, description)
    db.log_event("Donation", "added", description=description, amount=amount)
    return jsonify({"ok": True, "recorded": True, "amount": amount})


@app.route("/api/categories")
def api_categories():
    """Every category this database can use, each with its kind, icon and presets."""
    return jsonify([
        {**c, "presets": [{"name": name, "subscription": c["name"] == categories.SUBSCRIPTIONS
                           or name in categories.AUTO_PAID_PRESETS} for name in c["presets"]]}
        for c in categories.all_for(db)
    ])


@app.route("/api/categories", methods=["POST"])
def api_categories_add():
    data = body()
    name = text_in(data.get("name"), "name for the category", 40, required=True)
    need = data.get("need")
    if need not in categories.NEEDS:
        raise InputError("Choose need, want or savings")
    if categories.is_reserved(name):
        raise InputError(f"“{name}” is worked out by the app. Pick another name")
    known = next((c for c in categories.all_for(db)
                  if c["known"] and c["name"].lower() == name.lower()), None)
    if known:
        raise InputError(f"You already have “{known['name']}”")
    category_id = db.add_own_category(name, need)
    db.log_event("Budget", "category_added", entity_name=name, description=need)
    return jsonify({"ok": True, "id": category_id, "name": name})


@app.route("/api/categories/<int:category_id>", methods=["DELETE"])
def api_categories_delete(category_id):
    own = next((c for c in db.get_own_categories() if c["id"] == category_id), None)
    if not own:
        return not_found("This category")
    if any(name.lower() == own["name"].lower() for name in db.get_categories_in_use()):
        raise InputError(f"Items still use “{own['name']}”. Move them to another category first")
    db.delete_own_category(category_id)
    db.log_event("Budget", "category_deleted", entity_name=own["name"])
    return jsonify({"ok": True})


def _category_in(value, current: str | None = None) -> str:
    """A category name for an item. *current* is the item's own, always accepted.
    Spelling follows the known one, so "groceries" doesn't start a second group."""
    name = text_in(value, "category", TEXT_NAME, required=True)
    if name == current:
        return name
    if categories.is_reserved(name):
        raise InputError(f"“{name}” is worked out by the app. Pick another category")
    return next((c["name"] for c in categories.all_for(db) if c["name"].lower() == name.lower()), name)


def _log_budget_tick(item, action: str) -> None:
    db.log_budget_event(item_id=item["id"], description=item["description"] or "",
                        category=item["category"] or "", amount=item["amount"], action=action)


def _foreign_price(data: dict, item=None) -> dict | None:
    """An item priced in another currency: {currency, foreign_amount, fx_rate, fx_own, amount}.
    Its amount is only an estimate, at the rate the person typed or else today's published
    one, until it is paid. None: priced in the main currency."""
    code = str(data.get("currency") or "").upper()
    if not code or code == str(CUR):
        return None
    if not feature_currency.valid_code(code):
        raise InputError("Choose a currency from the list")
    foreign = amount_in(data.get("foreign_amount"), f"amount in {code}")
    rate = _from_feature(feature_currency.parse_rate, data.get("fx_rate"))
    own = rate > 0
    if not own:
        published = feature_currency.published(code, str(CUR), selling=True)
        if not published:
            raise InputError(f"There is no exchange rate for {code} yet. Type what one {code} is in {CUR}.")
        rate = published["rate"]
    amount = round(foreign * rate, 2)
    if not 0 < amount <= MAX_AMOUNT:
        raise InputError("Enter a valid amount")
    return {"currency": code, "foreign_amount": foreign, "fx_rate": rate, "fx_own": own, "amount": amount}


def _price_note(price: dict | None) -> str:
    return f" ({price['currency']} {price['foreign_amount']:,.2f} at {price['fx_rate']:g})" if price else ""


def _icon_in(data: dict) -> str | None:
    """The icon chosen for a bill, or None when the request says nothing about it."""
    if "icon" not in data:
        return None
    icon = feature_looks.icon_in(data["icon"])
    if icon is None:
        raise InputError("This icon isn't in the list")
    return icon


@app.route("/api/budget", methods=["POST"])
@atomic
def api_budget_add():
    data = body()
    category = _category_in(data.get("category"))
    description = text_in(data.get("description"), "description")
    billing_day = whole_in(data.get("billing_day") or 0, "billing day", 0, 31)
    price = _foreign_price(data)
    amount = price["amount"] if price else amount_in(data.get("amount"))
    icon = _icon_in(data)
    old_disc = disc_now()
    item_id = db.add_budget_item(category=category, description=description, amount=amount,
                                 billing_day=billing_day,
                                 is_subscription=data.get("is_subscription") is True,
                                 **{k: v for k, v in (price or {}).items() if k != "amount"})
    if icon:
        db._execute("UPDATE budget_items SET icon = ? WHERE id = ?", (icon, item_id))
    db.log_disc_event("Budget Add", old_disc, disc_now(),
                      f"[{category}] {description} {CUR} {amount:,.2f}" + _price_note(price))
    db.log_event("Budget", "item_added", entity_name=category,
                 description=description, amount=amount)
    # A bill added after its day was often paid before the app was: the page asks.
    past_due = bool(billing_day) and f"{db.get_budget_period()}-{billing_day:02d}" < today()
    return jsonify({"ok": True, "id": item_id, "past_due": past_due})


@app.route("/api/budget/<int:row_id>/check", methods=["POST"])
@atomic
def api_budget_check(row_id):
    """Tick an item paid, or untick it. A part payment made earlier stays, unless it
    covered the whole item: then unticking means nothing was paid."""
    item = db.get_budget_item(row_id)
    if not item:
        return not_found()
    to = (request.get_json(silent=True) or {}).get("to")
    if isinstance(to, bool) and to == bool(item["is_checked"]):
        return jsonify({"ok": True, "is_checked": to})   # already so: nothing to do
    old_disc = disc_now()
    checked = not item["is_checked"]
    full = float(item["paid_amount"] or 0) >= float(item["amount"])
    db.update_budget_item(row_id, is_checked=checked,
                          paid_amount=0.0 if full and not checked else None)
    _log_budget_tick(item, "checked" if checked else "unchecked")
    name = item["description"] or item["category"]
    db.log_disc_event("Budget", old_disc, disc_now(),
                      f"{name}: marked {'paid' if checked else 'unpaid'}, {CUR} {item['amount']:,.2f}")
    return jsonify({"ok": True, "is_checked": checked})


@app.route("/api/budget/<int:row_id>", methods=["DELETE"])
@atomic
def api_budget_delete(row_id):
    item = db.get_budget_item(row_id)
    if not item:
        return not_found()
    old_disc = disc_now()
    db.delete_budget_item(row_id)
    note = f"[{item['category']}] {item['description'] or ''} {CUR} {item['amount']:,.2f}"
    db.log_disc_event("Budget Delete", old_disc, disc_now(), note)
    db.log_event("Budget", "item_deleted", entity_name=item["category"] or "",
                 description=item["description"] or "", amount=item["amount"])
    return jsonify({"ok": True})


@app.route("/api/budget/<int:row_id>", methods=["PUT"])
@atomic
def api_budget_update(row_id):
    """Change the fields that were sent; the rest stay as they are."""
    data = body()
    item = db.get_budget_item(row_id)
    if not item:
        return not_found()
    fields = {}
    price = _foreign_price(data)
    if data.get("amount") is not None and not price:
        fields["amount"] = amount_in(data["amount"])
    if data.get("category") is not None:
        fields["category"] = _category_in(data["category"], item["category"])
    if data.get("description") is not None:
        fields["description"] = text_in(data["description"], "description")
    if data.get("billing_day") is not None:
        fields["billing_day"] = whole_in(data["billing_day"], "billing day", 0, 31)
    if data.get("paid_amount") is not None:
        fields["paid_amount"] = amount_in(data["paid_amount"], "paid amount", zero=True)
    if isinstance(data.get("is_subscription"), bool):
        fields["is_subscription"] = data["is_subscription"]
    icon = _icon_in(data)
    old_disc = disc_now()
    db.update_budget_item(row_id, **fields)
    if icon is not None:
        db._execute("UPDATE budget_items SET icon = ? WHERE id = ?", (icon, row_id))
    if price:
        db.set_budget_item_currency(row_id, **price)
    elif item["currency"] and ("currency" in data or "amount" in fields):    # now priced in the main currency
        db.set_budget_item_currency(row_id, "", 0.0, 0.0, False, fields.get("amount", float(item["amount"])))
    _tick_if_fully_paid(row_id)
    db.log_disc_event("Budget Update", old_disc, disc_now(),
                      f"{fields.get('description', item['description']) or item['category']} changed" + _price_note(price))
    return jsonify({"ok": True})


@app.route("/api/budget/<int:row_id>/pay", methods=["POST"])
@atomic
def api_budget_pay(row_id):
    """Record a part payment. A bill can come higher than planned, so paying more
    than what's left is accepted; it never counts toward another item."""
    added = amount_in(body().get("amount"))
    item = db.get_budget_item(row_id)
    if not item:
        return not_found()
    old_disc = disc_now()
    db.update_budget_item(row_id, paid_amount=round(float(item["paid_amount"] or 0) + added, 2))
    done = _tick_if_fully_paid(row_id)
    db.log_disc_event("Budget Partial Pay", old_disc, disc_now(),
                      f"{item['description'] or item['category']}: paid {CUR} {added:,.2f}")
    db.log_event("Budget", "part_paid", entity_name=item["category"] or "",
                 description=item["description"] or "", amount=added)
    return jsonify({"ok": True, "completed": done})


def _tick_if_fully_paid(row_id: int) -> bool:
    item = db.get_budget_item(row_id)
    if item["is_checked"] or float(item["paid_amount"] or 0) < float(item["amount"]) - 0.005:
        return False
    db.set_budget_item_checked(row_id, True)
    _log_budget_tick(item, "checked")
    return True


# A pay day on or after this day of the month pays for next month's budget cycle
# (paid on 25 November → the December cycle).
PAYCHECK_NEXT_MONTH_DAY = 15
# The day-of-month auto-reset is skipped this many days after a paycheck reset.
PAYCHECK_AUTO_RESET_GRACE_DAYS = 20
# A paycheck up to this many days before the pay day is that pay day's, whatever came before it.
PAYCHECK_EARLY_DAYS = 7


def _scheduled_pay_date(period: str) -> date:
    """The pay day (from the pay_day setting) that pays for budget cycle *period*."""
    pay_day = db.get_pay_day()
    if pay_day >= PAYCHECK_NEXT_MONTH_DAY:
        period = prev_period(period)
    y, m = (int(part) for part in period.split("-"))
    return date(y, m, min(pay_day, calendar.monthrange(y, m)[1]))


def _paycheck_cycle_period(on: date | None = None) -> str:
    """Return the budget cycle (YYYY-MM) a paycheck received on *on* (today) pays for.

    It is the cycle of the scheduled pay day nearest to that date, so paychecks
    that come early, late or in blocks around the pay day all land in the same
    cycle. It never runs behind the current cycle, and money that comes soon after the
    paycheck that opened a month, long before the next pay day, belongs to that month.
    """
    day = on or date.today()
    period = day.strftime("%Y-%m")
    # Earliest first: on a tie it is a late block of the earlier pay day, which
    # only adds donation and Life instead of starting a new budget month.
    candidates = [prev_period(period), period, next_period(period), next_period(next_period(period))]
    nearest = min(candidates, key=lambda p: abs((_scheduled_pay_date(p) - day).days))
    current, last = db.get_budget_period(), feature_paydays.last_opening(db)
    if (nearest > current and last and 0 <= (day - last).days < feature_paydays.SAME_CYCLE_DAYS
            and (_scheduled_pay_date(nearest) - day).days > PAYCHECK_EARLY_DAYS):
        return current
    return max(nearest, current)


def _pay_source(value, account: dict) -> dict | None:
    """Which of the person's paychecks this is: the one they chose, else the likeliest.
    None for someone who is paid once a month."""
    if feature_paydays.times(db) != "many":
        return None
    if value in (None, ""):
        return feature_paydays.guess(db, account["id"], date.today())
    source = feature_paydays.find(db, whole_in(value, "paycheck", 1, 10**9))
    if source is None:
        raise InputError("That paycheck isn't in your list any more. Choose another")
    return source


def _cycle_paychecks(side: bool = False) -> dict:
    """The budget cycle a paycheck received today pays for, and the paychecks
    already applied to it. The first paycheck of a cycle opens it; a *side* one
    (one of several, not the main one) never does."""
    period = db.get_budget_period() if side else _paycheck_cycle_period()
    runs = db.get_cycle_paycheck_runs(period)
    return {
        "period": period,
        "first": not side and not feature_paydays.opened(db, period),
        "count": len(runs),
        "total": round(sum(float(r["paycheck_amount"]) for r in runs), 2),
    }


def _reset_budget_items() -> int:
    """Uncheck every budget item and clear partial payments. Returns the count reset."""
    reset_count = 0
    ledger.new_budget_cycle(db)   # first, so unticking below isn't taken for an undo
    for item in db.get_all_budget_items():
        paid_amount = float(item["paid_amount"]) if "paid_amount" in item.keys() else 0.0
        if item["is_checked"] or paid_amount > 0:
            db.update_budget_item(item["id"], is_checked=False, paid_amount=0.0)
            if item["is_checked"]:
                db.log_budget_event(
                    item_id=item["id"],
                    description=item["description"] or "",
                    category=item["category"] or "",
                    amount=item["amount"],
                    action="unchecked",
                )
            reset_count += 1
    db.set_setting("budget_last_reset_date", date.today().isoformat())
    return reset_count


@app.route("/api/budget/reset", methods=["POST"])
@atomic
def api_budget_reset():
    """Reset (uncheck) all budget items."""
    old_disc = disc_now()
    reset_count = _reset_budget_items()
    db.log_disc_event("Budget", old_disc, disc_now(), f"{reset_count} item(s) marked unpaid again")
    db.log_event("Budget", "reset", description=f"{reset_count} items unchecked")
    return jsonify({"ok": True})


def _start_budget_cycle(run: dict | None = None, day: date | None = None) -> dict:
    """Start a new budget cycle after a paycheck: uncheck everything and open
    the cycle month's installments, even before the calendar month begins.
    *run*: the paycheck that opens it. *day*: it starts by itself, on the day the person chose."""
    period = _paycheck_cycle_period(day)
    reset_count = _reset_budget_items()
    db.set_setting("budget_cycle_period", period)
    db.set_setting("budget_last_paycheck_date", "" if day else date.today().isoformat())
    if run:
        feature_paydays.note_start(db, period, date.fromisoformat(run["created_at"][:10]), "run", run["id"])
    elif day:
        feature_paydays.note_start(db, period, day, "day")
    db.log_event("Budget", "paycheck_cycle",
                 description=f"Cycle {period}: {reset_count} items unchecked")
    return {"period": period, "reset_count": reset_count}


def _start_month_on_its_day() -> None:
    """For someone with several paychecks and no main one: the month starts on the day they
    chose, at the first visit from then on. Each paycheck then adds its shares to it."""
    if not feature_paydays.start_due(db, date.today()):
        return
    with _money_change():
        due = feature_paydays.start_due(db, date.today())
        if not due:
            return
        old_disc = disc_now()
        cycle = _start_budget_cycle(day=due)
        percent = _life_settings()["paycheck_donation_percent"]
        if percent > 0:   # the month's paychecks bring their shares one by one
            _start_donation_month("percent", 0.0, percent=percent)
        else:             # a target the person set by hand goes on
            _start_donation_month("fixed", round(_float_setting("donation_base_target"), 2))
        db.log_disc_event("Budget", old_disc, disc_now(),
                          f"New budget month {cycle['period']}: {cycle['reset_count']} item(s) unpaid again")


@app.route("/api/budget/start-cycle", methods=["POST"])
@atomic
def api_budget_start_cycle():
    old_disc = disc_now()
    cycle = _start_budget_cycle()
    db.log_disc_event("Budget", old_disc, disc_now(), f"New budget month {cycle['period']}")
    return jsonify({"ok": True, **cycle, "donation": _donation_month_defaults()})


# ═══════════════════════════════════════════════════════════════════════════════
#  JSON API – NEXT MONTH PLAN
# ═══════════════════════════════════════════════════════════════════════════════

def _next_month_period() -> str:
    """The budget cycle the next paycheck pays for: this cycle while its paycheck
    is still to come (before its pay day, none applied yet), otherwise the next."""
    period = db.get_budget_period()
    if date.today() < _scheduled_pay_date(period) and not feature_paydays.opened(db, period):
        return period
    return next_period(period)


def _next_month_installments() -> list[dict]:
    """Installment months the next paycheck pays, worked out live from the plans.

    DISC already counts this cycle's month of a direct plan, and a card plan's month
    on the card's next statement unless that bill waits for payday. A card bill
    that waits is listed here; otherwise a plan appears only if it has a month left
    after the one DISC counts.
    """
    period = db.get_budget_period()
    plan_period = _next_month_period()
    on_next_statement = set()   # card plans whose next-statement month DISC counts
    for card in card_summaries():
        if not card["installments_held"]:
            on_next_statement.update(m["id"] for m in card["statement_installments"])
    result = []
    for inst in installments_to_list(db.get_all_installments()):
        if inst["status"] != "active" or (inst["is_cc_installment"] and inst["end_date"] < today()):
            continue
        if inst["is_cc_installment"]:
            counted = 1 if inst["id"] in on_next_statement else 0
        elif plan_period == period:
            continue   # the coming paycheck pays this cycle, whose month DISC counts
        else:
            counted = 0 if inst["last_paid_month"] >= period else 1
        months_after = inst["remaining_months"] - counted
        if months_after > 0:
            amount = round(float(inst["monthly_amount"]), 2)
            if inst["is_cc_installment"]:   # the bank's last month takes the rounding
                done = inst["months"] - inst["remaining_months"]
                amount = cc_month_amount(inst, done + counted + 1)
            result.append({
                "id": inst["id"],
                "product": inst["product"],
                "amount": amount,
                "on_card": bool(inst["is_cc_installment"]),
                "card_name": inst["card_name"],
            })
    return result


def _coming_in(disc: float) -> dict:
    """Interest that certificates pay up to the end of the next cycle, with its day. What comes before the next
    paycheck (*this_cycle*) joins this month's money: *free_then* is Free to spend once it is there."""
    period = _next_month_period()
    pay_day = _scheduled_pay_date(period)
    until = _scheduled_pay_date(next_period(period)) - timedelta(days=1)
    out = feature_certificates.coming(db, until)
    for row in out["rows"]:
        row["this_cycle"] = row["day"] < pay_day.isoformat()
    counted = [r for r in out["rows"] if r["counts"]]
    soon = round(sum(r["net"] for r in counted if r["this_cycle"]), 2)
    return {**out, "until": until.isoformat(), "total": round(sum(r["net"] for r in counted), 2), "this_cycle": soon,
            "free_then": round(disc + soon, 2) + 0.0}


@app.route("/api/next-month")
@one_view
def api_next_month():
    plan = _next_month_plan()
    return jsonify({**plan, "forecast": feature_debt_plan.forecast(db, plan)})


def _next_month_plan() -> dict:
    """Next month's plan: items, installments, and the paycheck it needs."""
    installments = _next_month_installments()
    products = {i["product"] for i in installments}
    items = rows_to_list(db.get_all_next_month_items())
    for item in items:
        # Rows copied before installments were automatic would count twice.
        item["replaced_by_auto"] = item["category"] == "Installments" and item["description"] in products
        # Donation is a share of the paycheck now, not a planned expense.
        item["replaced_by_split"] = item["category"].strip().lower() == "donations"
    # DISC already nets out everything still owed this month, so what is left
    # (positive or negative) is what carries over into next month.
    disc = round(disc_now(), 2) + 0.0
    stored = db.get_setting("next_month_expected_income", "")
    try:
        expected = float(stored) if stored else _float_setting("last_paycheck_amount")
    except ValueError:
        expected = 0.0
    items_total = round(sum(float(i["amount"]) for i in items
                            if i["is_included"] and not i["replaced_by_auto"]
                            and not i["replaced_by_split"]), 2)
    installments_total = round(sum(i["amount"] for i in installments), 2)
    # DISC counts this cycle's loan payments; the next paycheck pays the month after.
    loans = [] if _next_month_period() == db.get_budget_period() else feature_loans.month_items_after(db)
    loans_total = round(sum(i["amount"] for i in loans), 2)
    coming = _coming_in(disc)      # interest is no paycheck: no Life share, and only the donation the person agreed to
    # DISC takes off everything owed to people. Paid in installments, next month is asked only for its
    # part of it, with that month's fees and interest.
    debts = feature_debt_plan.debts(db, _next_month_period())
    debt_totals, mode = feature_debt_plan.totals(debts), feature_debt_plan.mode(db)
    parts = mode == "parts"
    # The same with the cards: DISC takes off each one's whole statement, whatever of it waits is given back.
    cards = feature_card_plan.rows(db, _next_month_period())
    card_totals = feature_card_plan.totals(cards)
    at_once = round(items_total + installments_total + loans_total - disc - coming["total"]
                    - card_totals["later"] + card_totals["cost"], 2) + 0.0   # never −0
    in_parts = round(at_once - debt_totals["later"] + debt_totals["cost"], 2) + 0.0
    expenses_needed = in_parts if parts else at_once
    # The paycheck is split before it pays expenses: donation off the top, then
    # the Life share of the rest. Gross the expenses up so the remainder covers them.
    settings = _life_settings()
    life_percent = _life_percent(settings)
    factor = ((1 - settings["paycheck_donation_percent"] / 100)
              * (1 - life_percent / 100))
    if expenses_needed > 0 and factor > 0:
        needed = round(expenses_needed / factor, 2)
        split = _paycheck_split(needed)
    else:
        needed = max(expenses_needed, 0.0)
        split = None

    def option(expenses: float, pay: float) -> dict:
        return {"pay": pay, "needed": max(round(expenses / factor, 2) if expenses > 0 and factor > 0 else expenses, 0.0),
                "new_disc": round(expected_expenses - expenses, 2) + 0.0}

    expected_expenses = _paycheck_split(expected)["expenses"] if expected > 0 else 0.0
    return {
        "items": items,
        "installments": installments,
        "installments_total": installments_total,
        "loans": loans,
        "loans_total": loans_total,
        "coming": coming,
        "debts": {"mode": mode, "rows": debts, "owed": debt_totals["owed"],
                  "pay": debt_totals["pay"] if parts else debt_totals["owed"],
                  "later": debt_totals["later"] if parts else 0.0, "cost": debt_totals["cost"] if parts else 0.0,
                  "all": option(at_once, debt_totals["owed"]), "parts": option(in_parts, debt_totals["pay"])},
        "cards": {"rows": cards, **card_totals},
        "period": _next_month_period(),
        "disc": disc,
        "items_total": items_total,
        "needed": needed,
        "expenses_needed": expenses_needed,
        "split": split,
        "donation_percent": settings["paycheck_donation_percent"],
        "life_percent": life_percent,
        "life_plan": _life_plan_on(),
        "expected": round(expected, 2),
        "expected_source": "set" if stored else "last_paycheck",
        "new_disc": round(expected_expenses - expenses_needed, 2) + 0.0,
    }


@app.route("/api/next-month/copy-budget", methods=["POST"])
def api_next_month_copy_budget():
    """Replace the plan with this month's budget checklist at full amounts.

    Installments and the donation are not copied: the Next Month page works
    them out live (installments from the plans, donation from the paycheck split).
    """
    items = [
        (b["category"], b["description"] or "", float(b["amount"]))
        for b in db.get_all_budget_items()
    ]
    db.replace_next_month_items(items)
    db.log_event("Next Month", "copied_budget", description=f"{len(items)} items")
    return jsonify({"ok": True, "count": len(items)})


def _next_month_fields(current: str | None = None) -> tuple[str, str, float]:
    data = body()
    if data.get("category") == "Installments":
        current = "Installments"   # plans from before installments were automatic
    return (_category_in(data.get("category"), current),
            text_in(data.get("description"), "description"),
            amount_in(data.get("amount"), zero=True))


def _next_month_item(row_id: int):
    return next((i for i in db.get_all_next_month_items() if i["id"] == row_id), None)


@app.route("/api/next-month", methods=["POST"])
def api_next_month_add():
    category, description, amount = _next_month_fields()
    db.add_next_month_item(category=category, description=description, amount=amount)
    return jsonify({"ok": True})


@app.route("/api/next-month/<int:row_id>", methods=["PUT"])
def api_next_month_update(row_id):
    item = _next_month_item(row_id)
    if not item:
        return not_found()
    db.update_next_month_item(row_id, *_next_month_fields(item["category"]))
    return jsonify({"ok": True})


@app.route("/api/next-month/<int:row_id>/toggle", methods=["POST"])
def api_next_month_toggle(row_id):
    item = _next_month_item(row_id)
    if not item:
        return not_found()
    to = (request.get_json(silent=True) or {}).get("to")
    if not isinstance(to, bool) or to != bool(item["is_included"]):
        db.toggle_next_month_item(row_id)
    return jsonify({"ok": True})


@app.route("/api/next-month/<int:row_id>", methods=["DELETE"])
def api_next_month_delete(row_id):
    if not _next_month_item(row_id):
        return not_found()
    db.delete_next_month_item(row_id)
    return jsonify({"ok": True})


@app.route("/api/next-month/expected", methods=["POST"])
def api_next_month_expected():
    db.set_setting("next_month_expected_income", str(amount_in(body().get("amount"), zero=True)))
    return jsonify({"ok": True})


@app.route("/api/budget/settings")
def api_budget_settings():
    """Get budget settings including auto-reset day."""
    auto_reset_day_str = db.get_setting("budget_auto_reset_day", "0")
    try:
        auto_reset_day = int(auto_reset_day_str)
    except ValueError:
        auto_reset_day = 0
    
    last_reset = db.get_setting("budget_last_reset_date", "")
    return jsonify({
        "auto_reset_day": auto_reset_day,
        "last_reset_date": last_reset
    })


@app.route("/api/budget/auto-reset-day", methods=["POST"])
def api_budget_set_auto_reset():
    """Set the auto-reset day."""
    day = whole_in(body().get("day"), "day", 0, 31)
    db.set_setting("budget_auto_reset_day", str(day))
    db.set_setting("budget_auto_reset_since", today())
    return jsonify({"ok": True})


@app.route("/api/budget/check-auto-reset", methods=["POST"])
@atomic
def api_budget_check_auto_reset():
    """Check if auto-reset should happen and perform it if needed."""
    if feature_paydays.by_day(db):
        return jsonify({"reset_performed": False, "reason": "The month starts on the day chosen for the paychecks"})
    auto_reset_day_str = db.get_setting("budget_auto_reset_day", "0")
    try:
        auto_reset_day = int(auto_reset_day_str)
    except ValueError:
        auto_reset_day = 0
    
    if auto_reset_day == 0:
        return jsonify({"reset_performed": False, "reason": "Auto-reset disabled"})
    
    # Due on the chosen day, or on the month's last day when the month is shorter. If
    # nobody opened the budget that day, the first visit later that month does it.
    now = date.today()
    due = now.replace(day=min(auto_reset_day, calendar.monthrange(now.year, now.month)[1]))
    since = db.get_setting("budget_auto_reset_since", "")
    if not since:   # chosen before catching up existed: start from now, nothing retroactive
        since = today()
        db.set_setting("budget_auto_reset_since", since)
    if not since <= due.isoformat() <= today():
        return jsonify({"reset_performed": False, "reason": "Not reset day"})
    if db.get_setting("budget_last_reset_date", "") >= due.isoformat():
        return jsonify({"reset_performed": False, "reason": "Already reset"})

    # A recent paycheck already started this cycle; resetting again would wipe
    # items paid since then.
    last_paycheck_str = db.get_setting("budget_last_paycheck_date", "")
    if last_paycheck_str:
        try:
            days_since = (due - date.fromisoformat(last_paycheck_str)).days
        except ValueError:
            days_since = None
        if days_since is not None and days_since < PAYCHECK_AUTO_RESET_GRACE_DAYS:
            return jsonify({"reset_performed": False, "reason": "Paycheck reset recently"})

    old_disc = disc_now()
    reset_count = _reset_budget_items()
    db.log_disc_event("Budget", old_disc, disc_now(),
                      f"Automatic new month: {reset_count} item(s) unpaid again")
    db.log_event("Budget", "auto_reset", description=f"{reset_count} items unchecked")
    return jsonify({"reset_performed": True, "message": "Auto-reset executed"})


# ═══════════════════════════════════════════════════════════════════════════════
#  JSON API – DEBTS / PERSONS
# ═══════════════════════════════════════════════════════════════════════════════

@app.route("/api/persons")
def api_persons():
    include_archived = request.args.get("include_archived") == "1"
    balances = rows_to_list(db.get_all_person_balances(include_archived))
    return jsonify(shared_debts.add_to_people(auth, db, g.workspace["id"], balances))


def _new_uid(name: str) -> str:
    """A free 3-letter code for a new person. The database needs one; the user never
    has to think of it. Tries the initials and the name's letters first."""
    latin = re.sub(r"[^A-Z ]", "", name.translate(_AR_LATIN).upper())
    words = latin.split()
    letters = "".join(words)
    taken = {p["uid"] for p in db.get_all_persons()}
    tries = [letters[:3], "".join(w[0] for w in words)[:3]]
    if len(words) > 1:
        tries.append(words[0][:2] + words[-1][0])
    tries += [letters[:2] + c for c in letters[2:]]
    stem = (letters + "X")[:1]
    alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    tries += [stem + a + b for a in alphabet for b in alphabet]
    tries += [a + b + c for a in alphabet for b in alphabet for c in alphabet]
    return next(uid for uid in tries if len(uid) == 3 and uid not in taken)


def _person_named(name: str) -> dict | None:
    """The person already saved under *name*, ignoring case and extra spaces."""
    key = " ".join(name.split()).casefold()
    matches = [dict(p) for p in db.get_all_persons()
               if " ".join(p["full_name"].split()).casefold() == key]
    return min(matches, key=lambda p: p["is_archived"]) if matches else None


def _add_person(full_name: str, uid: str = "", phone: str = "") -> str:
    uid = uid or _new_uid(full_name)
    db.add_person(uid, full_name)
    if phone:
        db._execute("UPDATE persons SET phone = ? WHERE uid = ?", (phone, uid))
    db.log_event("Person", "added", entity_name=full_name, description=f"UID: {uid}")
    return uid


@app.route("/api/persons", methods=["POST"])
def api_persons_add():
    """Add a person by name, and their phone number if it is known. The 3-letter uid is worked out
    here unless one is sent."""
    data = body()
    full_name = text_in(data.get("full_name"), "name", TEXT_NAME, required=True)
    phone = _from_feature(shared_debts.number_in, data.get("phone"))
    uid = text_in(data.get("uid"), "code", 3).upper()
    if uid:
        if not re.fullmatch(r"[A-Z0-9]{3}", uid):
            raise InputError("The code must be 3 letters")
        if db.get_person(uid):
            raise InputError(f"{uid} is already used by {db.get_person(uid)['full_name']}")
    else:
        known = _person_named(full_name)
        if known:
            raise InputError(f"{known['full_name']} is already in your list")
    uid = _add_person(full_name, uid, phone)
    return jsonify({"ok": True, "uid": uid, "full_name": full_name, "match": shared_debts.match_of(auth, db, uid)})


@app.route("/api/persons/<uid>")
def api_person_get(uid):
    person = row_to_dict(db.get_person(uid.upper()))
    if not person:
        return jsonify({"ok": False, "error": "not found"}), 404
    balance = db.get_person_balance(uid.upper())
    person["balance"] = balance
    return jsonify({"ok": True, "person": person})


@app.route("/api/persons/<uid>/transactions")
def api_person_transactions(uid):
    person = row_to_dict(db.get_person(uid.upper()))
    if not person:
        return jsonify({"ok": False, "error": "not found"}), 404
    txns = rows_to_list(db.get_debt_transactions_for(uid))
    person["shared"] = shared_debts.of_person(auth, db, g.workspace["id"], person["uid"], txns)
    return jsonify({"person": person, "transactions": txns})


@app.route("/api/persons/<uid>/archive", methods=["POST"])
def api_person_archive(uid):
    person = row_to_dict(db.get_person(uid.upper()))
    if not person:
        return jsonify({"ok": False, "error": "not found"}), 404
    archived = body().get("archived", True)
    if not isinstance(archived, bool):
        return jsonify({"ok": False, "error": "Archived must be true or false"}), 400
    db.set_person_archived(uid, archived)
    db.log_event(
        "Person", "archived" if archived else "restored",
        entity_name=person["full_name"], description=f"UID: {uid.upper()}",
    )
    return jsonify({"ok": True, "archived": archived})


@app.route("/api/persons/<uid>", methods=["DELETE"])
@atomic
def api_person_delete(uid):
    person = row_to_dict(db.get_person(uid.upper()))
    if not person:
        return jsonify({"ok": False, "error": "not found"}), 404
    old_disc = db.get_discretionary_balance()["discretionary"]
    transactions = db.get_debt_transactions_for(uid)
    for transaction in transactions:
        db.delete_debt_transaction(transaction["id"])
    db.delete_person(uid)
    shared_debts.after_person_gone(auth, g.workspace["id"], person["uid"])
    db.remove_card_holders_for(uid)   # their cards' charges are the user's own again
    new_disc = db.get_discretionary_balance()["discretionary"]
    note = f"Deleted person {person['full_name']} ({uid.upper()}) and {len(transactions)} transaction(s)"
    db.log_disc_event("Person Delete", old_disc, new_disc, note)
    db.log_event("Person", "deleted", entity_name=person["full_name"],
                 description=note)
    return jsonify({"ok": True})


def _record_person_payment(uid: str, amount: float, action: str):
    person = row_to_dict(db.get_person(uid.upper()))
    if not person:
        return jsonify({"ok": False, "error": "not found"}), 404
    balance = db.get_person_balance(uid)
    outstanding = abs(balance)
    if amount > outstanding + 0.005:
        raise InputError(f"Only {CUR} {outstanding:,.2f} is left between you")

    txn_type = "Got" if balance > 0 else "Gave"
    description = "Debt settled" if action == "settled" else "Partial debt payment"
    old_disc = db.get_discretionary_balance()["discretionary"]
    row = db.add_debt_transaction(
        uid=uid, txn_type=txn_type, amount=amount,
        description=description,
    )
    asked = shared_debts.after_entry(auth, db, g.workspace["id"], person["uid"], row=row, kind="paid", gave=txn_type == "Gave",
                                     amount=amount, day=today(), note=description)
    new_disc = db.get_discretionary_balance()["discretionary"]
    note = f"{description}: {txn_type} {CUR} {amount:,.2f}"
    db.log_disc_event(person["full_name"], old_disc, new_disc, note)
    db.log_event("Debt", action, entity_name=person["full_name"],
                 description=note, amount=amount)
    return jsonify({"ok": True, "amount": amount, "asked": asked})


@app.route("/api/persons/<uid>/pay", methods=["POST"])
@atomic
def api_person_pay(uid):
    return _record_person_payment(uid, amount_in(body().get("amount")), "partially_paid")


@app.route("/api/persons/<uid>/settle", methods=["POST"])
@atomic
def api_person_settle(uid):
    if not db.get_person(uid.upper()):
        return jsonify({"ok": False, "error": "not found"}), 404
    balance = db.get_person_balance(uid)
    if balance == 0:
        return jsonify({"ok": False, "error": "This balance is already settled"}), 400
    return _record_person_payment(uid, abs(balance), "settled")


def _record_debt(uid: str, txn_type: str, amount: float, txn_date: str, description: str = "", due: str = "") -> int:
    """Money that went between the user and this person, with its log. Returns the new row's id."""
    person = db.get_person(uid)
    if person["is_archived"]:
        db.set_person_archived(uid, False)   # money moves again: back on the list
    old_disc = db.get_discretionary_balance()["discretionary"]
    row = db.add_debt_transaction(uid=uid, txn_type=txn_type,
                                  amount=amount, txn_date=txn_date,
                                  description=description, due_date=due)
    new_disc = db.get_discretionary_balance()["discretionary"]
    name = person["full_name"]
    note = f"{txn_type} {CUR} {amount:,.2f}" + (f" — {description}" if description else "")
    db.log_disc_event(name, old_disc, new_disc, note)
    db.log_event("Debt", txn_type.lower(), entity_name=name,
                 description=description, amount=amount)
    return row


@app.route("/api/debt-transaction", methods=["POST"])
@atomic
def api_debt_transaction():
    """Money given to or got from someone: *uid* for a saved person, or just *name*
    (saved on the way when new, with *phone* if it is known). *due*: the day to pay it back.
    When this person is connected (features/shared_debts.py) they are asked to confirm it."""
    data = body()
    txn_type = data.get("type")
    if txn_type not in ("Gave", "Got"):
        raise InputError("Choose whether you gave or got the money")
    amount = amount_in(data.get("amount"))
    txn_date = day_in(data.get("date"))
    description = text_in(data.get("description"), "note")
    due = _from_feature(shared_debts.due_in, data.get("due"), txn_date)
    phone = _from_feature(shared_debts.number_in, data.get("phone"))
    uid = text_in(data.get("uid"), "person", 3).upper()
    if not uid:
        full_name = text_in(data.get("name"), "name", TEXT_NAME, required=True)
        known = _person_named(full_name)
        uid = known["uid"] if known else _add_person(full_name, phone=phone)
    person = row_to_dict(db.get_person(uid))
    if not person:
        return not_found("This person")
    if phone and not person["phone"]:
        db._execute("UPDATE persons SET phone = ? WHERE uid = ?", (phone, uid))
    gave, before = txn_type == "Gave", db.get_person_balance(uid)
    # Less than what is open the other way is paying back, whatever button it was written with.
    kind = "paid" if (before < 0 if gave else before > 0) and amount <= abs(before) + 0.005 else "debt"
    row = _record_debt(uid, txn_type, amount, txn_date, description, "" if kind == "paid" else due)
    asked = shared_debts.after_entry(auth, db, g.workspace["id"], uid, row=row, kind=kind, gave=gave, amount=amount,
                                     day=txn_date, note=description, due="" if kind == "paid" else due)
    return jsonify({"ok": True, "uid": uid, "id": row, "balance": db.get_person_balance(uid), "asked": asked,
                    "match": shared_debts.match_of(auth, db, uid) if phone else None})


@app.route("/api/debt-transaction/<int:row_id>", methods=["DELETE"])
@atomic
def api_debt_transaction_delete(row_id):
    if not _drop_debt(row_id):
        return not_found("This entry")
    shared_debts.after_delete(auth, g.workspace["id"], row_id)
    return jsonify({"ok": True})


def _drop_debt(row_id: int) -> bool:
    """Deletes one entry, with its log. False when it isn't there."""
    # Fetch before deleting so we can log it
    rows = rows_to_list(db.get_all_debt_transactions())
    txn = next((r for r in rows if r["id"] == row_id), None)
    if not txn:
        return False
    old_disc = db.get_discretionary_balance()["discretionary"]
    db.delete_debt_transaction(row_id)
    new_disc = db.get_discretionary_balance()["discretionary"]
    name = txn.get("full_name") or txn.get("uid", "")
    note = f"Deleted {txn['txn_type']} {CUR} {txn['amount']:,.2f} — {txn.get('description','')}"
    db.log_disc_event(name, old_disc, new_disc, note)
    db.log_event("Debt", "deleted", entity_name=name,
                 description=txn.get("description", ""), amount=txn["amount"])
    return True


# ═══════════════════════════════════════════════════════════════════════════════
#  JSON API – INSTALLMENTS
# ═══════════════════════════════════════════════════════════════════════════════

@app.route("/api/installments")
def api_installments():
    rows = installments_to_list(db.get_all_installments())
    return jsonify(rows)


@app.route("/api/installments", methods=["POST"])
@atomic
def api_installments_add():
    data = body()
    product = text_in(data.get("product"), "name for the plan", TEXT_NAME, required=True)
    total_amount = amount_in(data.get("total_amount"), "total amount")
    months = whole_in(data.get("months"), "number of months", 1, 120)
    plan_type = data.get("plan_type")
    if plan_type not in ("triple_zero", "with_fees"):
        raise InputError("Choose a plan with or without fees")
    fee_amount = amount_in(data.get("fee_amount") or 0, "fee", zero=True)
    start_date = day_in(data.get("start_date"), "start date")
    payment_day = whole_in(data.get("payment_day") or 1, "payment day", 1, 28)
    paid_ahead = amount_in(data.get("amount_paid_advance") or 0, "amount paid ahead", zero=True)
    months_ahead = whole_in(data.get("months_paid_advance") or 0, "months already paid", 0, months)
    is_cc = data.get("is_cc") is True
    card_id = get_account_or_404(data.get("card_id"), "card")["id"] if is_cc else None
    old_disc = db.get_discretionary_balance()["discretionary"]
    db.add_installment(
        product=product,
        total_amount=total_amount,
        months=months,
        plan_type=plan_type,
        fee_amount=fee_amount,
        start_date=start_date,
        payment_day=payment_day,
        amount_paid_advance=paid_ahead,
        months_paid_advance=months_ahead,
        is_cc_installment=is_cc,
        card_id=card_id,
    )
    if is_cc:
        _rerun_auto_billing(log_disc=False)   # a purchase before a past statement day is already billed
    new_disc = db.get_discretionary_balance()["discretionary"]
    db.log_disc_event("Installment Add", old_disc, new_disc,
                      f"{product} {CUR} {total_amount:,.2f} / {months}mo")
    db.log_event("Installment", "added", entity_name=product,
                 description=f"{months} months, {CUR} {total_amount:,.2f}", amount=total_amount)
    return jsonify({"ok": True})


@app.route("/api/installments/<int:row_id>/note", methods=["POST"])
def api_installment_note(row_id):
    inst = db._execute(
        "SELECT product FROM installments WHERE id = ?", (row_id,), fetch="one"
    )
    if not inst:
        return jsonify({"ok": False, "error": "Not found"}), 404
    note = body().get("note")
    if not isinstance(note, str):
        return jsonify({"ok": False, "error": "Note must be text"}), 400
    if len(note) > 2000:
        return jsonify({"ok": False, "error": "Note must be 2000 characters or fewer"}), 400
    note = note.strip()
    db.update_installment_note(row_id, note)
    db.log_event(
        "Installment", "note_updated", entity_name=inst["product"],
        description=note[:500],
    )
    return jsonify({"ok": True, "note": note})


@app.route("/api/installments/<int:row_id>/settle", methods=["POST"])
@atomic
def api_installments_settle(row_id):
    inst = row_to_dict(db._execute(
        "SELECT * FROM installments WHERE id = ?", (row_id,), fetch="one"
    ))
    if not inst:
        return not_found("This plan")
    old_disc = db.get_discretionary_balance()["discretionary"]
    db.settle_installment(row_id)
    new_disc = db.get_discretionary_balance()["discretionary"]
    if inst:
        db.log_disc_event("Installment Settle", old_disc, new_disc, inst["product"])
        db.log_event("Installment", "settled", entity_name=inst["product"],
                     amount=inst["total_amount"])
    return jsonify({"ok": True})


@app.route("/api/installments/<int:row_id>/pay-month", methods=["POST"])
@atomic
def api_installments_pay_month(row_id):
    """Record this month's payment of an installment paid straight from the bank.

    Decrements remaining_months by 1. CC installments are refused: they are billed
    automatically on the statement day and paid with "Pay statement".
    """
    period = db.get_budget_period()
    inst = row_to_dict(db._execute(
        "SELECT * FROM installments WHERE id = ?", (row_id,), fetch="one"
    ))
    if not inst:
        return jsonify({"ok": False, "error": "Not found"}), 404
    if inst["is_cc_installment"]:
        return jsonify({"ok": False, "error": "Card installments are billed automatically on "
                        "the statement day. Pay them with “Pay statement” on the card."}), 400
    old_disc = db.get_discretionary_balance()["discretionary"]
    recorded = db.pay_installment_month(row_id, period)
    if recorded:
        new_disc = db.get_discretionary_balance()["discretionary"]
        db.log_disc_event("Installment Pay", old_disc, new_disc, f"{inst['product']} ({period})")
        db.log_event("Installment", "paid_month", entity_name=inst["product"],
                     description=period, amount=inst["monthly_amount"])
    return jsonify({"ok": True, "recorded": recorded, "period": period, "is_cc": False})


@app.route("/api/installments/<int:row_id>/unpay-month", methods=["POST"])
@atomic
def api_installments_unpay_month(row_id):
    """Undo the latest recorded month of an installment that was ticked by mistake.

    A CC month goes back from the card's outstanding balance to on hold and is not
    auto-billed again for that period. Months ticked before CC billing stopped
    crediting the card also left an "Installment payment" credit, which is reversed.
    """
    inst = row_to_dict(db._execute(
        "SELECT * FROM installments WHERE id = ?", (row_id,), fetch="one"
    ))
    if not inst:
        return jsonify({"ok": False, "error": "Not found"}), 404
    is_cc = bool(inst["is_cc_installment"])
    if is_cc and inst["last_paid_month"] and inst["last_paid_month"] <= inst["statement_paid_through"]:
        paid_on = db.get_last_statement_payment_date(row_id)
        when = f" on {paid_on}" if paid_on else ""
        return jsonify({"ok": False, "error": f"Already paid with your statement{when}. "
                        "Undo that payment on the card first."}), 400
    old_disc = db.get_discretionary_balance()["discretionary"]
    period = db.unpay_installment_month(row_id)
    if period is None:
        return jsonify({"ok": False, "error": "Nothing to undo"}), 400
    reversed_credit = False
    if is_cc:
        card = installment_card(inst)
        # Only a month whose statement day has passed would be billed again by itself;
        # undoing an early tick leaves the month to be billed on its statement day.
        if period <= cc_latest_closed_period(date.today(), card["cutoff_day"] if card else 0):
            db.set_installment_auto_bill_skip(row_id, period)
        legacy = db._execute(
            "SELECT * FROM transactions"
            " WHERE txn_type = 'Credit' AND description = ?"
            "   AND (card_id = ? OR (card_id IS NULL AND ?))"
            " ORDER BY id DESC LIMIT 1",
            (f"Installment payment – {inst['product']} ({period})",
             card["id"], card["balance_key"] == PRIMARY_CARD_KEY),
            fetch="one",
        )
        if legacy:
            _reverse_card_txn(card, row_to_dict(legacy))
            reversed_credit = True
    new_disc = db.get_discretionary_balance()["discretionary"]
    db.log_disc_event("Installment Undo", old_disc, new_disc, f"{inst['product']} ({period})")
    db.log_event("Installment", "unbilled_month" if is_cc else "unpaid_month",
                 entity_name=inst["product"], description=period,
                 amount=inst["monthly_amount"])
    return jsonify({"ok": True, "period": period, "is_cc": is_cc,
                    "reversed_credit": reversed_credit})


@app.route("/api/installments/<int:row_id>", methods=["DELETE"])
@atomic
def api_installments_delete(row_id):
    inst = row_to_dict(db._execute(
        "SELECT * FROM installments WHERE id = ?", (row_id,), fetch="one"
    ))
    if not inst:
        return not_found("This plan")
    old_disc = db.get_discretionary_balance()["discretionary"]
    db.delete_installment(row_id)
    new_disc = db.get_discretionary_balance()["discretionary"]
    if inst:
        db.log_disc_event("Installment Delete", old_disc, new_disc, inst["product"])
        db.log_event("Installment", "deleted", entity_name=inst["product"],
                     amount=inst["total_amount"])
    return jsonify({"ok": True})


# ═══════════════════════════════════════════════════════════════════════════════
#  JSON API – DONATIONS
# ═══════════════════════════════════════════════════════════════════════════════

@app.route("/api/donations")
def api_donations():
    rows = rows_to_list(db.get_all_donations())
    monthly_total = db.get_current_period_donations_total()
    target = _float_setting("monthly_donation_target")
    return jsonify({"donations": rows, "monthly_total": monthly_total, "target": target})


def _float_setting(key: str, default: float = 0.0) -> float:
    try:
        value = float(db.get_setting(key, "") or default)
    except ValueError:
        return default
    return value if math.isfinite(value) else default


def _donation_month_defaults() -> dict:
    """What the "start a new donation month" form needs: the leftover from the
    current period plus the last-used mode, fixed amount, percentage and income."""
    current_target = _float_setting("monthly_donation_target")
    rollover = max(current_target - db.get_current_period_donations_total(), 0.0)
    mode = db.get_setting("donation_target_mode", "fixed")
    return {
        "rollover": round(rollover, 2),
        "mode": mode if mode in ("fixed", "percent") else "fixed",
        "base_target": round(_float_setting("donation_base_target", current_target), 2),
        "percent": _float_setting("donation_target_percent"),
        "income": round(_float_setting("last_paycheck_amount"), 2),
    }


@app.route("/api/donations/start-month")
def api_donations_start_month_defaults():
    return jsonify(_donation_month_defaults())


@app.route("/api/donations/start-month", methods=["POST"])
@atomic
def api_donations_start_month():
    """Open a new donation month. The new base is either a fixed amount or a
    percentage of an income; the previous month's leftover is added on top."""
    data = body()
    mode = data.get("mode", "fixed")
    if mode == "percent":
        percent = amount_in(data.get("percent"), "percentage", zero=True)
        if percent > 100:
            raise InputError("The percentage can't be above 100")
        income = amount_in(data.get("income"), "income", zero=True)
        new_target = round(income * percent / 100, 2)
    elif mode == "fixed":
        new_target = amount_in(data.get("target"), "target", zero=True)
    else:
        raise InputError("Choose a fixed amount or a percentage")

    old_disc = disc_now()
    if mode == "percent":
        result = _start_donation_month(mode, new_target, percent=percent, income=income)
    else:
        result = _start_donation_month(mode, new_target)
    db.log_disc_event("Donation", old_disc, disc_now(),
                      f"New donation month: target {CUR} {result['compounded_target']:,.2f}")
    return jsonify({"ok": True, **result})


def _start_donation_month(mode: str, new_target: float,
                          percent: float = 0.0, income: float = 0.0) -> dict:
    """Open a new donation month at *new_target* plus the previous month's leftover."""
    amount_left = round(max(
        _float_setting("monthly_donation_target") - db.get_current_period_donations_total(), 0.0
    ), 2)
    compounded_target = round(new_target + amount_left, 2)

    db.set_setting("monthly_donation_target", str(compounded_target))
    db.set_setting("donation_base_target", str(new_target))
    db.set_setting("donation_target_mode", mode)
    if mode == "percent":
        db.set_setting("donation_target_percent", str(percent))
        db.set_setting("last_paycheck_amount", str(income))
    db.set_setting("donation_start_date", str(date.today()))
    db.set_setting("donation_start_id", str(db.get_last_donation_id()))

    basis = f"{percent:g}% of {CUR} {income:,.2f}" if mode == "percent" else "fixed"
    db.log_event("Donation", "started_new_month",
                 description=f"New target: {new_target} ({basis}), Rollover: {amount_left}",
                 amount=compounded_target)
    return {"base_target": new_target, "rollover": amount_left,
            "compounded_target": compounded_target}


@app.route("/api/donations", methods=["POST"])
@atomic
def api_donations_add():
    data = body()
    amount = amount_in(data.get("amount"))
    description = text_in(data.get("description"), "description")
    don_date = day_in(data.get("date"))
    old_disc = db.get_discretionary_balance()["discretionary"]
    db.add_donation(amount=amount, description=description, donation_date=don_date)
    new_disc = db.get_discretionary_balance()["discretionary"]
    db.log_disc_event("Donation", old_disc, new_disc, description)
    db.log_event("Donation", "added", description=description, amount=amount)
    return jsonify({"ok": True})


@app.route("/api/donations/target", methods=["POST"])
@atomic
def api_donations_set_target():
    target = amount_in(body().get("target"), "target", zero=True)
    old_disc = disc_now()
    db.set_setting("monthly_donation_target", str(target))
    db.log_disc_event("Donation", old_disc, disc_now(), f"Monthly target set to {CUR} {target:,.2f}")
    return jsonify({"ok": True})


@app.route("/api/donations/<int:row_id>", methods=["DELETE"])
@atomic
def api_donations_delete(row_id):
    don = row_to_dict(db.get_donation(row_id))
    if not don:
        return not_found("This donation")
    old_disc = db.get_discretionary_balance()["discretionary"]
    db.delete_donation(row_id)
    new_disc = db.get_discretionary_balance()["discretionary"]
    db.log_disc_event("Donation Reversed", old_disc, new_disc, don.get("description", ""))
    db.log_event("Donation", "deleted", description=don.get("description", ""),
                 amount=don["amount"])
    return jsonify({"ok": True})


# ═══════════════════════════════════════════════════════════════════════════════
#  JSON API – BUCKET LIST
# ═══════════════════════════════════════════════════════════════════════════════

@app.route("/api/bucketlist")
def api_bucketlist():
    rows = rows_to_list(db.get_all_bucketlist_items())
    return jsonify(rows)


@app.route("/api/bucketlist", methods=["POST"])
def api_bucketlist_add():
    data = body()
    item_name = text_in(data.get("item_name"), "name", TEXT_NAME, required=True)
    cost = amount_in(data.get("cost", 0), "cost", zero=True)
    db.add_bucketlist_item(
        item_name=item_name,
        cost=cost,
        is_acquired=data.get("is_acquired") is True,
    )
    db.log_event("BucketList", "added", entity_name=item_name, amount=cost)
    return jsonify({"ok": True})


@app.route("/api/bucketlist/<int:row_id>/toggle", methods=["POST"])
def api_bucketlist_toggle(row_id):
    item = row_to_dict(db.get_bucketlist_item(row_id))
    if not item:
        return not_found()
    db.toggle_acquired(row_id)
    db.log_event("BucketList", "unacquired" if item["is_acquired"] else "acquired",
                 entity_name=item["item_name"], amount=item["cost"])
    return jsonify({"ok": True})


@app.route("/api/bucketlist/<int:row_id>", methods=["DELETE"])
def api_bucketlist_delete(row_id):
    item = row_to_dict(db.get_bucketlist_item(row_id))
    if not item:
        return not_found()
    db.delete_bucketlist_item(row_id)
    db.log_event("BucketList", "deleted", entity_name=item["item_name"], amount=item["cost"])
    return jsonify({"ok": True})


# ═══════════════════════════════════════════════════════════════════════════════
#  JSON API – PAYCHECK → LIFE PLAN
#
#    Paycheck P (100%)
#     ├─ Donation   donation% of P, opened as a new donation month
#     └─ Rest R     treated as the new 100%
#         ├─ Life   life% of R, moved off the paycheck account into the first
#         │         bucket that isn't full: Backup up to min× P, Backup up to
#         │         max× P, then Savings (until the invest-big target)
#         └─ Expenses, the remainder, for the monthly budget items
#
#  The backup fund is off record: it lives in balances as Life_Backup, which
#  nothing totals, so it never counts toward DISC.
#
#  The Life step is opt-in per person (users.life_plan, Account page; off by
#  default). Off, the Life share is 0: Paycheck → Donation → Expenses.
# ═══════════════════════════════════════════════════════════════════════════════

LIFE_DEFAULTS = {
    "paycheck_donation_percent": 15.0,
    "paycheck_life_percent":     20.0,
    "life_backup_min_multiple":  3.0,
    "life_backup_max_multiple":  6.0,
    "life_invest_target":        0.0,   # 0 = not set yet
    "paycheck_fresh_days":       2.0,   # a DISC input older than this needs a check
    "pay_day":                   1.0,   # day of the month the paycheck is due (1-31)
}

# Settings a paycheck changes, saved on its run so Undo can put them back.
PAYCHECK_RESTORE_KEYS = (
    "monthly_donation_target", "donation_base_target", "donation_target_mode",
    "donation_target_percent", "donation_start_date", "donation_start_id", "last_paycheck_amount",
    "budget_cycle_period", "budget_last_paycheck_date",
)


def _life_settings() -> dict:
    return {key: _float_setting(key, default) for key, default in LIFE_DEFAULTS.items()}


def _life_percent(settings: dict) -> float:
    """The Life share a paycheck really gets: 0 while the person's Life plan is
    off. The stored paycheck_life_percent is kept for when it is turned back on."""
    return settings["paycheck_life_percent"] if _life_plan_on() else 0.0


def _life_position(backup: float, savings: float, paycheck: float, settings: dict) -> dict:
    """Where the waterfall stands: the bucket now filling and the targets."""
    backup_min = round(paycheck * settings["life_backup_min_multiple"], 2)
    backup_max = round(paycheck * settings["life_backup_max_multiple"], 2)
    invest_target = settings["life_invest_target"]
    if paycheck > 0 and backup >= backup_max:
        stage = "savings"
    elif paycheck > 0 and backup >= backup_min:
        stage = "backup_max"
    else:
        stage = "backup_min"
    return {
        "stage": stage,
        "paycheck": round(paycheck, 2),
        "backup": round(backup, 2),
        "savings": round(savings, 2),
        "backup_min": backup_min,
        "backup_max": backup_max,
        "min_multiple": settings["life_backup_min_multiple"],
        "max_multiple": settings["life_backup_max_multiple"],
        "multiple": round(backup / paycheck, 2) if paycheck > 0 else 0.0,
        "invest_target": round(invest_target, 2),
        "ready_to_invest": invest_target > 0 and savings >= invest_target,
    }


def _paycheck_split(paycheck: float, income: float | None = None, shares: bool = True) -> dict:
    """The waterfall for a paycheck of *paycheck*: the single source of the math.

    *income* is what the Life targets are multiples of: this cycle's paychecks
    together, this one included (default: this paycheck). A small second block
    then doesn't shrink the backup targets. *shares* False: a paycheck the person
    keeps out of donation and Life.
    """
    settings = _life_settings()
    life_percent = _life_percent(settings) if shares else 0.0
    donation_percent = settings["paycheck_donation_percent"] if shares else 0.0
    income = paycheck if income is None else income
    backup = db.get_latest_backup_balance()
    savings = db.get_latest_savings_balance()
    donation = round(paycheck * donation_percent / 100, 2)
    rest = round(paycheck - donation, 2)
    life = round(rest * life_percent / 100, 2)
    before = _life_position(backup, savings, income, settings)
    to_backup = round(min(life, max(before["backup_max"] - backup, 0.0)), 2)
    to_savings = round(life - to_backup, 2)
    to_backup_min = round(min(to_backup, max(before["backup_min"] - backup, 0.0)), 2)
    return {
        "paycheck": round(paycheck, 2),
        "donation_percent": donation_percent,
        "life_percent": life_percent,
        "life_plan": _life_plan_on(),
        "shares": shares,
        "donation": donation,
        "rest": rest,
        "life": life,
        "expenses": round(rest - life, 2),
        "to_backup": to_backup,
        "to_backup_min": to_backup_min,
        "to_backup_max": round(to_backup - to_backup_min, 2),
        "to_savings": to_savings,
        "income": round(income, 2),
        "before": before,
        "after": _life_position(backup + to_backup, savings + to_savings, income, settings),
    }


def _paycheck_split_preview(paycheck: float, cycle: dict | None = None, shares: bool = True) -> dict:
    """The split a paycheck would get if applied now, with the cycle it joins."""
    cycle = cycle or _cycle_paychecks()
    return {**_paycheck_split(paycheck, income=cycle["total"] + paycheck, shares=shares), "cycle": cycle}


def _life_summary() -> dict:
    """The waterfall stage for the dashboard tile; no amounts, the fund is off record."""
    position = _life_position(db.get_latest_backup_balance(), db.get_latest_savings_balance(),
                              _float_setting("last_paycheck_amount"), _life_settings())
    return {key: position[key] for key in
            ("stage", "multiple", "min_multiple", "max_multiple", "ready_to_invest", "paycheck")}


# ── Pre-check: every DISC input must be current before a paycheck lands ───────

def _is_fresh(day: str, fresh_days: float) -> bool:
    try:
        verified = date.fromisoformat((day or "")[:10])
    except ValueError:
        return False
    return (date.today() - verified).days <= fresh_days


def _paycheck_readiness(account: dict) -> list[dict]:
    """Every input of the DISC formula, and whether it can be trusted for the
    snapshot taken right before *account* receives the cycle's first paycheck.

    status: ok | stale (not entered or confirmed within paycheck_fresh_days)
            | confirm (asked on every paycheck) | info (handled automatically)
    """
    fresh_days = _life_settings()["paycheck_fresh_days"]

    def freshness(verified: str) -> str:
        return "ok" if _is_fresh(verified, fresh_days) else "stale"

    rows = []
    for bank in db.get_accounts("bank"):
        if bank["id"] == account["id"]:
            continue   # its balance after the paycheck is typed with the paycheck
        if bank["is_primary"] and not bank["last_verified"] and not db.get_account_balance(bank):
            continue   # the ready-made "Payroll" row, never used
        rows.append({"key": f"bank:{bank['id']}", "kind": "bank", "id": bank["id"],
                     "label": bank["name"], "amount": db.get_account_balance(bank),
                     "verified": bank["last_verified"], "status": freshness(bank["last_verified"])})
    for card in card_summaries():
        if card["unused"]:
            continue
        rows.append({"key": f"card:{card['id']}", "kind": "card", "id": card["id"],
                     "label": f"{card['name']} available", "amount": round(card["available"], 2),
                     "verified": card["last_verified"], "status": freshness(card["last_verified"])})

    disc = db.get_discretionary_balance()
    cash_verified = db.get_setting("cash_verified_at", "")
    if disc["cash_balance"] or cash_verified:   # never used: nothing to confirm
        rows.append({"key": "cash", "kind": "cash", "label": "Cash on hand",
                     "amount": disc["cash_balance"], "verified": cash_verified,
                     "status": freshness(cash_verified)})
    debts_verified = db.get_setting("debts_verified_at", "")
    if db.get_all_persons() or debts_verified:
        rows.append({"key": "debts", "kind": "debts", "label": "People (owed to me − I owe)",
                     "amount": round(disc["total_receivables"] - disc["total_payables"], 2),
                     "verified": debts_verified, "status": freshness(debts_verified)})

    unpaid = []
    for item in db.get_all_budget_items():
        paid = float(item["amount"]) if item["is_checked"] else float(item["paid_amount"] or 0)
        left = round(float(item["amount"]) - paid, 2)
        if left > 0:
            unpaid.append({"id": item["id"], "name": item["description"] or item["category"],
                           "category": item["category"], "amount": left})
    rows.append({"key": "budget", "kind": "budget", "label": "Budget items still unpaid",
                 "amount": round(sum(i["amount"] for i in unpaid), 2), "items": unpaid,
                 "status": "confirm" if unpaid else "ok"})
    donation_left = round(max(
        _float_setting("monthly_donation_target") - db.get_current_period_donations_total(), 0.0
    ), 2)
    rows.append({"key": "donation", "kind": "donation", "label": "Donation still to give",
                 "amount": donation_left, "status": "confirm" if donation_left > 0 else "ok"})
    rows.append({"key": "installments", "kind": "installments",
                 "label": "Installments this month, not on a card (automatic)",
                 "amount": db.get_total_active_installments_monthly(), "status": "info"})
    if disc["monthly_loans"]:
        rows.append({"key": "loans", "kind": "loans", "label": "Loan payments this month (automatic)",
                     "amount": disc["monthly_loans"], "status": "info"})
    return rows


def _apply_precheck(account: dict, precheck: dict) -> set[str]:
    """Save the corrections and confirmations made in the paycheck pre-check.
    Returns the keys the user confirmed. Raises ValueError on bad input."""
    banks = {int(k): float(v) for k, v in (precheck.get("banks") or {}).items()}
    cards = {int(k): float(v) for k, v in (precheck.get("cards") or {}).items()}
    if any(not 0 <= v <= MAX_AMOUNT for v in [*banks.values(), *cards.values()]):
        raise ValueError("negative or invalid amount")
    confirmed = {str(key) for key in (precheck.get("confirmed") or [])}

    for bank_id, amount in banks.items():
        bank = get_account_or_404(bank_id, "bank")
        if bank["id"] != account["id"]:   # its own balance comes as balance_after
            _set_bank_balance(bank, amount, "Checked before paycheck")
    for card_id, amount in cards.items():
        _set_card_available(get_account_or_404(card_id, "card"), amount, "Checked before paycheck")
    for key in confirmed:
        kind, _, raw_id = key.partition(":")
        if kind in ("bank", "card") and raw_id.isdigit():
            target = db.get_account(int(raw_id))
            if target and target["kind"] == kind:
                db.mark_account_verified(target["id"])
        elif key == "cash":
            db.set_setting("cash_verified_at", today())
        elif key == "debts":
            db.set_setting("debts_verified_at", today())
    return confirmed


def _readiness_blockers(account: dict, confirmed: set[str]) -> list[str]:
    """Keys of the DISC inputs that are neither current nor confirmed."""
    return [row["key"] for row in _paycheck_readiness(account)
            if row["status"] in ("stale", "confirm") and row["key"] not in confirmed]


@app.route("/api/paycheck/readiness")
@one_view
def api_paycheck_readiness():
    """What the Add paycheck form needs: the pre-check rows (asked only for the
    cycle's first paycheck), the cycle so far, and the balance for the suggestion.
    *source*: which of several paychecks it is; the answer says which one was taken."""
    account = get_account_or_404(request.args.get("account_id"), "bank")
    source = _pay_source(request.args.get("source"), account)
    cycle = _cycle_paychecks(feature_paydays.is_side(db, source))
    return jsonify({
        "times": feature_paydays.times(db),
        "source": source["id"] if source else None,
        "sources": feature_paydays.sources(db) if source else [],
        "rows": _paycheck_readiness(account) if cycle["first"] else [],
        "fresh_days": int(_life_settings()["paycheck_fresh_days"]),
        "cycle": cycle,
        "balance": round(db.get_account_balance(account), 2),
        "recorded_today": db.has_paycheck_recorded_on(account["id"], today()),
    })


@app.route("/api/paycheck/split")
def api_paycheck_split():
    try:
        amount = float(request.args.get("amount", ""))
        if not 0 <= amount <= MAX_AMOUNT:
            raise ValueError
    except (TypeError, ValueError):
        return jsonify({"error": "Invalid amount"}), 400
    run = _paycheck_run_or_none(request.args.get("run_id"))
    if not run:
        return jsonify(_paycheck_split_preview(amount))
    return jsonify(_paycheck_split_preview(amount, _cycle_paychecks(bool(run["is_side"])), feature_paydays.run_shares(db, run)))


def _paycheck_run_or_none(run_id) -> dict | None:
    try:
        return db.get_paycheck_run(int(run_id))
    except (TypeError, ValueError):
        return None


def _add_paycheck_donation(share: float, cycle_total: float) -> dict:
    """Another paycheck in the same cycle: its donation share joins the current
    donation month instead of opening a new one."""
    target = round(_float_setting("monthly_donation_target") + share, 2)
    base = round(_float_setting("donation_base_target") + share, 2)
    db.set_setting("monthly_donation_target", str(target))
    db.set_setting("donation_base_target", str(base))
    db.set_setting("last_paycheck_amount", str(cycle_total))
    db.log_event("Donation", "paycheck_added",
                 description=f"Another paycheck this cycle: target +{share:,.2f}", amount=target)
    return {"base_target": base, "added": share, "rollover": 0.0, "compounded_target": target}


@app.route("/api/paycheck/apply", methods=["POST"])
@atomic
def api_paycheck_apply():
    """Run the waterfall. The cycle's first paycheck unchecks the whole budget,
    opens the new cycle and a new donation month; any later paycheck in the same
    cycle only adds its donation share and moves its Life share."""
    data = body()
    run = _paycheck_run_or_none(data.get("run_id"))
    if not run or run["status"] == "applied":
        return jsonify({"error": "This paycheck was already handled"}), 400
    try:
        paycheck = round(float(data.get("amount")), 2)
        if not 0 < paycheck <= MAX_AMOUNT:
            raise ValueError
    except (TypeError, ValueError):
        return jsonify({"error": "Enter a valid paycheck amount"}), 400
    account = db.get_account(run["account_id"]) if run["account_id"] else None
    if not account or account["kind"] != "bank":
        return jsonify({"error": "The paycheck account no longer exists"}), 400

    settings = _life_settings()
    cycle_so_far = _cycle_paychecks(bool(run["is_side"]))
    cycle_total = round(cycle_so_far["total"] + paycheck, 2)
    split = _paycheck_split(paycheck, income=cycle_total, shares=feature_paydays.run_shares(db, run))
    restore = {key: db.get_setting(key, "") for key in PAYCHECK_RESTORE_KEYS}
    old_disc = db.get_discretionary_balance()["discretionary"]

    if cycle_so_far["first"]:
        cycle = _start_budget_cycle(run)
        donation = _start_donation_month("percent", split["donation"],
                                         percent=settings["paycheck_donation_percent"],
                                         income=cycle_total)
    else:
        cycle = {"period": cycle_so_far["period"], "reset_count": 0,
                 "additional": True, "number": cycle_so_far["count"] + 1}
        donation = _add_paycheck_donation(split["donation"], cycle_total)

    # Move the Life share off the paycheck account into its buckets.
    account_before = round(db.get_account_balance(account), 2)
    account_after = round(account_before - split["life"], 2)
    if split["life"] > 0:
        db.set_account_balance(account, account_after)
    if split["to_backup"] > 0:
        db.update_backup_balance(split["after"]["backup"])
    if split["to_savings"] > 0:
        db.update_savings_balance(split["after"]["savings"])

    after = db.get_disc_breakdown()
    record = {
        **split,
        "cycle": cycle,
        "donation_month": donation,
        "transfer": {"account_id": account["id"], "account_name": account["name"],
                     "account_before": account_before, "account_after": account_after},
        "restore": restore,
    }
    db.mark_paycheck_run_applied(run["id"], paycheck, after["disc"], after, record,
                                 cycle_period=cycle["period"])
    note = (f"Paycheck {CUR} {paycheck:,.2f}: donation {split['donation']:,.2f}, "
            + (f"Life {split['life']:,.2f}, " if split["life_plan"] else "")
            + f"expenses {split['expenses']:,.2f}")
    if not cycle_so_far["first"]:
        note += f" · paycheck {cycle['number']} of the {cycle['period']} cycle"
    db.log_disc_event("Paycheck", old_disc, after["disc"], note)
    db.log_event("Paycheck", "applied", entity_name=account["name"],
                 description=note, amount=paycheck)
    return jsonify({"ok": True, "run_id": run["id"], "split": split, "period": cycle["period"],
                    "additional": not cycle_so_far["first"],
                    "donation": donation, "disc_after": after["disc"]})


@app.route("/api/paycheck/<int:run_id>/skip", methods=["POST"])
@atomic
def api_paycheck_skip(run_id):
    run = db.get_paycheck_run(run_id)
    if not run or run["status"] != "pending":
        return jsonify({"error": "Nothing to skip"}), 400
    db.set_paycheck_run_status(run_id, "skipped")
    db.log_event("Paycheck", "skipped",
                 description=f"{CUR} {run['paycheck_amount']:,.2f} recorded without the split")
    return jsonify({"ok": True})


@app.route("/api/paycheck/<int:run_id>/undo", methods=["POST"])
@atomic
def api_paycheck_undo(run_id):
    """Reverse the latest applied paycheck: give the Life share back to the
    paycheck account and restore the donation and cycle settings. Budget items
    stay unchecked."""
    latest = db.get_latest_applied_paycheck_run()
    if not latest or latest["id"] != run_id:
        return jsonify({"error": "Only the latest applied paycheck can be undone"}), 400
    split = latest["split"]
    disc_before = db.get_discretionary_balance()
    old_disc = disc_before["discretionary"]

    account = db.get_account(latest["account_id"]) if latest["account_id"] else None
    if account and split.get("life", 0) > 0:
        db.set_account_balance(account, round(db.get_account_balance(account) + split["life"], 2))
    if split.get("to_backup", 0) > 0:
        db.update_backup_balance(round(db.get_latest_backup_balance() - split["to_backup"], 2))
    if split.get("to_savings", 0) > 0:
        db.update_savings_balance(round(db.get_latest_savings_balance() - split["to_savings"], 2))
    for key, value in (split.get("restore") or {}).items():
        db.set_setting(key, value)
    db.set_paycheck_run_status(run_id, "undone")
    feature_paydays.forget_start(db, run_id)

    disc_after = db.get_discretionary_balance()
    new_disc = disc_after["discretionary"]
    note = f"Undid paycheck {CUR} {latest['paycheck_amount']:,.2f}"
    held_again = round(disc_after["card_installments_held"] - disc_before["card_installments_held"], 2)
    if held_again > 0:
        note += f" · next card bill {CUR} {held_again:,.2f} waits for payday again"
    db.log_disc_event("Paycheck", old_disc, new_disc, note)
    db.log_event("Paycheck", "undone", entity_name=account["name"] if account else "",
                 description=note, amount=latest["paycheck_amount"])
    _save_card_hold_state()   # an undone paycheck can put a card bill back on hold
    return jsonify({"ok": True})


@app.route("/api/life")
def api_life():
    settings = _life_settings()
    position = _life_position(db.get_latest_backup_balance(), db.get_latest_savings_balance(),
                              _float_setting("last_paycheck_amount"), settings)
    latest = db.get_latest_applied_paycheck_run()
    return jsonify({
        "life_plan": _life_plan_on(),
        "settings": settings,
        "position": position,
        "backup_history": rows_to_list(db.get_backup_history()),
        "savings_history": rows_to_list(db.get_savings_history()),
        "savings_accounts": [{k: b[k] for k in ("id", "name", "currency", "balance", "in_main", "counts_in_disc")}
                             for b in bank_summaries() if b["is_savings"]],
        "runs": feature_paydays.with_names(db, db.get_paycheck_runs()),
        "pay": feature_paydays.as_json(db, date.today()),
        "undo_run_id": latest["id"] if latest else None,
        "assets": metals.with_worth(db, rows_to_list(db.get_all_assets())),
        "total_assets": db.get_total_asset_value(),
        "worth": feature_savings.worth(db, bank_summaries(), _life_plan_on()),
    })


@app.route("/api/life/backup", methods=["POST"])
@atomic
def api_life_backup():
    """Set the off-record backup fund by hand (a correction or an emergency withdrawal)."""
    data = body()
    try:
        amount = round(float(data.get("amount")), 2)
        if not 0 <= amount <= MAX_AMOUNT:
            raise ValueError
    except (TypeError, ValueError, OverflowError):
        return jsonify({"error": "Enter a valid amount"}), 400
    db.update_backup_balance(amount)
    # Off record: the event log notes the change but not the amount.
    db.log_event("Life", "backup_updated", description="Backup fund balance updated")
    return jsonify({"ok": True})


@app.route("/api/life/settings", methods=["POST"])
@atomic
def api_life_settings():
    data = body()
    current = _life_settings()
    try:
        values = {key: float(data.get(key, current[key])) for key in LIFE_DEFAULTS}
    except (TypeError, ValueError, OverflowError):
        return jsonify({"error": "Settings must be numbers"}), 400
    if not all(math.isfinite(v) for v in values.values()):
        return jsonify({"error": "Settings must be numbers"}), 400
    if not all(0 <= values[k] <= 100 for k in ("paycheck_donation_percent", "paycheck_life_percent")):
        return jsonify({"error": "Percentages must be between 0 and 100"}), 400
    if not 0 < values["life_backup_min_multiple"] <= values["life_backup_max_multiple"] <= 1000:
        return jsonify({"error": "Backup multiples need 0 < minimum ≤ maximum"}), 400
    if not 0 <= values["life_invest_target"] <= MAX_AMOUNT:
        return jsonify({"error": "The invest target can't be negative or above a billion"}), 400
    if not 0 <= values["paycheck_fresh_days"] <= 31:
        return jsonify({"error": "Freshness must be 0 to 31 days"}), 400
    values["paycheck_fresh_days"] = float(int(values["paycheck_fresh_days"]))
    if not 1 <= values["pay_day"] <= 31 or values["pay_day"] != int(values["pay_day"]):
        return jsonify({"error": "Pay day must be a day of the month, 1 to 31"}), 400
    for key, value in values.items():
        db.set_setting(key, str(value))
    db.log_event("Life", "settings_updated", description=", ".join(
        f"{key}={value:g}" for key, value in values.items() if key != "life_invest_target"))
    _sync_card_hold_log()   # a new pay day can start or end a card bill's wait
    return jsonify({"ok": True, "settings": values})


# ═══════════════════════════════════════════════════════════════════════════════
#  JSON API – SAVINGS & ASSETS
# ═══════════════════════════════════════════════════════════════════════════════

@app.route("/api/savings")
def api_savings():
    row = db.get_latest_balance("Savings_Account")
    balance = float(row["amount"]) if row else 0.0
    assets = rows_to_list(db.get_all_assets())
    total_assets = db.get_total_asset_value()
    return jsonify({"savings_balance": balance, "assets": assets, "total_assets": total_assets})


@app.route("/api/savings", methods=["POST"])
@atomic
def api_savings_update():
    amount = amount_in(body().get("amount"), "savings balance", zero=True)
    prev_row = db.get_latest_balance("Savings_Account")
    prev_amount = float(prev_row["amount"]) if prev_row else 0.0
    db.update_savings_balance(amount)
    delta = round(amount - prev_amount, 2)
    db.log_event("Savings", "updated",
                 description=f"{CUR} {prev_amount:,.2f} → {CUR} {amount:,.2f} (Δ {delta:+,.2f})",
                 amount=amount)
    return jsonify({"ok": True})


@app.route("/api/assets", methods=["POST"])
@atomic
def api_assets_add():
    data = body()
    asset_name = text_in(data.get("asset_name"), "name", TEXT_NAME, required=True)
    value = amount_in(data.get("value"), "value", zero=True)
    unit = text_in(data.get("unit"), "unit", 20, required=True)
    try:   # grams of gold: more than two decimals matter
        quantity = float(data.get("quantity"))
        if isinstance(data.get("quantity"), bool) or not 0 < quantity <= MAX_AMOUNT:
            raise ValueError
    except (TypeError, ValueError, OverflowError):
        raise InputError("Enter a quantity above zero") from None
    old_disc = db.get_discretionary_balance()["discretionary"]
    metal = metals.metal_of({"asset_name": asset_name})
    purity = data.get("purity") or ""      # gold and silver only; empty when nobody said
    if purity and (not metal or purity not in [k for k, *_ in metals.KINDS[metal]]):
        raise InputError("Choose how pure it is")
    row = db.add_asset(
        asset_name=asset_name,
        quantity=quantity,
        unit=unit,
        estimated_value_egp=value,
    )
    if purity:
        db._execute("UPDATE assets SET purity = ? WHERE id = ?", (purity, row))
    new_disc = db.get_discretionary_balance()["discretionary"]
    db.log_disc_event("Asset Add", old_disc, new_disc, asset_name)
    db.log_event("Asset", "added", entity_name=asset_name, amount=value)
    return jsonify({"ok": True})


@app.route("/api/assets/<int:row_id>", methods=["DELETE"])
@atomic
def api_assets_delete(row_id):
    asset = row_to_dict(db._execute("SELECT * FROM assets WHERE id = ?", (row_id,), fetch="one"))
    if not asset:
        return not_found("This asset")
    old_disc = db.get_discretionary_balance()["discretionary"]
    db._execute("DELETE FROM assets WHERE id = ?", (row_id,))
    new_disc = db.get_discretionary_balance()["discretionary"]
    if asset:
        db.log_disc_event("Asset Delete", old_disc, new_disc, asset["asset_name"])
        db.log_event("Asset", "deleted", entity_name=asset["asset_name"],
                     amount=asset["estimated_value_egp"])
    return jsonify({"ok": True})


# ═══════════════════════════════════════════════════════════════════════════════
#  JSON API – DISC LOG
# ═══════════════════════════════════════════════════════════════════════════════

@app.route("/api/disc-log")
def api_disc_log():
    rows = rows_to_list(db.get_disc_log(limit=200))
    totals = rows_to_list(db.get_disc_log_totals())
    return jsonify({"log": rows, "totals": totals})


# ═══════════════════════════════════════════════════════════════════════════════
#  JSON API – LOG ENDPOINTS
# ═══════════════════════════════════════════════════════════════════════════════

@app.route("/api/log/disc")
def api_log_disc():
    rows = rows_to_list(db.get_disc_log(limit=2000))
    totals = rows_to_list(db.get_disc_log_totals())

    # Aggregate monthly: rows are newest-first, so iterate in reverse to get the
    # chronological final balance_after and total event_count per month (YYYY-MM).
    monthly_map = {}
    for r in reversed(rows):
        month = r["logged_at"][:7]
        entry = monthly_map.setdefault(month, {"month": month, "final_balance": 0.0, "event_count": 0})
        entry["event_count"] += 1
        entry["final_balance"] = r["balance_after"]
    monthly = sorted(monthly_map.values(), key=lambda x: x["month"])

    return jsonify({"rows": rows, "totals": totals, "monthly": monthly})


@app.route("/api/log/cc")
def api_log_cc():
    rows = rows_to_list(db.get_all_transactions_full())

    # Aggregate monthly: group by txn_date[:7], sum Debit and Credit amounts
    monthly_map = {}
    for r in rows:
        month = r["txn_date"][:7]
        entry = monthly_map.setdefault(month, {"month": month, "total_debit": 0.0, "total_credit": 0.0})
        if r["txn_type"] == "Debit":
            entry["total_debit"] = round(entry["total_debit"] + r["amount"], 2)
        elif r["txn_type"] == "Credit":
            entry["total_credit"] = round(entry["total_credit"] + r["amount"], 2)
    monthly = sorted(monthly_map.values(), key=lambda x: x["month"])

    return jsonify({"rows": rows, "monthly": monthly})


@app.route("/api/log/budget")
def api_log_budget():
    rows = rows_to_list(db.get_budget_history(limit=2000))
    monthly = rows_to_list(db.get_budget_history_monthly())
    return jsonify({"rows": rows, "monthly": monthly})


@app.route("/api/log/debts")
def api_log_debts():
    rows = rows_to_list(db.get_all_debt_transactions())

    # Aggregate monthly: group by txn_date[:7], sum Gave and Got amounts
    monthly_map = {}
    for r in rows:
        month = r["txn_date"][:7]
        entry = monthly_map.setdefault(month, {"month": month, "total_gave": 0.0, "total_got": 0.0})
        if r["txn_type"] == "Gave":
            entry["total_gave"] = round(entry["total_gave"] + r["amount"], 2)
        elif r["txn_type"] == "Got":
            entry["total_got"] = round(entry["total_got"] + r["amount"], 2)
    monthly = sorted(monthly_map.values(), key=lambda x: x["month"])

    return jsonify({"rows": rows, "monthly": monthly})


@app.route("/api/log/donations")
def api_log_donations():
    rows = rows_to_list(db.get_all_donations())

    # Aggregate monthly: group by donation_date[:7], sum amount
    monthly_map = {}
    for r in rows:
        month = r["donation_date"][:7]
        entry = monthly_map.setdefault(month, {"month": month, "total": 0.0})
        entry["total"] = round(entry["total"] + r["amount"], 2)
    monthly = sorted(monthly_map.values(), key=lambda x: x["month"])

    return jsonify({"rows": rows, "monthly": monthly})


@app.route("/api/log/savings")
def api_log_savings():
    raw = rows_to_list(db.get_savings_history())  # already ASC by record_date, id

    # Compute delta vs previous snapshot
    enriched = []
    prev_amount = None
    for r in raw:
        delta = 0.0 if prev_amount is None else round(r["amount"] - prev_amount, 2)
        enriched.append({"id": r["id"], "record_date": r["record_date"], "amount": r["amount"], "delta": delta})
        prev_amount = r["amount"]

    # Monthly: last snapshot per month
    monthly_map = {}
    for r in enriched:
        month = r["record_date"][:7]
        monthly_map[month] = {"month": month, "final_balance": r["amount"]}
    monthly = sorted(monthly_map.values(), key=lambda x: x["month"])

    return jsonify({"rows": enriched, "monthly": monthly})


@app.route("/api/log/events")
def api_log_events():
    """Return the generic event_log (all entity types) with per-type monthly counts."""
    rows = rows_to_list(db.get_event_log(limit=2000))

    # Monthly aggregation: group by logged_at[:7] and entity_type
    monthly_map = {}
    for r in rows:
        month = r["logged_at"][:7]
        entry = monthly_map.setdefault(month, {"month": month, "event_count": 0, "by_type": {}})
        entry["event_count"] += 1
        entry["by_type"][r["entity_type"]] = entry["by_type"].get(r["entity_type"], 0) + 1
    monthly = sorted(monthly_map.values(), key=lambda x: x["month"])

    return jsonify({"rows": rows, "monthly": monthly})


# ═══════════════════════════════════════════════════════════════════════════════
#  ENTRY POINT
# ═══════════════════════════════════════════════════════════════════════════════


# ══════════════════════════════════════════════════════════════════
# REPORTS / EXPORT
# ══════════════════════════════════════════════════════════════════

def csv_cell(value):
    """Text that a spreadsheet would run as a formula gets a leading apostrophe.
    Numbers are left alone, so negative amounts stay numbers."""
    if isinstance(value, str) and value[:1] in ("=", "+", "-", "@", "\t", "\r", "\n"):
        return "'" + value
    return value


def generate_csv_response(filename, header, rows):
    si = io.StringIO()
    cw = csv.writer(si)
    if header:
        cw.writerow(header)
    cw.writerows([csv_cell(cell) for cell in row] for row in rows)
    return Response(
        "\ufeff" + si.getvalue(),   # the mark that makes Excel read Arabic correctly
        mimetype="text/csv",
        headers={"Content-Disposition": f"attachment; filename={filename}"}
    )

@app.route("/api/export/dashboard")
def export_dashboard():
    disc = db.get_discretionary_balance()
    savings_row = db.get_latest_balance("Savings_Account")
    savings = float(savings_row["amount"]) if savings_row else 0.0
    assets_total = db.get_total_asset_value()

    header = ["Metric", "Value"]
    rows = [
        ["Free to spend", disc.get("discretionary", 0)],
        ["Active Expenses", disc.get("amount_left_necessities", 0)],
        ["Loan Payments Due (in Active Expenses)", disc.get("monthly_loans", 0)],
        ["Loans Owed In Total", feature_loans.summary(db)["total_owed"]],
        *[[a["name"] + ("" if db.in_main_currency(a) else f" ({a['currency']})"), a["balance"]] for a in bank_summaries()],
        ["Cash", disc.get("cash_balance", 0)],
        ["Savings", savings],
        ["Savings Accounts (not in Free to spend)", _savings_apart(bank_summaries())],
        ["Certificates", feature_certificates.money_in(db)],
        ["Assets Total", assets_total],
        ["Card Statements (set aside)", disc.get("card_statements", 0)],
        ["CC Owed Now", disc.get("outstanding_cc", 0)],
        ["CC Amount on Hold", disc.get("cc_amount_on_hold", 0)],
        *[row for c in card_summaries() for row in (
            [f"{c['name']} Available", c["available"]],
            [f"{c['name']} Limit", c["credit_limit"]],
            [f"{c['name']} Next Cutoff", c["next_cutoff"]],
        ) if not c["unused"]],
        ["Receivables", disc.get("total_receivables", 0)],
        ["Payables", disc.get("total_payables", 0)]
    ]
    return generate_csv_response(f"dashboard_report_{today()}.csv", header, rows)

@app.route("/api/export/cc")
def export_cc():
    transactions = rows_to_list(db.get_all_transactions())
    header = ["ID", "Date", "Card", "Type", "Description", "Amount"]
    rows = [[t["id"], t["txn_date"], t["card_name"], t["txn_type"], t.get("description", ""), t["amount"]] for t in transactions]
    return generate_csv_response(f"credit_card_report_{today()}.csv", header, rows)

@app.route("/api/export/budget")
def export_budget():
    items = rows_to_list(db.get_all_budget_items())
    header = ["ID", "Category", "Description", "Allocated Amount", "Paid Amount", "Billing Day", "Checked", "Subscription"]
    rows = [[t["id"], t["category"], t.get("description", ""), t["amount"], t.get("paid_amount", 0.0), t["billing_day"], "Yes" if t["is_checked"] else "No", "Yes" if t["is_subscription"] else "No"] for t in items]
    return generate_csv_response(f"budget_report_{today()}.csv", header, rows)

@app.route("/api/export/debts")
def export_debts():
    txns = rows_to_list(db.get_all_debt_transactions())
    header = ["ID", "UID", "Name", "Date", "Type", "Amount", "Description"]
    rows = [[t["id"], t["uid"], t.get("full_name", ""), t["txn_date"], t["txn_type"], t["amount"], t.get("description", "")] for t in txns]
    return generate_csv_response(f"debts_report_{today()}.csv", header, rows)

@app.route("/api/export/donations")
def export_donations():
    donations = rows_to_list(db.get_all_donations())
    header = ["ID", "Date", "Description", "Amount"]
    rows = [[t["id"], t["donation_date"], t.get("description", ""), t["amount"]] for t in donations]
    return generate_csv_response(f"donations_report_{today()}.csv", header, rows)

@app.route("/api/export/bucketlist")
def export_bucketlist():
    items = rows_to_list(db.get_all_bucketlist_items())
    header = ["ID", "Name", "Type", "Target Amount", "Set Aside", "Planned Date", "Done"]
    rows = [[t["id"], t["item_name"], t["goal_type"], t["cost"], t["saved_amount"], t["planned_date"], "Yes" if t["is_acquired"] else "No"] for t in items]
    return generate_csv_response(f"bucket_list_report_{today()}.csv", header, rows)

@app.route("/api/export/savings")
def export_savings():
    """Savings balance history and the assets inventory. The backup fund is off
    record, so it is left out."""
    rows = [["Savings balance"], ["ID", "Date", "Amount"]]
    rows += [[r["id"], r["record_date"], r["amount"]] for r in db.get_savings_history()]
    rows += [[], ["Assets"], ["ID", "Name", "Quantity", "Unit", f"Value ({CUR})", "Date Added"]]
    rows += [[a["id"], a["asset_name"], a["quantity"], a["unit"], a["estimated_value_egp"],
              a["date_added"]] for a in db.get_all_assets()]
    return generate_csv_response(f"savings_assets_report_{today()}.csv", None, rows)

@app.route("/api/export/disclog")
def export_disclog():
    header = ["ID", "Timestamp", "Changed by", "Note", "Before", "After", "Change"]
    rows = [[t["id"], t["logged_at"], t["entity"], t["description"], t["balance_before"],
             t["balance_after"], round(t["balance_after"] - t["balance_before"], 2)]
            for t in rows_to_list(db.get_disc_log(limit=20000))]
    return generate_csv_response(f"free_to_spend_log_{today()}.csv", header, rows)


# Drafts were removed. The rows people wrote stay in the database; the Log page
# offers them once as a file (until "Hide").
DRAFTS_HIDDEN_SETTING = "drafts_offer_hidden"


@app.route("/drafts")
def drafts_page():
    return redirect(url_for("dashboard"))


def _drafts_to_offer() -> int:
    if db.get_setting(DRAFTS_HIDDEN_SETTING, ""):
        return 0
    return len(db.get_draft_transactions())


@app.route("/api/export/drafts")
def export_drafts():
    header = ["ID", "Date", "Description", "Label", "Note", "Amount"]
    rows = [[d["id"], d["txn_date"], d["description"], d["entity_label"], d["note"], d["amount"]]
            for d in db.get_draft_transactions()]
    return generate_csv_response(f"old_drafts_{today()}.csv", header, rows)


@app.route("/api/export/drafts/hide", methods=["POST"])
def api_drafts_hide():
    db.set_setting(DRAFTS_HIDDEN_SETTING, today())
    return jsonify({"ok": True})


# ══════════════════════════════════════════════════════════════════
# ACCOUNT / USERS / WORKSPACES
# ══════════════════════════════════════════════════════════════════

def _require_owner(workspace_id: int):
    """Return (workspace, None) if the current user owns it, else (None, error response)."""
    ws = auth.get_workspace(workspace_id)
    if not ws or not auth.is_member(workspace_id, g.user["id"]):
        return None, (jsonify({"ok": False, "error": "Not found"}), 404)
    if ws["owner_id"] != g.user["id"]:
        return None, (jsonify({"ok": False, "error": "Only the owner can do this"}), 403)
    return ws, None


def _new_workspace(owner_id: int, name: str) -> int:
    """Register a workspace and create its empty finance database file.
    Raises WorkspaceLimitReached, before any file exists."""
    os.makedirs(WORKSPACES_DIR, exist_ok=True)
    db_file = os.path.join(WORKSPACES_DIR, f"{uuid.uuid4().hex}.db")
    ws_id = auth.create_workspace(owner_id, name, db_file)
    try:
        _manager_for(db_file)   # creates the file and the full schema
    except Exception:
        auth.delete_workspace(ws_id)
        raise
    return ws_id


def _discard_workspace_file(db_file: str) -> None:
    """Move a workspace database into the _deleted folder. accounts_auth erases it
    from there after DELETED_KEEP_DAYS."""
    _close_manager(db_file)
    if os.path.abspath(db_file) == os.path.abspath(DB_PATH) or not os.path.exists(db_file):
        return
    os.makedirs(DELETED_DIR, exist_ok=True)
    stamp = datetime.now().strftime("%Y%m%d-%H%M%S")
    shutil.move(db_file, os.path.join(DELETED_DIR, f"{stamp}_{os.path.basename(db_file)}"))


@app.route("/api/account/themes")
def api_account_themes():
    custom = auth.list_user_themes(g.user["id"])
    presets = [{"ref": f"preset:{key}", **p} for key, p in themes.PRESETS.items()]
    return jsonify({
        "presets": presets,
        "custom": [{"ref": f"custom:{row['id']}", **dict(row)} for row in custom],
        "current": themes.resolve(g.user["theme"], custom),
    })


@app.route("/api/account/theme", methods=["POST"])
def api_account_set_theme():
    theme_ref = text_in(body().get("theme"), "theme")
    custom = auth.list_user_themes(g.user["id"])
    if not themes.theme_exists(theme_ref, custom):
        return jsonify({"ok": False, "error": "Unknown theme"}), 400
    auth.set_theme(g.user["id"], theme_ref)
    return jsonify({"ok": True, "theme": themes.resolve(theme_ref, custom)})


@app.route("/api/account/themes", methods=["POST"])
def api_account_add_theme():
    data = body()
    name = str(data.get("name") or "").strip()
    colors = data.get("colors")
    if not 1 <= len(name) <= 40:
        return jsonify({"ok": False, "error": "Name must be 1–40 characters"}), 400
    if not isinstance(colors, list) or len(colors) != 3:
        return jsonify({"ok": False, "error": "A theme needs exactly 3 colors"}), 400
    hexes = [themes.normalize_hex(c) for c in colors]
    if None in hexes:
        return jsonify({"ok": False, "error": "Colors must be hex like #1a2b3c"}), 400
    theme_id = auth.add_user_theme(g.user["id"], name, *hexes)
    theme_ref = f"custom:{theme_id}"
    auth.set_theme(g.user["id"], theme_ref)
    theme = themes.resolve(theme_ref, auth.list_user_themes(g.user["id"]))
    return jsonify({"ok": True, "id": theme_id, "theme": theme})


@app.route("/api/account/themes/<int:theme_id>", methods=["DELETE"])
def api_account_delete_theme(theme_id):
    auth.delete_user_theme(g.user["id"], theme_id)
    return jsonify({"ok": True})


@app.route("/api/account/nav", methods=["POST"])
def api_account_nav():
    pins = themes.valid_nav_pins(body().get("pins"))
    if pins is None:
        return jsonify({
            "ok": False,
            "error": f"Choose up to {themes.NAV_PINS_MAX - 1} pages of your own. Wallet, + and Menu always stay.",
        }), 400
    auth.set_nav_pins(g.user["id"], json.dumps(pins))
    return jsonify({"ok": True})


@app.route("/api/account/life-plan", methods=["POST"])
def api_account_life_plan():
    """Turn this person's Life plan on or off. Nothing is moved or deleted: off
    only stops new paychecks from feeding the backup fund and savings, and hides
    them; the balances and plan settings stay for when it is turned back on."""
    enabled = body().get("enabled")
    if not isinstance(enabled, bool):
        return jsonify({"ok": False, "error": "enabled must be true or false"}), 400
    auth.set_life_plan(g.user["id"], enabled)
    return jsonify({"ok": True, "enabled": enabled})


@app.route("/api/account/riba-view", methods=["POST"])
def api_account_riba_view():
    """Whether this person sees bank interest as riba. Only the wording and which debt goes
    first follow it: every figure stays the same."""
    enabled = body().get("enabled")
    if not isinstance(enabled, bool):
        return jsonify({"ok": False, "error": "enabled must be true or false"}), 400
    auth.set_riba_view(g.user["id"], enabled)
    return jsonify({"ok": True, "enabled": enabled})


@app.route("/api/workspaces")
def api_workspaces():
    active_id = g.workspace["id"] if g.workspace else None
    result = []
    for ws in rows_to_list(auth.list_workspaces_for(g.user["id"])):
        ws["active"] = ws["id"] == active_id
        ws["is_owner"] = ws["owner_id"] == g.user["id"]
        ws["members"] = rows_to_list(auth.list_members(ws["id"]))
        ws["invites"] = rows_to_list(auth.invites_sent(ws["id"])) if ws["is_owner"] else []
        result.append(ws)
    return jsonify(result)


@app.route("/api/workspaces", methods=["POST"])
def api_workspaces_add():
    data = body()
    name = text_in(data.get("name"), "name", TEXT_NAME) or f"Fresh – {today()}"
    if auth.workspace_limit(g.user) is not None:
        wait = auth.throttle([(f"ws-create:{g.user['id']}", 20, 3600, 3600, 86400)])
        if wait:
            return accounts_auth.too_many(wait)
    try:
        ws_id = _new_workspace(g.user["id"], name[:80])
    except WorkspaceLimitReached as full:
        return jsonify({"ok": False, "error": f"You have {full.owned} of {full.limit} databases. Delete one you "
                        "don't need, or ask the person who runs this server for more."}), 422
    auth.set_active_workspace(g.user["id"], ws_id)
    return jsonify({"ok": True, "id": ws_id})


@app.route("/api/workspaces/<int:ws_id>/switch", methods=["POST"])
def api_workspaces_switch(ws_id):
    if not auth.is_member(ws_id, g.user["id"]):
        return jsonify({"ok": False, "error": "You do not have access to this database"}), 403
    auth.set_active_workspace(g.user["id"], ws_id)
    return jsonify({"ok": True})


@app.route("/api/workspaces/<int:ws_id>", methods=["PUT"])
def api_workspaces_rename(ws_id):
    ws, error = _require_owner(ws_id)
    if error:
        return error
    name = text_in(body().get("name"), "name", TEXT_NAME)
    if not name:
        return jsonify({"ok": False, "error": "Name is required"}), 400
    auth.rename_workspace(ws_id, name[:80])
    return jsonify({"ok": True})


@app.route("/api/workspaces/<int:ws_id>", methods=["DELETE"])
def api_workspaces_delete(ws_id):
    ws, error = _require_owner(ws_id)
    if error:
        return error
    if os.path.abspath(ws["db_file"]) == os.path.abspath(DB_PATH):
        return jsonify({"ok": False, "error": "The Main database is shared with the desktop app and cannot be deleted"}), 400
    auth.delete_workspace(ws_id)
    _discard_workspace_file(ws["db_file"])
    return jsonify({"ok": True})


@app.route("/api/workspaces/<int:ws_id>/members/<int:user_id>", methods=["DELETE"])
def api_workspaces_unshare(ws_id, user_id):
    ws = auth.get_workspace(ws_id)
    if not ws or not auth.is_member(ws_id, g.user["id"]):
        return jsonify({"ok": False, "error": "Not found"}), 404
    # The owner can remove anyone; a member can only remove themselves (leave).
    if ws["owner_id"] != g.user["id"] and user_id != g.user["id"]:
        return jsonify({"ok": False, "error": "Only the owner can do this"}), 403
    if user_id == ws["owner_id"]:
        return jsonify({"ok": False, "error": "The owner cannot be removed"}), 400
    auth.remove_member(ws_id, user_id)
    return jsonify({"ok": True})


# ══════════════════════════════════════════════════════════════════
# FEATURE MODULES (features/*.py): see features/__init__.py
# ══════════════════════════════════════════════════════════════════
features.register_all(app, SimpleNamespace(
    db=db, auth=auth,
    helpers=SimpleNamespace(
        today=today, row_to_dict=row_to_dict, rows_to_list=rows_to_list,
        bank_summaries=bank_summaries, card_summaries=card_summaries,
        installments=lambda: installments_to_list(db.get_all_installments()),     # full_report
        generate_csv_response=generate_csv_response, csv_cell=csv_cell,
        # checking input: bad values raise InputError, answered as {"error": ...} 400
        InputError=InputError, body=body, amount_in=amount_in, whole_in=whole_in,
        text_in=text_in, day_in=day_in, not_found=not_found,
        fx_arrived=_fx_arrived, life_plan_on=_life_plan_on,
        bank_has_interest=_bank_has_interest, bank_figure_since=_bank_figure_since,   # certificates
        page_context=inject_account,   # mobile
        next_month_plan=_next_month_plan, next_month_period=_next_month_period, scheduled_pay_date=_scheduled_pay_date,   # moods
        atomic=atomic, pay_day_changed=_sync_card_hold_log,   # paydays
        person_named=_person_named, add_person=_add_person, record_debt=_record_debt, drop_debt=_drop_debt,   # shared_debts
    ),
    files=SimpleNamespace(   # used by accounts_auth
        data_dir=DATA_DIR, main_db=DB_PATH, auth_db=AUTH_DB_PATH, secret_key=SECRET_KEY_PATH,
        workspaces_dir=WORKSPACES_DIR, deleted_dir=DELETED_DIR,
        new_workspace=_new_workspace, discard=_discard_workspace_file, require_owner=_require_owner,
    ),
))


if __name__ == "__main__":
    accounts_auth.serve(app)
