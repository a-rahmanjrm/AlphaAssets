"""Religious wording for the Loans page. Source: the team's checked notes (audit/fiqh.md).

Ayat are given by reference, a short meaning and a link, not as Arabic text: phone fonts
that lack the Uthmani marks drop whole letters. To show the Arabic, first ship a Quran font
with the app and compare every ayah with quran.com. Never type or generate one.
"""

# (reference, link, plain meaning)
AYAT = [
    ("2:275", "https://quran.com/2/275",
     'Trade is permitted and riba is forbidden; whoever stops keeps what is past.'),
    ("2:276", "https://quran.com/2/276",
     'Allah removes blessing from riba and makes charity grow.'),
    ("2:278", "https://quran.com/2/278",
     'Believers are told to give up what remains of riba.'),
    ("2:279", "https://quran.com/2/279",
     'A stern warning; whoever repents keeps the principal, neither wronging nor wronged.'),
    ("2:280", "https://quran.com/2/280",
     'A debtor in hardship is given time, and forgiving the debt is better.'),
    ("3:130", "https://quran.com/3/130",
     'Do not consume riba, doubled and multiplied.'),
]

RULINGS = [
    ("International Islamic Fiqh Academy, Resolution 10 (10/2), Jeddah 1985",
     "Interest set at the start of a loan is riba, and so is extra charged for more time on a matured debt.",
     "https://iifa-aifi.org/en/32234.html"),
    ("Al-Azhar's Islamic Research Academy, second conference, Cairo 1965",
     "Interest on every kind of loan is forbidden riba (as reported by a secondary source).",
     "https://www.en.mugtama.com/index.php/islam-and-life/fatwas-and-rulings/item/45347-why-bank-interests-are-worse-than-pre-islamic-usury-2"),
]

DIFFERING_VIEW = (
    "Egypt's Dar al-Ifta takes a different view on some bank dealings (Fatwa 5111, 2020). "
    "Ask a scholar you trust.",
    "https://www.dar-alifta.org/ar/fatwa/details/15661/")

ARABIC_SUMMARY = 'قرر مجمع الفقه الإسلامي الدولي وغيره أن فوائد القروض ربا محرّم، ولدار الإفتاء المصرية رأي مختلف في بعض المعاملات البنكية. اسأل من تثق بعلمه.'
