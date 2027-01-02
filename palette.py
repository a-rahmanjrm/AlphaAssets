"""
palette.py
----------
The colors of the website: the same ones as in the phone app.

A person's look (users.app_look) is one of three ready sets, or two or three colors of their
own: cards, buttons and, if they like, the background. Everything else is worked out from it, so
that every word can be read. This is the app's Look.kt and Tone.kt in Python: change both, and
tests/palettes.json (made by tests/test_palette.py --write) keeps them the same.
"""

import json
import math
from functools import lru_cache

READY = ("blue", "green", "mono")
SHADES = ("light", "dark")      # anything else: as the device has it
WHITE, BLACK = (255, 255, 255), (0, 0, 0)


# ── one color: a tuple of red, green and blue, 0 to 255 ──────────────────────

def tone(hex_color: str) -> tuple:
    h = hex_color.lstrip("#")
    return int(h[0:2], 16), int(h[2:4], 16), int(h[4:6], 16)


def hex_of(t: tuple) -> str:
    return "#%02X%02X%02X" % t


def _whole(*parts) -> tuple:
    return tuple(min(255, max(0, math.floor(v + .5))) for v in parts)


def _linear(part: int) -> float:
    v = part / 255
    return v / 12.92 if v <= .04045 else ((v + .055) / 1.055) ** 2.4


def luminance(t: tuple) -> float:
    return .2126 * _linear(t[0]) + .7152 * _linear(t[1]) + .0722 * _linear(t[2])


def contrast(a: tuple, b: tuple) -> float:
    x, y = luminance(a), luminance(b)
    return (max(x, y) + .05) / (min(x, y) + .05)


def mix(a: tuple, b: tuple, part: float) -> tuple:
    """*part* of *a*, the rest of *b*."""
    return _whole(*(x * part + y * (1 - part) for x, y in zip(a, b)))


def to_lch(t: tuple) -> tuple:
    """Lightness 0 to 1, strength from 0 (gray), hue 0 to 360 (OKLCH: equal steps look equal)."""
    r, g, b = (_linear(v) for v in t)
    l = math.cbrt(.4122214708 * r + .5363325363 * g + .0514459929 * b)
    m = math.cbrt(.2119034982 * r + .6806995451 * g + .1073969566 * b)
    s = math.cbrt(.0883024619 * r + .2817188376 * g + .6299787005 * b)
    a = 1.9779984951 * l - 2.4285922050 * m + .4505937099 * s
    bb = .0259040371 * l + .7827717662 * m - .8086757660 * s
    return .2104542553 * l + .7936177850 * m - .0040720468 * s, math.hypot(a, bb), (math.degrees(math.atan2(bb, a)) + 360) % 360


def lch(light: float, strength: float, hue: float) -> tuple:
    """Strength gives way when a screen can't show the color."""
    c, turn = strength, math.radians(hue)
    while True:
        a, b = c * math.cos(turn), c * math.sin(turn)
        l = (light + .3963377774 * a + .2158037573 * b) ** 3
        m = (light - .1055613458 * a - .0638541728 * b) ** 3
        s = (light - .0894841775 * a - 1.2914855480 * b) ** 3
        out = (4.0767416621 * l - 3.3077115913 * m + .2309699292 * s, -1.2684380046 * l + 2.6097574011 * m - .3413193965 * s,
               -.0041960863 * l - .7034186147 * m + 1.7076147010 * s)
        if all(-.0005 <= v <= 1.0005 for v in out) or c < .002:
            return _whole(*(255 * (12.92 * v if v <= .0031308 else 1.055 * v ** (1 / 2.4) - .055) for v in out))
        c *= .97


def clear(t: tuple, grounds: list, least: float, night: bool) -> tuple:
    """Moves *t* away from the grounds it lies on until it can be told apart from all of them."""
    light, c, h = to_lch(t)
    out = t
    while any(contrast(out, g) < least for g in grounds) and 0 <= light <= 1:
        light += .01 if night else -.01
        out = lch(min(1, max(0, light)), c, h)
    return out


