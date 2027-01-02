"""The spending ledger: one row per real spend, whatever recorded it.

Rows come from card transactions, bank SMS, budget payments, goals and manual entries. The
money-moving code only says "this changed" (sync_sms, sync_budget, card_txn_added, ...) and
the ledger works out what that means from the source rows, so undo and backfill use the same
code as recording.

One spend can be known twice (a bill ticked in the budget AND charged to a card). The charge
is then the only row in `spending`, and the other record waits in `spending_links` (with its
row, so undoing the charge brings it back). Rows the user marked "not spending" wait in
`spending_skips`. So a plain SELECT on `spending` never counts anything twice.
"""
import functools
import json
import logging
import math
import os
import re
import threading
import unicodedata
import uuid
from contextlib import contextmanager
from datetime import date, datetime, timedelta

from flask import jsonify, render_template, request

from features import bill_match, paydays
from vault import sqlite3
from money_words import CUR

try:
    import categories
except ImportError:   # categories.py is a separate module; this is just enough to run without it
    class categories:   # noqa: N801
        CATEGORIES = [
            {"key": k, "name": n, "icon": "", "need": need, "presets": []} for k, n, need in (
                ("utilities", "Utility Bills", "need"), ("phone", "Phone & Internet", "need"),
                ("groceries", "Groceries", "need"), ("household", "Household", "need"),
                ("transport", "Transport & Fuel", "need"), ("health", "Health", "need"),
                ("education", "Education", "need"), ("personal", "Personal Care", "need"),
                ("clothing", "Clothing", "want"), ("eating_out", "Eating Out & Fun", "want"),
                ("subscriptions", "Subscriptions", "want"), ("fees", "Fees & Obligations", "need"),
                ("savings", "Savings", "save"), ("other", "Other", "want"))]

        @staticmethod
        def names():
            return [c["name"] for c in categories.CATEGORIES]

        @staticmethod
        def need_of(name):
            return next((c["need"] for c in categories.CATEGORIES if c["name"] == name), "need")

log = logging.getLogger(__name__)
STRICT = bool(os.environ.get("WFA_STRICT_LEDGER"))   # tests: let hook errors through

NAV = ("spending", "/spending", "Spending",
       '<path d="M4 2v20l3-2 3 2 2-2 2 2 3-2 3 2V2l-3 2-3-2-2 2-2-2-3 2z"/>'
       '<path d="M8 9h8M8 13h5"/>')

UNCATEGORISED = "Uncategorised"
UNSORTED = "unsorted"                      # its "need"
# llm_reader.CATEGORIES in this app's names. "shopping", "travel" and "other" could be a need
# or a want, so those stay for the user to sort.
READER_CATEGORIES = {"groceries": "Groceries", "food": "Eating Out & Fun", "entertainment": "Eating Out & Fun",
                     "transport": "Transport & Fuel", "bills": "Utility Bills", "health": "Health",
                     "education": "Education", "subscription": "Subscriptions"}
SOURCES = ("card", "sms", "budget", "cash", "manual", "loan")
READY_SETTING = "spending_backfilled"
READY_VERSION = "1"
CYCLE_SETTING = "spending_cycle"           # counts budget resets; a tick belongs to its cycle
CYCLE_START_SETTING = "spending_cycle_started_at"
NOT_BILLS_SETTING = "not_these_bills"      # what the user said a shop's charges don't pay (bill_match.refuse)
MATCH_DAYS = 3                             # the same money recorded twice is at most this far apart
MAX_AMOUNT = 1e9

CHARGE_KINDS = ("card_charge", "debit_card")
REFUND_KINDS = ("card_refund", "debit_card_refund")
TRANSFER_KINDS = ("instapay_out", "account_debit")
MONEY_IN_KINDS = ("instapay_in", "account_credit")
SMS_LABELS = {"card_charge": "Card charge", "debit_card": "Debit card", "card_refund": "Card refund",
              "debit_card_refund": "Refund", "instapay_out": "InstaPay transfer",
              "account_debit": "Bank transfer"}
# Balance corrections: spending nobody described.
GAP_DESCRIPTIONS = ("", "Matched CIB's available limit (SMS)", "Matched the bank's available limit (SMS)",
                    "Checked before paycheck")
REFUND_WORDS = re.compile(r"\b(refund\w*|return\w*|cash\s?back|reversal)\b|استرداد|مرتجع|استرجاع", re.I)

_local = threading.local()


# ── schema ───────────────────────────────────────────────────────────────────

def migrate(conn) -> None:
    conn.executescript("""
        CREATE TABLE IF NOT EXISTS spending (
            id              INTEGER PRIMARY KEY AUTOINCREMENT,
            day             TEXT    NOT NULL,
            amount          REAL    NOT NULL,
            direction       TEXT    NOT NULL DEFAULT 'out' CHECK(direction IN ('out', 'refund')),
            category        TEXT    NOT NULL DEFAULT 'Uncategorised',
            merchant        TEXT    NOT NULL DEFAULT '',
            merchant_key    TEXT    NOT NULL DEFAULT '',
            note            TEXT    NOT NULL DEFAULT '',
            source          TEXT    NOT NULL DEFAULT 'manual',
            account_id      INTEGER,
            ref_kind        TEXT    NOT NULL,
            ref_id          TEXT    NOT NULL,
            is_subscription INTEGER NOT NULL DEFAULT 0,
            holder_uid      TEXT    NOT NULL DEFAULT '',
            need            TEXT    NOT NULL DEFAULT 'unsorted',
            category_locked INTEGER NOT NULL DEFAULT 0,   -- the user chose this row's category
            bank_moved      INTEGER NOT NULL DEFAULT 0,   -- a manual entry that took money off its bank
            created_at      TEXT    NOT NULL DEFAULT (DATETIME('now', 'localtime')),
            UNIQUE(ref_kind, ref_id)
        );
        CREATE INDEX IF NOT EXISTS idx_spending_day ON spending(day);
        CREATE INDEX IF NOT EXISTS idx_spending_merchant ON spending(merchant_key);
        -- A second record of a spend that is already in the ledger. parent_kind '' = the user
        -- said the two are different, so never link them again.
        CREATE TABLE IF NOT EXISTS spending_links (
            child_kind  TEXT NOT NULL,
            child_ref   TEXT NOT NULL,
            parent_kind TEXT NOT NULL,
            parent_ref  TEXT NOT NULL,
            row_json    TEXT NOT NULL DEFAULT '',
            gave_json   TEXT NOT NULL DEFAULT '',   -- the parent's category before and after it
            PRIMARY KEY (child_kind, child_ref)
        );
        CREATE INDEX IF NOT EXISTS idx_spending_links_parent ON spending_links(parent_kind, parent_ref);
        CREATE TABLE IF NOT EXISTS spending_skips (
            ref_kind TEXT NOT NULL,
            ref_id   TEXT NOT NULL,
            reason   TEXT NOT NULL DEFAULT 'user',
            day      TEXT NOT NULL,
            row_json TEXT NOT NULL,
            PRIMARY KEY (ref_kind, ref_id)
        );
        CREATE TABLE IF NOT EXISTS spending_gaps (txn_id INTEGER PRIMARY KEY, account_id INTEGER);
        CREATE TABLE IF NOT EXISTS merchant_rules (
            merchant_key TEXT PRIMARY KEY,
            merchant     TEXT NOT NULL DEFAULT '',
            category     TEXT NOT NULL,
            created_at   TEXT NOT NULL DEFAULT (DATETIME('now', 'localtime'))
        );
    """)
    if "gave_json" not in {r[1] for r in conn.execute("PRAGMA table_info(spending_links)")}:
        conn.execute("ALTER TABLE spending_links ADD COLUMN gave_json TEXT NOT NULL DEFAULT ''")


@contextmanager
def _tx(db):
    """One transaction on the workspace's connection. Code inside uses the connection only:
    DatabaseManager methods take the same lock and would deadlock."""
    conn = getattr(_local, "conn", None)
    if conn is not None:
        yield conn
        return
    with db._lock:   # only this lock: a money action already holds it when it calls a hook
        conn = _local.conn = db._get_connection()
        nested = bool(db._transaction_depth)
        if nested:
            # Inside db.transaction(): undo or keep our own rows only. A commit or rollback
            # here would save or cancel half of the money action around us.
            if not conn.in_transaction:
                conn.execute("BEGIN")
            conn.execute("SAVEPOINT ledger")
        try:
            yield conn
            conn.execute("RELEASE ledger") if nested else conn.commit()
        except BaseException:
            if nested:
                conn.execute("ROLLBACK TO ledger")
                conn.execute("RELEASE ledger")
            else:
                conn.rollback()
            raise
        finally:
            _local.conn = None


def ensure(db) -> None:
    """Fill the ledger from existing data, once per database."""
    if getattr(db, "_spending_ready", False):
        return
    with _tx(db) as c:
        if _setting(c, READY_SETTING) != READY_VERSION:
            _backfill(c)
            _set_setting(c, READY_SETTING, READY_VERSION)
    db._spending_ready = True


def _public(fn):
    """fn(conn, ...) → a function taking the DatabaseManager."""
    @functools.wraps(fn)
    def wrapper(db, *args, **kwargs):
        ensure(db)
        with _tx(db) as c:
            return fn(c, *args, **kwargs)
    return wrapper


def _hook(fn):
    """Like _public, for calls from money-moving code: a ledger problem is logged and never
    stops the money action, which is already saved."""
    public = _public(fn)

    @functools.wraps(fn)
    def wrapper(db, *args, **kwargs):
        try:
            return public(db, *args, **kwargs)
        except Exception:
            if STRICT:
                raise
            log.exception("Spending ledger: %s failed", fn.__name__)
            return None
    return wrapper


# ── small helpers ────────────────────────────────────────────────────────────

def _one(c, sql, params=()):
    return c.execute(sql, params).fetchone()


def _all(c, sql, params=()):
    return c.execute(sql, params).fetchall()


def _setting(c, key, default=""):
    row = _one(c, "SELECT value FROM app_settings WHERE key = ?", (key,))
    return row["value"] if row else default


def _set_setting(c, key, value):
    c.execute("INSERT INTO app_settings (key, value) VALUES (?, ?)"
              " ON CONFLICT(key) DO UPDATE SET value = excluded.value", (key, str(value)))


