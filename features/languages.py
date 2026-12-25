"""The app in Arabic and Spanish.

Every page and every answer is written in English. The dictionaries in static/i18n hold what
each English sentence is called in the other language: the browser says it while a page opens
(static/i18n.js), and for the phone app, which asks with an X-Language header, the sentences
in an answer are said here. Names, categories and everything else the app is keyed by stay as
they are saved. Figures keep the digits 0 to 9.

In a dictionary {} stands for a figure or a name; the translation calls them {1}, {2}, … in the
order of the English sentence. Arabic counts in more ways than one: "two~few~many~other" gives
a form for each, picked by the first figure. Text the dictionary doesn't know stays as it is, and
so does a sentence of which a longer part isn't known: half a sentence says less than none.
Religious texts are left out of the dictionaries on purpose, until someone who knows them has
checked a translation.
static/i18n.js follows the same rules. Change both together; tests/test_languages.py compares them.
"""
import hashlib
import json
import re
from functools import lru_cache
from pathlib import Path

from flask import g, jsonify, request

from marriage_template import MARRIAGE_TEMPLATE

LANGUAGES = {"en": "English", "ar": "العربية", "es": "Español"}
RTL = {"ar"}
COOKIE = "language"
FOLDER = Path(__file__).resolve().parent.parent / "static" / "i18n"

HOLE = re.compile(r"\{(\d+)\}")
WORD = re.compile(r"[A-Za-z’]+")
SENTENCES = re.compile(r"(?<=[.!?…:]) +(?=[^a-z])|\n+")
LOWER = re.compile("[a-z]")
# Pay {} {}: a name and an amount, so the amount is looked for first.
TWO, NAME_AMOUNT = "(.+?)\\ (.+?)", r"(.+?)\ ([−+]?(?:[A-Z]{3} )?[−+]?[0-9][0-9,.]*%?)"
NEXT = re.compile(r"[.!?…] +[A-Z]")
PIECES = 400
# A religious text is said as a whole or not at all, never a sentence of it.
WHOLE = re.compile(r"[Ff]iqh|Quran|\bharam\b|al-Ifta|Azhar|scholar|fatwa")
LISTED = re.compile(r"( · |^· | ·$| — | – | - | → | \+ | / |^\[|\] )")
IN_A_ROW = re.compile(r" · |[:;] |, (?![0-9])|^[·+—–:;]|[·+—–:;]$")
PARTS = re.compile(r"(, |; |: | \(|\) |\)$|^\()")
# The small words a name rarely has: where one is left over, a piece of a sentence isn't known.
# None of them is a Spanish word too.
SMALL = re.compile(r"(?:^|(?<=[^A-Za-z’]))(?:the|of|to|is|isn’t|was|are|aren’t|were|it|its|it’s|and|or|in|on|at|for|from|by|with|without|you|your|not|have|had|be|been"
                   r"|this|that|there|then|than|left|more|most|when|if|which|what|what’s|will|would|can|can’t|don’t|doesn’t|didn’t|only|each|every|until|since|below|above)(?![A-Za-z’])")
MONTHS = "January|February|March|April|May|June|July|August|September|October|November|December"
DAYS = "Monday|Tuesday|Wednesday|Thursday|Friday|Saturday|Sunday"
# 4 Dec, Fri, 4 Dec 2026, December 2026, Friday, December 4: what the pages and the answers write.
DATE = re.compile("^(?:({0}),? )?(?:([0-9]{{1,2}}) )?({1})(?: ([0-9]{{1,2}})(?=,|$))?(?:,? ([0-9]{{4}}))?(?:,? ([0-9]{{1,2}}:[0-9]{{2}}))?$".format(
    *("|".join([names, *(n[:3] for n in names.split("|")), *(["Sept"] if names is MONTHS else [])]) for names in (DAYS, MONTHS))))


def tidy(text: str) -> str:
    return " ".join(text.replace("\u00a0", " ").replace("'", "’").split())


def _turned(text: str) -> str:
    """Paid for paid, and the other way round."""
    first = text[0]
    return (first.lower() if first.isupper() else first.upper()) + text[1:]


