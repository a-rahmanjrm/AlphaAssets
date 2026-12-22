"""
categories.py  –  The one list of spending categories.

Every page, export and reader takes its categories from here. A category is one of
three kinds: a "need" (life stops without it), a "want" (nice, but it can wait) or a
"save" (money you keep). Users can add their own per database (budget_categories).

The four names the app started with (Savings, Utility Bills, Household,
Subscriptions) are written in live data and in the desktop app: never rename them.
Never name a category Donations or Installments: Next Month works those out itself
and leaves such rows out of the plan.

Presets are typical item names only. Amounts always come from the user.
"""

SAVINGS = "Savings"
SUBSCRIPTIONS = "Subscriptions"
OTHER = "Other"
NEEDS = ("need", "want", "save")
RESERVED = {"donation", "donations", "installment", "installments"}

# icon: the inside of a 24×24 stroke SVG, like the nav icons.
CATEGORIES: list[dict] = [
    {"key": "housing", "name": "Housing & Rent", "need": "need",
     "icon": '<path d="M3 11l9-8 9 8"/><path d="M5 9.5V21h14V9.5"/><path d="M10 21v-6h4v6"/>',
     "presets": ["Rent", "Building Maintenance", "Doorman (Bawab)", "Garbage Collection", "Property Tax"]},
    {"key": "utilities", "name": "Utility Bills", "need": "need",
     "icon": '<path d="M13 2L4 14h7l-1 8 9-12h-7l1-8z"/>',
     "presets": ["Electricity", "Water", "Natural Gas", "Gas Cylinder"]},
    {"key": "phone", "name": "Phone & Internet", "need": "need",
     "icon": '<rect x="6" y="2" width="12" height="20" rx="2"/><path d="M11 18h2"/>',
     "presets": ["Home Internet", "Mobile Bill", "Mobile Recharge", "Landline"]},
    {"key": "groceries", "name": "Groceries", "need": "need",
     "icon": '<circle cx="9" cy="20" r="1.5"/><circle cx="18" cy="20" r="1.5"/>'
             '<path d="M2 3h3l2.6 12.4a1 1 0 0 0 1 .8h9.2a1 1 0 0 0 1-.8L21 7H6"/>',
     "presets": ["Groceries", "Vegetables & Fruits", "Meat & Poultry", "Bread & Bakery",
                 "Dairy & Eggs", "Drinking Water"]},
    {"key": "household", "name": "Household", "need": "need",
     "icon": '<path d="M14.7 6.3a4 4 0 0 0-5.4 5.2L3 17.8 6.2 21l6.3-6.3a4 4 0 0 0 5.2-5.4L15 12l-3-3 2.7-2.7z"/>',
     "presets": ["Cleaning Supplies", "Housekeeper", "Home Repairs", "Appliance Repair",
                 "Kitchen & Home Items", "Pet Supplies"]},
    {"key": "transport", "name": "Transport & Fuel", "need": "need",
     "icon": '<path d="M4 16v-4l2-6h12l2 6v4"/><path d="M4 12h16v5H4z"/><circle cx="7.5" cy="17.5" r="1.8"/>'
             '<circle cx="16.5" cy="17.5" r="1.8"/>',
     "presets": ["Fuel", "Metro & Bus", "Microbus", "Uber / Careem / inDrive", "Car Maintenance",
                 "Parking", "Car Licence", "Car Insurance"]},
    {"key": "health", "name": "Health", "need": "need",
     "icon": '<path d="M9 3h6v6h6v6h-6v6H9v-6H3V9h6z"/>',
     "presets": ["Pharmacy / Medicine", "Doctor Visit", "Lab Tests", "Dentist", "Health Insurance"]},
    {"key": "education", "name": "Education", "need": "need",
     "icon": '<path d="M2 9l10-5 10 5-10 5L2 9z"/><path d="M6 11.5V16c0 1.5 2.7 3 6 3s6-1.5 6-3v-4.5"/>',
     "presets": ["School Fees", "University Fees", "Private Lessons", "Books & Supplies",
                 "School Bus", "Courses"]},
    {"key": "family", "name": "Family & Kids", "need": "need",
     "icon": '<circle cx="8" cy="7" r="3.2"/><path d="M2 20v-1.5A4.5 4.5 0 0 1 6.5 14h3A4.5 4.5 0 0 1 14 18.5V20"/>'
             '<circle cx="17.5" cy="11" r="2.3"/><path d="M16 20v-1a3 3 0 0 1 1.5-2.6A3 3 0 0 1 22 19v1"/>',
     "presets": ["Home Allowance", "Help for Parents", "Nursery", "Diapers & Baby Milk",
                 "Pocket Money", "Kids' Activities"]},
    {"key": "personal", "name": "Personal Care", "need": "need",
     "icon": '<circle cx="6" cy="6" r="3"/><circle cx="6" cy="18" r="3"/><path d="M20 4L8.1 15.9M14.5 14.5L20 20M8.1 8.1L12 12"/>',
     "presets": ["Haircut", "Toiletries", "Skin & Hair Care", "Gym Membership"]},
    {"key": "clothing", "name": "Clothing", "need": "want",
     "icon": '<path d="M8 3L2 7l2.5 4L7 9.5V21h10V9.5l2.5 1.5L22 7l-6-4a4 4 0 0 1-8 0z"/>',
     "presets": ["Clothes", "Shoes", "Kids' Clothes", "Laundry & Ironing"]},
    {"key": "eating_out", "name": "Eating Out & Fun", "need": "want",
     "icon": '<path d="M7 2v8M4 2v5a3 3 0 0 0 6 0V2M7 10v12"/><path d="M17 22V2c-2.5 1-4 4-4 7.5 0 2.5 1.5 4 4 4"/>',
     "presets": ["Restaurants", "Coffee & Cafés", "Food Delivery", "Outings", "Cinema & Events", "Travel"]},
    {"key": "subscriptions", "name": SUBSCRIPTIONS, "need": "want",
     "icon": '<path d="M21 12a9 9 0 0 1-15.5 6.2L3 16"/><path d="M3 21v-5h5"/><path d="M3 12a9 9 0 0 1 15.5-6.2L21 8"/>'
             '<path d="M21 3v5h-5"/>',
     "presets": ["Netflix", "Shahid VIP", "Watch It", "OSN+", "YouTube Premium", "Spotify", "Anghami",
                 "Apple iCloud", "Google One", "Amazon Prime", "ChatGPT / AI Tools", "Microsoft 365"]},
    {"key": "gifts", "name": "Gifts & Occasions", "need": "want",
     "icon": '<rect x="3" y="8" width="18" height="4"/><path d="M5 12v9h14v-9M12 8v13"/>'
             '<path d="M12 8C8 8 6.5 6.5 7 4.8S10.5 3 12 8zM12 8c4 0 5.5-1.5 5-3.2S13.5 3 12 8z"/>',
     "presets": ["Ramadan & Eid", "Eidiya", "Weddings & Nokta", "Birthdays", "Family Visits"]},
    {"key": "fees", "name": "Fees & Obligations", "need": "need",
     "icon": '<path d="M6 2h9l4 4v16H6z"/><path d="M14 2v5h5M9 12h7M9 16h7"/>',
     "presets": ["Bank Fees", "Government Fees", "Social Insurance", "Taxes", "Syndicate Fees",
                 "Legal & Paperwork"]},
    {"key": "savings", "name": SAVINGS, "need": "save",
     "icon": '<path d="M4 11a7 6 0 0 1 7-5h4l3-2v3.5A6 6 0 0 1 20 10h2v4h-2.5A7 7 0 0 1 17 16.5V20h-3v-2h-4v2H7v-3.5A6 6 0 0 1 4 11z"/>'
             '<path d="M15.5 10.5h.01"/>',
     "presets": ["Emergency Fund", "Monthly Savings", "Gam'eya", "Gold Savings", "Investment Contribution"]},
    {"key": "other", "name": OTHER, "need": "want",
     "icon": '<circle cx="5" cy="12" r="1.5"/><circle cx="12" cy="12" r="1.5"/><circle cx="19" cy="12" r="1.5"/>',
     "presets": []},
]
OWN_ICON = '<path d="M3 3h8l10 10-8 8L3 11z"/><path d="M7.5 7.5h.01"/>'