def _day(value) -> str:
    try:
        return date.fromisoformat(str(value or "")[:10]).isoformat()
    except ValueError:
        return date.today().isoformat()


def _around(day: str, days: int = MATCH_DAYS) -> tuple[str, str]:
    d = date.fromisoformat(day)
    return (d - timedelta(days=days)).isoformat(), (d + timedelta(days=days)).isoformat()


def _apart(a: str, b: str) -> int:
    return abs((date.fromisoformat(a) - date.fromisoformat(b)).days)


def _now() -> str:
    return datetime.now().strftime("%Y-%m-%d %H:%M:%S")


def _own_categories(c) -> list[dict]:
    try:
        return [dict(r) for r in _all(c, "SELECT name, need FROM budget_categories ORDER BY name")]
    except sqlite3.OperationalError:   # no table for the user's own categories
        return []


def _need(c, category: str) -> str:
    """'need', 'want', 'save', or 'unsorted' for no category."""
    if not category or category == UNCATEGORISED:
        return UNSORTED
    if category not in categories.names():
        for own in _own_categories(c):
            if own["name"].lower() == category.lower():
                return own["need"]
    return categories.need_of(category) or UNSORTED


def _choices(c) -> list[dict]:
    """Categories a spend can have (money to savings isn't spending)."""
    ready = [{"name": x["name"], "need": x["need"]} for x in categories.CATEGORIES]
    own = [x for x in _own_categories(c) if x["name"] not in categories.names()]
    return [x for x in ready + own if x["need"] != "save" and x["name"] != UNCATEGORISED]


# ── category guess ───────────────────────────────────────────────────────────

# Well-known merchants in Egypt → what they sell. SLOTS turns that into whichever category
# the app has for it. Longer names are tried first ("uber eats" before "uber").
SLOTS = {
    "groceries": ("groceries", "grocery", "food", "household"),
    "eating": ("eating", "restaurants", "restaurant", "dining", "cafes", "takeaway"),
    "transport": ("transport", "transportation", "commute", "fuel", "car"),
    "health": ("health", "medical", "medicine", "pharmacy"),
    "bills": ("utility", "utilities", "bills"),
    "phone": ("phone", "internet", "utility", "bills"),
    "subs": ("subscriptions",),
    "shopping": ("shopping", "other"),
    "clothes": ("clothing", "clothes", "shopping"),
    "gym": ("gym", "fitness", "personal"),
    "home": ("household", "home", "furniture"),
    "education": ("education", "school", "learning", "kids"),
    "fun": ("entertainment", "fun", "leisure", "outings", "hobbies"),
    "travel": ("travel", "trips", "fun"),
    "fees": ("fees",),
}
MERCHANTS = {
    "groceries": "carrefour,كارفور,spinneys,سبينيس,seoudi,سعودي ماركت,metro market,مترو ماركت,gourmet,"
                 "kazyon,كازيون,bim,بيم,hyperone,هايبر وان,hyper one,panda,بنده,oscar,اوسكار,ragab sons,"
                 "اولاد رجب,awlad ragab,lulu hyper,لولو,fathalla,فتح الله,breadfast,بريدفاست,rabbit,رابيت,"
                 "talabat mart,royal house,mahmoud elfar,alfa market,الفا ماركت,supermarket,سوبر ماركت,"
                 "grocery,بقاله,instashop,انستاشوب",
    "eating": "talabat,طلبات,elmenus,المنيوز,otlob,اطلب,mcdonald,ماكدونالدز,kfc,كنتاكي,pizza hut,بيتزا هت,"
              "dominos,دومينوز,papa johns,buffalo burger,بافلو برجر,cook door,كوك دور,"
              "starbucks,ستاربكس,costa,كوستا,cilantro,سيلانترو,beanos,tbs,hardees,هارديز,burger king,"
              "برجر كنج,subway,zooba,زوبا,el tazag,التازج,shawerma,شاورما,krispy kreme,dunkin,دانكن,"
              "restaurant,مطعم,cafe,كافيه,coffee,قهوه,bakery,مخبز,mori sushi,willys,bazooka,بازوكا,"
              "abou el sid,abo shakra,ابو شقره,uber eats",
    "transport": "uber,اوبر,careem,indrive,اندرايف,in drive,didi,ديدي,bolt,swvl,سويفل,cairo metro,"
                 "مترو الانفاق,wataniya,وطنيه,total energies,totalenergies,chillout,شيل اوت,misr petroleum,"
                 "مصر للبترول,shell,taqa,co op petrol,gas station,بنزين,بنزينه,fuel,parking,جراج,"
                 "enr,السكه الحديد,egypt railways,go bus,جو باص,blue bus,"
                 "super jet",
    "health": "pharmacy,صيدليه,صيدليات,seif pharmac,العزبي,el ezaby,ezaby,vezeeta,فيزيتا,"
              "chefaa,شفاء,yodawy,يداوي,al borg,البرج,al mokhtabar,المختبر,alfa lab,معمل,hospital,مستشفي,"
              "clinic,عياده,dr,cleopatra hosp,dar al fouad,دار الفؤاد,as salam int",
    "": "vodafone cash,فودافون كاش,instapay,انستاباي,atm,",   # money moved, no telling what for
    "phone": "vodafone,فودافون,etisalat,اتصالات,e and,orange,اورنج,we telecom,telecom egypt,المصريه للاتصالات,"
             "te data,landline",
    "bills": "electricity,كهرباء,petrotrade,بتروتريد,natural gas,غاز,town gas,water company,مياه,"
             "fawry,فوري,masary,مصاري",
    "subs": "uber one,careem plus,talabat pro,netflix,نتفلكس,spotify,سبوتيفاي,anghami,انغامي,shahid,شاهد,osn,watch it,youtube,apple com bill,"
            "itunes,icloud,google one,google storage,google play,amazon prime,openai,chatgpt,anthropic,"
            "claude ai,microsoft 365,playstation network,disney plus,canva,adobe,dropbox,github",
    "shopping": "amazon,امازون,noon,نون,jumia,جوميا,temu,aliexpress,btech,b tech,بي تك,raya shop,رايه,2b computer,select store,dubai phone,"
                "tradeline,sephora,faces,mazaya,the body shop,miniso,ميني سو,"
                "city stars,mall of",
    "clothes": "shein,شي ان,zara,زارا,h m,lc waikiki,defacto,ديفاكتو,max fashion,town team,concrete,"
               "adidas,اديداس,nike,نايك,decathlon,ديكاتلون",
    "gym": "gym,جيم,golds gym",
    "home": "ikea,ايكيا,homzmart,هومزمارت,jotun,home centre,in and out furn",
    "education": "udemy,coursera,school,مدرسه,مدارس,university,جامعه,academy,اكاديميه,alef bookstore,"
                 "diwan,ديوان,jarir",
    "fun": "vox cinema,فوكس,cinema,سينما,imax,point 90,kidzania,ticketsmarche,tazkarti,تذكرتي,steam,"
           "steampowered,xbox,family park",
    "travel": "booking com,airbnb,egyptair,مصر للطيران,flynas,air cairo,nile air,hotel,فندق,trip com,"
              "expedia,wego,agoda,air arabia",
}
# Kinds of shop, not names: they give a category but one shop's rule isn't every shop's.
GENERIC = set("supermarket,سوبر ماركت,grocery,بقاله,restaurant,مطعم,cafe,كافيه,coffee,قهوه,bakery,مخبز,"
              "gas station,بنزين,بنزينه,fuel,parking,جراج,pharmacy,صيدليه,صيدليات,معمل,hospital,مستشفي,clinic,"
              "عياده,dr,electricity,كهرباء,natural gas,غاز,water company,مياه,landline,school,مدرسه,مدارس,"
              "university,جامعه,academy,اكاديميه,cinema,سينما,gym,جيم,hotel,فندق,mall of".split(","))
_KEYWORDS: list[tuple[str, str]] = []


def _norm(text: str) -> str:
    """Lowercase words without digits-only tokens, punctuation or Arabic spelling variants."""
    text = unicodedata.normalize("NFKC", str(text or "")).lower()
    text = re.sub("[\u064b-\u0652\u0640]", "", text)
    text = text.translate(str.maketrans("أإآٱىةؤئ", "ااااي" + "هوي"))
    return " ".join(re.sub(r"[\W_]+", " ", text).split())


def _keywords() -> list[tuple[str, str]]:
    if not _KEYWORDS:
        pairs = {_norm(word): slot for slot, words in MERCHANTS.items() for word in words.split(",") if word}
        _KEYWORDS.extend(sorted(pairs.items(), key=lambda p: -len(p[0])))
    return _KEYWORDS


@functools.lru_cache(maxsize=1024)
def _brand(norm: str) -> tuple[str, str]:
    """(brand, slot) of a known merchant inside *norm*, or ('', '')."""
    padded = f" {norm} "
    for word, slot in _keywords():
        # A long name may run on ("UBERTRIP", "NETFLIXCOM"); a short one must stand alone.
        if f" {word} " in padded or (len(word) >= 5 and f" {word}" in padded) or (
                len(word) == 4 and re.search(rf" {re.escape(word)}(trip|eats|com|eg)\b", padded)):
            return word, slot
    return "", ""


def shop_kind(merchant: str) -> tuple[str, str]:
    """(brand, kind of shop) for bill_match.rank(), or ('', '') when the shop isn't known."""
    return _brand(_norm(merchant))


def merchant_key(merchant: str) -> str:
    """What a merchant rule is stored under: the brand when it's a known one (so one rule
    covers every branch), else the name without its numbers."""
    norm = _norm(merchant)
    brand, _ = _brand(norm)
    return (brand if brand not in GENERIC else "") or " ".join(w for w in norm.split() if not w.isdigit())[:80]


def _slot_category(slot: str) -> str:
    for word in SLOTS.get(slot, ()):
        for cat in categories.CATEGORIES:
            if cat["need"] != "save" and word in _norm(f"{cat['key']} {cat['name']}").split():
                return cat["name"]
    return UNCATEGORISED


def _guess(c, merchant: str) -> str:
    key = merchant_key(merchant)
    if not key:
        return UNCATEGORISED
    row = _one(c, "SELECT category FROM merchant_rules WHERE merchant_key = ? OR"
                  " (LENGTH(merchant_key) >= 4 AND ? LIKE merchant_key || ' %')"
                  " ORDER BY LENGTH(merchant_key) DESC LIMIT 1", (key, key))
    if row:
        return row["category"]
    return _slot_category(_brand(_norm(merchant))[1])