class Dictionary:
    def __init__(self, words: dict, code: str):
        self.code = code
        self.exact: dict[str, str] = {}
        self.patterns: dict[str, list] = {}
        for english, said in words.items():
            key = tidy(english)
            if "{}" not in key:
                self.exact[key] = said
                continue
            parts = key.split("{}")
            word = max((w for p in parts for w in WORD.findall(p)), key=len, default="")
            loose = "^" + "(.+?)".join(map(re.escape, parts)) + "$"
            shapes = [re.compile(s) for s in ([loose.replace(TWO, NAME_AMOUNT)] if TWO in loose else []) + [loose]]
            said_by = [w for p in parts for w in WORD.findall(p)]
            letters = sum(len(w) for w in said_by if not SMALL.fullmatch(w)) or len(said_by) // 3
            one = (-sum(map(len, parts)), key, shapes, letters, said)
            self.patterns.setdefault(word, []).append(one)

    def _date(self, text: str) -> str | None:
        found = DATE.match(text)
        if not found:
            return None
        weekday, day, month, after, year, time = found.groups()
        day = day or after
        said = self.exact.get(month)
        if said is None:
            return None
        of = " de " if self.code == "es" and len(month) > 3 and month != "Sept" else " "
        said = of.join(p for p in (day, said, year) if p)
        if weekday:
            said = f"{self.exact.get(weekday, weekday)}{', ' if self.code == 'es' else ' '}{said}"
        return f"{said} {time}" if time else said

    def _sentence(self, text: str, seen: dict) -> str | None:
        said = self.exact.get(text)
        if said is not None:
            return said
        fits = [p for w in set(WORD.findall(text)) for p in self.patterns.get(w, ())]
        for *_, shapes, letters, said in sorted(fits, key=lambda p: p[:2]):   # the one that says most first
            found = next(filter(None, (shape.match(text) for shape in shapes)), None)
            if not found:
                continue
            names = [None, *(self._name(hole, letters, seen) for hole in found.groups())]
            if None in names[1:]:
                continue
            if "~" in said:
                count = found[1].replace(",", "")
                if not count.isdigit():
                    continue
                said = said.split("~")[_form(int(count))]
            elif any(f"{{{i}}}" not in said and hole != "1" for i, hole in enumerate(found.groups(), 1)):
                continue                             # "one message" is what 1 message is called, not New message
            return HOLE.sub(lambda m: names[int(m[1])], said)
        return None

    def _name(self, hole: str, letters: int, seen: dict) -> str | None:
        """What stands in a {}: a figure, a name or something known, said. None for a piece of a sentence:
        "{} of {}" is a pattern too, and would fit half of what is written, and the National Bank of Egypt."""
        name = hole.strip()
        said = self._say(name, seen)
        if NEXT.search(hole) or (said is None and not letters and LOWER.search(hole)):
            return None
        said = hole.replace(name, said or name, 1) if name else hole
        if letters < 12 and IN_A_ROW.search(name):   # several things in a row: each is said by itself
            return None
        return None if SMALL.search(said) and (letters < 12 or hole.count(" ") > 4) else said

    def _known(self, text: str, seen: dict) -> str | None:
        said = self._sentence(text, seen)
        if said is None and text[:1].isalpha():
            said = self._sentence(_turned(text), seen)
            if said is not None and self.code == "es" and text[0].isupper() != said[:1].isupper():
                said = said[:1].upper() + said[1:] if text[0].isupper() else said[:1].lower() + said[1:]
        if said is None and text[-1:] in ".:!?…" and len(text) > 1:
            said = self._known(text[:-1], seen)
            if said is not None:
                said += "؟" if text[-1] == "?" and self.code == "ar" else text[-1]
        return said

    def _say(self, text: str, seen: dict | None = None) -> str | None:
        """None when nothing in it is known. *seen* holds the pieces already tried, and ends the search
        in a long text that no pattern fits."""
        seen = {} if seen is None else seen
        if text not in seen:
            if len(seen) >= PIECES or not re.search("[A-Za-z]{2}", text):
                return None
            seen[text] = None
            seen[text] = self._pieces(text, seen)
        return seen[text]

    def _pieces(self, text: str, seen: dict) -> str | None:
        said = self._date(text) or self._known(text, seen)
        if said is not None:
            return said
        for cut in (SENTENCES, LISTED, PARTS):
            pieces = cut.split(text) if cut is not SENTENCES else [text]
            if cut is SENTENCES:
                pieces, at = [], 0
                for m in SENTENCES.finditer(text):
                    pieces += [text[at:m.start()], m[0]]
                    at = m.end()
                pieces.append(text[at:])
            if len(pieces) < 2:
                continue
            out = [self._say(p, seen) if not i % 2 and p else None for i, p in enumerate(pieces)]
            if cut is PARTS and any(SMALL.search(o or p) for o, p in zip(out, pieces)):
                return None
            if any(o is not None for o in out):
                own = {", ": "، ", "; ": "؛ ", " → ": " ← "} if self.code == "ar" else {}
                return "".join(own.get(p, p) if o is None else o for o, p in zip(out, pieces))
        return None

    def say(self, text: str) -> str:
        clean = tidy(text) if "\n" not in text else "\n".join(tidy(line) for line in text.split("\n"))
        return (self.exact.get(clean) if WHOLE.search(clean) else self._say(clean)) or text


