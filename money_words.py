"""The main currency's code inside the app's sentences: f"{CUR} {amount:,.2f}".

One database keeps its totals in one currency (db_manager.main_currency), and people can
have several databases, so the code can't be a constant. app.py says where to read it.
"""


class _Code:
    def __init__(self):
        self.current = lambda: "EGP"

    def __str__(self) -> str:
        return self.current()

    def __format__(self, spec: str) -> str:
        return format(str(self), spec)


CUR = _Code()
