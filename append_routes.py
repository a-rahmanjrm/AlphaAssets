
path = r'c:\ARahman\Projects\AlphaAssets\WFA\app.py'
with open(path, 'r', encoding='utf-8') as f:
    content = f.read()

insertion = '''
# ══════════════════════════════════════════════════════════════════
# DRAFTS / NOTES
# ══════════════════════════════════════════════════════════════════

@app.route("/drafts")
def drafts_page():
    return render_template("drafts.html")

@app.route("/api/drafts", methods=["GET"])
def api_get_drafts():
    return jsonify(rows_to_list(db.get_draft_transactions()))

@app.route("/api/drafts", methods=["POST"])
def api_add_draft():
    data = request.json
    db.add_draft_transaction(
        amount=float(data["amount"]),
        description=data["description"],
        entity_label=data["entity_label"],
        note=data.get("note", ""),
        txn_date=data.get("txn_date")
    )
    return jsonify({"success": True})

@app.route("/api/drafts/<int:draft_id>", methods=["DELETE"])
def api_delete_draft(draft_id):
    db.delete_draft_transaction(draft_id)
    return jsonify({"success": True})

'''

if "def drafts_page()" not in content:
    content = content.replace('if __name__ == "__main__":', insertion + 'if __name__ == "__main__":')
    with open(path, 'w', encoding='utf-8') as f:
        f.write(content)
print("Done")
