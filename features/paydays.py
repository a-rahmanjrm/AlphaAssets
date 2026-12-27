"""How the person is paid, and the month that follows from it: from one paycheck to the next.

Once a month: every paycheck is the main one. Several times: the person says which paycheck is the main
one, and only that one starts a month; the others add their share of donation and Life to it. Without a
main one, the month starts on a day the person picks. Nothing here changes before the person has
answered (`pay_times`): until then a month is a calendar month.

How it works and why: docs/modules/paydays.md
"""
import calendar
from datetime import date, timedelta

from flask import jsonify, render_template

NAV = ("paydays", "/paydays", "Paychecks",
       '<rect x="2" y="7" width="20" height="13" rx="2"/><path d="M8 7V5a1 1 0 0 1 1-1h6a1 1 0 0 1 1 1v2"/>'
       '<circle cx="12" cy="13.5" r="2.5"/>')

TIMES_SETTING = "pay_times"        # '' = never answered | once | many
SINCE_SETTING = "pay_since"        # the day it was answered: nothing before it starts a month by itself
ASK_SETTING = "pay_ask"            # 'later' = the person closed the question
MAX_SOURCES = 12
NEAR_DAYS = 15                     # a pay day this close to a recorded start is that same paycheck
WAIT_DAYS = 45                     # a paycheck later than this was not recorded: the pay days count then
SAME_CYCLE_DAYS = 20               # another paycheck this soon after the one that opened the month joins it


def migrate(conn) -> None:
    conn.executescript("""
        CREATE TABLE IF NOT EXISTS pay_sources (
            id       INTEGER PRIMARY KEY AUTOINCREMENT,
            name     TEXT    NOT NULL,
            day      INTEGER NOT NULL DEFAULT 0,      -- 0: it changes. The main one's day is the setting pay_day
            is_main  INTEGER NOT NULL DEFAULT 0,
            shares   INTEGER NOT NULL DEFAULT 1,      -- donation and Life are taken from it
            is_gone  INTEGER NOT NULL DEFAULT 0       -- removed, kept for the paychecks that name it
        );
        CREATE TABLE IF NOT EXISTS pay_cycles (       -- when each budget month really started
            period     TEXT    NOT NULL,              -- YYYY-MM, as in paycheck_runs.cycle_period
            how        TEXT    NOT NULL,              -- run: a paycheck | day: the chosen day
            started_on TEXT    NOT NULL,
            run_id     INTEGER,
            PRIMARY KEY (period, how)
        );
    """)
    have = {r[1] for r in conn.execute("PRAGMA table_info(paycheck_runs)")}
    for name, kind in (("source_id", "INTEGER"), ("is_side", "INTEGER NOT NULL DEFAULT 0")):
        if name not in have:
            conn.execute(f"ALTER TABLE paycheck_runs ADD COLUMN {name} {kind}")
    if "is_side" not in have:      # the months that paychecks opened before this table existed
        conn.execute("INSERT OR IGNORE INTO pay_cycles (period, how, started_on, run_id)"
                     " SELECT cycle_period, 'run', MIN(substr(created_at, 1, 10)), MIN(id) FROM paycheck_runs"
                     " WHERE status = 'applied' AND length(cycle_period) = 7 GROUP BY cycle_period")


# ── the answers ──────────────────────────────────────────────────────────────

def _all(db, sql: str, params=()) -> list[dict]:
    return [dict(r) for r in db._execute(sql, params, fetch="all")]


def times(db) -> str:
    value = db.get_setting(TIMES_SETTING, "")
    return value if value in ("once", "many") else ""


def answered(db) -> bool:
    return times(db) != ""


def sources(db) -> list[dict]:
    """The person's paychecks, the main one first."""
    rows = _all(db, "SELECT * FROM pay_sources WHERE is_gone = 0 ORDER BY is_main DESC, id")
    return [{"id": r["id"], "name": r["name"], "day": db.get_pay_day() if r["is_main"] else r["day"],
             "main": bool(r["is_main"]), "shares": bool(r["shares"])} for r in rows]


def by_day(db) -> bool:
    """The month starts on a day of its own: there are several paychecks and none is the main one."""
    return times(db) == "many" and not any(s["main"] for s in sources(db))


