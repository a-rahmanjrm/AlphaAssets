"""Builds static/shared/brands.json: the icons of brands people pay every month, and the names they go by.

    python data/build_brands.py simple-icons-16.42.0.tgz      # from registry.npmjs.org/simple-icons

The shapes are from Simple Icons (CC0); the brands and their marks belong to their owners. Brands that asked Simple Icons
to take their icon out (Amazon, Disney+, Microsoft, LinkedIn, OpenAI, …) aren't here: their bills show their category.
"""
import hashlib
import json
import re
import sys
import tarfile
from pathlib import Path

SHA512 = "1a13ebdf0f6c255d168bccdffc02aacb7a2be0c0f5241e55d6adc4a6910d9dd3"\
         "6ceb8d89623d387aa1974c50f38854c699c25454d43fca5b331236e371e167e7"
OUT = Path(__file__).resolve().parent.parent / "static" / "shared" / "brands.json"

# The icon's name in the package, then the names it is found by, whole words only, as find() writes them.
# A brand whose name is also an everyday word is only found by a name that can't be anything else.
BRANDS = {
    "spotify": "spotify, سبوتيفاي, سبوتفاي", "netflix": "netflix, نتفليكس, نيتفليكس", "youtube": "youtube, يوتيوب", "youtubemusic": "youtube music, يوتيوب ميوزك",
    "applemusic": "apple music, ابل ميوزك", "appletv": "apple tv, ابل تي في", "icloud": "icloud, اي كلاود", "apple": "apple, app store, ابل", "google": "google, google one, جوجل",
    "googledrive": "google drive, جوجل درايف", "googleplay": "google play, جوجل بلاي", "googlegemini": "gemini, google ai", "audible": "audible",
    "hbomax": "hbo max, hbo", "paramountplus": "paramount plus, paramount", "crunchyroll": "crunchyroll, كرانشي رول", "twitch": "twitch, تويتش", "deezer": "deezer, ديزر", "soundcloud": "soundcloud, ساوند كلاود", "tidal": "tidal",
    "vodafone": "vodafone, فودافون", "orange": "orange, اورنج, اورانج",
    "uber": "uber, اوبر", "ubereats": "uber eats, اوبر ايتس", "lyft": "lyft",
    "steam": "steam, ستيم", "playstation": "playstation, play station, ps plus, psn, ps5, بلايستيشن, بلاي ستيشن", "epicgames": "epic games", "ea": "ea play, ea sports", "ubisoft": "ubisoft", "roblox": "roblox, روبلوكس",
    "claude": "claude, claude ai, كلود", "anthropic": "anthropic", "perplexity": "perplexity", "cursor": "cursor ai, cursor pro", "githubcopilot": "copilot, github copilot", "deepl": "deepl", "grammarly": "grammarly",
    "figma": "figma", "notion": "notion", "dropbox": "dropbox, دروب بوكس", "github": "github", "gitlab": "gitlab", "jetbrains": "jetbrains", "zoom": "zoom, زوم", "evernote": "evernote", "todoist": "todoist", "trello": "trello", "1password": "1password", "bitwarden": "bitwarden",
    "telegram": "telegram, تيليجرام, تليجرام", "whatsapp": "whatsapp, واتساب", "instagram": "instagram, انستجرام", "facebook": "facebook, فيسبوك", "meta": "meta verified, meta ads", "x": "x premium, twitter, تويتر", "tiktok": "tiktok, tik tok, تيك توك", "snapchat": "snapchat, سناب شات", "discord": "discord, ديسكورد",
    "duolingo": "duolingo, دولينجو", "coursera": "coursera, كورسيرا", "udemy": "udemy, يوديمي", "skillshare": "skillshare", "strava": "strava", "fitbit": "fitbit",
    "substack": "substack", "patreon": "patreon", "medium": "medium membership, medium com", "goodreads": "goodreads",
    "expressvpn": "expressvpn, express vpn", "nordvpn": "nordvpn, nord vpn", "surfshark": "surfshark", "protonvpn": "protonvpn, proton vpn", "proton": "proton, protonmail, proton mail", "norton": "norton", "kaspersky": "kaspersky", "mcafee": "mcafee", "malwarebytes": "malwarebytes",
    "godaddy": "godaddy", "namecheap": "namecheap", "cloudflare": "cloudflare", "digitalocean": "digitalocean, digital ocean", "hostinger": "hostinger", "wordpress": "wordpress", "squarespace": "squarespace", "wix": "wix", "shopify": "shopify, شوبيفاي",
    "ikea": "ikea, ايكيا", "carrefour": "carrefour, كارفور", "mcdonalds": "mcdonalds, mcdonald s, ماكدونالدز", "starbucks": "starbucks, ستاربكس", "burgerking": "burger king, برجر كنج", "kfc": "kfc, كنتاكي",
    "airbnb": "airbnb", "bookingdotcom": "booking com, booking", "aliexpress": "aliexpress, علي اكسبرس", "ebay": "ebay", "nike": "nike, نايك", "adidas": "adidas, اديداس", "zara": "zara, زارا", "shell": "shell, شل",
    "paypal": "paypal, باي بال", "samsung": "samsung, سامسونج", "huawei": "huawei, هواوي", "lg": "lg", "sony": "sony, سوني", "hp": "hp instant ink", "dell": "dell", "lenovo": "lenovo",
    "toyota": "toyota, تويوتا", "hyundai": "hyundai, هيونداي", "kia": "kia, كيا", "renault": "renault, رينو", "nissan": "nissan, نيسان", "chevrolet": "chevrolet, شيفروليه", "volkswagen": "volkswagen, فولكس", "skoda": "skoda, سكودا", "bmw": "bmw", "fiat": "fiat, فيات", "opel": "opel, اوبل", "peugeot": "peugeot, بيجو", "honda": "honda, هوندا", "jeep": "jeep", "mg": "mg car",
    "dhl": "dhl", "fedex": "fedex", "ups": "ups shipping", "emirates": "emirates airline", "qatarairways": "qatar airways", "turkishairlines": "turkish airlines",
}


