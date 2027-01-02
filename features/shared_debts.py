"""Debts that two people of this server keep together.

Whoever writes an entry has it at once. The other person gets a question, and it counts for them only
after they say yes. Paying back, deleting and another pay-back day are asked the same way. What waits
between them lives in auth.db (debt_links, debt_entries); each person's database is only written while
that person is the one asking for it.

A link has two sides, 'a' (who connected) and 'b'. In an entry *giver* is the side that gave the money.
Nobody sees the other's list, name for them or balance: only the entries that were sent.

Also here: the day a debt is to be paid back (debt_transactions.due_date) and what is due (dues()).
"""
import time
from datetime import date, datetime, timedelta

from flask import g, has_request_context, jsonify

from features import looks, phones
from features.spending import InputError, json_body, json_errors
from money_words import CUR

FIRST_ALERT_ID = 1_000_000_000     # a question among the alerts: this + its id, so no real alert has it
SAME_DAYS = 7                      # the same amount this close is the same money
MAX_WAITING = 50                   # questions one person can leave with another
OTHER = {"a": "b", "b": "a"}
_auth = None                       # set by register(): alerts ask for this person's questions without a ctx


# ── small helpers ────────────────────────────────────────────────────────────

def _all(auth, sql, params=()) -> list[dict]:
    return [dict(r) for r in auth._execute(sql, params, fetch="all")]


def _one(auth, sql, params=()) -> dict | None:
    row = auth._execute(sql, params, fetch="one")
    return dict(row) if row else None


def _money(amount: float, code: str) -> str:
    return f"{code} {amount:,.2f}".removesuffix(".00")


def _day(day: str) -> str:
    d = date.fromisoformat(day)
    return f"{d.day} {d:%b}" + (f" {d.year}" if d.year != date.today().year else "")


def _near(a: str, b: str) -> bool:
    return abs((date.fromisoformat(a[:10]) - date.fromisoformat(b[:10])).days) <= SAME_DAYS


def _cents(amount: float) -> int:
    return round(amount * 100)


# ── who shares what ──────────────────────────────────────────────────────────

def link_of(auth, ws: int, uid: str) -> dict | None:
    """The link behind this person in this database, with *side*: which of the two is here."""
    row = _one(auth, "SELECT *, CASE WHEN a_ws = ? AND a_uid = ? THEN 'a' ELSE 'b' END AS side FROM debt_links"
                     " WHERE blocked_by = '' AND ((a_ws = ? AND a_uid = ?) OR (b_ws = ? AND b_uid = ?))",
               (ws, uid, ws, uid, ws, uid))
    return row


def _entries(auth, link: dict) -> list[dict]:
    return _all(auth, "SELECT * FROM debt_entries WHERE link_id = ? ORDER BY id", (link["id"],))


def _update(auth, entry_id: int, **values) -> None:
    auth._execute(f"UPDATE debt_entries SET {', '.join(f'{k} = ?' for k in values)} WHERE id = ?", (*values.values(), entry_id))


def _ask(what: str, side: str) -> dict:
    """The columns that put a question to the other side. A new question is news again."""
    return {"ask": what, "ask_by": side, "asked_at": int(time.time()), "read_at": None, "told_at": None, "quiet_until": 0}


def _shared(entries: list[dict], side: str) -> float:
    """What these entries add up to on this side: + is owed to them. Only what counts there."""
    return round(sum(e[f"{side}_amount"] * (1 if e["giver"] == side else -1) for e in entries
                     if e["state"] in ("waiting", "agreed") and e[f"{side}_amount"] is not None), 2)


def _lone_row(db, uid: str, rest: float, entries: list[dict], side: str) -> dict | None:
    """When one entry alone makes up what hasn't been asked, it is asked as itself, with its day and note."""
    known = {e[f"{side}_row"] for e in entries if e["state"] in ("waiting", "agreed")}
    fits = [r for r in db.get_debt_transactions_for(uid) if r["id"] not in known
            and _cents(r["amount"]) == _cents(abs(rest)) and (r["txn_type"] == "Gave") == (rest > 0)]
    return dict(fits[0]) if len(fits) == 1 else None