def find(db, source_id) -> dict | None:
    return next((s for s in sources(db) if s["id"] == source_id), None)


def brief(db) -> list[tuple[str, str]]:
    """What the menu says under Paychecks: how many there are, and what starts the month. The second of
    each pair is a name the person gave, which stays as it is in every language."""
    day = f"Day {db.get_pay_day()} of each month"
    if times(db) == "many":
        mine = sources(db)
        main = next((s["name"] for s in mine if s["main"]), None)
        return [(f"{len(mine)} paychecks", ""), ("Main:", main) if main else (day, "")]
    if times(db) == "once":
        return [("Once a month", ""), (day, "")]
    return [(day if db.get_setting("pay_day", "") else "Not set", "")]


def guess(db, account_id: int, today: date) -> dict | None:
    """Which paycheck this most likely is, for an app that doesn't ask: one that came to this account
    before, then the one whose day is nearest."""
    mine = sources(db) if times(db) == "many" else []
    here = {r["source_id"] for r in _all(
        db, "SELECT DISTINCT source_id FROM paycheck_runs WHERE account_id = ? AND source_id IS NOT NULL"
            " AND status != 'undone'", (account_id,))}

    def away(s: dict) -> int:
        if not s["day"]:
            return 16
        gap = abs(s["day"] - today.day)
        return min(gap, 30 - gap) if gap <= 30 else 0
    return min(mine, key=lambda s: (s["id"] not in here, away(s), not s["main"]), default=None)


def is_side(db, source: dict | None) -> bool:
    """A paycheck that never starts a month."""
    return times(db) == "many" and not (source and source["main"])


# ── when each month started ──────────────────────────────────────────────────

def opened(db, period: str) -> bool:
    """A paycheck, or the chosen day, has started this budget month."""
    return db._execute("SELECT 1 FROM pay_cycles WHERE period = ? LIMIT 1", (period,), fetch="one") is not None


def last_opening(db) -> date | None:
    """The day a paycheck last started a month."""
    row = db._execute("SELECT MAX(started_on) AS day FROM pay_cycles WHERE how = 'run'", fetch="one")
    return _day(row["day"] if row else None)


def note_start(db, period: str, day: date, how: str, run_id: int | None = None) -> None:
    db._execute("INSERT OR REPLACE INTO pay_cycles (period, how, started_on, run_id) VALUES (?, ?, ?, ?)",
                (period, how, day.isoformat(), run_id))


def forget_start(db, run_id: int) -> None:
    db._execute("DELETE FROM pay_cycles WHERE run_id = ?", (run_id,))


def _day(text) -> date | None:
    try:
        return date.fromisoformat((text or "")[:10])
    except ValueError:
        return None


def recorded(db) -> list[date]:
    """The days on which a month really started. A paycheck counts before the chosen day."""
    found: dict[str, date] = {}
    for row in _all(db, "SELECT period, started_on FROM pay_cycles ORDER BY how = 'run'"):   # the paycheck comes last, and stays
        if day := _day(row["started_on"]):
            found[row["period"]] = day
    return sorted(set(found.values()))


def _pay_day_in(year: int, month: int, pay_day: int) -> date:
    return date(year, month, min(pay_day, calendar.monthrange(year, month)[1]))


def _pay_days(pay_day: int, first: date, last: date) -> list[date]:
    out, year, month = [], first.year, first.month
    while (day := _pay_day_in(year, month, pay_day)) <= last:
        if day >= first:
            out.append(day)
        year, month = (year + 1, 1) if month == 12 else (year, month + 1)
    return out


def next_pay_day(db, after: date) -> date:
    return _pay_days(db.get_pay_day(), after + timedelta(days=1), after + timedelta(days=32))[0]


def _starts(db, around: date, today: date) -> list[date]:
    """The first days of the months near *around*. What was recorded counts. The pay days fill in where
    nothing was: before the first paycheck, and where one was forgotten. A paycheck that is only late is
    waited for: spending goes on in the same month until it comes. A month that starts on a chosen day
    follows that day alone."""
    days = _pay_days(db.get_pay_day(), around - timedelta(days=100), min(around + timedelta(days=100), today))
    if by_day(db):
        return days
    real = [d for d in recorded(db) if d <= today]
    out = set(real)
    for day in days:
        before = max((d for d in real if d <= day), default=None)
        after = min((d for d in real if d > day), default=None)
        if before and (day - before).days <= NEAR_DAYS or after and (after - day).days <= NEAR_DAYS:
            continue
        if before and after and (after - before).days <= WAIT_DAYS:
            continue
        if before and not after and (today - before).days <= WAIT_DAYS:
            continue
        out.add(day)
    return sorted(out)


