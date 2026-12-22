# qaux: one product (branch `qaux`)
Files that may conflict with qasec/qamoney: app.py, features/{moods,alerts,spending}.py, dashboard.html, accounts.html, base.html, style.css. Every `?v=` is now 20261222-one.
- First bank or card added on Accounts fills the starter `Payroll` / `Credit Card` row (`unused` in /api/accounts and /api/dashboard); the row and its key stay.
- A bank added with a balance is marked checked today. POST /api/budget returns `past_due`; the page then asks if it was already paid.
- moods: a bank minimum holds back at most what is in that account. `told_unread`, `safe_until_pay_day()` are new.
- alerts can-buy: pay day follows the budget cycle; wants above the safe amount are "close". `safe` is new.
- spending: the reader's category sorts a shop nobody knows (`READER_CATEGORIES`); shopping, travel and other stay unsorted.
- Wants paid by a charge linked to a budget item no longer count as enjoyed today or as a single purchase.
- `shared_by` in templates; dashboard shows waiting sign-ups (admins) and invitations.
- log names are translated on the page only (PLAIN in disc_log.html).