guess_category = _public(_guess)


def _names_match(item: str, merchant: str) -> bool:
    """'Netflix' ↔ 'NETFLIX.COM', the way app.py matches subscriptions."""
    name = _norm(item).replace(" ", "")
    words = _norm(merchant).split()
    return len(name) >= 3 and bool(words) and (
        name in "".join(words) or (len(words[0]) >= 4 and words[0] in name))


# ── rows, links and skips ────────────────────────────────────────────────────

ROW_FIELDS = ("day", "amount", "direction", "category", "merchant", "merchant_key", "note", "source",
              "account_id", "ref_kind", "ref_id", "is_subscription", "holder_uid", "need",
              "category_locked", "bank_moved", "created_at")


def _get(c, kind, ref):
    row = _one(c, "SELECT * FROM spending WHERE ref_kind = ? AND ref_id = ?", (kind, str(ref)))
    return dict(row) if row else None


def _insert(c, row: dict) -> dict:
    c.execute(f"INSERT INTO spending ({', '.join(ROW_FIELDS)}) VALUES ({', '.join('?' * len(ROW_FIELDS))})"
              " ON CONFLICT(ref_kind, ref_id) DO NOTHING", tuple(row[f] for f in ROW_FIELDS))
    return _get(c, row["ref_kind"], row["ref_id"])


def _update(c, row_id: int, **fields) -> None:
    c.execute(f"UPDATE spending SET {', '.join(f'{k} = ?' for k in fields)} WHERE id = ?",
              (*fields.values(), row_id))


def _children(c, kind, ref) -> list[dict]:
    return [dict(r) for r in _all(c, "SELECT * FROM spending_links WHERE parent_kind = ? AND parent_ref = ?",
                                  (kind, str(ref)))]


def _link_of(c, kind, ref):
    row = _one(c, "SELECT * FROM spending_links WHERE child_kind = ? AND child_ref = ?", (kind, str(ref)))
    return dict(row) if row else None


def _kept_apart(c, child: dict) -> bool:
    """The user said this budget item's payment and its charge are two spends."""
    if child["ref_kind"] != "budget":
        return False
    item = _link_of(c, "budget_item", child["ref_id"].rpartition(":")[0])
    return bool(item) and not item["parent_kind"]


def _account_fits(child: dict, parent: dict) -> bool:
    if child["ref_kind"] == "card_txn":
        return child["account_id"] == parent["account_id"]
    return not child["account_id"] or not parent["account_id"] or child["account_id"] == parent["account_id"]


def _is_charge(row: dict) -> bool:
    return row["ref_kind"] in ("sms", "card_txn") and row["direction"] == "out"


def _best_match(c, row: dict, as_parent: bool) -> dict | None:
    """The other record of the same money: same amount, a few days apart at most, on an
    account that fits. *as_parent*: row is the charge and we look for what it pays."""
    if row["direction"] != "out" or row["source"] == "cash":
        return None
    start, end = _around(row["day"])
    best = None
    for other in _all(c, "SELECT * FROM spending WHERE day BETWEEN ? AND ? AND ABS(amount - ?) < 0.011"
                         " AND direction = 'out' AND source != 'cash' AND id != ?",
                      (start, end, row["amount"], row["id"])):
        other = dict(other)
        parent, child = (row, other) if as_parent else (other, row)
        if not _is_charge(parent) or child["ref_kind"] in ("sms", "card_gap"):
            continue
        if child["ref_kind"] == "card_txn" and parent["ref_kind"] != "sms":
            continue
        if not _account_fits(child, parent) or _link_of(c, child["ref_kind"], child["ref_id"]) \
                or _kept_apart(c, child):
            continue
        if any(link["child_kind"] != "budget_item" and link["row_json"]
               for link in _children(c, parent["ref_kind"], parent["ref_id"])):
            continue
        score = (not _names_match(child["merchant"], parent["merchant"]), _apart(row["day"], other["day"]))
        if best is None or score < best[0]:
            best = (score, other)
    return best[1] if best else None


def _attach(c, child: dict, parent: dict) -> None:
    """*child* is a second record of *parent*: take it out of the ledger, keeping its row."""
    c.execute("INSERT OR REPLACE INTO spending_links (child_kind, child_ref, parent_kind, parent_ref, row_json)"
              " VALUES (?, ?, ?, ?, ?)",
              (child["ref_kind"], child["ref_id"], parent["ref_kind"], parent["ref_id"],
               json.dumps({f: child[f] for f in ROW_FIELDS}, ensure_ascii=False)))
    c.execute("UPDATE spending_links SET parent_kind = ?, parent_ref = ? WHERE parent_kind = ? AND parent_ref = ?",
              (parent["ref_kind"], parent["ref_id"], child["ref_kind"], child["ref_id"]))
    c.execute("DELETE FROM spending WHERE id = ?", (child["id"],))
    _inherit(c, parent, child["category"], child["is_subscription"], child["category_locked"],
             (child["ref_kind"], child["ref_id"]))


_KNOWN = ("category", "need", "category_locked", "is_subscription")


def _inherit(c, parent: dict, category: str, is_subscription, locked=0, child: tuple | None = None) -> None:
    """The budget item or the user's own entry knows the category better than a guess.
    *child*: its link, which keeps what the charge had before, for when the link goes."""
    fields = {"is_subscription": int(bool(parent["is_subscription"] or is_subscription))}
    if category != UNCATEGORISED and _need(c, category) != "save" and not parent["category_locked"]:
        fields.update(category=category, need=_need(c, category), category_locked=int(bool(locked)))
    _update(c, parent["id"], **fields)
    if child:
        was = [parent[k] for k in _KNOWN]
        gave = [{**parent, **fields}[k] for k in _KNOWN]
        c.execute("UPDATE spending_links SET gave_json = ? WHERE child_kind = ? AND child_ref = ?",
                  (json.dumps([was, gave], ensure_ascii=False), *child))


def _take_back(c, link: dict) -> None:
    """The record that gave a charge its category is gone (its link already is): the charge
    gets back what it had, unless the user chose something else since."""
    row = _get(c, link["parent_kind"], link["parent_ref"])
    if row is None:
        return
    if not link["gave_json"]:
        _reguess(c, link["parent_kind"], link["parent_ref"])
        return
    was, gave = json.loads(link["gave_json"])
    if was == gave:
        return
    for other in _children(c, link["parent_kind"], link["parent_ref"]):   # one that came after it
        if other["gave_json"] and json.loads(other["gave_json"])[0] == gave:
            c.execute("UPDATE spending_links SET gave_json = ? WHERE child_kind = ? AND child_ref = ?",
                      (json.dumps([was, json.loads(other["gave_json"])[1]], ensure_ascii=False),
                       other["child_kind"], other["child_ref"]))
            return
    if [row[k] for k in _KNOWN] == gave:
        _update(c, row["id"], **dict(zip(_KNOWN, was)))


def _detach_all(c, kind, ref) -> None:
    """The charge is gone: whatever it stood for counts on its own again."""
    links = _children(c, kind, ref)
    c.execute("DELETE FROM spending_links WHERE parent_kind = ? AND parent_ref = ?", (kind, str(ref)))
    for link in links:
        if link["row_json"]:
            _settle(c, _insert(c, json.loads(link["row_json"])))
        elif link["child_kind"] == "budget_item":
            item_id, _, cycle = link["child_ref"].partition(":")
            if cycle == _cycle(c):
                _sync_budget(c, int(item_id))


def _settle(c, row: dict | None) -> dict | None:
    """Link a row that just entered the ledger with its other record, if there is one.
    Returns the row that counts."""
    if row is None:
        return None
    if _is_charge(row):
        # A typed card charge can itself be the second record of an SMS.
        if row["ref_kind"] == "card_txn" and not _link_of(c, "card_txn", row["ref_id"]):
            sms = _best_match(c, row, as_parent=False)
            if sms:
                _attach(c, row, sms)
                return _get(c, sms["ref_kind"], sms["ref_id"])
        child = _best_match(c, row, as_parent=True)
        if child:
            _attach(c, child, row)
        else:
            _pay_named_item(c, row)
        return _get(c, row["ref_kind"], row["ref_id"])
    if row["ref_kind"] != "card_gap" and not _link_of(c, row["ref_kind"], row["ref_id"]):
        parent = _best_match(c, row, as_parent=False)
        if parent:
            _attach(c, row, parent)
            return _get(c, parent["ref_kind"], parent["ref_id"])
    return row


def _upsert(c, *, day, amount, direction="out", category="", merchant="", note="", source="manual",
            account_id=None, ref_kind="", ref_id="", is_subscription=False, holder_uid="", need=None,
            category_locked=False, bank_moved=False, link=True) -> int:
    amount = round(float(amount), 2)
    if not math.isfinite(amount) or not 0 < amount <= MAX_AMOUNT:
        raise ValueError("amount")
    if source not in SOURCES or direction not in ("out", "refund"):
        raise ValueError("source or direction")
    ref_kind = ref_kind or "manual"
    ref_id = str(ref_id) if ref_id not in (None, "") else uuid.uuid4().hex
    if holder_uid or _need(c, category) == "save":   # someone else's charge, or money kept
        _remove(c, ref_kind, ref_id)
        return 0
    merchant, note = str(merchant or "").strip()[:80], str(note or "").strip()[:500]
    given = category if category and category != UNCATEGORISED else ""
    fields = {"day": _day(day), "amount": amount, "direction": direction, "merchant": merchant,
              "merchant_key": merchant_key(merchant), "source": source, "account_id": account_id}

    skip = _one(c, "SELECT * FROM spending_skips WHERE ref_kind = ? AND ref_id = ?", (ref_kind, ref_id))
    if skip:
        c.execute("UPDATE spending_skips SET day = ?, row_json = ? WHERE ref_kind = ? AND ref_id = ?",
                  (fields["day"], json.dumps({**json.loads(skip["row_json"]), **fields}, ensure_ascii=False),
                   ref_kind, ref_id))
        return 0
    linked = _link_of(c, ref_kind, ref_id)
    if linked and linked["parent_kind"] and linked["row_json"]:
        was = json.loads(linked["row_json"])
        if abs(was["amount"] - amount) < 0.011:
            parent = _get(c, linked["parent_kind"], linked["parent_ref"])
            return parent["id"] if parent else 0
        _remove(c, ref_kind, ref_id)   # its amount changed: match it afresh

    old = _get(c, ref_kind, ref_id)
    if old:
        if given and not old["category_locked"]:
            fields.update(category=given, need=_need(c, given))
        elif not old["category_locked"] and merchant != old["merchant"] and not _children(c, ref_kind, ref_id):
            guess = _guess(c, merchant)
            fields.update(category=guess, need=_need(c, guess))
        if note:
            fields["note"] = note
        _update(c, old["id"], **fields)
        return old["id"]
    category = given or _guess(c, merchant)
    known = _need(c, category)
    is_subscription = is_subscription or category == "Subscriptions"
    row = _insert(c, {**fields, "category": category, "note": note, "ref_kind": ref_kind, "ref_id": ref_id,
                      "is_subscription": int(bool(is_subscription)), "holder_uid": "",
                      "need": known if known != UNSORTED else need or UNSORTED,
                      "category_locked": int(bool(category_locked)),
                      "bank_moved": int(bool(bank_moved)), "created_at": _now()})
    if not link:
        c.execute("INSERT OR IGNORE INTO spending_links (child_kind, child_ref, parent_kind, parent_ref)"
                  " VALUES (?, ?, '', '')", (ref_kind, ref_id))
        return row["id"]
    counted = _settle(c, row)
    return counted["id"] if counted else 0