def month_of(db, day: date | None = None, today: date | None = None) -> dict:
    """The person's month that holds *day*: {from, until, open, by, due}. *due*: the pay day that has
    passed without its paycheck, so the month goes on. Before the person has answered: the calendar month."""
    today = today or date.today()
    day = min(day or today, today)
    if not answered(db):
        first = day.replace(day=1)
        last = first.replace(day=calendar.monthrange(first.year, first.month)[1])
        return {"from": first, "until": last, "open": last >= today, "by": "month", "due": None}
    starts = _starts(db, day, today)
    first = max((d for d in starts if d <= day), default=day.replace(day=1))
    after = min((d for d in starts if d > day), default=None)
    if after:
        return {"from": first, "until": after - timedelta(days=1), "open": False, "by": "pay", "due": None}
    due = next_pay_day(db, first if by_day(db) else first + timedelta(days=NEAR_DAYS - 1))      # a paycheck a few days early pays for the next pay day's month
    late = due <= today
    return {"from": first, "until": today if late else due - timedelta(days=1), "open": True, "by": "pay",
            "due": due if late else None}


def months_before(db, today: date, count: int) -> list[dict]:
    """The whole months before this one, newest first."""
    out, one = [], month_of(db, today, today)
    for _ in range(count):
        one = month_of(db, one["from"] - timedelta(days=1), today)
        out.append(one)
    return out


def months_since(db, first_day: str, today: date, most: int = 60) -> list[dict]:
    """The person's months from this one back to the one that holds *first_day*: {from, until}, newest first."""
    out, one = [], month_of(db, today, today)
    while len(out) < most:
        out.append({"from": one["from"].isoformat(), "until": one["until"].isoformat()})
        if not first_day or first_day >= out[-1]["from"]:
            break
        one = month_of(db, one["from"] - timedelta(days=1), today)
    return out


def last_paycheck(db) -> dict | None:
    """The newest paycheck that arrived: {day, name, amount}."""
    rows = _all(db, "SELECT r.created_at, r.paycheck_amount, s.name FROM paycheck_runs r"
                    " LEFT JOIN pay_sources s ON s.id = r.source_id"
                    " WHERE r.status IN ('pending', 'applied', 'skipped') ORDER BY r.created_at DESC, r.id DESC LIMIT 1")
    return {"day": rows[0]["created_at"][:10], "name": rows[0]["name"] or "", "amount": rows[0]["paycheck_amount"]} if rows else None


def as_json(db, today: date) -> dict:
    now = month_of(db, today, today)
    return {
        "times": times(db), "day": db.get_pay_day(), "day_set": bool(db.get_setting("pay_day", "")),
        "sources": sources(db), "by_day": by_day(db),
        "give": float(db.get_setting("paycheck_donation_percent", "15") or 0),     # what app.LIFE_DEFAULTS says
        "ask": not answered(db) and db.get_setting(ASK_SETTING, "") != "later",
        "month": {"from": now["from"].isoformat(), "until": now["until"].isoformat(), "by": now["by"],
                  "due": now["due"].isoformat() if now["due"] else ""},
    }


def start_due(db, today: date) -> date | None:
    """The chosen day on which a month should have started by itself and hasn't yet."""
    if not by_day(db):
        return None
    day, since = max(_pay_days(db.get_pay_day(), today - timedelta(days=31), today)), _day(db.get_setting(SINCE_SETTING, ""))
    if since and day <= since or any(start >= day for start in recorded(db)):
        return None
    return day


def run_shares(db, run: dict) -> bool:
    """Donation and Life are taken from this paycheck. Also for one that isn't in the list any more."""
    row = db._execute("SELECT shares FROM pay_sources WHERE id = ?", (run["source_id"],), fetch="one") if run["source_id"] else None
    return row is None or bool(row["shares"])