def _send(auth, db, link: dict, *, kind: str, gave: bool, amount: float, day: str, note="", due="", row=None) -> bool:
    """Leaves an entry with the other side. False when too many already wait there."""
    side = link["side"]
    waiting = _one(auth, "SELECT COUNT(*) AS n FROM debt_entries WHERE link_id = ? AND ask != '' AND ask_by = ?", (link["id"], side))["n"]
    if waiting >= MAX_WAITING:
        return False
    values = {"link_id": link["id"], "giver": side if gave else OTHER[side], "kind": kind, "amount": amount,
              "currency": db.main_currency(), "day": day, "note": note, "due": due, f"{side}_row": row, f"{side}_amount": amount,
              **_ask("new", side)}
    auth._execute(f"INSERT INTO debt_entries ({', '.join(values)}) VALUES ({', '.join('?' * len(values))})", tuple(values.values()))
    return True


def _send_rest(auth, db, link: dict, uid: str) -> float:
    """Asks about everything that is open between them and was never asked. Returns that amount."""
    entries, side = _entries(auth, link), link["side"]
    rest = round(db.get_person_balance(uid) - _shared(entries, side), 2)
    if not _cents(rest):
        return 0.0
    row = _lone_row(db, uid, rest, entries, side)
    if row:       # after a no it is asked again as the same entry, not as a second one
        auth._execute(f"DELETE FROM debt_entries WHERE link_id = ? AND {side}_row = ?", (link["id"], row["id"]))
        sent = _send(auth, db, link, kind="debt", gave=rest > 0, amount=row["amount"], day=row["txn_date"], note=row["description"] or "",
                     due=row["due_date"], row=row["id"])
    else:
        days = [d["due"] for d in dues(db, uid) if d["owed_to_me"] == (rest > 0)]
        sent = _send(auth, db, link, kind="rest", gave=rest > 0, amount=abs(rest), day=date.today().isoformat(), due=min(days, default=""))
    if not sent:
        raise InputError("They already have many questions from you. Wait until they answer some.")
    return abs(rest)


# ── called by the debts routes in app.py, inside their transaction ───────────

def after_entry(auth, db, ws: int, uid: str, *, row: int, kind: str, gave: bool, amount: float, day: str, note="", due="") -> str:
    """The user wrote an entry: "asked" when the other person gets a question about it, "agreed" when it
    answers one of theirs, "" when this person isn't connected."""
    link = link_of(auth, ws, uid)
    if not link:
        return ""
    side = link["side"]
    for e in _entries(auth, link):
        if (e["ask"] == "new" and e["ask_by"] != side and e["kind"] != "rest" and e["giver"] == (side if gave else OTHER[side])
                and _cents(e["amount"]) == _cents(amount) and e["currency"] == db.main_currency() and _near(e["day"], day)):
            _update(auth, e["id"], state="agreed", ask="", **{f"{side}_row": row, f"{side}_amount": amount})
            return "agreed"
    return "asked" if _send(auth, db, link, kind=kind, gave=gave, amount=amount, day=day, note=note, due=due, row=row) else ""


def _entry_of(auth, ws: int, row: int) -> dict | None:
    """The shared entry behind a row of this database, with the side that is here."""
    return _one(auth, "SELECT e.*, CASE WHEN l.a_ws = ? AND e.a_row = ? THEN 'a' ELSE 'b' END AS side, l.blocked_by"
                      " FROM debt_entries e JOIN debt_links l ON l.id = e.link_id"
                      " WHERE (l.a_ws = ? AND e.a_row = ?) OR (l.b_ws = ? AND e.b_row = ?)", (ws, row, ws, row, ws, row))


def after_delete(auth, ws: int, row: int) -> None:
    """The user deleted a row. What the other person has on their list is theirs, so they are only told."""
    e = _entry_of(auth, ws, row)
    if not e:
        return
    side = e["side"]
    if e["state"] != "agreed" or e["blocked_by"]:     # never confirmed, or already gone on the other side
        auth._execute("DELETE FROM debt_entries WHERE id = ?", (e["id"],))
        return
    _update(auth, e["id"], state="closed", **{f"{side}_row": None, f"{side}_amount": None}, **_ask("delete", side))


def after_person_gone(auth, ws: int, uid: str) -> None:
    """The person was deleted from this database, and their code can be given to someone else."""
    auth._execute("DELETE FROM debt_links WHERE (a_ws = ? AND a_uid = ?) OR (b_ws = ? AND b_uid = ?)", (ws, uid, ws, uid))


def after_due(auth, ws: int, row: int, due: str) -> None:
    e = _entry_of(auth, ws, row)
    if not e or e["blocked_by"] or e["state"] not in ("waiting", "agreed"):
        return
    side = e["side"]
    if e["state"] == "waiting":
        _update(auth, e["id"], due=due)
    elif due == e["due"]:
        if e["ask"] == "due" and e["ask_by"] == side:     # back to what both had
            _update(auth, e["id"], ask="")
    elif e["ask"] == "due" and e["ask_by"] != side and due == e["ask_due"]:
        _update(auth, e["id"], ask="", due=due)
    else:
        _update(auth, e["id"], ask_due=due, **_ask("due", side))


