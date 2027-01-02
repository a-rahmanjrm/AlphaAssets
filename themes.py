"""
themes.py
---------
The pages and their places: the five buttons, and the groups of the menu. (The colors are in palette.py.)
"""

import re
from typing import Any, Iterable

import features

HEX_RE = re.compile(r"^#[0-9a-fA-F]{6}$")


def normalize_hex(value: Any) -> str | None:
    """Return *value* as a lowercase '#rrggbb' string, or None if it is not one."""
    if not isinstance(value, str) or not HEX_RE.match(value.strip()):
        return None
    return value.strip().lower()


# ── Bottom navigation ────────────────────────────────────────────────────────
# (key, href, label, inner SVG markup)
NAV_ITEMS: list[tuple[str, str, str, str]] = [
    ("dashboard", "/dashboard", "Wallet",
     '<path d="M18 9V6a1 1 0 0 0-1-1H5a2 2 0 0 0 0 4h15a1 1 0 0 1 1 1v8a1 1 0 0 1-1 1H5a2 2 0 0 1-2-2V7M17 14h.01"/>'),
    ("credit-card", "/credit-card", "Cards",
     '<rect x="2" y="5" width="20" height="14" rx="2"/><line x1="2" y1="10" x2="22" y2="10"/>'),
    ("accounts", "/accounts", "Accounts",
     '<path d="M3 21h18M5 21V10m5 11V10m4 11V10m5 11V10M3 10l9-6 9 6H3z"/>'),
    ("budget", "/budget", "Bills",
     '<path d="M9 5H7a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V7a2 2 0 0 0-2-2h-2"/>'
     '<rect x="9" y="3" width="6" height="4" rx="1"/><line x1="9" y1="12" x2="15" y2="12"/>'
     '<line x1="9" y1="16" x2="13" y2="16"/>'),
    ("next-month", "/next-month", "Next Month",
     '<rect x="3" y="4" width="18" height="17" rx="2"/><path d="M16 2v4M8 2v4M3 10h18"/>'
     '<polyline points="10 13 13 15.5 10 18"/>'),
    ("debts", "/debts", "Debts",
     '<path d="M17 21v-2a4 4 0 0 0-4-4H5a4 4 0 0 0-4 4v2"/><circle cx="9" cy="7" r="4"/>'
     '<path d="M23 21v-2a4 4 0 0 0-3-3.87"/><path d="M16 3.13a4 4 0 0 1 0 7.75"/>'),
    ("installments", "/installments", "Installments",
     '<rect x="3" y="4" width="18" height="17" rx="2"/><path d="M16 2v4M8 2v4M3 10h18M8 14h2M14 14h2M8 18h2"/>'),
    ("donations", "/donations", "Donations",
     '<path d="M20.84 4.61a5.5 5.5 0 0 0-7.78 0L12 5.67l-1.06-1.06a5.5 5.5 0 0 0-7.78 7.78l1.06 1.06'
     'L12 21.23l7.78-7.78 1.06-1.06a5.5 5.5 0 0 0 0-7.78z"/>'),
    ("bucket-list", "/bucket-list", "Goals",
     '<path d="M12 2l3.09 6.26L22 9.27l-5 4.87 1.18 6.88L12 17.77l-6.18 3.25L7 14.14 2 9.27'
     'l6.91-1.01L12 2z"/>'),
    ("life", "/life", "Life",
     '<path d="M3 20h18"/><rect x="4" y="14" width="4" height="6" rx="1"/>'
     '<rect x="10" y="10" width="4" height="10" rx="1"/><rect x="16" y="5" width="4" height="15" rx="1"/>'),
    ("marriage", "/marriage", "Marriage",
     '<path d="M12 21s-8-4.35-8-10.2A4.3 4.3 0 0 1 12 7.2a4.3 4.3 0 0 1 8 3.6C20 16.65 12 21 12 21Z"/>'),
    ("disc-log", "/disc-log", "Log",
     '<polyline points="22 12 18 12 15 21 9 3 6 12 2 12"/>'),
    ("bank-sms", "/bank-sms", "Bank SMS",
     '<path d="M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z"/>'
     '<line x1="8" y1="9" x2="16" y2="9"/><line x1="8" y1="13" x2="13" y2="13"/>'),
    ("account", "/account", "Account",
     '<path d="M20 21v-2a4 4 0 0 0-4-4H8a4 4 0 0 0-4 4v2"/><circle cx="12" cy="7" r="4"/>'),
]
# Feature pages go before Account, which stays last.
NAV_ITEMS[-1:-1] = features.nav_items()
NAV_KEYS = [item[0] for item in NAV_ITEMS]
DEFAULT_NAV_PINS = ["dashboard", "budget", "debts"]
NAV_ALWAYS = ("dashboard",)    # the wallet. The + and the menu are in the bar too, but are no pages
NAV_PINS_MIN = 1
NAV_PINS_MAX = 3              # with the + and the menu: five buttons
# Pages folded into another one: a stored pin follows its page.
LEGACY_NAV_KEYS = {"savings-assets": "life", "net-worth": "life"}

