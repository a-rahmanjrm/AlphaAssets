# shared_debts: a debt that two people keep together
**What it is.** On Debts a person in the list can be connected with someone who has an account here. From then on each of them confirms what the other writes. Also here: the phone number everyone has, and the day a debt is to be paid back.

**Files.** New: features/shared_debts.py, features/phones.py (reading and showing numbers, WhatsApp links; no routes), static/features/shared_debts.js and .css, static/features/debt_report.js (the report, no server part), templates/phone.html, `_phone_field.html`, `_whatsapp_code.html`, tests/test_shared_debts.py. Edited: auth_store.py, db_manager.py, app.py (debt routes, the page gate), features/accounts_auth.py (number at sign-up, `phone_gate`, confirming), features/alerts.py (due days, questions), features/mobile.py (`start`), templates debts, account, people, signup, login, agree, privacy, terms.

**Tables.** auth.db: `debt_links` (who with whom: `a_*` connected first, `b_*` the other; each with their database and their person's uid), `debt_entries` (one row for each thing sent: kind, amount, currency, giver, day, due, note, status, each side's transaction id). `users`: `phone`, `phone_confirmed`, `phone_code`, `findable`; only confirmed numbers are unique. Each database: `persons.phone`, `debt_transactions.due_date`.

**Rules**
- What I write counts for me at once. For the other person it is a question; it counts for them after they say yes. A repayment, a deletion and a new pay-back day are asked the same way.
- After a no, the writer is told and decides: delete it, or keep it. Nothing in anybody's list changes without that person.
- Nobody sees the other's list, name for them, or balance. They see the username, the number, and the entries that were sent.
- **A person's database is written only in that person's own request**, with their own database open. auth.db holds what waits between them. A question about another of their databases answers 409 `other_database`; send it again with that database's `X-Workspace`.
- Two people who both open the same database already see the same debts, so they can't be connected there (409 `same_database`).
- "It's in my list already": the answer takes the row they have, no second one is added. The page offers it for anyone with something open, and ticks it itself when the same amount is there within 7 days.
- Different currencies: the other person says how much it is in theirs. Nothing is converted.
- Entries from before connecting are never sent by themselves. "Ask about it" sends what is still open as one sum.
- One person can leave at most 50 questions with another. "No more questions from them" blocks; the block is on the Account page.

**Finding someone.** Only by the exact username or the exact number, 30 tries before it slows down, and the answer is the same whether nobody has the number, it isn't confirmed, or the person doesn't want to be found. A number finds someone only after an admin confirmed it, otherwise anyone could type another person's number and get their questions.

**Confirming a number.** Nobody is paid to send codes. The person opens a `wa.me` link to the owner with a code already written, and the owner sees which number it comes from and presses Confirm on People. It needs the owner's own number and their tick "New people see my number". The owner's number confirms itself. Changing a number makes it unconfirmed.

**The phone number is required** at sign-up, and once from everyone else: `phone_gate` sends pages to /account/phone. API calls are never stopped by it, so older apps go on saving.

**Pay-back day.** `dues()` reads it from the entries of a person whose balance is still open. The alert comes on that day, to each of the two for their own side; it goes away when nothing is open any more. What was paid back is taken off the nearest day first, since a repayment isn't tied to one entry. Only what came since the two were last even counts: a debt that was settled before must not use up the day of a new one.

**The debt report (2027-01-02).** "Send the debt report" on a person writes a message with every open entry (day, amount, what it was for), the sum and the days to pay back, and opens WhatsApp with it; without a number WhatsApp asks whom to send it to, and "Copy" works for anything else. It is written in the language the sender uses, in the page or the app, never on the server, and nothing is sent by itself. It starts after the last moment the balance was 0. tests/debt_reports.json holds the cases that the website and the app must write the same, word for word.

**Alerts.** Questions aren't stored as alerts: `as_alerts()` makes them from auth.db, with id `1_000_000_000 + entry id`, so they show in every list, on the phone and in older apps, and disappear when answered.

**API.** docs/native/api-contract.md, sections 3, 9, 17 and 20.

**For other agents.** Whoever adds or deletes a row in `debt_transactions` goes through `record_debt` / `drop_debt` (app.py, in ctx helpers), or calls `after_entry` / `after_delete`; otherwise the other person never hears of it. The phone number is personal: never in a log, never in an answer to someone who isn't connected.