def main(package: str) -> None:
    raw = Path(package).read_bytes()
    if hashlib.sha512(raw).hexdigest() != SHA512:
        raise SystemExit("This isn't simple-icons 16.42.0. Look at what changed, then put the new sum here.")
    with tarfile.open(package) as tar:
        read = lambda name: tar.extractfile("package/" + name).read().decode("utf-8")     # noqa: E731
        listed = json.loads(read("data/simple-icons.json"))
        by_slug = {(i.get("slug") or _slug(i["title"])): i for i in listed}
        out = []
        for slug, names in BRANDS.items():
            svg = read(f"icons/{slug}.svg")
            icon = by_slug[slug]
            out.append({"key": slug, "name": icon["title"], "color": "#" + icon["hex"], "names": [n.strip() for n in names.split(",")],
                        "path": _spelled(svg.split(' d="', 1)[1].split('"', 1)[0])})
    head = '{"about": "Icons from Simple Icons 16.42.0 (CC0), made by data/build_brands.py. The brands and their marks belong to their owners.",\n "brands": [\n'
    OUT.write_text(head + ",\n".join("  " + json.dumps(b, ensure_ascii=False) for b in out) + "\n]}\n", encoding="utf-8", newline="\n")
    print(len(out), "brands,", OUT.stat().st_size // 1024, "KB")


def _spelled(path: str) -> str:
    """The same path with the two flags of every arc as numbers of their own: "0 01.5" is right, but not every reader of paths knows it."""
    number = r"[-+]?(?:\d+\.?\d*|\.\d+)(?:[eE][-+]?\d+)?"
    gap = r"[\s,]*"
    arc = re.compile(gap + gap.join([f"({number})"] * 3 + ["([01])", "([01])"] + [f"({number})"] * 2))

    def arcs(m: re.Match) -> str:
        found = list(arc.finditer(m[2]))
        assert "".join(a[0] for a in found).strip() == m[2].strip(), m[0]
        return m[1] + " ".join(" ".join(a.groups()) for a in found)
    return re.sub(r"([aA])([^a-zA-Z]+)", arcs, path)


def _slug(title: str) -> str:
    """As Simple Icons makes its file names."""
    import unicodedata
    text = title.lower().replace("+", "plus").replace(".", "dot").replace("&", "and")
    text = "".join(c for c in unicodedata.normalize("NFD", text) if not unicodedata.combining(c))
    return "".join(c for c in text if c.isascii() and c.isalnum())


if __name__ == "__main__":
    main(sys.argv[1])
