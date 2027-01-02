"""Gets the apps' own icons from the app stores into static/shared/apps/: once per machine, again for a new look.

    python3 data/fetch_app_icons.py          # the ones that are missing
    python3 data/fetch_app_icons.py --all    # all of them anew

Which apps: the entries with a "store" in static/shared/brands.json. The icons belong to their owners and are shown only
next to what someone pays for that app, so they stay on this machine: the folder isn't in the repo. Only the apps'
numbers are sent, nothing about the person. Without an icon the page and the app show the bill's category.
"""
import json
import re
import sys
import urllib.parse
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

SHARED = Path(__file__).resolve().parent.parent / "static" / "shared"
OUT = SHARED / "apps"
MOST = 60_000           # bytes; they are about 5 KB


def get(url: str) -> bytes:
    with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"}), timeout=20) as answer:
        return answer.read(4_000_000)


def sources(apps: list[dict]) -> dict[str, str]:
    """Where each app's icon is now."""
    found, by_country = {}, {}
    for app in apps:
        shop, number = app["store"].split("/")
        by_country.setdefault(shop, {})[number] = app["key"]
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


def save(key: str, url: str) -> str:
    try:
        picture = get(url)
    except OSError as problem:
        return f"{key}: {problem}"
    if picture[:4] != b"RIFF" or picture[8:12] != b"WEBP" or len(picture) > MOST:
        return f"{key}: not a small WebP picture"
    (OUT / f"{key}.webp").write_bytes(picture)
    return ""


def main() -> None:
    OUT.mkdir(exist_ok=True)
    apps = [b for b in json.loads((SHARED / "brands.json").read_text(encoding="utf-8"))["brands"] if "store" in b]
    wanted = [a for a in apps if "--all" in sys.argv or not (OUT / f"{a['key']}.webp").exists()]
    found = sources(wanted) if wanted else {}
    with ThreadPoolExecutor(6) as pool:
        problems = [p for p in pool.map(lambda item: save(*item), found.items()) if p]
    problems += [f"{a['key']}: not in the store any more" for a in wanted if a["key"] not in found]
    print(f"{len(list(OUT.glob('*.webp')))} of {len(apps)} icons are here.", *problems, sep="\n")


if __name__ == "__main__":
    main()
