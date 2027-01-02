"""Faces for people in Debts, and brand icons for bills.

A face is drawn from parts (static/shared/faces.json) or is a small picture the person adds: a photo, or a Memoji or
sticker saved as a picture. Brand icons are in static/shared/brands.json, made by data/build_brands.py. Both files are
also what the Android app reads. A bill finds its icon by its name; here is only what the person chose instead.
"""
from __future__ import annotations

import base64
import binascii
import json
import re
from functools import lru_cache
from pathlib import Path

SHARED = Path(__file__).resolve().parent.parent / "static" / "shared"
NONE = "none"                   # a bill's icon: its category's, whatever its name is
MOST = 48_000                   # letters: a picture of about 35 KB. The page and the app make them 160 px wide.
KINDS = {"png": b"\x89PNG\r\n\x1a\n", "jpeg": b"\xff\xd8\xff", "webp": b"RIFF"}


def migrate(conn) -> None:
    for table, column in (("persons", "face"), ("budget_items", "icon")):
        if column not in {r[1] for r in conn.execute(f"PRAGMA table_info({table})")}:
            conn.execute(f"ALTER TABLE {table} ADD COLUMN {column} TEXT NOT NULL DEFAULT ''")


@lru_cache(maxsize=1)
def _parts() -> list[int]:
    """How many there are to choose from: skin, hair, its color, beard, glasses, clothes."""
    f = json.loads((SHARED / "faces.json").read_text(encoding="utf-8"))
    return [len(f["skin"]), len(f["hair"]), min(len(f["color"]), len(f["scarf"])), len(f["beard"]), 2, len(f["clothes"])]


@lru_cache(maxsize=1)
def brands() -> frozenset[str]:
    return frozenset(b["key"] for b in json.loads((SHARED / "brands.json").read_text(encoding="utf-8"))["brands"])


def face_in(value) -> str | None:
    """The face as it is stored ("" = none), or None when it is neither a drawn one nor a small picture."""
    if value in (None, ""):
        return ""
    if not isinstance(value, str) or len(value) > MOST:
        return None
    drawn = re.fullmatch(r"d:(\d)-(\d)-(\d)-(\d)-(\d)-(\d)", value, re.ASCII)
    if drawn:
        return value if all(int(n) < most for n, most in zip(drawn.groups(), _parts())) else None
    picture = re.fullmatch(r"data:image/(png|jpeg|webp);base64,([A-Za-z0-9+/]+={0,2})", value, re.ASCII)
    if not picture:
        return None
    try:
        raw = base64.b64decode(picture[2], validate=True)
    except (binascii.Error, ValueError):
        return None
    good = raw.startswith(KINDS[picture[1]]) and (picture[1] != "webp" or raw[8:12] == b"WEBP")
    return value if good else None


def icon_in(value) -> str | None:
    """A bill's icon as it is stored: "" = by its name, "none" = its category's, or a brand. None when it is none of these."""
    if value in (None, ""):
        return ""
    return value if isinstance(value, str) and (value == NONE or value in brands()) else None


def register(app, ctx) -> None:
    """Nothing of its own: PUT /api/persons/{uid} and the budget's routes take them."""