def _over(fill: tuple) -> tuple:
    """The words on a filled button: a dark shade of its own color, or white, whichever can be read."""
    _, c, h = to_lch(fill)
    dark = lch(.20, c * .25, h)
    for ink in (dark, WHITE, BLACK):
        if contrast(ink, fill) >= (5.5 if ink == dark else 4.6):
            return ink
    return max((WHITE, BLACK), key=lambda t: contrast(t, fill))


# ── a look ───────────────────────────────────────────────────────────────────

def _within(v, low, high):
    return min(high, max(low, v))


def _set(night: bool, h, c, accent, nc, front, needs, wants) -> dict:
    """Everything leans on one hue *h*. *c* is how strong the cards are, *nc* how much the grays lean."""
    accent, on = tone(accent[0]), tone(accent[1])
    if night:
        return dict(night=True, cards=[lch(.27 + .04 * i, c * (.7 + .05 * i), h) for i in range(5)] + [lch(front, c, h)], dark_ink=tone("#101418"),
                    bg=lch(.17, nc, h), panel=lch(.225, nc * 1.2, h), up=lch(.29, nc * 1.4, h), line=lch(.33, nc * 1.3, h),
                    rest=lch(.44, nc * 1.5, h), edge=lch(.44, nc * 1.5, h), quiet=lch(.62, nc * 1.3, h), ink=lch(.975, .005, h), sub=lch(.77, nc * .9, h),
                    word=lch(.84, min(.075, c * .6), h), accent=accent, on_accent=on, mark=lch(.74, c * .95, h), needs=tone(needs), wants=tone(wants))
    return dict(night=False, cards=[lch(.915 - .035 * i, .055 * (.55 + .22 * i), h) for i in range(5)] + [lch(front, c, h)], dark_ink=lch(.21, nc * 1.3, h),
                bg=lch(.965, nc * .28, h), panel=WHITE, up=lch(.925, nc * .5, h), line=lch(.89, nc * .5, h),
                rest=lch(.80, nc * .9, h), edge=lch(.60, nc * 1.2, h), quiet=lch(.60, nc * 1.2, h), ink=lch(.21, nc * 1.3, h), sub=lch(.46, nc * 1.2, h),
                word=lch(.42, c * .85, h), accent=accent, on_accent=on, mark=lch(.52, c, h), needs=tone(needs), wants=tone(wants))


_BLUE, _GREEN = ("#FFC04F", "#1E1402"), ("#FFD166", "#1C1503")


def _mono(night: bool) -> dict:
    t = tone
    if night:
        return dict(night=True, cards=[t(x) for x in "#1B1B1D #232326 #2C2C2F #363639 #414145 #F4F3EF".split()], dark_ink=t("#121213"), bg=t("#0B0B0C"), panel=t("#19191B"),
                    up=t("#28282B"), line=t("#303034"), rest=t("#505056"), edge=t("#505056"), quiet=t("#85858B"), ink=t("#F6F6F4"), sub=t("#B0B0B4"), word=t("#F6F6F4"),
                    accent=t("#FF6B3D"), on_accent=t("#1E0A02"), mark=t("#F6F6F4"), needs=t("#8F8F96"), wants=t("#FF6B3D"))
    return dict(night=False, cards=[t(x) for x in "#E9E9E6 #DFDFDC #D4D4D1 #C8C8C4 #BBBBB7 #17171A".split()], dark_ink=t("#17171A"), bg=t("#F4F4F1"), panel=WHITE,
                up=t("#E9E9E5"), line=t("#DEDEDA"), rest=t("#C2C2BD"), edge=t("#8C8C88"), quiet=t("#8C8C88"), ink=t("#17171A"), sub=t("#595A5C"), word=t("#17171A"),
                accent=t("#FF6B3D"), on_accent=t("#1E0A02"), mark=t("#17171A"), needs=t("#77777A"), wants=t("#D2420F"))