# ── what is due ──────────────────────────────────────────────────────────────

def _open_account(rows: list[dict]) -> list[dict]:
    """The entries since nothing was open between the two: what was paid back before that is over."""
    rows, balance, start = sorted(rows, key=lambda r: (r["txn_date"], r["id"])), 0, 0
    for i, r in enumerate(rows, 1):
        balance += _cents(r["amount"]) if r["txn_type"] == "Gave" else -_cents(r["amount"])
        start = start if balance else i
    return rows[start:]


def dues(db, uid: str = "") -> list[dict]:
    """Debts with a day to pay them back that are still open, the nearest first. What was paid back is
    taken off the nearest day first, since a repayment isn't tied to one entry."""
    rows = [dict(r) for r in db._execute(
        "SELECT t.id, t.uid, t.txn_type, t.amount, t.txn_date, t.due_date, p.full_name FROM debt_transactions t"
        " JOIN persons p ON p.uid = t.uid WHERE t.uid IN (SELECT uid FROM debt_transactions WHERE due_date != '')"
        " AND (? = '' OR t.uid = ?)", (uid, uid), fetch="all")]
    people: dict[str, list[dict]] = {}
    for r in rows:
        people.setdefault(r["uid"], []).append(r)
    out = []
    for person, every in people.items():
        theirs = _open_account(every)
        balance = _cents(sum(r["amount"] if r["txn_type"] == "Gave" else -r["amount"] for r in theirs))
        if not balance:
            continue
        way = "Gave" if balance > 0 else "Got"
        open_side = sorted((r for r in theirs if r["txn_type"] == way), key=lambda r: (r["due_date"] or "9999", r["txn_date"], r["id"]))
        paid = sum(_cents(r["amount"]) for r in open_side) - abs(balance)
        for r in open_side:
            off = min(paid, _cents(r["amount"]))
            paid -= off
            left = _cents(r["amount"]) - off
            if left > 0 and r["due_date"]:
                out.append({"id": r["id"], "uid": person, "name": r["full_name"], "due": r["due_date"], "left": left / 100,
                            "owed_to_me": balance > 0})
    return sorted(out, key=lambda d: (d["due"], d["id"]))


# ── the questions waiting for someone ────────────────────────────────────────

_MINE = ("SELECT e.*, l.a_user, l.a_ws, l.a_uid, l.b_user, l.b_ws, l.b_uid, l.blocked_by, u.username, u.phone, u.phone_confirmed,"
         " CASE WHEN e.ask_by = 'a' THEN 'b' ELSE 'a' END AS side"
         " FROM debt_entries e JOIN debt_links l ON l.id = e.link_id"
         " JOIN users u ON u.id = CASE WHEN e.ask_by = 'a' THEN l.a_user ELSE l.b_user END"
         " WHERE e.ask != '' AND ((e.ask_by = 'b' AND l.a_user = ?) OR (e.ask_by = 'a' AND l.b_user = ?))")


def questions(auth, user_id: int) -> list[dict]:
    return _all(auth, _MINE + " ORDER BY e.asked_at DESC, e.id DESC", (user_id, user_id))


def _sentence(e: dict) -> str:
    """What the other person says, about them as "they"."""
    amount = _money(e["amount"], e["currency"])
    mine = e["giver"] == e["side"]          # I am the one who gave
    if e["ask"] == "new":
        return {
            ("debt", False): f"They say they gave you {amount}, so you owe it to them.",
            ("debt", True): f"They say you gave them {amount}, so they owe it to you.",
            ("paid", False): f"They say they paid you back {amount}.",
            ("paid", True): f"They say you paid them back {amount}.",
            ("rest", False): f"They say you owe them {amount} in all.",
            ("rest", True): f"They say they owe you {amount} in all.",
        }[(e["kind"], mine)]
    if e["ask"] == "declined":
        return f"They said no to {amount}. It still counts on your side."
    if e["ask"] == "delete":
        return f"They deleted {amount} from their list."
    if e["ask"] == "due":
        return (f"They want {amount} to be paid back by {_day(e['ask_due'])}." if e["ask_due"]
                else f"They took away the day to pay back {amount}.")
    return f"They keep their own day for {amount}."


