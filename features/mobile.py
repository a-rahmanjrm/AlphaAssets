"""Phone and watch apps: changes that are safe to send twice, and small answers for
widgets and watches. Nothing here works out money: every figure comes from the functions
the pages use. Signing in and up lives in accounts_auth.py, next to the web pages for it."""
import hashlib
import json
import os
import re
import time
from datetime import datetime
from html.parser import HTMLParser

from flask import Response, current_app, g, jsonify, request

import themes
from features import accounts_auth, alerts, moods

KEY_RE = re.compile(r"[A-Za-z0-9_-]{16,64}")
KEEP_SECONDS = 7 * 86400
RUNNING_SECONDS = 120
COLOR_SETS = ("blue", "green", "mono")
# Passwords, keys and codes go through these: nothing about them is kept, so a repeat simply runs again.
NOT_KEPT = ("/api/account/", "/api/users", "/api/invites", "/api/mobile/", "/api/bank-sms/token")


def _sha(text) -> str:
    return hashlib.sha256(text if isinstance(text, bytes) else text.encode()).hexdigest()


class _Words(HTMLParser):
    """The text of a legal page as headings, paragraphs and list items, so the app shows
    the page's own words without a browser. A paragraph with only links is left out."""
    KINDS = {"h2": "heading", "p": "text", "li": "item"}

    def __init__(self, page: str):
        super().__init__()
        self.blocks: list[dict] = []
        self.divs: list[bool] = []       # the card's <div>s, True = written right to left
        self.block = None
        self.bold = self.link = self.own_words = False
        self.feed(page)

    def handle_starttag(self, tag, attrs):
        attrs = dict(attrs)
        if tag == "div" and (self.divs or "legal" in (attrs.get("class") or "").split()):
            self.divs.append(attrs.get("dir") == "rtl")
        elif self.divs and tag in self.KINDS:
            self.block = {"kind": self.KINDS[tag], "rtl": any(self.divs), "parts": []}
            self.own_words = False
        elif tag == "strong":
            self.bold = True
        elif tag == "a":
            self.link = True

    def handle_data(self, data):
        if self.block is None:
            return
        parts, text = self.block["parts"], re.sub(r"\s+", " ", data)
        if not parts or parts[-1]["text"].endswith(" "):
            text = text.lstrip()
        if text:
            parts.append({"text": text, "bold": self.bold})
        self.own_words |= not self.link and any(c.isalnum() for c in text)

    def handle_endtag(self, tag):
        if tag == "div" and self.divs:
            self.divs.pop()
        elif self.block is not None and tag in self.KINDS:
            if self.block["parts"] and self.own_words:
                self.block["parts"][-1]["text"] = self.block["parts"][-1]["text"].rstrip()
                self.blocks.append(self.block)
            self.block = None
        elif tag == "strong":
            self.bold = False
        elif tag == "a":
            self.link = False


def migrate(conn) -> None:
    conn.execute("CREATE TABLE IF NOT EXISTS sent_changes (key TEXT PRIMARY KEY, what TEXT NOT NULL,"
                 " started_at INTEGER NOT NULL, status INTEGER, answer TEXT)")