def with_names(db, runs: list[dict]) -> list[dict]:
    names = {r["id"]: r["name"] for r in _all(db, "SELECT id, name FROM pay_sources")}
    return [{**r, "source": names.get(r["source_id"], "")} for r in runs]


# ── page and API ─────────────────────────────────────────────────────────────

def _read(data: dict, helpers) -> tuple[str, int, list[dict]]:
    """The checked answers: how often, the day the month starts on, and the paychecks."""
    how = data.get("times")
    if how not in ("once", "many"):
        raise helpers.InputError("Say how often you are paid")
    if how == "once":
        return how, helpers.whole_in(data.get("day"), "day", 1, 31), []
    given = data.get("sources")
    if not isinstance(given, list) or not all(isinstance(s, dict) for s in given):
        raise helpers.InputError("Add your paychecks")
    if not 2 <= len(given) <= MAX_SOURCES:
        raise helpers.InputError(f"Add 2 to {MAX_SOURCES} paychecks" if len(given) != 1 else "Add your other paycheck too, or choose once a month")
    out, names = [], set()
    for s in given:
        name = helpers.text_in(s.get("name"), "name", 40).strip()
        if not name:
            raise helpers.InputError("Give each paycheck a name")
        if name.casefold() in names:
            raise helpers.InputError(f"There are two paychecks called {name}")
        names.add(name.casefold())
        main = s.get("main") is True
        day = helpers.whole_in(s.get("day") or 0, "day", 0, 31)
        if main and not day:
            raise helpers.InputError(f"Choose the day {name} comes")
        out.append({"id": s.get("id") if isinstance(s.get("id"), int) else None, "name": name, "day": day, "main": main,
                    "shares": s.get("shares") is not False})
    if sum(s["main"] for s in out) > 1:
        raise helpers.InputError("Only one paycheck can be the main one")
    main = next((s for s in out if s["main"]), None)
    return how, main["day"] if main else helpers.whole_in(data.get("day"), "day", 1, 31), out


def save(db, how: str, day: int, given: list[dict], today: date) -> None:
    """Called inside the caller's money change."""
    was_by_day, was_day = by_day(db), db.get_pay_day()
    db.set_setting(TIMES_SETTING, how)
    db.set_setting("pay_day", str(float(day)))      # as the settings form stores it
    if how == "many":
        known = {s["id"] for s in sources(db)}
        kept = {s["id"] for s in given if s["id"] in known}
        for gone in known - kept:
            db._execute("UPDATE pay_sources SET is_gone = 1, is_main = 0 WHERE id = ?", (gone,))
        for s in given:
            values = (s["name"], s["day"], int(s["main"]), int(s["shares"]))
            if s["id"] in known:
                db._execute("UPDATE pay_sources SET name = ?, day = ?, is_main = ?, shares = ? WHERE id = ?", (*values, s["id"]))
            else:
                db._execute("INSERT INTO pay_sources (name, day, is_main, shares) VALUES (?, ?, ?, ?)", values)
    if not db.get_setting(SINCE_SETTING, "") or by_day(db) and (not was_by_day or was_day != day):
        db.set_setting(SINCE_SETTING, today.isoformat())


def register(app, ctx) -> None:
    db, helpers = ctx.db, ctx.helpers

    @app.route("/paydays")
    def paydays_page():
        return render_template("paydays.html")

    @app.route("/api/paydays")
    def api_paydays():
        return jsonify(as_json(db, date.today()))

    @app.route("/api/paydays", methods=["PUT"])
    @helpers.atomic
    def api_paydays_save():
        data = helpers.body()
        how, day, given = _read(data, helpers)
        percent = helpers.amount_in(data["give"], "percentage", zero=True) if "give" in data else None
        if percent is not None and percent > 100:
            raise helpers.InputError("Percentages must be between 0 and 100")
        save(db, how, day, given, date.today())
        if percent is not None:
            db.set_setting("paycheck_donation_percent", str(percent))
        db.log_event("Life", "paydays_set", description="Paid once a month" if how == "once" else
                     f"{len(given)} paychecks a month: " + ", ".join(s["name"] for s in given))
        helpers.pay_day_changed()
        return jsonify({"ok": True, **as_json(db, date.today())})

    @app.route("/api/paydays/later", methods=["POST"])
    def api_paydays_later():
        db.set_setting(ASK_SETTING, "later")
        return jsonify({"ok": True})
