# Currencies, savings accounts, certificates, My banks, full report, riba wording

Added 2026-12-25. Code: `money_words.py`, `features/currency.py`, `certificates.py`, `bank_overview.py`, `full_report.py`; pages `certificates.html`, `banks.html`, `full_report.html`, `_cash_in.html`, `static/features/wealth.css`; tests `test_currency.py`, `test_certificates.py`.

**Main currency.** One per database (setting `main_currency`, EGP at first). Every total is in it. In Python write `f"{CUR} …"` with `from money_words import CUR`; in Jinja `{{ CUR }}`; in JS `CUR`, `egp(n)`, `money(n, code)`. Never type "EGP" for the person's own money; only Egyptian banks' published figures and Egyptian SMS wording keep it. Changing the main currency renames amounts and never converts them, so it needs `{"rename": true}` once anything is recorded.

**Accounts in another currency.** The balance is in the account's own money (`balances`), and it counts at `accounts.fx_rate`. The rate is stored, so Free to spend depends only on the database. `renew_rates()` takes the published rate once a day per database (`fx_own = 1`: the person's own rate, never touched) and logs each change as "Exchange rate". No rate yet: the account counts as 0 and says so. Money in the main currency is never taken from such an account (`spending.in_main`): only the bank knows what it took. Cards are in the main currency only.

**Savings accounts.** `accounts.is_savings`, and `counts_in_disc` = the person's switch. A new one is out of Free to spend until it is switched on. Shown apart on the Dashboard, Accounts and Life pages; left out of Free to spend it goes with the savings.

**Prices in another currency.** `budget_items.currency/foreign_amount/fx_rate/fx_own`. `amount` stays in the main currency and follows the selling rate until the item is paid.

**Cash received.** POST `/api/dashboard/cash/add {denominations, note}` joins what was counted; `/api/dashboard/cash` still replaces it. Notes of each currency: `currency.CURRENCIES`.

**Certificates.** The money in them is never in Free to spend. `schedule()` works out the dates (a month without that day gives the 1st of the one after) and the parts always add up to the whole. `past_received: true` when adding, or `{"all_due": true}` on `/payout`, records the ones already due without touching a balance.

- **Interest goes into its account by itself** (since 2026-12-26, the owner's wish; the one exception to "the person types every amount"). `settle()` runs once a day per database (`app._add_interest`, setting `certificate_interest_ran_on`), after messages came in, and when a certificate is saved. Only with an account chosen, in the certificate's currency, and `auto_add` on. Only what is due from `auto_from` on: the day it was added, changed or switched on, or the day of the update. An earlier payment may be in the balance already, so the person is asked.
- **An account with bank messages waits until the next day.** The bank's message then records the payment itself (`match()`: 2 days early to 4 days late, within 15% of the amount when it speaks of interest, 1% when it doesn't). If a balance of the bank's already has it, it is recorded without moving anything (`app._sms_interest`, `_bank_has_interest`), so nothing counts twice. A message that comes after the app added it takes the app's own entry back first.
- **Taking one back** leaves a payout row of kind `held`: that payment never goes in by itself again. One that a message recorded is undone on the Bank SMS page.
- **Donation share** (`donate`, off until switched on): the paycheck's percentage of each payment joins what is still to give, when it comes. In the plans it is off the interest already.
- **The plans.** `coming(db, until)` lists the interest up to the end of the month that is planned next, and `app._coming_in()` adds what Free to spend will be with it. Budget, Next month (its `expenses_needed` is less by it) and the figure on the Dashboard use it. Free to spend itself only changes once the interest is there. The money that comes back at the end is shown, never counted.
- **One month before the end** (`ends_soon`) the alerts and the page ask what comes next: renew it, invest it, keep it. `at_maturity: "invest"`, and `how: "invest"` on `/end`, which raises the savings of the Life page.
- **This month and this year** (`this_month`, `this_year`: received, to come, total, days) for each certificate and all together, in the main currency.

**My banks and the full report** only read, from the module that owns each figure. A loan from a person (`qard`) is a person's, not a bank's.

**Riba wording is each person's choice** (`users.riba_view`: NULL = never asked, seen as on). Off: the same figures, called interest, no Arabic word, no "riba first", no fiqh texts. In Python `loans.riba_view()`, in pages `riba_view`, in JS `window.RIBA_VIEW`. A loan's `interest` says it carries interest; `riba` is that and the person sees it so. The checked texts themselves are never reworded (`docs/fiqh.md`).

**Bank messages.** Sender names: those of the accounts' banks, one typed on an account, and the person's own list (setting `sms_senders`, Bank SMS page → Bank senders; a name up to 11 characters or a short number up to 6 digits, so never a person's phone). Over the limit: `bank_sms._card_available()` for CIB, `llm_reader._numbers()` (`over`, `below`, `other`) for any bank in English or Arabic; the available figure is then below zero. A limit for paying abroad, in cash or a day is never taken for what is left on the card.

**Routes.** GET/POST `/api/currency`; POST `/api/dashboard/cash/add`; GET/POST `/api/certificates`, PUT/DELETE `/<id>`, POST `/<id>/payout`, `/<id>/end`, DELETE `/payouts/<id>`; GET `/api/overview/banks` (`/api/banks` is the bank picker), `/api/report/full`; POST `/api/account/riba-view`; GET/POST/DELETE `/api/bank-sms/senders`.
