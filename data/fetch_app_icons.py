"""Gets the apps' and the banks' own icons from the app stores into static/shared/apps/ and static/shared/banks/:
once per machine, again for a new look.

    python3 data/fetch_app_icons.py          # the ones that are missing
    python3 data/fetch_app_icons.py --all    # all of them anew

Which ones: the entries with a "store" in static/shared/brands.json and banks.json. The icons belong to their owners and
are shown only next to what someone pays for that app or has with that bank, so they stay on this machine: the folders
aren't in the repo. Only the apps' numbers are sent, nothing about the person. Without an icon the page and the app show
the bill's category, or the bank's letters.
"""
import json
import re
import sys
import urllib.parse
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

SHARED = Path(__file__).resolve().parent.parent / "static" / "shared"
KINDS = (("apps", "brands", "key"), ("banks", "banks", "code"))         # folder, the list and its file, what names a picture
MOST = 60_000           # bytes; they are about 5 KB


def get(url: str) -> bytes:
    with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"}), timeout=20) as answer:
        return answer.read(4_000_000)


def sources(stores: dict[str, str]) -> dict[str, str]:
    """Where each icon is now: its name -> its address."""
    found, by_country = {}, {}
    for key, store in stores.items():
        shop, number = store.split("/")
        by_country.setdefault(shop, {})[number] = key
    for package, key in by_country.pop("play", {}).items():
        page = get("https://play.google.com/store/apps/details?" + urllib.parse.urlencode({"id": package, "hl": "en"})).decode("utf-8", "replace")
        if picture := re.search(r'property="og:image" content="(https://play-lh\.googleusercontent\.com/[\w-]+)', page):
            found[key] = picture[1] + "=s128-rw"
    for country, numbers in by_country.items():
        answer = json.loads(get("https://itunes.apple.com/lookup?" + urllib.parse.urlencode({"id": ",".join(numbers), "country": country})))
        for app in answer["results"]:
            if str(app.get("trackId")) in numbers:
                found[numbers[str(app["trackId"])]] = re.sub(r"/[^/]+$", "/128x128bb.webp", app["artworkUrl512"])
    return found


def save(folder: Path, key: str, url: str) -> str:
    try:
        picture = get(url)
    except OSError as problem:
        return f"{key}: {problem}"
    if picture[:4] != b"RIFF" or picture[8:12] != b"WEBP" or len(picture) > MOST:
        return f"{key}: not a small WebP picture"
    (folder / f"{key}.webp").write_bytes(picture)
    return ""


def fetch(kind: str, file: str, name: str) -> None:
    folder = SHARED / kind
    folder.mkdir(exist_ok=True)
    stores = {b[name]: b["store"] for b in json.loads((SHARED / f"{file}.json").read_text(encoding="utf-8"))[file] if "store" in b}
    wanted = {k: s for k, s in stores.items() if "--all" in sys.argv or not (folder / f"{k}.webp").exists()}
    found = sources(wanted) if wanted else {}
    with ThreadPoolExecutor(6) as pool:
        problems = [p for p in pool.map(lambda item: save(folder, *item), found.items()) if p]
    problems += [f"{k}: not in the store any more" for k in wanted if k not in found]
    print(f"{len(list(folder.glob('*.webp')))} of {len(stores)} {kind}' icons are here.", *problems, sep="\n")


if __name__ == "__main__":
    for which in KINDS:
        fetch(*which)
