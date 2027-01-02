"""The website's colors are the app's (palette.py and Look.kt). `python tests/test_palette.py --write` makes
palettes.json anew after a change; LookTest.kt reads the same file."""
import json
import random
import sys
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
import palette   # noqa: E402

FILE = Path(__file__).with_name("palettes.json")


def _looks():
    r = random.Random(20270102)
    pick = lambda: "#%06x" % r.randrange(0x1000000)
    return [{"set": s} for s in palette.READY] + [{"set": "own", "colors": [pick() for _ in range(2 + i % 2)]} for i in range(12)]


def _colors(look, night):
    p = palette.palette(look, night)
    out = {n: palette.hex_of(p[n]) for n in palette.NAMES}
    out.update({f"card{i}": palette.hex_of(s["bg"]) for i, s in enumerate(p["skins"])})
    out.update({f"card{i}_ink": palette.hex_of(s["ink"]) for i, s in enumerate(p["skins"])})
    out.update({f"front_{k}": palette.hex_of(p["skins"][-1][k]) for k in ("sub", "act")})
    return out


def _all():
    return [{**look, "night": _colors(look, True), "day": _colors(look, False)} for look in _looks()]


def test_the_shared_file_is_up_to_date():
    assert json.loads(FILE.read_text("utf-8")) == _all()


def test_the_blue_set_has_the_apps_colors():
    night, day = _colors({"set": "blue"}, True), _colors(None, False)
    assert (night["bg"], night["accent"], night["card5"]) == ("#060F1F", "#FFC04F", "#306DC4")
    assert (day["bg"], day["panel"], day["card5"]) == ("#F0F4F9", "#FFFFFF", "#0F4EA3")


def test_any_colors_can_be_read():
    r = random.Random(7)
    plain = ["#000000", "#ffffff", "#ffff00", "#0000ff", "#808080", "#ff0000"]
    looks = _looks() + [{"set": "own", "colors": [a, b]} for a in plain for b in plain]
    looks += [{"set": "own", "colors": ["#%06x" % r.randrange(0x1000000) for _ in range(3)]} for _ in range(150)]
    for look in looks:
        for night in (True, False):
            p = palette.palette(look, night)
            for ground in ("bg", "panel", "up"):
                for ink, least in (("ink", 7), ("sub", 4.5), ("word", 4.5)):
                    assert palette.contrast(p[ink], p[ground]) >= least, (look, night, ink, ground)
            assert palette.contrast(p["on_accent"], p["accent"]) >= 4.5, (look, night)
            for skin in p["skins"]:
                assert palette.contrast(skin["ink"], skin["bg"]) >= 4.5, (look, night)


@pytest.mark.parametrize("bad", [None, 5, [], {}, {"set": "sunset"}, {"set": "own"}, {"set": "own", "colors": ["#112233"]}])
def test_an_unknown_look_is_the_blue_one(bad):
    assert _colors(bad, True) == _colors({"set": "blue"}, True)


if __name__ == "__main__" and "--write" in sys.argv:
    FILE.write_text(json.dumps(_all(), indent=0) + "\n", encoding="utf-8", newline="\n")