# The "More" sheet's sections. A page that isn't listed goes to Plan, and an empty
# section is left out, so a new feature page needs no change here.
NAV_GROUPS: list[tuple[str, tuple[str, ...]]] = [
    ("Money", ("dashboard", "accounts", "banks", "certificates", "credit-card", "debts", "installments", "loans", "bank-sms")),
    ("Plan", ("budget", "next-month", "life", "metals", "savings", "paydays", "goals", "bucket-list", "donations", "marriage")),
    ("Insights", ("full-report", "reports", "spending", "insights", "alerts", "limits", "disc-log")),
    ("Settings", ("moods", "account")),
]


def group_nav(items: Iterable[tuple]) -> list[tuple[str, list[tuple]]]:
    """*items* (nav tuples) sorted into the sections of the More sheet."""
    items = list(items)
    group_of = {key: name for name, keys in NAV_GROUPS for key in keys}
    grouped = []
    for name, keys in NAV_GROUPS:
        found = [item for item in items if group_of.get(item[0], "Plan") == name]
        found.sort(key=lambda item: keys.index(item[0]) if item[0] in keys else len(keys))
        if found:
            grouped.append((name, found))
    return grouped


def fill_nav_pins(pins: list) -> list:
    """Add the page that is always there, and keep no more than there is room for."""
    pins = [k for k in NAV_ALWAYS if k not in pins] + list(pins)
    while len(pins) > NAV_PINS_MAX:
        pins.remove(next(p for p in reversed(pins) if p not in NAV_ALWAYS))
    return pins


def nav_sides(pins: list, recent: str | None, keys: list) -> tuple[list, list]:
    """What stands before the wallet and what after the menu, as many on each side so that the + is in the exact
    middle. An odd number of own pages leaves a place empty: the page opened last fills it, or the first one
    that isn't there yet. The app has the same rule (BottomBar.kt)."""
    own = [p for p in pins if p not in NAV_ALWAYS and p in keys]
    if len(own) % 2:
        free = [k for k in keys if k not in own and k not in NAV_ALWAYS]
        own += [recent] if recent in free else free[:1]
    half = len(own) // 2
    return own[:half], own[half:]


def migrate_nav_pins(pins: Any) -> Any:
    """Follow pins of moved pages and drop pins of removed ones (Drafts, or a page
    this version doesn't have), keeping the rest of the person's bar as it is."""
    if not isinstance(pins, list):
        return pins
    if all(p in NAV_KEYS for p in pins):        # saved before two pages became fixed: add them
        return fill_nav_pins(pins)
    migrated: list = []
    for pin in pins:
        pin = LEGACY_NAV_KEYS.get(pin, pin) if isinstance(pin, str) else None
        if pin in NAV_KEYS and pin not in migrated:
            migrated.append(pin)
    return fill_nav_pins(migrated)


def valid_nav_pins(pins: Any) -> list[str] | None:
    """Return *pins* if it is a list of unique known keys, the wallet and up to two others, else None."""
    if not isinstance(pins, list) or not all(isinstance(p, str) for p in pins):
        return None
    if len(set(pins)) != len(pins) or not NAV_PINS_MIN <= len(pins) <= NAV_PINS_MAX:
        return None
    if any(p not in NAV_KEYS for p in pins) or any(k not in pins for k in NAV_ALWAYS):
        return None
    return pins