def register(app, ctx) -> None:
    db, auth, helpers = ctx.db, ctx.auth, ctx.helpers

    def refuse(message, code, status=422):
        return jsonify({"ok": False, "error": message, "code": code}), status

    @app.before_request
    def repeated_change():
        key = request.headers.get("Idempotency-Key", "")
        if (not key or g.get("workspace") is None or request.method in ("GET", "HEAD", "OPTIONS")
                or request.path.startswith(NOT_KEPT)):
            return None
        if not KEY_RE.fullmatch(key):
            return refuse("Bad Idempotency-Key", "bad_key", 400)
        what = _sha(f"{g.user['id']} {request.method} {request.full_path}\n".encode() + request.get_data())
        now = int(time.time())
        with db.transaction():
            row = db._execute("SELECT * FROM sent_changes WHERE key = ?", (key,), fetch="one")
            if row is None:
                db._execute("DELETE FROM sent_changes WHERE started_at < ?", (now - KEEP_SECONDS,))
                db._execute("INSERT INTO sent_changes (key, what, started_at) VALUES (?, ?, ?)", (key, what, now))
                g.change_key = key
                return None
        if row["what"] != what:
            return refuse("This id was already used for another change", "key_reused")
        if row["status"] is not None:
            return Response(row["answer"], row["status"], {"Idempotent-Replay": "1"}, mimetype="application/json")
        if now - row["started_at"] < RUNNING_SECONDS:
            return refuse("This change is still being saved. Try again in a moment.", "still_saving", 503)
        return refuse("This may already be saved. Check the list before adding it again.", "outcome_unknown")

    @app.after_request
    def remember_answer(response):
        key = g.pop("change_key", None)
        if key:
            if 200 <= response.status_code < 300 and response.is_json:
                db._execute("UPDATE sent_changes SET status = ?, answer = ? WHERE key = ?",
                            (response.status_code, response.get_data(as_text=True), key))
            else:   # refused: nothing was saved, so the same change may be tried again
                db._execute("DELETE FROM sent_changes WHERE key = ?", (key,))
        return response

    @app.after_request
    def nothing_new(response):
        """A phone keeps the answers it has. One that is still the same goes as "304", without a body."""
        if (request.method == "GET" and response.status_code == 200 and response.is_json
                and request.headers.get("Authorization") and "ETag" not in response.headers):
            response.add_etag()
            response.make_conditional(request)
        return response

    @app.route("/api/mobile/welcome")
    def api_mobile_welcome():
        """For someone who isn't signed in: this is an AlphaAssets server, its rules for
        names and passwords, and its privacy policy and terms."""
        page = current_app.view_functions
        return jsonify({
            "app": "AlphaAssets", "contact": os.environ.get("WFA_CONTACT", "").strip(),
            "username_rules": accounts_auth.USERNAME_RULES, "password_rules": accounts_auth.PASSWORD_RULES,
            "password_min": accounts_auth.PASSWORD_MIN, "terms_version": accounts_auth.TERMS_VERSION,
            "privacy": _Words(page["privacy"]()).blocks, "terms": _Words(page["terms"]()).blocks,
        })

    @app.route("/api/mobile/look", methods=["PUT"])
    def api_mobile_look():
        """The app's colors this person chose, so their tablet and watch follow their phone:
        one of the sets, or two or three colors of their own (cards, buttons, background)."""
        body = request.get_json(silent=True)
        body = body if isinstance(body, dict) else {}
        look, colors = {"set": body.get("set")}, body.get("colors")
        if look["set"] == "own":
            look["colors"] = [themes.normalize_hex(c) for c in colors] if isinstance(colors, list) else []
            if not 2 <= len(look["colors"]) <= 3 or None in look["colors"]:
                return refuse("Choose two or three colors", "bad_colors", 400)
        elif look["set"] not in COLOR_SETS:
            return refuse("Choose one of the color sets", "bad_colors", 400)
        auth.set_app_look(g.user["id"], json.dumps(look))
        return jsonify({"ok": True, "look": look})

    @app.route("/api/mobile/start")
    def api_mobile_start():
        """What the app needs before its first screen. Works without a database too."""
        page, user, ws = helpers.page_context(), g.user, g.workspace
        return jsonify({
            "today": helpers.today(), "user": {k: user[k] for k in ("id", "username", "role")},
            "phone": accounts_auth.phone_of(auth, user),
            "workspace": {"id": ws["id"], "name": ws["name"], "shared_by": page["shared_by"]} if ws else None,
            "workspaces": [{"id": w["id"], "name": w["name"]} for w in auth.list_workspaces_for(user["id"])],
            "theme": page["theme"], "look": json.loads(user["app_look"] or "null"),
            "life_plan": page["life_plan"], "marriage_plan": page["marriage_plan"],
            "riba_view": page["riba_view"], "riba_asked": page["riba_asked"], "language": user["language"],
            "main_currency": page["CUR"],
            "nav": {"pins": page["nav_pins"],
                    "groups": [{"name": name, "pages": [{"key": i[0], "path": i[1], "label": i[2]} for i in items]}
                               for name, items in page["nav_groups"]]},
            "recovery_codes_left": auth.recovery_codes_left(user["id"]),
            "two_step": {"on": bool(user["totp_secret"]), "everyone": auth.two_step_for_all(),
                         "must": accounts_auth.must_use_two_step(user, auth.two_step_for_all())},
        })

    @app.route("/api/mobile/summary")
    def api_mobile_summary():
        if g.workspace is None:
            return refuse("no_workspace", "no_workspace", 409)
        with db.transaction():
            disc = db.get_discretionary_balance()
            figures = moods.figures(db, disc, db.get_disc_breakdown()) or {}
        manager = db._get_current_object()
        top = alerts.open_alerts(manager)[:1]
        bills, enjoy = figures.get("bills") or {}, figures.get("enjoy") or {}
        data = {
            "workspace": {"id": g.workspace["id"], "name": g.workspace["name"]},
            # No figure while a bank message waits for the person.
            "free": None if manager.count_pending_bank_messages() else disc["discretionary"],
            "to_confirm": manager.count_pending_bank_messages(),
            "bills": {"left": bills.get("total"), "count": bills.get("count"), "done": bills.get("done"),
                      "next": [{k: i[k] for k in ("name", "amount", "due", "overdue", "kind")}
                               for i in bills.get("items", [])[:3]]},
            "enjoy": {k: None if manager.count_pending_bank_messages() else enjoy.get(k) for k in ("state", "today", "pool", "text")},
            "alerts": {"unread": alerts.unread_count(manager),
                       "top": {k: top[0][k] for k in ("id", "level", "title")} if top else None},
            "theme": themes.resolve(g.user["theme"], auth.list_user_themes(g.user["id"])),
        }
        tag = f'"{_sha(json.dumps([data, request.headers.get("X-Language")], sort_keys=True, default=str))[:20]}"'
        if request.headers.get("If-None-Match") == tag:
            return Response(status=304, headers={"ETag": tag})
        response = jsonify({"as_of": datetime.now().strftime("%Y-%m-%d %H:%M:%S"), **data})
        response.headers["ETag"] = tag
        return response