def _remove(c, ref_kind, ref_id) -> None:
    ref_id = str(ref_id)
    c.execute("DELETE FROM spending WHERE ref_kind = ? AND ref_id = ?", (ref_kind, ref_id))
    c.execute("DELETE FROM spending_skips WHERE ref_kind = ? AND ref_id = ?", (ref_kind, ref_id))
    link = _link_of(c, ref_kind, ref_id)
    c.execute("DELETE FROM spending_links WHERE child_kind = ? AND child_ref = ?", (ref_kind, ref_id))
    if link and link["parent_kind"]:
        _take_back(c, link)
    _detach_all(c, ref_kind, ref_id)


def _reguess(c, kind, ref) -> None:
    """The record that gave a charge its category is gone."""
    row = _get(c, kind, ref)
    if row and not row["category_locked"] and not _children(c, kind, ref):
        guess = _guess(c, row["merchant"])
        _update(c, row["id"], category=guess, need=_need(c, guess), is_subscription=0)


@_hook
def prepare(c) -> None:
    """Called when a database opens. Later would be too late: a first call from the middle of
    applying an SMS would backfill from half-saved data."""


# ── the shared contract ──────────────────────────────────────────────────────

@_public
def record(c, **fields) -> int:
    """Add or update a spend (day, amount, ref_kind + ref_id, ...). Returns the id of the
    row that counts it: another record's row when the same money is already there, 0 when it
    isn't spending (a holder's charge, a savings category, or marked "not spending")."""
    return _upsert(c, **fields)


@_public
def remove(c, ref_kind, ref_id) -> None:
    _remove(c, ref_kind, ref_id)


_NET = "SUM(CASE WHEN direction = 'refund' THEN -amount ELSE amount END)"


def _totals(c, start, end) -> dict:
    out = {"total": 0.0}
    for key, column in (("by_category", "category"), ("by_need", "need"), ("by_source", "source")):
        rows = _all(c, f"SELECT {column} AS k, {_NET} AS t FROM spending WHERE day BETWEEN ? AND ?"
                       f" GROUP BY {column} ORDER BY t DESC", (str(start), str(end)))
        out[key] = {r["k"]: round(r["t"], 2) for r in rows}
    out["total"] = round(sum(out["by_source"].values()), 2)
    return out


@_public
def totals(c, start, end) -> dict:
    """Net spending (refunds taken off) from *start* to *end*, both included. by_need has
    'need', 'want' and 'unsorted' (Uncategorised)."""
    return _totals(c, start, end)


@_public
def daily(c, start, end) -> list[dict]:
    """[{"day", "total"}] for every day from *start* to *end*, both included."""
    got = {r["day"]: round(r["t"], 2) for r in _all(
        c, f"SELECT day, {_NET} AS t FROM spending WHERE day BETWEEN ? AND ? GROUP BY day",
        (str(start), str(end)))}
    first, last = date.fromisoformat(str(start)), date.fromisoformat(str(end))
    days = [(first + timedelta(days=n)).isoformat() for n in range((last - first).days + 1)]
    return [{"day": d, "total": got.get(d, 0.0)} for d in days]


# ── bank SMS ─────────────────────────────────────────────────────────────────

def _transfer_reason(c, msg, amount: float, day: str) -> str:
    """Why a transfer out isn't spending ('' = it is)."""
    parsed, result = json.loads(msg["parsed_json"] or "{}"), json.loads(msg["result_json"] or "{}")
    if msg["pair_id"] or result.get("paired_with"):
        return "card payment"
    start, end = _around(day)
    if _one(c, "SELECT 1 FROM statement_payments WHERE ABS(amount - ?) < 0.011 AND paid_on BETWEEN ? AND ?",
            (amount, start, end)):
        return "card payment"
    said = result.get("about")      # the user's own answer, asked for every InstaPay transfer since 2027
    if said == "own":
        return "own transfer"
    if said:
        return _saved_reason(c, amount, start, end)
    near, until = _around(day, 1)
    for other in _all(c, "SELECT * FROM bank_messages WHERE kind IN ('instapay_in', 'account_credit')"
                         " AND status != 'ignored' AND SUBSTR(event_at, 1, 10) BETWEEN ? AND ?", (near, until)):
        got = json.loads(other["parsed_json"] or "{}")
        if parsed.get("ref") and got.get("ref") == parsed["ref"]:
            return "own transfer"
        if (other["kind"] == "account_credit" and other["account_id"] and other["account_id"] != msg["account_id"]
                and abs((got.get("amount") or 0) - amount) < 0.011):
            return "own transfer"
    for debt in _all(c, "SELECT id FROM debt_transactions WHERE txn_type = 'Gave' AND ABS(amount - ?) < 0.011"
                        " AND SUBSTR(txn_date, 1, 10) BETWEEN ? AND ?", (amount, start, end)):
        if not _one(c, "SELECT 1 FROM bank_messages WHERE status = 'applied' AND ? IN ("
                       " json_extract(result_json, '$.debt_txn_id'), json_extract(result_json, '$.debt_extra_id'),"
                       " json_extract(result_json, '$.debt_existing'),"
                       " json_extract(result_json, '$.holder_debt_txn_id'),"
                       " json_extract(result_json, '$.holder_debt_existing'))", (debt["id"],)):
            return "debt"
    return _saved_reason(c, amount, start, end)


def _saved_reason(c, amount: float, start: str, end: str) -> str:
    saved = [x["name"] for x in [*categories.CATEGORIES, *_own_categories(c)] if x["need"] == "save"]
    if saved and _one(c, "SELECT 1 FROM budget_history h JOIN budget_items b ON b.id = h.item_id"
                         f" WHERE h.action = 'checked' AND b.category IN ({', '.join('?' * len(saved))})"
                         " AND ABS(h.amount - ?) < 0.011 AND SUBSTR(h.logged_at, 1, 10) BETWEEN ? AND ?"
                         " AND b.is_checked = 1", (*saved, amount, start, end)):
        return "savings"
    return ""


def _sync_sms(c, msg_id: int) -> None:
    msg = _one(c, "SELECT * FROM bank_messages WHERE id = ?", (msg_id,))
    if msg is None or msg["kind"] not in CHARGE_KINDS + REFUND_KINDS + TRANSFER_KINDS + MONEY_IN_KINDS:
        return
    kind = msg["kind"]
    parsed, result = json.loads(msg["parsed_json"] or "{}"), json.loads(msg["result_json"] or "{}")
    # main_amount: the account is kept in another currency, and this is what it comes to.
    amount, day = result.get("main_amount") or result.get("amount") or parsed.get("amount") or 0.0, _day(msg["event_at"])
    if kind in MONEY_IN_KINDS:
        _sync_transfers(c, amount, day)
        return
    _sync_instapay_fee(c, msg, result, day)
    amount = result.get("spent", amount)      # the part of an InstaPay transfer that is no debt
    applied = msg["status"] == "applied" and (amount > 0 or "spent" in result)
    if result.get("holder"):
        _sync_transfers(c, amount, day)   # their debt row belongs to this message now
    counts = applied and not result.get("holder")
    if counts and kind in ("card_charge", "card_refund") and result.get("card_txn_id"):
        # Undone from the card page: the message stays applied, its transaction is gone.
        counts = _one(c, "SELECT 1 FROM transactions WHERE id = ?", (result["card_txn_id"],)) is not None
    if counts and kind in TRANSFER_KINDS:
        counts = amount > 0 and not _transfer_reason(c, msg, amount, day)
    if not counts:
        if applied and _one(c, "SELECT 1 FROM spending_skips WHERE ref_kind = 'sms' AND ref_id = ?"
                               " AND reason = 'user'", (str(msg_id),)):
            pass   # already out of the ledger, and the user's own choice outlives today's reason
        elif _get(c, "sms", msg_id) or _children(c, "sms", msg_id) or _one(
                c, "SELECT 1 FROM spending_skips WHERE ref_kind = 'sms' AND ref_id = ?", (str(msg_id),)):
            _remove(c, "sms", msg_id)
    else:
        _upsert(c, day=day, amount=amount, direction="refund" if kind in REFUND_KINDS else "out",
                merchant=result.get("words") or parsed.get("merchant") or parsed.get("counterparty") or "", source="sms",
                note=parsed.get("detail") or "", account_id=msg["account_id"], ref_kind="sms", ref_id=msg_id)
        # The message reader's word for the shop, used only when the name says nothing to us.
        row, read_as = _get(c, "sms", msg_id), READER_CATEGORIES.get(parsed.get("category"))
        if (read_as and row and kind not in TRANSFER_KINDS and row["category"] == UNCATEGORISED
                and not row["category_locked"]):
            _update(c, row["id"], category=read_as, need=_need(c, read_as))
        if result.get("sub_item_id"):
            _link_subscription(c, msg, result["sub_item_id"])
    gap = (result.get("check") or {}).get("txn_id")
    if applied and gap:
        _card_txn(c, gap, True)
    if msg["account_id"] and kind in ("card_charge", "card_refund"):
        _sync_gaps(c, msg["account_id"])


