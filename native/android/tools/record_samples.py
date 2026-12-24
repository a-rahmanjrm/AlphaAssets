"""Records the practice server's real answers for the app's tests (core/src/test/resources/samples).

Start the practice server first (python docs/native/server/sandbox.py), then run this. Run it again when the
server's answers change. Everything in them is invented; never point this at a real server.
"""
import json
import urllib.request
from pathlib import Path

BASE = "http://127.0.0.1:5099"
OUT = Path(__file__).resolve().parents[1] / "core" / "src" / "test" / "resources" / "samples"
PASSWORD = "sandbox-pass-9"
CALLS = {
    "start": "/api/mobile/start", "summary": "/api/mobile/summary", "dashboard": "/api/dashboard", "unread": "/api/alerts/unread",
    "accounts": "/api/accounts", "budget": "/api/budget", "spending": "/api/spending", "sms": "/api/bank-sms", "report": "/api/reports?kind=month",
    "cash": "/api/dashboard/cash", "setup": "/api/setup", "workspaces": "/api/workspaces", "loans": "/api/loans",
}


def call(path, token=None, body=None):
    headers = {"Accept": "application/json", "Content-Type": "application/json", **({"Authorization": f"Bearer {token}"} if token else {})}
    data = json.dumps(body).encode() if body is not None else None
    with urllib.request.urlopen(urllib.request.Request(BASE + path, data=data, headers=headers), timeout=20) as answer:
        return json.load(answer)


def keep(name, answer):
    (OUT / f"{name}.json").write_text(json.dumps(answer, ensure_ascii=False, indent=1) + "\n", encoding="utf-8", newline="\n")


if __name__ == "__main__":
    OUT.mkdir(parents=True, exist_ok=True)
    welcome = call("/api/mobile/welcome")
    welcome["privacy"], welcome["terms"] = welcome["privacy"][:8], welcome["terms"][:8]     # the shape is enough
    keep("welcome", welcome)
    for who in ("nour", "sami"):
        login = call("/api/mobile/login", body={"username": who, "password": PASSWORD, "device_name": "samples"})
        for name, path in CALLS.items():
            keep(f"{who}-{name}", call(path, login["token"]))
        if who == "nour":
            periods = call("/api/reports?kind=month", login["token"])["periods"]
            earlier = [p["period"] for p in periods if not p["open"]]
            if earlier:
                keep("nour-report-before", call(f"/api/reports?kind=month&period={earlier[0]}", login["token"]))
        call("/api/mobile/logout", login["token"], {})
    print(f"{len(list(OUT.glob('*.json')))} answers in {OUT}")
