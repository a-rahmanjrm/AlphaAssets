
path = r'c:\ARahman\Projects\AlphaAssets\WFA\db_manager.py'
with open(path, 'a', encoding='utf-8') as f:
    f.write('''

    # ==================================================================
    # DRAFT TRANSACTIONS
    # ==================================================================

    def get_draft_transactions(self) -> list[dict]:
        """Get all draft transactions ordered by date descending."""
        rows = self._execute(
            "SELECT * FROM draft_transactions ORDER BY txn_date DESC, id DESC",
            fetch="all"
        )
        return [dict(row) for row in rows]

    def add_draft_transaction(
        self, amount: float, description: str, entity_label: str, note: str, txn_date: str = None
    ) -> int:
        """Add a new draft transaction."""
        if txn_date is None:
            return self._execute(
                "INSERT INTO draft_transactions (amount, description, entity_label, note) VALUES (?, ?, ?, ?)",
                (amount, description, entity_label, note)
            )
        else:
            return self._execute(
                "INSERT INTO draft_transactions (txn_date, amount, description, entity_label, note) VALUES (?, ?, ?, ?, ?)",
                (txn_date, amount, description, entity_label, note)
            )

    def delete_draft_transaction(self, draft_id: int) -> None:
        """Delete a draft transaction by ID."""
        self._execute("DELETE FROM draft_transactions WHERE id = ?", (draft_id,))
''')
print("Done")