def _sync_instapay_fee(c, msg, result: dict, day: str) -> None:
    """InstaPay's fee is a spend of its own: the app works it out, and no bill or typed entry is it."""
    fee = result.get("main_fee") or 0.0
    if msg["status"] == "applied" and fee > 0:
        _upsert(c, day=day, amount=fee, category="Fees & Obligations", merchant="InstaPay fee", source="sms",
                note="Worked out by the app", account_id=msg["account_id"], ref_kind="sms_fee", ref_id=msg["id"], link=False)
    else:
        _remove(c, "sms_fee", msg["id"])


@_hook
def sync_sms(c, msg_id: int) -> None:
    """A bank message changed (applied, undone, paired, linked to a holder...)."""
    _sync_sms(c, msg_id)


def _sync_transfers(c, amount: float, day: str) -> None:
    start, end = _around(_day(day))
    for row in _all(c, "SELECT id FROM bank_messages WHERE kind IN ('instapay_out', 'account_debit')"
                       " AND status = 'applied' AND SUBSTR(event_at, 1, 10) BETWEEN ? AND ?"
                       " AND ABS(json_extract(parsed_json, '$.amount') - ?) < 0.011", (start, end, amount)):
        _sync_sms(c, row["id"])


@_hook
def sync_transfers(c, amount: float, day: str = "") -> None:
    """A debt, own transfer or statement payment of *amount* was added or deleted: transfers
    that looked like spending may be it (and the other way round)."""
    _sync_transfers(c, amount, day)


@_hook
def already_taken_off(c, account_id: int, amount: float, day: str) -> bool:
    """A manual entry already took this money off the bank, so its SMS mustn't do it again."""
    start, end = _around(_day(day))
    row = _one(c, "SELECT 1 FROM spending WHERE bank_moved = 1 AND account_id = ? AND ABS(amount - ?) < 0.011"
                  " AND day BETWEEN ? AND ? AND NOT EXISTS (SELECT 1 FROM spending_links l WHERE"
                  " l.child_kind = ref_kind AND l.child_ref = ref_id)", (account_id, amount, start, end))
    return row is not None


# ── card transactions ────────────────────────────────────────────────────────

def _card_txn(c, txn_id: int, balance_update: bool) -> None:
    txn = _one(c, "SELECT * FROM transactions WHERE id = ?", (txn_id,))
    if txn is None:
        return
    what = (txn["description"] or "").strip()
    card_id = txn["card_id"] or _one(c, "SELECT id FROM accounts WHERE balance_key = 'Credit Card'")["id"]
    if txn["txn_type"] == "Credit":
        # A payment and a refund look the same here, so only a described refund counts.
        if REFUND_WORDS.search(what):
            _upsert(c, day=txn["txn_date"], amount=txn["amount"], direction="refund", merchant=what,
                    source="card", account_id=card_id, ref_kind="card_txn", ref_id=txn_id)
        return
    # The first balance known for a card says what was already owed, not a purchase. A bank
    # SMS can bring it too: its own charge is then the only thing before it, and the gap
    # is more than a fee on that charge.
    first = balance_update and not _one(c, "SELECT 1 FROM transactions t WHERE t.id < ? AND (t.card_id = ? OR (t.card_id IS NULL AND ?))"
                        " AND NOT EXISTS (SELECT 1 FROM bank_messages m WHERE m.account_id = ? AND m.status = 'applied'"
                        " AND json_extract(m.result_json, '$.card_txn_id') = t.id"
                        " AND json_extract(m.result_json, '$.check.txn_id') = ?"
                        " AND ? > MAX(50, t.amount * 0.1))",
                     (txn_id, card_id, card_id == _one(
                         c, "SELECT id FROM accounts WHERE balance_key = 'Credit Card'")["id"], card_id, txn_id, txn["amount"]))
    if balance_update and not first and what in GAP_DESCRIPTIONS:
        c.execute("INSERT OR IGNORE INTO spending_gaps VALUES (?, ?)", (txn_id, card_id))
        _sync_gaps(c, card_id)
        return
    opening = first and not _get(c, "card_txn", txn_id)   # not one the user counts
    if opening:     # an SMS's gap is only known as the first once the SMS is saved
        c.execute("DELETE FROM spending_gaps WHERE txn_id = ?", (txn_id,))
        _remove(c, "card_gap", txn_id)
    _upsert(c, day=txn["txn_date"], amount=txn["amount"], merchant=what, source="card",
            account_id=card_id, ref_kind="card_txn", ref_id=txn_id, link=not opening)
    row = _get(c, "card_txn", txn_id) if opening else None
    if row:
        _skip(c, row, "opening")


@_hook
def card_txn_added(c, txn_id: int, balance_update: bool = False) -> None:
    """A card transaction was typed. *balance_update*: it is the difference between two
    available balances, not a described charge."""
    if txn_id:
        _card_txn(c, txn_id, balance_update)


@_hook
def sort_charge(c, txn_id: int, category: str) -> None:
    """The category a person picked while typing a card charge. *category* is one of choices()."""
    row = _one(c, "SELECT id FROM spending WHERE ref_kind = 'card_txn' AND ref_id = ?", (str(txn_id),))
    if row:
        _update(c, row["id"], category=category, need=_need(c, category), category_locked=1)


@_hook
def card_txn_removed(c, txn_id: int) -> None:
    _remove(c, "card_txn", txn_id)
    _remove(c, "card_gap", txn_id)
    c.execute("DELETE FROM spending_gaps WHERE txn_id = ?", (txn_id,))
    for row in _all(c, "SELECT id FROM bank_messages WHERE status = 'applied'"
                       " AND json_extract(result_json, '$.card_txn_id') = ?", (txn_id,)):
        _remove(c, "sms", row["id"])


def _sync_gaps(c, card_id: int) -> None:
    """A card's balance corrections are spending without a description. Charges whose SMS
    came later and said "already in the balance" are part of them, so they come off."""
    since = ""
    for gap in _all(c, "SELECT t.* FROM spending_gaps g JOIN transactions t ON t.id = g.txn_id"
                       " WHERE g.account_id = ? ORDER BY t.txn_date, t.id", (card_id,)):
        day = _day(gap["txn_date"])
        if since == day:
            since = (date.fromisoformat(day) - timedelta(days=1)).isoformat()
        known = _one(c, "SELECT COALESCE(SUM(CASE WHEN kind = 'card_refund' THEN -1 ELSE 1 END *"
                        " COALESCE(json_extract(result_json, '$.amount'), 0)), 0) AS t FROM bank_messages"
                        " WHERE account_id = ? AND status = 'applied' AND kind IN ('card_charge', 'card_refund')"
                        " AND json_extract(result_json, '$.included') = 1"
                        " AND SUBSTR(event_at, 1, 10) > ? AND SUBSTR(event_at, 1, 10) <= ?"
                        " AND NOT EXISTS (SELECT 1 FROM spending_links l WHERE l.parent_kind = 'sms'"
                        " AND l.parent_ref = CAST(bank_messages.id AS TEXT) AND l.child_kind = 'card_txn')",
                     (card_id, since, day))["t"]
        left = round(gap["amount"] - max(known, 0.0), 2)
        if left > 0:
            from_bank = gap["description"] in GAP_DESCRIPTIONS[1:3]
            _upsert(c, day=day, amount=left, source="card", account_id=card_id, ref_kind="card_gap",
                    ref_id=gap["id"], category=_slot_category("fees") if from_bank else "",
                    note="The bank's figure was lower than the app's: often a fee, or a charge with no SMS."
                    if from_bank else "The card's balance was lower than the app's. What it was for isn't known.")
        else:
            _remove(c, "card_gap", gap["id"])
        since = day


# ── budget ───────────────────────────────────────────────────────────────────

def _cycle(c) -> str:
    return _setting(c, CYCLE_SETTING, "0")


@_hook
def new_budget_cycle(c) -> None:
    """The budget was reset: what was paid stays spent, and new ticks are new spends."""
    _set_setting(c, CYCLE_SETTING, int(_cycle(c)) + 1)
    _set_setting(c, CYCLE_START_SETTING, _now())


def _is_subscription(item) -> bool:
    return item["category"] == "Subscriptions" or bool("is_subscription" in item.keys() and item["is_subscription"])


def _item_parts(c, prefix: str) -> list[dict]:
    """Every record of one item's payments this cycle, oldest first, wherever it waits."""
    parts = [{"where": "ledger", "ref": r["ref_id"], "amount": r["amount"], "id": r["id"]} for r in _all(
        c, "SELECT * FROM spending WHERE ref_kind = 'budget' AND ref_id LIKE ?", (prefix + "%",))]
    for table, kind, ref in (("spending_links", "child_kind", "child_ref"), ("spending_skips", "ref_kind", "ref_id")):
        parts += [{"where": table, "ref": r[ref], "amount": json.loads(r["row_json"])["amount"]} for r in _all(
            c, f"SELECT * FROM {table} WHERE {kind} = 'budget' AND {ref} LIKE ? AND row_json != ''",
            (prefix + "%",))]
    return sorted(parts, key=lambda p: int(p["ref"].rsplit(":", 1)[1]))