def _own(night: bool, cards: tuple, buttons: tuple, background: tuple | None) -> dict:
    """Two or three colors someone picked. The pick decides hue and strength. Its lightness is kept as long as the
    open card stays the strongest one, the button can be seen, and every text can be read."""
    light, picked, h = to_lch(cards)
    c = 0.0 if picked < .012 else min(picked, .19)
    base = to_lch(background) if background else None
    bh = base[2] if base and base[1] >= .012 else h
    nc = min(base[1], .05) if base else 0.0 if c == 0 else min(c * .2, .036)
    if night:
        bg = _within(base[0] if base and base[0] < .5 else .17, .12, .25)
    else:
        bg = _within(base[0] if base and base[0] > .5 else .965, .93, .985)
    soft = min(nc * .6, .03) if base else nc * .28

    def gray(l, lean):
        return lch(l, nc * lean, bh)
    back = [lch(bg + .10 + .04 * i, c * (.7 + .05 * i), h) if night else lch(bg - .05 - .035 * i, min(.055, c * .5) * (.55 + .22 * i), h) for i in range(5)]
    front = _within(light, bg + .33, .97) if night else _within(light, .20, .66)
    page = gray(bg, 1.0) if night else lch(bg, soft, bh)
    panel = gray(bg + .055, 1.2) if night else WHITE
    up = gray(bg + .12, 1.4) if night else lch(bg - .04, soft * 1.6, bh)
    seen = [page, panel, up]
    accent = clear(lch(*to_lch(buttons)), [page, panel], 2.0 if night else 1.5, night)
    _, wc, wh = to_lch(accent)
    return dict(night=night, cards=back + [lch(front, c, h)], dark_ink=tone("#101214") if night else gray(.21, 1.3), bg=page, panel=panel, up=up,
                line=gray(bg + .16, 1.3) if night else lch(bg - .075, soft * 1.6, bh), rest=gray(bg + .27, 1.5) if night else gray(.80, .9),
                edge=gray(bg + .27, 1.5) if night else gray(.60, 1.2), quiet=clear(gray(.62 if night else .60, 1.2), [panel], 3.0, night),
                ink=lch(.975, .005, bh) if night else gray(.21, 1.3), sub=clear(gray(.77 if night else .46, 1.0), seen, 4.6, night),
                word=clear(lch(.84, min(.075, c * .6), h) if night else lch(.42, c * .85, h), seen, 4.6, night), accent=accent, on_accent=_over(accent),
                mark=clear(lch(.74, c * .95, h) if night else lch(.52, c, h), [page, panel], 3.2, night),
                needs=clear(lch(.64 if night else .48, c, h), [panel], 3.0, night), wants=clear(lch(.82 if night else .645, wc, wh), [panel], 3.0, night))


def _skin(p: dict, card: tuple) -> dict:
    """Words, quieter words and buttons on a card, worked out from the card's own color."""
    ink = WHITE if contrast(WHITE, card) >= 4.6 else p["dark_ink"] if contrast(p["dark_ink"], card) >= 4.6 else BLACK
    part = .78
    while part < 1 and contrast(mix(ink, card, part), card) < 4.9:
        part += .02
    soft = mix(ink, card, .13)
    act = mix(BLACK, card, .32) if ink == WHITE and luminance(card) > .012 else soft if contrast(ink, soft) >= 4.6 else mix(WHITE, card, .25)
    return {"bg": card, "ink": ink, "sub": mix(ink, card, min(part, 1.0)), "act": act}


