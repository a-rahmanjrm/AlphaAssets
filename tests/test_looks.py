"""Faces of people and icons of bills: what may be kept, and that the lists carry it. Invented names."""
import base64
import json
import re

import pytest

from features import looks

PNG = "data:image/png;base64," + base64.b64encode(looks.KINDS["png"] + b"\0" * 40).decode()
WEBP = "data:image/webp;base64," + base64.b64encode(b"RIFF\x10\0\0\0WEBPVP8 ").decode()


def person(api, **more):
    return api.post("/api/persons", {"full_name": "Sample Person", **more})["uid"]


@pytest.mark.parametrize("face", ["", "d:0-0-0-0-0-0", "d:5-7-5-2-1-5", PNG, WEBP])
def test_faces_that_are_kept(face):
    assert looks.face_in(face) == face


@pytest.mark.parametrize("face", ["d:9-0-0-0-0-0", "d:0-0-0-0-2-0", "d:0-0-0", "d:٠-0-0-0-0-0", 5, ["d:0-0-0-0-0-0"], "https://example.com/a.png",
                                  "data:image/svg+xml;base64,PHN2Zz4=", "data:image/png;base64,PHN2Zz4=", PNG + '" onerror="x', PNG + "\n",
                                  "data:image/jpeg;base64," + PNG.split(",")[1], "data:image/png;base64," + "A" * looks.MOST])
def test_faces_that_are_not(face):
    assert looks.face_in(face) is None


def test_a_face_shows_wherever_the_person_does(fresh):
    uid = person(fresh)
    fresh.put(f"/api/persons/{uid}", {"face": "d:1-2-0-0-1-3"})
    fresh.put(f"/api/persons/{uid}", {"full_name": "Another Name"})              # other changes leave it
    assert [p["face"] for p in fresh.get("/api/persons")] == ["d:1-2-0-0-1-3"]
    assert fresh.get(f"/api/persons/{uid}")["person"]["face"] == "d:1-2-0-0-1-3"
    fresh.put(f"/api/persons/{uid}", {"face": "javascript:alert(1)"}, 422)
    fresh.put(f"/api/persons/{uid}", {"face": ""})
    assert fresh.get("/api/persons")[0]["face"] == ""


def test_an_icon_stays_with_its_bill(fresh):
    bill = {"category": "Entertainment", "description": "Music", "amount": 100}
    i = fresh.post("/api/budget", {**bill, "icon": "spotify"})["id"]
    item = lambda: next(b for b in fresh.get("/api/budget")["items"] if b["id"] == i)
    assert item()["icon"] == "spotify"
    fresh.put(f"/api/budget/{i}", {"amount": 120})
    assert item()["icon"] == "spotify"
    fresh.put(f"/api/budget/{i}", {"icon": "none"})
    assert item()["icon"] == "none"
    fresh.put(f"/api/budget/{i}", {"icon": "<svg>"}, 400)
    fresh.post("/api/budget", {**bill, "icon": "no such brand"}, 400)
    assert item()["icon"] == "none"


def test_the_drawings_are_sound():
    path = re.compile(r"[MmLlHhVvCcSsQqTtAaZz0-9 ,.\-e]+")
    brands = json.loads((looks.SHARED / "brands.json").read_text(encoding="utf-8"))["brands"]
    keys = [b["key"] for b in brands]
    assert len(set(keys)) == len(keys) > 100 and {"", looks.NONE}.isdisjoint(keys)
    for b in brands:
        assert b["names"] and b["name"] and re.fullmatch(r"[a-z0-9]+", b["key"]), b["key"]
        if "store" in b:
            assert re.fullmatch(r"play/[\w.]+|[a-z]{2}/\d+", b["store"]) and "path" not in b, b["key"]
            continue
        assert path.fullmatch(b["path"]) and re.fullmatch(r"#[0-9A-Fa-f]{6}", b["color"]), b["key"]
    faces = json.loads((looks.SHARED / "faces.json").read_text(encoding="utf-8"))
    assert looks._parts() == [6, 8, 6, 3, 2, 6]
    for d in [faces[k] for k in ("body", "neck", "head", "ears", "eyes", "mouth", "glasses")] + [h[k] for h in faces["hair"] for k in ("back", "front") if h.get(k)]:
        assert path.fullmatch(d)