def _sync_budget(c, item_id: int, edited: bool = False, day: str = "") -> None:
    """Make the item's rows add up to what is paid on it this cycle: a payment adds a row
    for today, taking one back removes the newest. An edited figure corrects the last row."""
    item = _one(c, "SELECT * FROM budget_items WHERE id = ?", (item_id,))
    if item is None:
        return
    paid = float(item["paid_amount"] or 0)
    if item["is_checked"]:   # a bill can come higher than planned
        paid = max(paid, float(item["amount"]))
    today, cycle = day or date.today().isoformat(), _cycle(c)
    prefix = f"{item_id}:{cycle}:"
    if _need(c, item["category"]) == "save":
        _sync_transfers(c, paid or float(item["amount"]), today)
        paid = 0.0
    charge = _link_of(c, "budget_item", f"{item_id}:{cycle}")
    if charge and charge["parent_kind"]:
        paid = 0.0   # a card or bank charge is the record of this payment

    diff = round(paid - sum(p["amount"] for p in _item_parts(c, prefix)), 2)
    if diff < 0:   # taken back
        for part in reversed(_item_parts(c, prefix)):
            if diff > -0.005:
                break
            if part["where"] == "ledger" and part["amount"] + diff > 0.005:
                _update(c, part["id"], amount=round(part["amount"] + diff, 2))
                diff = 0.0
            else:
                _remove(c, "budget", part["ref"])
                diff = round(diff + part["amount"], 2)
    if diff > 0.005:
        parts = _item_parts(c, prefix)
        last = parts[-1] if parts else None
        if edited and last and last["where"] == "ledger":
            _update(c, last["id"], amount=round(last["amount"] + diff, 2))
        else:
            number = int(last["ref"].rsplit(":", 1)[1]) + 1 if last else 1
            _upsert(c, day=today, amount=diff, category=item["category"], merchant=item["description"] or item["category"],
                    source="budget", ref_kind="budget", ref_id=f"{prefix}{number}",
                    is_subscription=_is_subscription(item))
            if item["is_checked"]:
                _find_named_charge(c, item, today)
    if edited:
        need = _need(c, item["category"])
        c.execute("UPDATE spending SET merchant = ?, merchant_key = ? WHERE ref_kind = 'budget' AND ref_id LIKE ?",
                  ((item["description"] or item["category"])[:80], merchant_key(item["description"]), prefix + "%"))
        c.execute("UPDATE spending SET category = ?, need = ? WHERE ref_kind = 'budget' AND ref_id LIKE ?"
                  " AND category_locked = 0", (item["category"] if need != UNSORTED else UNCATEGORISED, need, prefix + "%"))


@_hook
def sync_budget(c, item_id: int, edited: bool = False) -> None:
    """A budget item was ticked, unticked, part-paid or edited."""
    _sync_budget(c, item_id, edited)


def _claim_item(c, item, cycle: str, charge: dict) -> None:
    """*charge* paid the whole of *item*: its real figure counts, the tick doesn't."""
    c.execute("INSERT OR REPLACE INTO spending_links (child_kind, child_ref, parent_kind, parent_ref)"
              " VALUES ('budget_item', ?, ?, ?)",
              (f"{item['id']}:{cycle}", charge["ref_kind"], charge["ref_id"]))
    _sync_budget(c, item["id"])
    _inherit(c, _get(c, charge["ref_kind"], charge["ref_id"]), item["category"], _is_subscription(item),
             child=("budget_item", f"{item['id']}:{cycle}"))


def _close(a: float, b: float) -> bool:
    return abs(a - b) <= 0.25 * max(a, b)


def _said(c) -> list:
    try:
        said = json.loads(_setting(c, NOT_BILLS_SETTING) or "[]")
    except ValueError:
        said = []
    return said if isinstance(said, list) else []


not_these_bills = _public(_said)


@_public
def not_this_bill(c, item_id: int, shop: str, how_sure: int) -> None:
    """Remember that charges at *shop* don't pay this budget item."""
    _set_setting(c, NOT_BILLS_SETTING, json.dumps(bill_match.refuse(_said(c), item_id, shop, how_sure), ensure_ascii=False))


@_hook
def leave_bill(c, msg_id: int, item_id: int) -> None:
    """The user says this message's charge didn't pay the item: each counts as what it is."""
    link = _one(c, "SELECT * FROM spending_links WHERE child_kind = 'budget_item' AND parent_kind = 'sms'"
                   " AND parent_ref = ? AND child_ref LIKE ?", (str(msg_id), f"{int(item_id)}:%"))
    if link:
        c.execute("DELETE FROM spending_links WHERE child_kind = 'budget_item' AND child_ref = ?", (link["child_ref"],))
        _take_back(c, dict(link))
        if link["child_ref"].partition(":")[2] == _cycle(c):
            _sync_budget(c, int(item_id))
    else:   # only its category came from the bill
        _reguess(c, "sms", str(msg_id))


def _bill_fits(c, item, charge) -> bool:
    """Is *charge* the payment of the ticked *item*, though the figures differ a little?"""
    price, shop = float(item["amount"]), charge["merchant"]
    if not _close(price, charge["amount"]) or not _names_match(item["description"], shop):
        return False
    sure = bill_match.rank(item["description"] or "", shop, *shop_kind(shop), same=abs(price - charge["amount"]) < 0.011,
                           close=True, apart=bill_match.days_apart(item["billing_day"], int(charge["day"][8:10])))
    return sure >= bill_match.PRICE and sure > bill_match.refused(_said(c), item["id"], shop)


def _find_named_charge(c, item, today: str) -> None:
    """A ticked bill whose charge is slightly different (Vodafone 300 vs 315.50)."""
    cycle = _cycle(c)
    if _link_of(c, "budget_item", f"{item['id']}:{cycle}") or not _one(
            c, "SELECT 1 FROM spending WHERE ref_kind = 'budget' AND ref_id LIKE ?", (f"{item['id']}:{cycle}:%",)):
        return
    since = max(_around(today, 10)[0], _setting(c, CYCLE_START_SETTING)[:10])
    for row in _all(c, "SELECT * FROM spending WHERE ref_kind IN ('sms', 'card_txn') AND direction = 'out'"
                       " AND day BETWEEN ? AND ? ORDER BY day DESC", (since, today)):
        row = dict(row)
        if (_bill_fits(c, item, row)
                and not _children(c, row["ref_kind"], row["ref_id"])):
            _claim_item(c, item, cycle, row)
            return


def _pay_named_item(c, charge: dict) -> None:
    """The same match when the charge comes after the tick."""
    cycle = _cycle(c)
    if charge["day"] < _setting(c, CYCLE_START_SETTING)[:10] or _children(c, charge["ref_kind"], charge["ref_id"]):
        return
    start, end = _around(charge["day"], 10)
    for row in _all(c, "SELECT * FROM spending WHERE ref_kind = 'budget' AND day BETWEEN ? AND ?", (start, end)):
        parts = row["ref_id"].split(":")
        if len(parts) != 3 or parts[1] != cycle or _link_of(c, "budget", row["ref_id"]):
            continue
        item = _one(c, "SELECT * FROM budget_items WHERE id = ?", (int(parts[0]),))
        if (item and item["is_checked"] and _bill_fits(c, item, charge)
                and not _link_of(c, "budget_item", f"{item['id']}:{cycle}")):
            _claim_item(c, item, cycle, charge)
            return


def _link_subscription(c, msg, item_id: int) -> None:
    """The SMS code matched this charge to a budget item and ticked it."""
    item, charge = _one(c, "SELECT * FROM budget_items WHERE id = ?", (item_id,)), _get(c, "sms", msg["id"])
    if item is None or charge is None:
        return
    cycle = _cycle(c)
    linked = _link_of(c, "budget_item", f"{item_id}:{cycle}")
    if not linked and (msg["applied_at"] or "") >= _setting(c, CYCLE_START_SETTING):
        _claim_item(c, item, cycle, charge)
    else:
        _inherit(c, charge, item["category"], item["is_subscription"])


# ── not spending / the same spend ────────────────────────────────────────────

def _skip(c, row: dict, reason: str) -> None:
    c.execute("INSERT OR REPLACE INTO spending_skips VALUES (?, ?, ?, ?, ?)",
              (row["ref_kind"], row["ref_id"], reason, row["day"],
               json.dumps({f: row[f] for f in ROW_FIELDS}, ensure_ascii=False)))
    c.execute("DELETE FROM spending WHERE id = ?", (row["id"],))


def _unlink(c, child_kind: str, child_ref: str) -> None:
    """The user says the two records are different spends."""
    link = _link_of(c, child_kind, child_ref)
    if not link or not link["parent_kind"]:
        return
    c.execute("UPDATE spending_links SET parent_kind = '', parent_ref = '', row_json = '', gave_json = ''"
              " WHERE child_kind = ? AND child_ref = ?", (child_kind, child_ref))
    _take_back(c, link)
    if link["row_json"]:
        _insert(c, json.loads(link["row_json"]))
    elif child_kind == "budget_item":
        item_id, _, cycle = child_ref.partition(":")
        if cycle == _cycle(c):
            _sync_budget(c, int(item_id))


# ── backfill ─────────────────────────────────────────────────────────────────

def _backfill(c) -> None:
    for row in _all(c, "SELECT id FROM bank_messages WHERE status = 'applied' ORDER BY event_at, id"):
        _sync_sms(c, row["id"])
    from_sms = set()
    for row in _all(c, "SELECT result_json FROM bank_messages WHERE status = 'applied'"):
        result = json.loads(row["result_json"] or "{}")
        from_sms |= {result.get("card_txn_id"), (result.get("check") or {}).get("txn_id")}
    updates = {(round(r["amount"] or 0, 2), r["description"]) for r in _all(
        c, "SELECT amount, description FROM event_log WHERE entity_type = 'CreditCard' AND action = 'balance_updated'")}
    for txn in _all(c, "SELECT * FROM transactions ORDER BY id"):
        amount, what = round(txn["amount"], 2), txn["description"] or ""
        if txn["id"] in from_sms or amount <= 0:
            continue
        update = (amount, what or f"{txn['txn_type']} {CUR} {amount:,.2f}") in updates
        _card_txn(c, txn["id"], update or (what in GAP_DESCRIPTIONS and what != ""))
    _backfill_budget(c)