def _headline(e: dict) -> str:
    who, amount = e["username"], _money(e["amount"], e["currency"])
    return {"new": f"{who} asks you to confirm {amount}", "declined": f"{who} said no to {amount}",
            "delete": f"{who} deleted {amount} from your debts", "due": f"{who} chose a day for {amount}",
            "due_no": f"{who} keeps their own day for {amount}"}[e["ask"]]


def _details(e: dict) -> str:
    return " · ".join(p for p in (_day(e["day"]), f"Due {_day(e['due'])}" if e["due"] and e["ask"] == "new" else "") if p)


# ── among the alerts (features/alerts.py) ────────────────────────────────────

def _me() -> int | None:
    user = g.get("user") if has_request_context() else None
    return user["id"] if user and _auth else None


def _as_alert(e: dict) -> dict:
    stamp = lambda t: datetime.fromtimestamp(t).strftime("%Y-%m-%d %H:%M:%S") if t else ""     # noqa: E731
    return {"id": FIRST_ALERT_ID + e["id"], "level": "warning", "title": _headline(e), "text": _sentence(e), "href": "/debts",
            "created_at": stamp(e["asked_at"]), "snoozed_until": stamp(e["quiet_until"]) if e["quiet_until"] > time.time() else "",
            "resolved_at": "", "read": bool(e["read_at"])}


def as_alerts(snoozed: bool = False) -> list[dict]:
    """This person's questions in the shape of alerts, whichever database is open."""
    me = _me()
    return [a for a in map(_as_alert, questions(_auth, me)) if bool(a["snoozed_until"]) == snoozed] if me else []


def for_phone() -> list[dict]:
    """The ones no phone has shown yet, and marks them shown."""
    me = _me()
    news = [e for e in questions(_auth, me) if not e["told_at"] and not e["read_at"] and e["quiet_until"] <= time.time()] if me else []
    for e in news:
        _update(_auth, e["id"], told_at=int(time.time()))
    return [_as_alert(e) for e in news]


def mark_alert(alert_id: int, **values) -> bool:
    """False when that question isn't there any more, or isn't this person's."""
    entry_id = alert_id - FIRST_ALERT_ID
    if entry_id <= 0 or not any(e["id"] == entry_id for e in questions(_auth, _me() or 0)):
        return False
    _update(_auth, entry_id, **values)
    return True


def everything(auth, user_id: int) -> list[dict]:
    """For the download of a person's data."""
    return _all(auth, "SELECT u.username AS other, e.giver = CASE WHEN l.a_user = ? THEN 'a' ELSE 'b' END AS i_gave, e.kind, e.amount,"
                      " e.currency, e.day, e.note, e.due, e.state FROM debt_entries e JOIN debt_links l ON l.id = e.link_id"
                      " JOIN users u ON u.id = CASE WHEN l.a_user = ? THEN l.b_user ELSE l.a_user END"
                      " WHERE l.a_user = ? OR l.b_user = ? ORDER BY e.id", (user_id,) * 4)


# ── on the Debts page ────────────────────────────────────────────────────────

def add_to_people(auth, db, ws: int, people: list[dict]) -> list[dict]:
    """The rows of /api/persons with who they are here, what is due next and the day of the newest entry."""
    links = _all(auth, "SELECT l.*, u.username, CASE WHEN l.a_ws = ? THEN 'a' ELSE 'b' END AS side,"
                       " (SELECT COUNT(*) FROM debt_entries e WHERE e.link_id = l.id AND e.ask = 'new'"
                       "   AND e.ask_by = CASE WHEN l.a_ws = ? THEN 'a' ELSE 'b' END) AS waiting"
                       " FROM debt_links l JOIN users u ON u.id = CASE WHEN l.a_ws = ? THEN l.b_user ELSE l.a_user END"
                       " WHERE l.blocked_by = '' AND (l.a_ws = ? OR l.b_ws = ?)", (ws,) * 5)
    known = {l[f"{l['side']}_uid"]: l for l in links}
    nearest: dict[str, dict] = {}
    for d in dues(db):
        nearest.setdefault(d["uid"], d)
    last = {r["uid"]: r["day"] for r in _all(db, "SELECT uid, MAX(substr(txn_date, 1, 10)) AS day FROM debt_transactions GROUP BY uid")}
    for p in people:
        p["last_day"] = last.get(p["uid"], "")
        p["phone_shown"] = phones.show(p["phone"])
        link, due = known.get(p["uid"]), nearest.get(p["uid"])
        p["user"] = {"username": link["username"], "waiting": link["waiting"]} if link else None
        p["next_due"] = {"day": due["due"], "amount": due["left"], "owed_to_me": due["owed_to_me"]} if due else None
    return people


