"""Builds static/shared/brands.json: the icons of brands people pay every month, and the names they go by.

    python data/build_brands.py simple-icons-16.42.0.tgz      # from registry.npmjs.org/simple-icons

The shapes are from Simple Icons (CC0); the brands and their marks belong to their owners. Brands that asked Simple Icons
to take their icon out, and apps it never had, are in APPS: data/fetch_app_icons.py gets their own icons from the app
stores into static/shared/apps/, which isn't in the repo. Without it their bills show their category.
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
# A brand whose name is also an everyday word is only found by a name that can't be anything else, or ("=") when it is
# all that was written.
BRANDS = {
    "spotify": "spotify, سبوتيفاي, سبوتفاي", "netflix": "netflix, نتفليكس, نيتفليكس", "youtube": "youtube, يوتيوب", "youtubemusic": "youtube music, يوتيوب ميوزك",
    "applemusic": "apple music, ابل ميوزك", "appletv": "apple tv, ابل تي في", "icloud": "icloud, icloud plus, اي كلاود", "apple": "apple, ابل", "appstore": "app store, apple store, apple com bill, ابل ستور, اب ستور", "google": "google, جوجل",
    "googledrive": "google drive, جوجل درايف", "googleplay": "google play, play store, جوجل بلاي, بلاي ستور", "googlegemini": "gemini, google gemini, google ai, جيميناي", "audible": "audible",
    "hbomax": "hbo max, hbo", "paramountplus": "paramount plus, paramount", "crunchyroll": "crunchyroll, كرانشي رول", "twitch": "twitch, تويتش", "deezer": "deezer, ديزر", "soundcloud": "soundcloud, ساوند كلاود", "tidal": "tidal",
    "vodafone": "vodafone, فودافون", "orange": "orange, اورنج, اورانج",
    "uber": "uber, اوبر", "ubereats": "uber eats, اوبر ايتس", "lyft": "lyft",
    "steam": "steam, ستيم", "playstation": "playstation, play station, ps plus, psn, ps5, بلايستيشن, بلاي ستيشن", "epicgames": "epic games", "ea": "ea play, ea sports", "ubisoft": "ubisoft", "roblox": "roblox, روبلوكس",
    "claude": "claude, claude ai, كلود", "anthropic": "anthropic", "perplexity": "perplexity", "cursor": "cursor ai, cursor pro", "githubcopilot": "copilot, github copilot", "deepl": "deepl", "grammarly": "grammarly", "tradingview": "tradingview, trading view, تريدنج فيو",
    "figma": "figma", "notion": "notion", "dropbox": "dropbox, دروب بوكس", "github": "github", "gitlab": "gitlab", "jetbrains": "jetbrains", "zoom": "zoom, زوم", "evernote": "evernote", "todoist": "todoist", "trello": "trello", "1password": "1password", "bitwarden": "bitwarden",
    "telegram": "telegram, تيليجرام, تليجرام", "whatsapp": "whatsapp, واتساب", "instagram": "instagram, انستجرام", "facebook": "facebook, فيسبوك", "meta": "meta verified, meta ads", "x": "=x, x premium, twitter, تويتر", "tiktok": "tiktok, tik tok, تيك توك", "snapchat": "snapchat, سناب شات", "discord": "discord, ديسكورد",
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


# Apps by their own icon: name, where it is (a country's App Store and the number there, or Google Play), names.
APPS = {
    "chatgpt": ("ChatGPT", "eg/6448311069", "chatgpt, chat gpt, openai, شات جي بي تي"),
    "googleone": ("Google One", "eg/1451784328", "google one, جوجل وان"),
    "grok": ("Grok", "eg/6670324846", "grok, supergrok, جروك"),
    "linkedin": ("LinkedIn", "eg/288429040", "linkedin, linked in, لينكدان, لينكد ان"),
    "canva": ("Canva", "eg/897446215", "canva, كانفا"),
    "microsoft365": ("Microsoft 365", "play/com.microsoft.office.officehubrow", "microsoft 365, office 365, microsoft office, ms office, microsoft, مايكروسوفت"),
    "shahid": ("Shahid", "us/879915134", "=shahid, shahid vip, mbc shahid, =شاهد, شاهد vip"),
    "yangoplay": ("Yango Play", "eg/6468647440", "yango play, yango, يانجو"),
    "watchit": ("WATCH IT", "eg/1462196003", "watch it, watchit, واتش ات"),
    "osn": ("OSN+", "eg/862390640", "osn, osn plus, او اس ان"),
    "tod": ("TOD by beIN", "eg/1585841527", "=tod, tod by bein, bein, بي ان سبورت"),
    "netshort": ("NetShort", "eg/6504849169", "netshort, net short"),
    "dramawave": ("DramaWave", "eg/6670430706", "dramawave, drama wave"),
    "dramabox": ("DramaBox", "eg/6445905219", "dramabox, drama box"),
    "flickreels": ("FlickReels", "eg/6514312894", "flickreels, flick reels"),
    "reelshort": ("ReelShort", "eg/1636235979", "reelshort, reel short"),
    "primevideo": ("Prime Video", "eg/545519333", "prime video, amazon prime, برايم فيديو, امازون برايم"),
    "disneyplus": ("Disney+", "eg/1446075923", "disney, disney plus, ديزني"),
    "starzplay": ("STARZPLAY", "eg/962284784", "starzplay, starz play, starz, ستارز بلاي, ستارزبلاي"),
    "anghami": ("Anghami", "eg/545395155", "anghami, انغامي"),
    "storytel": ("Storytel", "eg/348177651", "storytel, ستوريتل"),
    "whatsappbusiness": ("WhatsApp Business", "eg/1386412985", "whatsapp business, واتساب بيزنس, واتساب للاعمال"),
    "truecaller": ("Truecaller", "eg/448142450", "truecaller, true caller, تروكولر"),
    "getcontact": ("Getcontact", "eg/1010631459", "getcontact, get contact, جيت كونتاكت"),
    "capcut": ("CapCut", "eg/1500855883", "capcut, cap cut, كاب كات"),
    "faceapp": ("FaceApp", "eg/1180884341", "faceapp, face app, فيس اب"),
    "tinder": ("Tinder", "eg/547702041", "tinder, تيندر"),
    "bumble": ("Bumble", "eg/930441707", "bumble, بامبل"),
    "azar": ("Azar", "us/972558973", "azar, ازار"),
    "sugo": ("SUGO", "us/1574436604", "sugo, سوجو"),
    "timo": ("Timo Club", "play/com.hwsj.club", "timo club, =timo, تيمو كلوب"),
    "superlive": ("SuperLive", "play/com.superlive.liveapp", "superlive, super live, سوبر لايف"),
    "fortnite": ("Fortnite", "us/6483539426", "fortnite, فورتنايت"),
    "efootball": ("eFootball", "eg/1117270703", "efootball, e football, =pes, اي فوتبول"),
    "pubgmobile": ("PUBG MOBILE", "eg/1330123889", "pubg, pubg mobile, ببجي"),
    "coinmaster": ("Coin Master", "eg/406889139", "coin master, كوين ماستر"),
    "royalmatch": ("Royal Match", "eg/1482155847", "royal match, رويال ماتش"),
    "candycrush": ("Candy Crush Saga", "eg/553834731", "candy crush, candy crush saga, كاندي كراش"),
    "gossipharbor": ("Gossip Harbor", "eg/1623318294", "gossip harbor"),
    "whiteoutsurvival": ("Whiteout Survival", "eg/6443575749", "whiteout survival"),
    "kingshot": ("Kingshot", "eg/6739554056", "kingshot"),
    "loveanddeepspace": ("Love and Deepspace", "eg/6443467666", "love and deepspace, deepspace"),
    "fcmobile": ("EA SPORTS FC Mobile", "eg/1094930513", "ea sports fc, ea sports fc mobile, fc mobile, ea fc, fifa, فيفا"),
    "township": ("Township", "eg/638689075", "township, تاون شيب"),
    "tastytravels": ("Tasty Travels", "eg/6471045672", "tasty travels"),
    "freefire": ("Free Fire", "eg/1300146617", "free fire, freefire, فري فاير"),
    "gardenscapes": ("Gardenscapes", "eg/1105855019", "gardenscapes, جاردن سكيبس"),
    "clashofclans": ("Clash of Clans", "eg/529479190", "clash of clans, كلاش اوف كلانس"),
    "lastwar": ("Last War: Survival", "eg/6448786147", "last war, last war survival"),
    "royalkingdom": ("Royal Kingdom", "eg/1606549505", "royal kingdom, رويال كينجدوم"),
    "totalbattle": ("Total Battle", "eg/1274132545", "total battle"),
    "traveltown": ("Travel Town", "eg/1521236603", "travel town"),
    "flambe": ("Flambé", "eg/6618142292", "flambe"),
    "backgammon": ("Backgammon - Lord of the Board", "eg/1128669274", "backgammon, lord of the board"),
    "chesscom": ("Chess.com", "eg/329218549", "chess com, chesscom, =chess"),
    "yallaludo": ("Yalla Ludo", "eg/1419536376", "yalla ludo, يلا لودو"),
    "minecraft": ("Minecraft", "eg/479516143", "minecraft, ماينكرافت, ماين كرافت"),
    "gtasanandreas": ("GTA: San Andreas", "eg/763692274", "gta, gta san andreas, grand theft auto, san andreas, جاتا"),
    "xbox": ("Xbox Game Pass", "eg/736179781", "xbox, game pass, xbox game pass, اكس بوكس"),
    "indrive": ("inDrive", "eg/780125801", "indrive, in drive, اندرايف, ان درايف"),
    "didi": ("DiDi", "eg/1362398401", "didi, ديدي"),
    "careem": ("Careem", "eg/592978487", "careem, =كريم"),
    "talabat": ("talabat", "eg/451001072", "talabat, =طلبات"),
    "breadfast": ("Breadfast", "eg/1288436997", "breadfast, بريدفاست"),
    "elmenus": ("elmenus", "eg/843479108", "elmenus, el menus, المنيوز"),
    "rabbit": ("Rabbit", "eg/1588565838", "=rabbit, rabbit mart, rabbit app, =رابيت"),
    "amazon": ("Amazon", "eg/297606951", "amazon, امازون"),
    "noon": ("noon", "eg/1269038866", "=noon, noon food, noon minutes, noon com, =نون"),
    "jumia": ("Jumia", "eg/925015459", "jumia, جوميا"),
    "anavodafone": ("Ana Vodafone", "eg/437564823", "ana vodafone, انا فودافون"),
    "myorange": ("My Orange", "eg/942568333", "my orange, orange max it, ماي اورنج"),
    "myetisalat": ("My e&", "us/558287646", "my e, =e, my etisalat, etisalat, =اتصالات, اي اند"),
    "mywe": ("My WE", "eg/1413151505", "my we, =we, we internet, we home internet, telecom egypt, =وي, المصريه للاتصالات"),
    "fawry": ("Fawry", "eg/1462911630", "fawry, myfawry, =فوري, ماي فوري"),
    "valu": ("valU", "eg/1199345579", "valu, فاليو"),
}

# In Simple Icons (CC0) until version 11.
CREATIVE_CLOUD = {"key": "creativecloud", "name": "Adobe Creative Cloud", "color": "#DA1F26", "names": ["adobe", "creative cloud", "photoshop", "ادوبي"],
                  "path": "M14.782 3.153c-.231.02-.472.04-.703.07a8.453 8.453 0 0 0-2.832.834 8.951 8.951 0 0 0-2.46 1.777c-.03.04-.09.06-.141.05a7.44 7.44 0 0 0-1.496-.07 7.424 7.424 0 0 0-2.932.763c-1.768.884-3.013 2.26-3.736 4.108a7.089 7.089 0 0 0-.462 2.139c0 .05-.01.09-.02.13v.773c.02.201.05.392.07.593.1.813.332 1.596.703 2.33.824 1.646 2.089 2.851 3.786 3.594a7.127 7.127 0 0 0 2.45.593c.032 0 .06.004.086.01h8.576c.183-.017.362-.035.547-.06a8.344 8.344 0 0 0 2.811-.834 8.836 8.836 0 0 0 3.646-3.304 8.187 8.187 0 0 0 1.184-3.093c.05-.34.08-.692.121-1.034 0-.05.01-.09.02-.13v-.794c-.02-.23-.05-.452-.05-.662a8.345 8.345 0 0 0-.834-2.812 8.952 8.952 0 0 0-3.324-3.645 8.245 8.245 0 0 0-3.072-1.175c-.362-.06-.713-.09-1.075-.13-.05 0-.09-.01-.14-.02zm.369 1.693c2.126.005 3.93.826 5.395 2.455a6.93 6.93 0 0 1 1.616 3.323c.15.764.181 1.547.07 2.32-.19 1.346-.702 2.55-1.576 3.605a7.082 7.082 0 0 1-3.997 2.45 7.297 7.297 0 0 1-2.56.1c-1.095-.14-2.099-.501-3.003-1.154a5.2 5.2 0 0 1-.672-.573c-1.226-1.205-2.44-2.42-3.666-3.625-.301-.3-.321-.632-.18-.934a.822.822 0 0 1 .863-.472c.21.02.372.141.522.292 1.105 1.114 2.2 2.209 3.304 3.324a5.263 5.263 0 0 0 3.093 1.536c1.948.261 3.605-.341 4.92-1.798.713-.793 1.145-1.747 1.326-2.811.26-1.587-.11-3.013-1.095-4.268-.873-1.115-2.018-1.808-3.404-2.059-1.416-.25-2.751.02-3.966.794-.03.02-.1.03-.131.01a9.04 9.04 0 0 0-1.406-.854s-.01-.01-.02-.03a6.603 6.603 0 0 1 1.255-.823 6.646 6.646 0 0 1 2.641-.784 8.45 8.45 0 0 1 .67-.024zM7.546 7.509c1.455-.024 2.791.525 3.982 1.63.854.802 1.637 1.636 2.46 2.47.231.23.281.522.171.833-.11.311-.362.462-.683.512a.722.722 0 0 1-.632-.23c-.784-.784-1.567-1.557-2.34-2.35-.633-.653-1.386-1.025-2.27-1.186-1.958-.351-3.936.784-4.639 2.641-.904 2.36.522 5.031 2.982 5.594.482.11.995.11 1.497.1.14-.01.22.04.32.13.483.473.995.945 1.497 1.416.03.03.07.06.1.09-.06 0-.1.01-.14.01h-2.3a5.833 5.833 0 0 1-5.693-4.568c-.653-2.942 1.034-5.925 3.926-6.798a6.33 6.33 0 0 1 1.762-.294Z"}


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
    out.append({**CREATIVE_CLOUD, "path": _spelled(CREATIVE_CLOUD["path"])})
    for key, (name, store, names) in APPS.items():
        out.append({"key": key, "name": name, "names": [n.strip() for n in names.split(",")], "store": store})
    assert len({b["key"] for b in out}) == len(out)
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