def _backfill_budget(c) -> None:
    """Every tick in budget_history that a reset ended was a payment; one the user took back
    wasn't. The items ticked now go through the normal path, so they can still be undone."""
    def seconds(text):
        try:
            return datetime.fromisoformat(text).timestamp()
        except ValueError:
            return 0.0
    history = [dict(r) for r in _all(c, "SELECT * FROM budget_history ORDER BY logged_at, id")]
    resets = [seconds(r["logged_at"]) for r in _all(
        c, "SELECT logged_at FROM event_log WHERE entity_type = 'Budget'"
           " AND action IN ('reset', 'auto_reset', 'paycheck_cycle')")]
    unticks = [seconds(h["logged_at"]) for h in history if h["action"] == "unchecked"]

    def was_reset(at: float, ticked: float) -> bool:
        return (any(-2 <= r - at <= 10 for r in resets) or sum(abs(u - at) <= 3 for u in unticks) >= 3
                or at - ticked > 20 * 86400)

    spans: list[dict] = []
    open_spans: dict = {}
    for h in history:
        at = seconds(h["logged_at"])
        if h["action"] == "checked":
            if h["item_id"] in open_spans:
                open_spans.pop(h["item_id"])["end"] = at
            span = {"h": h, "start": at, "end": None, "undone": False, "sms": None}
            open_spans[h["item_id"]] = span
            spans.append(span)
        elif h["item_id"] in open_spans:
            span = open_spans.pop(h["item_id"])
            span["end"], span["undone"] = at, not was_reset(at, span["start"])

    # Ticks that a subscription SMS made or found are the SMS's spend.
    for msg in _all(c, "SELECT * FROM bank_messages WHERE status = 'applied'"
                       " AND json_extract(result_json, '$.sub_item_id') IS NOT NULL"):
        item_id, at = json.loads(msg["result_json"])["sub_item_id"], seconds(msg["applied_at"] or "")
        for span in spans:
            if span["h"]["item_id"] == item_id and span["start"] <= at + 5 and (span["end"] or math.inf) > at:
                span["sms"] = msg["id"]

    items = {r["id"]: r for r in _all(c, "SELECT * FROM budget_items")}
    linked = {r["child_ref"]: r["child_kind"] for r in _all(
        c, "SELECT * FROM spending_links WHERE child_kind = 'budget_item'")}
    current: dict = {}
    for span in spans:
        h, item = span["h"], items.get(span["h"]["item_id"])
        if span["undone"]:
            continue
        if span["end"] is None and item is not None and item["is_checked"]:
            current[item["id"]] = (h["logged_at"][:10], span["sms"])
            continue
        if not h["amount"] or h["amount"] <= 0 or _need(c, h["category"]) == "save" or span["sms"]:
            continue
        _upsert(c, day=h["logged_at"], amount=h["amount"], category=h["category"] or "",
                merchant=h["item_description"] or h["category"] or "", source="budget", ref_kind="budget",
                ref_id=f"h{h['id']}", is_subscription=h["category"] == "Subscriptions")

    # A subscription SMS from an earlier cycle must not stand in for today's tick.
    for ref in linked:
        item_id = int(ref.partition(":")[0])
        if not current.get(item_id, ("", None))[1]:
            c.execute("DELETE FROM spending_links WHERE child_kind = 'budget_item' AND child_ref = ?", (ref,))
    for item in items.values():
        if item["is_checked"] or (item["paid_amount"] or 0) > 0:
            day = current.get(item["id"], ("", None))[0]
            if not day:
                paid = _one(c, "SELECT MAX(logged_at) AS at FROM disc_log WHERE entity = 'Budget Partial Pay'"
                               " AND INSTR(description, ?) > 0", (item["description"] or item["category"],))
                day = _day(paid["at"] or _setting(c, "budget_last_reset_date"))
            _sync_budget(c, item["id"], day=day)


# ── page and API ─────────────────────────────────────────────────────────────

class InputError(ValueError):
    """Bad input; the text is shown to the user."""


def parse_amount(value, label="amount", zero=False) -> float:
    try:
        if isinstance(value, bool):
            raise ValueError
        amount = round(float(value), 2)
    except (TypeError, ValueError):
        raise InputError(f"Enter a valid {label}") from None
    if not math.isfinite(amount) or amount < 0 or (amount == 0 and not zero) or amount > MAX_AMOUNT:
        raise InputError(f"Enter a valid {label}")
    return amount


def parse_day(value, default="") -> str:
    if value in (None, "") and default is not None:
        return default or date.today().isoformat()
    try:
        return date.fromisoformat(str(value)).isoformat()
    except ValueError:
        raise InputError("Enter a valid date") from None


def parse_text(value, limit, label, required=False) -> str:
    if value is not None and not isinstance(value, str):
        raise InputError(f"Enter a valid {label}")
    text = (value or "").strip()
    if required and not text:
        raise InputError(f"Enter a {label}")
    if len(text) > limit:
        raise InputError(f"Keep the {label} under {limit} characters")
    return text


def parse_category(db, value) -> str:
    if value in (None, "", UNCATEGORISED):
        return UNCATEGORISED
    if value not in [x["name"] for x in choices(db)]:
        raise InputError("Choose a category from the list")
    return value


def json_body() -> dict:
    data = request.get_json(silent=True)
    if not isinstance(data, dict):
        raise InputError("Send the details as JSON")
    return data


def json_errors(view):
    @functools.wraps(view)
    def wrapper(*args, **kwargs):
        try:
            return view(*args, **kwargs)
        except InputError as exc:
            return jsonify({"ok": False, "error": str(exc)}), 422
    return wrapper


def all_or_nothing(db):
    """Decorator for a view that changes several things: every write is kept, or none.
    Goes under @json_errors, so a refused request undoes what it had started."""
    def decorate(view):
        @functools.wraps(view)
        def wrapper(*args, **kwargs):
            with db.transaction():
                return view(*args, **kwargs)
        return wrapper
    return decorate


def bank_or_error(db, account_id) -> dict:
    account = db.get_account(account_id) if isinstance(account_id, int) and not isinstance(account_id, bool) else None
    if account is None or account["kind"] != "bank" or account["is_archived"]:
        raise InputError("Choose one of your bank accounts")
    in_main(db, account)
    return account


def in_main(db, account: dict) -> None:
    """Refuse to take main-currency money out of an account kept in another currency: only
    the bank knows what it really took."""
    if not db.in_main_currency(account):
        raise InputError(f"{account['name']} is in {account['currency']}. Choose an account in {CUR}, "
                         "or change its balance on the Accounts page.")


def take_from_bank(db, account: dict, amount: float, what: str) -> None:
    """Money left the bank (negative: came back). Moves DISC and logs it."""
    old = db.get_discretionary_balance()["discretionary"]
    after = round(db.get_account_balance(account) - amount, 2)
    db.set_account_balance(account, after)
    db.log_disc_event(account["name"], old, db.get_discretionary_balance()["discretionary"],
                      f"{'−' if amount > 0 else '+'}{CUR} {abs(amount):,.2f} {what}")
    db.log_event("Payroll", "spending", entity_name=account["name"], description=what, amount=abs(amount))


def bank_checked_since(db, account: dict, created_at: str) -> bool:
    """The balance was typed again or set by an SMS after *created_at*, so it already
    reflects what happened before."""
    row = db._execute("SELECT 1 FROM event_log WHERE entity_type = 'Payroll' AND action = 'updated'"
                      " AND entity_name = ? AND logged_at > ? LIMIT 1", (account["name"], created_at), fetch="one")
    return (row is not None or db.latest_bank_figure_at(account["id"]) > created_at[:16]
            or (account["last_verified"] or "") > created_at[:10])


def _month(value) -> tuple[str, str, str]:
    try:
        first = date.fromisoformat(f"{value}-01") if value else date.today().replace(day=1)
        if not 2000 <= first.year <= 2100:
            raise ValueError
    except ValueError:
        raise InputError("Enter a valid month") from None
    last = (first.replace(day=28) + timedelta(days=4)).replace(day=1) - timedelta(days=1)
    return first.isoformat()[:7], first.isoformat(), last.isoformat()


choices = _public(_choices)


@_public
def _month_view(c, start: str, end: str) -> dict:
    names = {r["id"]: r["name"] for r in _all(c, "SELECT id, name FROM accounts")}
    covers: dict = {}
    for link in _all(c, "SELECT * FROM spending_links WHERE parent_kind != ''"):
        if link["row_json"]:
            row = json.loads(link["row_json"])
            what = {"label": row["merchant"] or row["category"], "source": row["source"], "amount": row["amount"]}
        else:
            item = _one(c, "SELECT description, category, amount FROM budget_items WHERE id = ?",
                        (int(link["child_ref"].partition(":")[0]),))
            if item is None:
                continue
            what = {"label": item["description"] or item["category"], "source": "budget", "amount": item["amount"]}
        covers.setdefault((link["parent_kind"], link["parent_ref"]), []).append(
            {**what, "kind": link["child_kind"], "ref": link["child_ref"]})
    kinds = {str(r["id"]): r["kind"] for r in _all(c, "SELECT id, kind FROM bank_messages")}

    def view(row) -> dict:
        row = dict(row)
        label = row["merchant"] or (SMS_LABELS.get(kinds.get(row["ref_id"], ""), "") if row["ref_kind"] == "sms" else "")
        return {
            "id": row.get("id"), "day": row["day"], "amount": row["amount"], "direction": row["direction"],
            "category": row["category"], "need": row["need"], "note": row["note"],
            "merchant": row["merchant"], "source": row["source"], "account": names.get(row["account_id"], ""),
            "label": label or ("Card balance difference" if row["ref_kind"] == "card_gap" else
                               "Cash" if row["source"] == "cash" else row["category"]),
            "is_subscription": bool(row["is_subscription"]), "ref_kind": row["ref_kind"], "ref_id": row["ref_id"],
            "bank_moved": bool(row["bank_moved"]), "account_id": row["account_id"], "created_at": row["created_at"],
            "can_learn": bool(row["merchant_key"]) and row["ref_kind"] not in ("budget", "card_gap"),
            "covers": covers.get((row["ref_kind"], row["ref_id"]), []),
        }
    items = [view(r) for r in _all(c, "SELECT * FROM spending WHERE day BETWEEN ? AND ? ORDER BY day DESC, id DESC",
                                   (start, end))]
    skipped = [{**view(json.loads(r["row_json"])), "reason": r["reason"]} for r in _all(
        c, "SELECT * FROM spending_skips WHERE day BETWEEN ? AND ? ORDER BY day DESC", (start, end))]
    first = _one(c, "SELECT MIN(day) AS d FROM spending")["d"]
    return {**_totals(c, start, end), "items": items, "skipped": skipped, "first_day": first or ""}


def _since_paycheck(db, start: str) -> dict | None:
    """For someone with several paychecks: what went out since the last one, when that isn't the one
    the month started with."""
    last = paydays.last_paycheck(db) if paydays.times(db) == "many" else None
    if not last or last["day"] <= start:
        return None
    return {"day": last["day"], "name": last["name"], "total": totals(db, last["day"], date.today().isoformat())["total"]}