def palette(look: dict | None, night: bool) -> dict:
    """Every color of one look, by day or by night, as tuples. Anything unknown is the blue set."""
    look = look if isinstance(look, dict) else {}
    colors = [tone(c) for c in look.get("colors") or []]
    if look.get("set") == "own" and len(colors) >= 2:
        p = _own(night, colors[0], colors[1], colors[2] if len(colors) > 2 else None)
    elif look.get("set") == "green":
        p = _set(True, 163.0, .105, _GREEN, .018, .50, "#2FA67E", "#C68D1A") if night else _set(False, 163.0, .10, _GREEN, .018, .42, "#1B8263", "#B97A0A")
    elif look.get("set") == "mono":
        p = _mono(night)
    else:
        p = _set(True, 258.0, .15, _BLUE, .036, .54, "#4F94EE", "#CB8C20") if night else _set(False, 258.0, .15, _BLUE, .028, .44, "#2F6FC8", "#C27A08")
    grounds = [p["bg"], p["panel"]]
    p["plus"] = clear(lch(.78, .18, 152.0) if night else lch(.50, .13, 152.0), grounds, 4.6, night)
    p["short"] = clear(lch(.67, .21, 25.0) if night else lch(.51, .20, 27.0), grounds, 4.6, night)
    # The wallet that holds the cards: the color of the open card, as dark as leather, and a darker one for its lower edge.
    _, strength, hue = to_lch(p["cards"][-1])
    p["leather"] = lch(.285 if night else .34, min(strength, .10), hue)
    p["leather_low"] = mix(BLACK, p["leather"], .28)
    p["leather_sub"] = mix(WHITE, p["leather"], .80)
    both = [p["leather"], p["leather_low"]]
    p["leather_plus"] = clear(lch(.84, .15, 152.0), both, 4.6, True)
    p["leather_short"] = clear(lch(.78, .13, 25.0), both, 4.6, True)
    p["skins"] = [_skin(p, card) for card in p["cards"]]
    return p


def samples(shade: str | None) -> str:
    """Each ready set in the colors it would give the page: for the small pictures to choose from."""
    def rules(night):
        return "".join(f".look-{name}{{{sheet({'set': name}, night)}}}" for name in READY)
    return rules(shade == "dark") if shade in SHADES else f"{rules(False)}@media (prefers-color-scheme:dark){{{rules(True)}}}"


NAMES = ("bg", "panel", "up", "line", "rest", "edge", "quiet", "ink", "sub", "word", "accent", "on_accent", "mark", "needs", "wants",
         "plus", "short", "leather", "leather_low", "leather_sub", "leather_plus", "leather_short")


@lru_cache(maxsize=256)
def _sheet(look_json: str, night: bool) -> str:
    p = palette(json.loads(look_json), night)
    parts = [f"--{name.replace('_', '-')}:{hex_of(p[name])}" for name in NAMES]
    for i, skin in enumerate(p["skins"]):
        parts.append(f"--card{i}:{hex_of(skin['bg'])};--card{i}-ink:{hex_of(skin['ink'])}")
    front = p["skins"][-1]
    parts.append(f"--front-sub:{hex_of(front['sub'])};--front-act:{hex_of(front['act'])};color-scheme:{'dark' if night else 'light'}")
    return ";".join(parts)


def sheet(look: dict | None, night: bool) -> str:
    """The same as CSS variables: --bg, --panel, ... --card0 to --card5 (the open one)."""
    return _sheet(json.dumps(look, sort_keys=True), night)


def three(look: dict | None) -> dict:
    """The look by night in the three colors that older apps know as a theme."""
    p = palette(look, True)
    return {"c1": hex_of(p["bg"]).lower(), "c2": hex_of(p["cards"][-1]).lower(), "c3": hex_of(p["accent"]).lower(), "mode": "dark",
            "ink": hex_of(p["on_accent"]).lower(), "ref": f"look:{(look or {}).get('set') or 'blue'}"}


def page(look: dict | None, shade: str | None) -> dict:
    """What the page's head needs. Without a chosen *shade* the device decides, also while the page is open."""
    day, night = sheet(look, False), sheet(look, True)
    grounds = {"light": hex_of(palette(look, False)["bg"]), "dark": hex_of(palette(look, True)["bg"])}
    if shade in SHADES:
        css = f":root{{{night if shade == 'dark' else day}}}"
        bars = [(grounds[shade], "")]
    else:
        shade = "auto"
        css = f":root{{{day}}}@media (prefers-color-scheme:dark){{:root{{{night}}}}}"
        bars = [(grounds["light"], "(prefers-color-scheme: light)"), (grounds["dark"], "(prefers-color-scheme: dark)")]
    css += f"@media print{{:root{{{day};--bg:#fff}}}}"     # paper is white
    return {"css": css, "bars": bars, "shade": shade, "set": (look or {}).get("set") or "blue", "colors": (look or {}).get("colors") or []}
