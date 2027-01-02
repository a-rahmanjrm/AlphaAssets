"""Feature modules: each file here owns one area of the app end to end.

A module may define any of:
  NAV                    one (key, href, label, svg) tuple, or a list of them
  migrate(conn)          idempotent schema for each workspace database; runs when it opens
  register(app, ctx)     adds the Flask routes. *ctx* carries what app.py shares:
                         ctx.db (active workspace's DatabaseManager), ctx.auth, ctx.helpers
Modules never import app.py: it runs as __main__, so importing it would load it twice.
"""
import importlib

# Order matters: a later module may use tables of an earlier one.
MODULE_NAMES: list[str] = ["sms_reader", "paydays", "spending", "goals", "loans", "banks", "fx", "metals", "accounts_auth", "shared_debts", "setup", "insights", "debt_plan", "card_plan", "looks", "reports", "alerts", "moods", "currency", "certificates", "savings", "bank_marks", "bank_overview", "full_report", "mobile", "languages"]

_modules = None


def modules() -> list:
    global _modules
    if _modules is None:
        _modules = [importlib.import_module(f"{__name__}.{name}") for name in MODULE_NAMES]
    return _modules


def migrate_all(conn) -> None:
    for module in modules():
        if hasattr(module, "migrate"):
            module.migrate(conn)


def register_all(app, ctx) -> None:
    for module in modules():
        if hasattr(module, "register"):
            module.register(app, ctx)


def nav_items() -> list[tuple]:
    items: list[tuple] = []
    for module in modules():
        nav = getattr(module, "NAV", None)
        if nav:
            items.extend(nav if isinstance(nav, list) else [nav])
    return items