def of_person(auth, db, ws: int, uid: str, rows: list[dict]) -> dict | None:
    """How far the two are with each other, and what each of *rows* is to the other person: adds
    `shared` ('' | waiting | agreed | declined | closed) and `due_ask` to them."""
    for r in rows:
        r["shared"], r["due_ask"] = "", ""
    link = link_of(auth, ws, uid)
    if not link:
        return None
    side, entries = link["side"], _entries(auth, link)
    by_row = {e[f"{side}_row"]: e for e in entries if e[f"{side}_row"]}
    for r in rows:
        e = by_row.get(r["id"])
        if e:
            r["shared"] = e["state"]
            r["due_ask"] = "waiting" if e["ask"] == "due" and e["ask_by"] == side else ""
    other = auth.get_user(link[f"{OTHER[side]}_user"])
    return {"username": other["username"], "phone": phones.show(other["phone"]) if other["phone_confirmed"] else "",
            "agreed": _shared([e for e in entries if e["state"] == "agreed"], side),
            "waiting": _shared([e for e in entries if e["state"] == "waiting"], side),
            "rest": round(db.get_person_balance(uid) - _shared(entries, side), 2)}


# ── finding people ───────────────────────────────────────────────────────────

def look_up(auth, who) -> dict | None:
    """Someone who can be asked here, by username or confirmed number. Never the user themself."""
    text = who.strip() if isinstance(who, str) else ""
    found = auth.find_person(text.lower().lstrip("@")[:64], phones.parse(text, g.user["phone"] or ""))
    if not found or found["id"] == g.user["id"]:
        return None
    blocked = _one(auth, "SELECT 1 FROM debt_links WHERE (a_user = ? AND b_user = ? AND blocked_by = 'b')"
                         " OR (b_user = ? AND a_user = ? AND blocked_by = 'a')", (g.user["id"], found["id"]) * 2)
    return None if blocked else dict(found)


def _too_often(auth) -> int:
    """Looking for people has a limit, so nobody can try out who is here. The seconds to wait."""
    return auth.throttle([(f"find:{g.user['id']}", 30, 60, 3600, 3600)])


def match_of(auth, db, uid: str) -> dict | None:
    """Whether someone just saved with a number is on this server, to offer asking them."""
    person = db.get_person(uid)
    if not person or not person["phone"] or not g.user["phone"] or link_of(auth, g.workspace["id"], person["uid"]) or _too_often(auth):
        return None
    found = look_up(auth, person["phone"])
    return {"username": found["username"]} if found and not auth.is_member(g.workspace["id"], found["id"]) else None


def number_in(text) -> str:
    """A phone number as it is kept, "" for none."""
    if text not in (None, "") and not isinstance(text, str):
        raise InputError(phones.RULE)
    number = phones.parse(text, g.user["phone"] or "")
    if text and text.strip() and not number:
        raise InputError(phones.RULE)
    return number


# ── routes ───────────────────────────────────────────────────────────────────