def _form(count: int) -> int:
    """Which of "two~few~many~other" a number takes in Arabic."""
    if count == 2:
        return 0
    if 3 <= count % 100 <= 10:
        return 1
    return 2 if count % 100 >= 11 else 3


def words(code: str) -> dict:
    """static/i18n/<code>.js holds one JSON object: `window.I18N = {…};`"""
    text = (FOLDER / f"{code}.js").read_text(encoding="utf-8")
    return json.loads(text[text.index("{"):text.rindex("}") + 1])


@lru_cache(maxsize=None)
def dictionary(code: str) -> Dictionary:
    return Dictionary(words(code), code)


@lru_cache(maxsize=None)
def version(code: str) -> str:
    return hashlib.sha256((FOLDER / f"{code}.js").read_bytes()).hexdigest()[:10]


def say(text: str, code: str) -> str:
    return dictionary(code).say(text) if code in LANGUAGES and code != "en" else text


# ── Answers to the phone app ─────────────────────────────────────────────────
# Only what is written to be read. The rest are names, codes and things people typed.
READ = {"error", "message", "title", "text", "note", "detail", "hint", "why", "reason", "summary", "label", "warning",
        "username_rules", "password_rules", "rate_from"}
READ_IF_WORDS = {"tip", "action", "how", "product"}      # a code word elsewhere: read only when there is a space in it
READ_INSIDE = {"milestones", "units", "products"}      # lists of names the app itself gave
OWN_NAMES = {"presets", "choices"}               # what a budget item can be called, and the currencies
LEGAL = {"privacy", "terms"}                     # whole and in English, like the pages
WEDDING = {word for row in MARRIAGE_TEMPLATE for word in row if word}      # what the marriage list starts with


def _said(value, book: Dictionary, key: str = "", inside: str = ""):
    if isinstance(value, dict):
        if key in OWN_NAMES and "name" in value:
            value = {**value, "name": book.say(value["name"])}
        return {k: _said(v, book, k, key if key in READ_INSIDE else inside) for k, v in value.items()}
    if isinstance(value, list):
        return value if key in LEGAL else [_said(v, book, key, inside) for v in value]
    if isinstance(value, str) and (key in READ or key.endswith("_label") or inside
                                   or key in READ_IF_WORDS and " " in value):
        return book.say(value)
    return value


def asked() -> str:
    """The language the phone app speaks, for this request."""
    code = request.headers.get("X-Language", "").strip().lower()[:5]
    return code if code in LANGUAGES else "en"


def _wedding(value, book: Dictionary, key: str = ""):
    """The marriage list with its own names said. They are kept in English, so everyone in it reads their language."""
    if isinstance(value, dict):
        return {k: _wedding(v, book, k) for k, v in value.items()}
    if isinstance(value, list):
        return [_wedding(v, book, key) for v in value]
    return book.say(value) if key in ("category", "room", "name") and value in WEDDING else value


@lru_cache(maxsize=None)
def _wedding_words(code: str) -> dict:
    return {say(word, code): word for word in WEDDING}


def wedding_name(text: str) -> str:
    """A name in the marriage list as it is kept: one of its own comes back in English from the phone app."""
    return _wedding_words(asked()).get(text, text)


def of_page() -> str:
    """The language of a page: the person's choice, or this browser's, or what it asks for."""
    user = g.get("user")
    for code in (user["language"] if user else None, request.cookies.get(COOKIE)):
        if code in LANGUAGES:
            return code
    return request.accept_languages.best_match(list(LANGUAGES), default="en")


def register(app, ctx) -> None:
    @app.context_processor
    def inject_language():
        code = of_page()
        return {"language": code, "languages": LANGUAGES, "language_dir": "rtl" if code in RTL else "ltr",
                "language_file": f"/static/i18n/{code}.js?v={version(code)}" if code != "en" else ""}

    # Registered after everything else, so it runs first: before an answer gets its ETag.
    @app.after_request
    def in_their_language(response):
        code = asked()
        if code != "en" and response.is_json and not response.direct_passthrough:
            data = response.get_json(silent=True)
            if isinstance(data, (dict, list)):
                book = dictionary(code)
                data = _said(_wedding(data, book) if request.path == "/api/marriage" else data, book)
                response.set_data(json.dumps(data, ensure_ascii=False))
        return response

    @app.route("/api/account/language", methods=["POST"])
    def api_account_language():
        """The language of the web pages. The phone app has its own choice, on the phone."""
        body = request.get_json(silent=True)
        code = body.get("language") if isinstance(body, dict) else None
        if code not in LANGUAGES:
            return jsonify({"ok": False, "error": "Choose one of the languages"}), 400
        ctx.auth.set_language(g.user["id"], code)
        return jsonify({"ok": True, "language": code})
