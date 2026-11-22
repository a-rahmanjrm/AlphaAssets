"""
marriage_template.py  –  Preloaded checklist for the marriage planner.

Copied once into each database when its planner tables are created. Prices and
months are left empty, so the list suits any wedding.
"""

# (category, room, item names); room is "" where rooms don't apply
_GROUPS = (
    ("Home Appliances", "Kitchen", (
        "Fridge", "Freezer", "Stove / oven", "Hood", "Microwave", "Dishwasher",
        "Blender", "Mixer", "Food processor", "Kettle", "Toaster", "Coffee machine",
        "Air fryer", "Water filter",
    )),
    ("Home Appliances", "Laundry & Bathroom", ("Washing machine", "Dryer", "Water heater")),
    ("Home Appliances", "Living Room", ("TV", "Air conditioner", "Vacuum cleaner", "Iron", "Fan")),
    ("Home Appliances", "Bedroom", ("Air conditioner", "Hair dryer")),
    ("Furniture", "Bedroom", ("Bed", "Mattress", "Wardrobe", "Dresser", "Nightstands", "Mirror")),
    ("Furniture", "Living Room", ("Sofa set", "Coffee table", "TV unit", "Curtains", "Carpets")),
    ("Furniture", "Dining Room", ("Dining table", "Dining chairs", "Buffet")),
    ("Furniture", "Kitchen", ("Kitchen cabinets", "Countertop")),
    ("Furniture", "Guest / Kids Room", ("Beds", "Wardrobe", "Desk")),
    ("Furniture", "Entrance", ("Shoe cabinet", "Console")),
    ("Kitchenware & Home Essentials", "", (
        "Cookware set", "Dinner set", "Cutlery", "Glasses and cups", "Food containers",
        "Bed linen", "Blankets and pillows", "Towels", "Bathroom accessories",
        "Cleaning supplies",
    )),
    ("Home Setup", "", (
        "Finishing and painting", "Lighting fixtures", "Plumbing fixtures",
        "Internet and utilities setup", "Moving costs",
    )),
    ("Engagement", "", ("Rings", "Shabka", "Engagement party", "Engagement photographer")),
    ("Venue & Reception", "", (
        "Wedding venue", "Catering", "Wedding cake", "Decoration and flowers",
        "DJ / entertainment", "Lighting and sound",
    )),
    ("Bride & Groom Attire", "", (
        "Wedding dress", "Veil and accessories", "Groom suit", "Shoes",
        "Hair and makeup", "Groom grooming",
    )),
    ("Photography & Media", "", ("Photographer", "Videographer", "Wedding album")),
    ("Invitations & Guests", "", (
        "Invitations", "Guest favors", "Guest transport", "Wedding car",
    )),
    ("Honeymoon", "", ("Flights", "Hotel", "Spending money", "Travel documents")),
    ("Legal & Paperwork", "", (
        "Marriage contract", "Officiant fees", "Medical tests", "Official documents",
    )),
    ("Contingency", "", ("Unexpected costs",)),
)

MARRIAGE_TEMPLATE = tuple(
    (category, room, name)
    for category, room, names in _GROUPS
    for name in names
)