def register(app, ctx) -> None:
    global _auth
    db, auth, helpers = ctx.db, ctx.auth, ctx.helpers
    _auth = auth

    def refuse(message: str, code: str, status: int = 409, **more):
        return jsonify({"ok": False, "error": message, "code": code, **more}), status

    def person_or_error(uid: str) -> dict:
        person = helpers.row_to_dict(db.get_person(uid))
        if not person:
            raise InputError("This person no longer exists")
        return person

    # ── finding and connecting ──

    @app.route("/api/people/find", methods=["POST"])
    @json_errors
    def api_people_find():
        """{who: a username or a phone number}. Exact only, and with a limit on tries, so nobody can list who is here."""
        from features import accounts_auth       # it imports this module
        who = json_body().get("who")
        if not isinstance(who, str) or not 3 <= len(who.strip()) <= 64:
            raise InputError("Type their username or phone number")
        wait = _too_often(auth)
        if wait:
            return accounts_auth.too_many(wait)
        found = look_up(auth, who)
        return jsonify({"ok": True, "found": {"username": found["username"], "confirmed": bool(found["phone_confirmed"])} if found else None})

    @app.route("/api/persons/<uid>/connect", methods=["POST"])
    @json_errors
    @helpers.atomic
    def api_person_connect(uid):
        """{who: a username}. From here on both keep the same debts. What is already open between them is asked first."""
        person, ws = person_or_error(uid), g.workspace["id"]
        if not g.user["phone"]:
            raise InputError("Add your own phone number first, on the Account page")
        wait = auth.throttle([(f"connect:{g.user['id']}", 20, 60, 3600, 3600)])
        if wait:
            raise InputError("Too many tries. Please wait a little and try again.")
        found = look_up(auth, json_body().get("who"))
        if not found:
            raise InputError("Nobody here can be found with that username or number")
        if auth.is_member(ws, found["id"]):
            raise InputError("They can open this database, so they see this debt already")
        if link_of(auth, ws, person["uid"]):
            raise InputError("This person is already connected")
        for other in _all(auth, "SELECT * FROM debt_links WHERE blocked_by = '' AND ((a_user = ? AND b_user = ?) OR (a_user = ? AND b_user = ?))",
                          (g.user["id"], found["id"], found["id"], g.user["id"])):
            if other["b_user"] == g.user["id"] and other["b_ws"] is None:
                raise InputError("They already asked you to confirm something. Answer that first, at the top of Debts.")
            if ws in (other["a_ws"], other["b_ws"]):
                raise InputError("You are already connected with them, under another name in your list")
        link_id = auth._execute("INSERT INTO debt_links (a_user, a_ws, a_uid, b_user, created_at) VALUES (?, ?, ?, ?, ?)",
                                (g.user["id"], ws, person["uid"], found["id"], int(time.time())))
        try:
            asked = _send_rest(auth, db, {**_one(auth, "SELECT * FROM debt_links WHERE id = ?", (link_id,)), "side": "a"}, person["uid"])
        except Exception:
            auth._execute("DELETE FROM debt_links WHERE id = ?", (link_id,))
            raise
        db.log_event("Person", "connected", entity_name=person["full_name"], description=f"As {found['username']}")
        return jsonify({"ok": True, "username": found["username"], "asked": asked})

    @app.route("/api/persons/<uid>/connect", methods=["DELETE"])
    @json_errors
    def api_person_disconnect(uid):
        """Both keep what is on their own list. Questions that wait are taken back."""
        person = person_or_error(uid)
        after_person_gone(auth, g.workspace["id"], person["uid"])
        db.log_event("Person", "disconnected", entity_name=person["full_name"])
        return jsonify({"ok": True})

    @app.route("/api/persons/<uid>/ask", methods=["POST"])
    @json_errors
    @helpers.atomic
    def api_person_ask(uid):
        """Asks about the part of the balance that was never asked, such as what came in by bank SMS."""
        person = person_or_error(uid)
        link = link_of(auth, g.workspace["id"], person["uid"])
        if not link:
            raise InputError("Connect with this person first")
        return jsonify({"ok": True, "asked": _send_rest(auth, db, link, person["uid"])})

    @app.route("/api/persons/<uid>", methods=["PUT"])
    @json_errors
    def api_person_edit(uid):
        """{full_name?, phone?, face?}: "" takes the number or the face away."""
        person, data = person_or_error(uid), json_body()
        if "full_name" in data:
            name = " ".join(helpers.text_in(data["full_name"], "name", 80, required=True).split())
            same = helpers.person_named(name)
            if same and same["uid"] != person["uid"]:
                raise InputError(f"{same['full_name']} is already in your list")
            db.update_person(person["uid"], name)
        if "phone" in data:
            db._execute("UPDATE persons SET phone = ? WHERE uid = ?", (number_in(data["phone"]), person["uid"]))
        if "face" in data:
            face = looks.face_in(data["face"])
            if face is None:
                raise InputError("This picture can't be used. Choose a smaller one")
            db._execute("UPDATE persons SET face = ? WHERE uid = ?", (face, person["uid"]))
        person = person_or_error(uid)
        return jsonify({"ok": True, "person": {**person, "phone_shown": phones.show(person["phone"])}})

    @app.route("/api/debt-transaction/<int:row_id>/due", methods=["PUT"])
    @json_errors
    @helpers.atomic
    def api_debt_due(row_id):
        """{due: "YYYY-MM-DD", or "" for none}."""
        row = db._execute("SELECT * FROM debt_transactions WHERE id = ?", (row_id,), fetch="one")
        if not row:
            raise InputError("This entry no longer exists")
        due = due_in(json_body().get("due"), row["txn_date"])
        db._execute("UPDATE debt_transactions SET due_date = ? WHERE id = ?", (due, row_id))
        after_due(auth, g.workspace["id"], row_id, due)
        return jsonify({"ok": True, "due": due})

    # ── questions and answers ──

    def view(e: dict) -> dict:
        """One question, with a guess who it is about in the open database and whether it is there already."""
        side, code = e["side"], db.main_currency()
        ws = home(e)
        here = ws is None or ws["id"] == g.workspace["id"]
        person = None
        if here:
            person = db.get_person(e[f"{side}_uid"]) if ws else None
            if person is None and e["ask"] == "new":
                number = e["phone"] if e["phone_confirmed"] else ""
                person = next((p for p in db.get_all_persons() if number and p["phone"] == number), None) or helpers.person_named(e["username"])
        return {
            "id": e["id"], "ask": e["ask"], "from": e["username"], "phone": phones.show(e["phone"]) if e["phone_confirmed"] else "",
            "text": _sentence(e), "detail": _details(e), "description": e["note"] if e["kind"] == "debt" else "", "kind": e["kind"], "amount": e["amount"], "currency": e["currency"],
            "i_gave": e["giver"] == side, "day": e["day"], "due": e["due"], "ask_due": e["ask_due"],
            "person": {"uid": person["uid"], "full_name": person["full_name"], "sure": bool(ws)} if person else None,
            "workspace": {"id": ws["id"], "name": ws["name"], "open": here} if ws else None,
            "own_amount": e["ask"] == "new" and here and e["currency"] != code, "my_currency": code,
            "has_row": e[f"{side}_row"] is not None, "there": bool(person and e["ask"] == "new" and row_like(e, person["uid"])),
            "first": e["ask"] == "new" and ws is None,
        }

    def home(e: dict):
        """This side's database, while the person can still open it."""
        ws_id = e[f"{e['side']}_ws"]
        return auth.get_workspace(ws_id) if ws_id and auth.is_member(ws_id, g.user["id"]) else None

    def row_like(e: dict, uid: str) -> dict | None:
        """An entry of their own about the same money, or for "in all" the whole balance."""
        gave = e["giver"] == e["side"]
        if e["currency"] != db.main_currency():
            return None
        if e["kind"] == "rest":
            return {"id": None} if _cents(db.get_person_balance(uid)) == _cents(e["amount"]) * (1 if gave else -1) else None
        taken = {r[f"{s}_row"] for r in _all(auth, "SELECT e.a_row, e.b_row FROM debt_entries e JOIN debt_links l ON l.id = e.link_id"
                                                   " WHERE l.a_ws = ? OR l.b_ws = ?", (g.workspace["id"],) * 2) for s in "ab"}
        return next((dict(r) for r in db.get_debt_transactions_for(uid) if r["id"] not in taken and _cents(r["amount"]) == _cents(e["amount"])
                     and (r["txn_type"] == "Gave") == gave and _near(r["txn_date"], e["day"])), None)

    @app.route("/api/debts/asks")
    def api_debt_asks():
        return jsonify({"asks": [view(e) for e in questions(auth, g.user["id"])]})

    @app.route("/api/debts/asks/<int:entry_id>", methods=["POST"])
    @json_errors
    @helpers.atomic
    def api_debt_answer(entry_id):
        """{yes: b}. For a new entry also who it is with (uid, or name for someone new), have: true when it is on
        their list already, amount when their main currency is another one; with no, block: true ends all of it."""
        data = json_body()
        yes = data.get("yes")
        if not isinstance(yes, bool):
            raise InputError("Answer yes or no")
        e = next((q for q in questions(auth, g.user["id"]) if q["id"] == entry_id), None)
        if not e:
            return refuse("This was already answered or taken back", "gone", 404)
        side, ws = e["side"], home(e)
        if ws and ws["id"] != g.workspace["id"]:
            return refuse("This is about another of your databases. Open that one first.", "other_database", workspace={"id": ws["id"], "name": ws["name"]})
        answer = {"new": confirm if yes else decline, "due": move if yes else keep_day}.get(e["ask"])
        if answer:
            return answer(e, side, ws, data)
        row = e[f"{side}_row"]
        if yes and row and ws and e["ask"] != "due_no":       # declined or deleted there: it goes here too
            helpers.drop_debt(row)
            row = None
        if row is None and e["ask"] != "due_no":
            auth._execute("DELETE FROM debt_entries WHERE id = ?", (e["id"],))
        else:
            _update(auth, e["id"], ask="")
        return jsonify({"ok": True})

    def still(e: dict, **values) -> None:
        """Writes the answer only if the question is still the same one: the other person may have
        taken it back this very moment. Raising undoes what was written here."""
        sets = ", ".join(f"{k} = ?" for k in values)
        with auth._transaction() as conn:
            done = conn.execute(f"UPDATE debt_entries SET {sets} WHERE id = ? AND ask = ? AND ask_by = ? AND asked_at = ?",
                                (*values.values(), e["id"], e["ask"], e["ask_by"], e["asked_at"])).rowcount
        if not done:
            raise InputError("They changed this a moment ago. Look at it again.")

    def confirm(e: dict, side: str, ws, data: dict):
        here = g.workspace["id"]
        if here == e[f"{OTHER[side]}_ws"]:
            return refuse("This database is where they keep it, so it is here already. Open a database of your own to answer.", "same_database")
        person = db.get_person(e[f"{side}_uid"]) if ws else None
        if person is None:
            uid = helpers.text_in(data.get("uid"), "person", 3).upper()
            if uid:
                person = person_or_error(uid)
            else:
                name = helpers.text_in(data.get("name"), "name", 80) or e["username"]
                person = helpers.person_named(name) or person_or_error(helpers.add_person(name))
            other = link_of(auth, here, person["uid"])
            if other and other["id"] != e["link_id"]:
                raise InputError("This person is already connected with someone else")
        uid, gave, code = person["uid"], e["giver"] == side, db.main_currency()
        have = data.get("have")
        if have not in (None, True, False):
            raise InputError("have must be true or false")
        amount = e["amount"] if e["currency"] == code else helpers.amount_in(data.get("amount"))
        if have:
            row = (row_like(e, uid) or {"id": None})["id"]
        else:
            row = helpers.record_debt(uid, "Gave" if gave else "Got", amount, e["day"], e["note"], e["due"])
        if e["phone_confirmed"] and not person["phone"]:
            db._execute("UPDATE persons SET phone = ? WHERE uid = ?", (e["phone"], uid))
        still(e, state="agreed", ask="", **{f"{side}_row": row, f"{side}_amount": amount})
        auth._execute(f"UPDATE debt_links SET {side}_ws = ?, {side}_uid = ? WHERE id = ?", (here, uid, e["link_id"]))
        return jsonify({"ok": True, "uid": uid, "full_name": person["full_name"], "balance": db.get_person_balance(uid)})

    def decline(e: dict, side: str, _ws, data: dict):
        still(e, state="declined", **_ask("declined", side))
        if data.get("block") is True:
            for other in _all(auth, "SELECT id FROM debt_entries WHERE link_id = ? AND ask = 'new' AND ask_by = ?", (e["link_id"], OTHER[side])):
                _update(auth, other["id"], state="declined", **_ask("declined", side))
            auth._execute("UPDATE debt_links SET blocked_by = ? WHERE id = ?", (side, e["link_id"]))
        return jsonify({"ok": True})

    def move(e: dict, side: str, ws, _data: dict):
        if e[f"{side}_row"] and ws:
            db._execute("UPDATE debt_transactions SET due_date = ? WHERE id = ?", (e["ask_due"], e[f"{side}_row"]))
        still(e, ask="", due=e["ask_due"])
        return jsonify({"ok": True})

    def keep_day(e: dict, side: str, _ws, _data: dict):
        still(e, **_ask("due_no", side))
        return jsonify({"ok": True})

    @app.route("/api/account/blocked")
    def api_account_blocked():
        """People this person doesn't want questions from."""
        return jsonify(_all(auth, "SELECT l.id, u.username FROM debt_links l JOIN users u"
                                  " ON u.id = CASE WHEN l.blocked_by = 'a' THEN l.b_user ELSE l.a_user END"
                                  " WHERE (l.blocked_by = 'a' AND l.a_user = ?) OR (l.blocked_by = 'b' AND l.b_user = ?)", (g.user["id"],) * 2))

    @app.route("/api/account/blocked/<int:link_id>", methods=["DELETE"])
    def api_account_unblock(link_id):
        """They can ask again, as if they never had: the old link is gone."""
        auth._execute("DELETE FROM debt_links WHERE id = ? AND ((blocked_by = 'a' AND a_user = ?) OR (blocked_by = 'b' AND b_user = ?))",
                      (link_id, g.user["id"], g.user["id"]))
        return jsonify({"ok": True})


def due_in(value, since: str) -> str:
    """A day to pay back: not before the money changed hands."""
    if value in (None, ""):
        return ""
    try:
        day = date.fromisoformat(value)
    except (TypeError, ValueError):
        raise InputError("Enter a valid day to pay it back") from None
    if day.isoformat() < since[:10]:
        raise InputError("The day to pay it back can't be before the debt itself")
    if day > date.today() + timedelta(days=366 * 50):
        raise InputError("Enter a valid day to pay it back")
    return day.isoformat()