# Items a bank charges by itself, wherever they are filed: a card or bank SMS ticks them.
AUTO_PAID_PRESETS = {"Health Insurance", "Car Insurance", "Gym Membership"}

_BY_NAME = {c["name"].lower(): c for c in CATEGORIES}


def names() -> list[str]:
    """The ready-made category names, in display order."""
    return [c["name"] for c in CATEGORIES]


def is_reserved(name: str) -> bool:
    return (name or "").strip().lower() in RESERVED


def need_of(name: str, db=None) -> str:
    """'need', 'want' or 'save'. Pass *db* to include the user's own categories.

    A name nobody described counts as a need: the app must not call spending
    wasteful when it doesn't know what it was."""
    key = (name or "").strip().lower()
    if key in _BY_NAME:
        return _BY_NAME[key]["need"]
    if db is not None:
        for own in db.get_own_categories():
            if own["name"].lower() == key:
                return own["need"]
    return "need"


def all_for(db) -> list[dict]:
    """Everything a page can offer or show for this database: the ready-made list,
    the user's own, then any other name still on an item (older or typed ones)."""
    result = [{**c, "own_id": None, "known": True} for c in CATEGORIES]
    seen = set(_BY_NAME)
    for own in db.get_own_categories():
        if own["name"].lower() not in seen:
            seen.add(own["name"].lower())
            result.append({"key": f"own-{own['id']}", "name": own["name"], "need": own["need"],
                           "icon": OWN_ICON, "presets": [], "own_id": own["id"], "known": True})
    for name in db.get_categories_in_use():
        if name and name.strip().lower() not in seen:
            seen.add(name.strip().lower())
            result.append({"key": f"used-{len(result)}", "name": name, "need": "need",
                           "icon": OWN_ICON, "presets": [], "own_id": None, "known": False})
    return result