@_public
def _row_by_id(c, row_id: int):
    row = _one(c, "SELECT * FROM spending WHERE id = ?", (row_id,))
    return dict(row) if row else None


@_public
def _similar(c, amount: float, day: str, account_id=None) -> dict | None:
    """A recorded charge that a manual entry may be repeating."""
    start, end = _around(day, 1)
    row = _one(c, "SELECT * FROM spending WHERE ref_kind IN ('sms', 'card_txn', 'budget') AND direction = 'out'"
                  " AND ABS(amount - ?) < 0.011 AND day BETWEEN ? AND ?"
                  " AND (account_id IS NULL OR ? IS NULL OR account_id = ?) LIMIT 1",
               (amount, start, end, account_id, account_id))
    return {"id": row["id"], "label": row["merchant"] or row["category"], "day": row["day"]} if row else None


@_public
def _recategorise(c, row: dict, category: str, always: bool) -> int:
    """Returns how many other rows of the same merchant changed too."""
    _update(c, row["id"], category=category, need=_need(c, category), category_locked=1)
    if not always or not row["merchant_key"] or row["ref_kind"] in ("budget", "card_gap"):
        return 0
    if category == UNCATEGORISED:
        c.execute("DELETE FROM merchant_rules WHERE merchant_key = ?", (row["merchant_key"],))
        return 0
    c.execute("INSERT INTO merchant_rules (merchant_key, merchant, category) VALUES (?, ?, ?)"
              " ON CONFLICT(merchant_key) DO UPDATE SET category = excluded.category, merchant = excluded.merchant",
              (row["merchant_key"], row["merchant"], category))
    return c.execute("UPDATE spending SET category = ?, need = ? WHERE merchant_key = ? AND id != ?"
                     " AND category_locked = 0 AND ref_kind NOT IN ('budget', 'card_gap')",
                     (category, _need(c, category), row["merchant_key"], row["id"])).rowcount


@_public
def _skip_row(c, row: dict) -> None:
    _skip(c, row, "user")


@_public
def _restore_skip(c, kind: str, ref: str) -> bool:
    skip = _one(c, "SELECT * FROM spending_skips WHERE ref_kind = ? AND ref_id = ?", (kind, ref))
    if skip is None:
        return False
    c.execute("DELETE FROM spending_skips WHERE ref_kind = ? AND ref_id = ?", (kind, ref))
    _insert(c, json.loads(skip["row_json"]))
    return True


@_public
def _separate(c, kind: str, ref: str) -> None:
    _unlink(c, kind, ref)


@_public
def _charges_near(c, row: dict) -> list[dict]:
    start, end = _around(row["day"], 35)
    return [{"id": r["id"], "label": r["merchant"] or "Charge", "day": r["day"], "amount": r["amount"]} for r in _all(
        c, "SELECT * FROM spending WHERE ref_kind IN ('sms', 'card_txn') AND direction = 'out' AND id != ?"
           " AND day BETWEEN ? AND ? ORDER BY ABS(amount - ?), day DESC LIMIT 12",
        (row["id"], start, end, row["amount"]))]


@_public
def _same_as(c, child_id: int, parent_id: int) -> bool:
    child, parent = (dict(r) if r else None for r in (
        _one(c, "SELECT * FROM spending WHERE id = ?", (i,)) for i in (child_id, parent_id)))
    if not child or not parent or child_id == parent_id or not _is_charge(parent) or child["ref_kind"] == "sms" \
            or child["direction"] != "out":
        return False
    _attach(c, child, parent)
    return True


def register(app, ctx) -> None:
    db = ctx.db

    def row_or_error(row_id: int) -> dict:
        row = _row_by_id(db, row_id)
        if row is None:
            raise InputError("That entry isn't there any more")
        return row

    @app.route("/spending")
    def spending_page():
        return render_template("spending.html")

    @app.route("/api/spending")
    @json_errors
    def api_spending():
        """*month*: that calendar month. *at*: the person's own month that holds this day, today's when
        it is empty (from one paycheck to the next, features/paydays.py)."""
        at, today = request.args.get("at"), date.today()
        if at is None:
            month, start, end = _month(request.args.get("month"))
            before = (date.fromisoformat(start) - timedelta(days=1)).isoformat()
            prev_from, extra = before[:7] + "-01", {}
        else:
            mine = paydays.month_of(db, date.fromisoformat(parse_day(at)) if at else today, today)
            start, end, month = mine["from"].isoformat(), mine["until"].isoformat(), mine["from"].isoformat()[:7]
            before = (mine["from"] - timedelta(days=1)).isoformat()
            prev_from = paydays.month_of(db, mine["from"] - timedelta(days=1), today)["from"].isoformat()
            extra = {"mine": {"from": start, "until": end, "open": mine["open"], "by": mine["by"], "before": before, "prev_from": prev_from,
                              "after": "" if mine["open"] else (mine["until"] + timedelta(days=1)).isoformat(),
                              "due": mine["due"].isoformat() if mine["due"] else "",
                              "since": _since_paycheck(db, start) if mine["open"] else None},
                     "pay": {"times": paydays.times(db), "ask": paydays.as_json(db, today)["ask"]}}
        view = {**_month_view(db, start, end), **extra}
        if at is not None and mine["open"]:     # for the phone, which turns to them without a connection
            view["mine"]["months"] = paydays.months_since(db, view["first_day"], today)
        banks = db.get_accounts("bank")
        by_id = {b["id"]: b for b in banks}
        for item in view["items"]:
            if item["bank_moved"]:
                bank = by_id.get(item["account_id"])
                item["put_back"] = bool(bank) and not bank_checked_since(db, bank, item["created_at"])
        return jsonify({**view, "month": month, "prev_total": totals(db, prev_from, before)["total"],
                        "categories": choices(db), "today": date.today().isoformat(),
                        "banks": [{"id": b["id"], "name": b["name"], "balance": round(db.get_account_balance(b), 2),
                                   "sms": bool(b["sms_digits"])} for b in banks if db.in_main_currency(b)]})

    @app.route("/api/spending", methods=["POST"])
    @json_errors
    @all_or_nothing(db)
    def api_spending_add():
        data = json_body()
        amount, day = parse_amount(data.get("amount")), parse_day(data.get("day"))
        if day > date.today().isoformat():
            raise InputError("That day hasn't come yet")
        category = parse_category(db, data.get("category"))
        merchant = parse_text(data.get("merchant"), 80, "name")
        note = parse_text(data.get("note"), 500, "note")
        source = data.get("source")
        if source not in ("bank", "cash"):
            raise InputError("Choose bank or cash")
        account = bank_or_error(db, data.get("account_id")) if source == "bank" else None
        take_off = source == "bank" and data.get("take_off") is True
        if source == "bank" and not data.get("anyway"):
            same = _similar(db, amount, day, account["id"])
            if same:
                return jsonify({"ok": True, "recorded": False, "same": same})
        row_id = record(db, day=day, amount=amount, category=category, merchant=merchant, note=note,
                        source="cash" if source == "cash" else "manual",
                        account_id=account["id"] if account else None, category_locked=category != UNCATEGORISED,
                        bank_moved=take_off, link=not data.get("anyway"))
        if take_off:
            take_from_bank(db, account, amount, f"spent: {merchant or category}")
        db.log_event("Spending", "added", entity_name=merchant or category,
                     description=f"{category} · {account['name'] if account else 'Cash'}", amount=amount)
        return jsonify({"ok": True, "recorded": True, "id": row_id, "recount_cash": source == "cash"})

    @app.route("/api/spending/<int:row_id>", methods=["PUT"])
    @json_errors
    @all_or_nothing(db)
    def api_spending_update(row_id):
        data, row = json_body(), row_or_error(row_id)
        also = 0
        if "category" in data:
            also = _recategorise(db, row, parse_category(db, data["category"]), data.get("always") is True)
        if "note" in data:
            with _tx(db) as c:
                _update(c, row_id, note=parse_text(data["note"], 500, "note"))
        return jsonify({"ok": True, "also": also})

    @app.route("/api/spending/<int:row_id>", methods=["DELETE"])
    @json_errors
    @all_or_nothing(db)
    def api_spending_delete(row_id):
        """Only entries typed here; the others are undone where they were made."""
        row = row_or_error(row_id)
        if row["ref_kind"] != "manual":
            raise InputError("Undo this where it was recorded, or mark it as not spending")
        put_back = bool(row["bank_moved"]) and (request.get_json(silent=True) or {}).get("put_back") is True
        remove(db, "manual", row["ref_id"])
        account = db.get_account(row["account_id"]) if put_back else None
        if account:
            take_from_bank(db, account, -row["amount"], f"entry deleted: {row['merchant'] or row['category']}")
        db.log_event("Spending", "deleted", entity_name=row["merchant"] or row["category"], amount=row["amount"])
        return jsonify({"ok": True, "put_back": bool(account)})

    @app.route("/api/spending/<int:row_id>/skip", methods=["POST"])
    @json_errors
    @all_or_nothing(db)
    def api_spending_skip(row_id):
        row = row_or_error(row_id)
        _skip_row(db, row)
        return jsonify({"ok": True})

    @app.route("/api/spending/restore", methods=["POST"])
    @json_errors
    @all_or_nothing(db)
    def api_spending_restore():
        data = json_body()
        if not _restore_skip(db, str(data.get("kind") or ""), str(data.get("ref") or "")):
            raise InputError("That entry isn't there any more")
        return jsonify({"ok": True})

    @app.route("/api/spending/separate", methods=["POST"])
    @json_errors
    @all_or_nothing(db)
    def api_spending_separate():
        data = json_body()
        _separate(db, str(data.get("kind") or ""), str(data.get("ref") or ""))
        return jsonify({"ok": True})

    @app.route("/api/spending/<int:row_id>/charges")
    @json_errors
    def api_spending_charges(row_id):
        return jsonify({"charges": _charges_near(db, row_or_error(row_id))})

    @app.route("/api/spending/<int:row_id>/same-as", methods=["POST"])
    @json_errors
    @all_or_nothing(db)
    def api_spending_same_as(row_id):
        other = json_body().get("id")
        if not isinstance(other, int) or abs(other) > 2**53 or not _same_as(db, row_id, other):
            raise InputError("Those two can't be the same spend")
        return jsonify({"ok": True})
