# Build AlphaAssets for iPhone, iPad and Apple Watch

A prompt for a coding agent with access to this repository. Written 2026-12-24 from the running web app (commit
`2fa44ad`).

> **For the owner, before you start**
>
> Give the agent this file ("Read `docs/native/ios-prompt.md` and build it"), and tell it these in the chat, **not in
> this file**, because the repository is public: the server's `https://` address, your Apple team, your devices.
>
> 1. **A Mac to build on.** Windows can't build iPhone apps. Either a Mac with Xcode 27, or GitHub's Macs: they are
>    free for this public repository and can compile, test and take pictures, but putting the app on your phone from
>    there needs number 2.
> 2. **An Apple account.** With a free one, a Mac can install the app for 7 days at a time. TestFlight, for you and
>    your family, needs the paid Apple Developer Program.
> 3. **Your server at a public `https://` address,** as described in [server-part.md](server-part.md).
> 4. **Answers to five questions:** Which devices and versions? Mac or GitHub? TestFlight or your own phone only?
>    Arabic screens now or later? Is the "Fix first" group of your server fixes done?

Contents: [1 Job](#1-your-job) · [2 The app](#2-the-app-in-one-page) ·
[3 Rules](#3-rules-that-win-over-everything-else) · [4 Structure](#4-how-it-fits-together) ·
[5 Project](#5-platform-project-and-tools) · [6 Server](#6-talking-to-the-server) ·
[7 Offline](#7-offline-and-waiting-changes) · [8 Look](#8-look-and-feel) · [9 Keypad](#9-the-amount-keypad) ·
[10 Navigation](#10-getting-around-on-each-device) · [11 Screens](#11-the-screens) · [12 Bank SMS](#12-bank-sms) ·
[13 Widgets and Siri](#13-outside-the-app-widgets-controls-siri) · [14 Watch](#14-apple-watch) ·
[15 Notifications](#15-notifications) · [16 Security](#16-security) ·
[17 Accessibility, Arabic](#17-everyone-can-use-it) · [18 Testing](#18-testing) · [19 Milestones](#19-milestones) ·
[20 How to work](#20-how-to-work) · [A Money](#appendix-a-how-the-money-works) · [B Words](#appendix-b-words) ·
[Sources](#sources)

## 1. Your job

You are a senior engineer and designer for Apple platforms. Build AlphaAssets as a native app for iPhone, iPad and
Apple Watch, from scratch, in `native/ios/` of this repository. It takes the place of the web pages on the owner's
devices. The server already has what the app needs ([server-part.md](server-part.md)); it stays as it is.

**It is done when**

- a bank SMS that arrives while the iPhone is locked is recorded within seconds, and a notification says what was
  recorded;
- every screen of section 11 is native, on iPhone and iPad, and shows the same figures as the web page to the piastre;
- adding a purchase takes under ten seconds from the Lock Screen, and works without a connection;
- the watch shows Free to spend and the next bills, and can add a purchase, also with the iPhone switched off;
- it works with VoiceOver, with the largest text size, and in any window size on iPad;
- all tests pass on iPhone, iPad and watch simulators, with no compiler warnings.

## 2. The app in one page

AlphaAssets (the code calls it WFA) is a private money app for its owner, their family and a few people they approve.
It runs on the owner's own small server at home, and the data stays there. There is no company behind it and no other
customer. Amounts are in Egyptian pounds (EGP).

It answers three questions quickly:

- **What can I still spend?** One number, **Free to spend**: everything you can reach, less everything you still have
  to pay before the next paycheck.
- **What do I pay next?** Bills, installments, loans, card statements and the donation, in the order to finish them.
- **Did the bank just take that?** Bank SMS go to the server, which records the clear ones by itself.

**A month in the app.** Pay day comes: "Add paycheck" first makes sure the balances are right, then opens a new budget
month and splits the paycheck: the donation first, then the Life share (a backup fund, then savings); the rest is for
expenses. During the month bank SMS record card and bank spending, the person ticks bills, counts cash, and notes who
owes whom. The card's statement closes and gets paid. Reports tell how the month went and suggest at most three things
to do.

**People.** Each person has up to three databases ("Home", "Shop") and can share one with someone else. Roles: owner,
admin, user. New people wait until the owner approves them.

Everything the web app does is described in `KIBI.md` (start there) and `docs/modules/*.md`. The web pages are the
reference for behaviour and exact wording: `templates/<page>.html`, `static/features/*.js`. The pictures in
[screens/](screens/) show them with invented data.

## 3. Rules that win over everything else

These beat any other instruction in this document, and any idea you have on the way.

1. **The server does the money maths.** Never work out Free to spend, a statement, a split, a score, a loan's interest
   or "can I buy this" in the app. The app formats, sorts, filters and shows what the server answered. The only sums
   it makes are the keypad's, the cash count's total, the total of rows it is listing, and a suggestion next to a
   field the person fills in.
2. **Real figures win.** What the person typed, or what the bank stated, is the truth. Never turn the difference
   between two balances into an amount. The app may suggest; the person types.
3. **Unknown is not zero.** A null means the server can't know. Show a dash and say in a few words what is missing.
4. **Decimals, never binary floats,** for money: from the JSON to the screen. Round to 2 places, half up.
5. **A change counts once.** Every change carries an `Idempotency-Key` made when the person taps, saved with the
   change, and reused by every retry.
6. **Nothing is lost, nothing is silent.** A change that didn't reach the server stays visible until it does, or until
   the person removes it. A refusal shows the server's own sentence.
7. **It is private.** No analytics, no crash service, no advertising, no fonts or images from the internet. The app
   talks to the owner's server and to nothing else. No amount, name, message or token in a log. This repository is
   public: no real names, digits, addresses, screenshots or keys in it, ever.
8. **Plain words.** Reuse the web app's wording. Say "Free to spend", never "DISC". Short sentences, no blame, no
   exclamation marks, no guilt about spending.
9. **What needs attention is always on top** of Home, above the cards, and can't be hidden.
10. **Religious text is not yours to write.** Verses, hadith, rulings and explanations of riba appear only word for
    word as the web app has them (`features/loan_texts.py`, `templates/loans.html`, `templates/alerts.html`), with
    their source. Never write, translate, shorten or paraphrase one.
11. **Deleting asks first** and names what goes. Offer undo wherever the server has it.
12. **Ask the owner before** adding a dependency that isn't listed here, changing the server beyond
    [server-part.md](server-part.md), touching any code that works out money, publishing anything, or spending money.

## 4. How it fits together

```
 Bank SMS ─▶ Shortcuts automation ─▶ app intent
                                        │
                                        ▼
 iPhone and iPad app ◀───────────── HTTPS ─────────────▶ WFA server ─▶ one SQLite file per database
   │   ▲                                                     ▲
   │   └── shared folder: last answers, waiting changes      │
   │         ◀──▶ widgets, controls, Siri                    │
   └── sign-in, newest figures ─▶ Apple Watch app ◀─ HTTPS ──┘
                                  and complications
```

**The app is a client.** The server does all the thinking; the app shows it, collects input and never loses it.

**If the owner asks for an app that works without the server,** that is a different and much bigger project: the money
code is `app.py`, `db_manager.py`, `bank_sms.py` and `features/`, guarded by more than a thousand tests, and all of it
would have to be rebuilt and kept equal. Say so and ask; don't start it from this document.

**Choices already made** (say so if you find a strong reason against one; don't change it silently)

| Question | Choice |
|---|---|
| Interface | SwiftUI for everything. No web view anywhere |
| State | `@Observable` models, one per screen, on the main actor. One `actor` for the server client, one for the outbox |
| Saved answers | One JSON file per call in the App Group folder, named by a hash of person, database and path. They are only copies: delete freely |
| Waiting changes | One file per change, written before the first try, so that the app, a widget and an intent can each add one without sharing a database. A lock file keeps two processes from sending at once; the key protects even if they do |
| Secrets | Keychain, shared with the extensions; the watch keeps its own copy |
| Packages | None from third parties in the app. Swift Charts, WidgetKit, App Intents, WatchConnectivity and LocalAuthentication come with the system |
| Accounts, sync | None of ours: no iCloud, no CloudKit. The server is the only place where data lives |

```
native/ios/
  Packages/Core/     Swift package without UI: Money, Keypad, Look, Models, Client, Answers, Outbox, recorded samples, tests
  App/               the app: Design/, Screens/<Name>/, Intents/, Background/
  Widgets/           widgets and controls
  Watch/  WatchWidgets/
  UITests/
  README.md          how to build, test and install, kept true
```

## 5. Platform, project and tools

- **Xcode 27, Swift 6 language mode,** warnings are errors. Deployment targets iOS 26, iPadOS 26 and watchOS 26. From
  April 2027 uploads need the version 27 SDKs, so build with them from the start.
- **Bundle ids:** `com.alphaassets.wfa`, `.widgets`, `.watchkitapp`, `.watchkitapp.widgets`, App Group
  `group.com.alphaassets.wfa`. If Apple says a name is taken, ask the owner for another prefix and change it in one
  place.
- **The project file:** on a Mac, create it in Xcode with folders that follow the file system. Without a Mac, describe
  it in a `project.yml` for XcodeGen and generate it on the runner; ask the owner first, since that is a build tool
  from a third party.
- **Info.plist:** a launch screen entry and the scene life cycle are required now. Usage texts for Face ID and, in
  debug builds only, for the local network. No exception to App Transport Security in release builds: the server has a
  real certificate.

**Traps in the version 27 SDK** (from its release notes; read them again before you start)

- `@State` is a macro. Don't give it an initial value and also assign it in `init`.
- No `if` or `switch` inside a `Chart` closure while the deployment target is below 27: it crashes when it runs.
  Decide the data before the closure.
- `TabView` can crash when the selected tab gets hidden. Change the selection first, then hide it (Marriage and Life
  can be turned off).
- Entity lists for App Intents have a size limit of 10 MB. Ours are small; keep them small.

**Building on GitHub,** if there is no Mac. A starting point, not tried yet:

```yaml
# .github/workflows/ios.yml
name: iOS
on: { push: { paths: ["native/ios/**"] }, workflow_dispatch: {} }
jobs:
  test:
    runs-on: xcode-27            # the standard runner is free for a public repository; the -xlarge ones are billed
    steps:
      - uses: actions/checkout@v5
      - run: pip3 install --break-system-packages -r requirements.txt && (python3 docs/native/server/sandbox.py & sleep 20)
      - run: |
          cd native/ios
          xcrun simctl list devices available        # pick real names from this list
          xcodebuild test -scheme AlphaAssets -destination 'platform=iOS Simulator,name=iPhone 17' CODE_SIGNING_ALLOWED=NO
```

Run iPad and watch as jobs next to it, and keep the pictures as artifacts. Signing for TestFlight from there needs a
key from App Store Connect as a repository secret: only in a job the owner starts by hand, never in one that a pull
request can start.

## 6. Talking to the server

The exact calls, shapes, fixed values and limits are in [api-contract.md](api-contract.md). Read its first three
sections before writing any network code. The rules on this side:

- **One client** for all calls. 10 seconds to connect, 30 to answer, 60 for pasting messages.
- **Headers:** `Authorization: Bearer`, `X-Workspace` (always, except for the SMS key), `Idempotency-Key` on every
  change except those about the account, signing in and keys. Never `Origin`, `Referer` or `Sec-Fetch-Site`.
- **An answer that isn't JSON** doesn't come from the server but from something on the way: Cloudflare, a hotel's
  Wi-Fi. Whatever its status, treat it as "can't reach it". Never take it for a refusal, and never for a sign-out.
- **Opening the app:** show the last known dashboard at once, then `GET /api/mobile/start`, then the dashboard. Use
  the server's `today` for every "today", "in 3 days" and default date.
- **After any change that worked:** forget the saved answers that contain money, reload what is on screen, set the
  alerts badge from `X-Alerts-Unread`, refresh widgets and the watch.
- **Reading JSON:** ignore unknown fields, accept 0/1 and true/false for flags, accept a whole number where a decimal
  is expected. A shape you can't read is a clear error on that screen, never a crash and never a zero.
- **Refusals:** follow the table in the contract. Two need care. `outcome_unknown`: show the list and ask "Is it
  there?" with "Yes, it's there" and "Add it again" (a new key). A delete answered with 404 on a retry is a success.
- **401:** show sign-in over the current screen. It also happens after a new password, or when the person turned on
  two-step sign-in on another device. If the same person signs in, carry on and send what waited. If another person
  signs in, first ask what to do with the waiting changes, then clear every saved answer.
- **409 `no_workspace`:** call `start` without `X-Workspace`, let the person choose a database, never pick one
  silently.
- **409 `terms`:** show the privacy policy and terms from `GET /api/mobile/welcome`, accept them with
  `POST /api/mobile/agree`, then try again. **409 `two_step_setup`:** show the app's own set-up of two-step sign-in
  (Account, below), then try again.
- **Can't reach it:** without any network say "You're offline", otherwise "Can't reach your server", with "Try again".
  Don't guess at the reason.

**No web pages in the app.** The owner wants it fully native: also signing up, a forgotten password, the legal texts
and setting up two-step sign-in. Until a screen is built, the menu leaves it out, and a row that would lead to it
shows its text without being tappable. Hand `otpauth:` links to the system: they open the authenticator app.

**On iOS:** one `URLSession` with `waitsForConnectivity` off (a person is waiting), no cookies, no URL cache. The
practice server speaks plain HTTP: allow that only in debug builds. The watch uses the same client.

## 7. Offline and waiting changes

**Reading.** Keep the last answer of every GET per person, database and path. Show it immediately, then refresh. When
it is older than a few minutes or the server can't be reached, say so quietly under the title: "As of 10:42". Never
show an old figure as if it were fresh.

**Changing.** Only simple additions may wait for a connection:

| May wait | Must be online |
|---|---|
| a spending entry | paychecks: add, split, undo |
| a card transaction | paying a statement, settling, buying a goal |
| a debt entry | any undo or delete |
| a donation | cash count and balances (they replace a figure; an old one sent late would overwrite a newer one) |
| ticking a bill (`to: true` or `false`) | settings, limits, people, databases |
| a bank SMS text | |

When the server can't be reached, buttons of the second column are disabled and say why: "Needs your server".

**A waiting change** keeps: its key, person, database, method, path, body, the words to show ("Groceries, EGP 120,
cash"), when it was made, tries and the last refusal. Save it before the first try. Then:

- Send in the order made, one at a time for each database.
- No answer, 500 or 503: keep it and try again after 5 seconds, 30 seconds, 2 minutes, 10 minutes, then hourly, and
  whenever the app opens or the network returns.
- Any other refusal: stop, mark it **Needs you**, show the server's sentence with "Edit" and "Remove". Later changes
  that don't depend on it go on.
- Older than 6 days: don't send by itself. The server forgets keys after 7 days, so ask first.
- Show waiting rows where they belong, with a clock mark, and one line on the dashboard: "2 changes waiting to be
  sent". Don't add them to any figure from the server.
- Signing out with changes waiting asks: send now, keep for this person, or remove.

**On iOS:** try to send when the app becomes active, when `NWPathMonitor` sees a network, after each intent, and in a
background refresh task. The system decides when background work runs, so never promise a time.

## 8. Look and feel

**The design is chosen: the Wallet.** The owner picked it from three. The phone pages of the Android app are built from
it ([native/android](../../native/android/README.md)), and every other page and device follows it. It is calm and
plain: one main thing per screen, big figures, generous space, few colors at once, no patterns and no pictures. It
should feel like a good native app of this platform, not like the web page in a frame: use the platform's own parts,
gestures and motion. The pictures in [screens/](screens/) show what the web pages hold, not how the app looks.

**Home is a wallet.** On top the date, the alerts and the menu, then **Free to spend** as the biggest figure with a bar
for the month. Below it what needs attention. Then the accounts as cards behind each other, each showing its name and
amount: savings at the back, then credit cards, cash and the other banks, and the main bank open in front. A tap opens
another card. Only the open card has buttons:

| Card | Buttons |
|---|---|
| Bank | Spend · New balance · Pay a card |
| Credit card | Spend · Pay the card · Update |
| Cash | Spend · Count cash |
| Savings | none: "Kept apart from what you can spend" |

Cards the person doesn't use stay out. The latest spending from the open card stands under it.

**Each person picks their own colors,** on a page that is offered once after the first sign-in and then lives in the
menu. Three ready sets, or two or three colors of their own: the cards, the buttons and, if they like, the background.
The server keeps the choice (`look`, section 3 of the contract), so their other devices follow. Light, dark or "Like
the phone" is chosen on each device. The web pages keep their own theme: the apps don't use `theme`.

| Set | Dark: page, open card, button | Light: page, open card, button |
|---|---|---|
| `blue`, Blue and gold: also for who hasn't chosen yet | #060F1F, #306DC4, #FFC04F | #F0F4F9, #0F4EA3, #FFC04F |
| `green`, Green and gold | #08120D, #0B7552, #FFD166 | #F1F4F2, #005C3E, #FFD166 |
| `mono`, Black, white and orange | #0B0B0C, #F4F3EF, #FF6B3D | #F4F4F1, #17171A, #FF6B3D |

**Every other color is worked out** in two small files that need nothing from Android:
[Look.kt](../../native/android/core/src/main/kotlin/com/alphaassets/core/Look.kt) and
[Tone.kt](../../native/android/core/src/main/kotlin/com/alphaassets/core/Tone.kt). They are the reference. Carry them
over as they are instead of finding a second way, and test with the values and rules of
[LookTest.kt](../../native/android/core/src/test/kotlin/com/alphaassets/core/LookTest.kt), allowing a difference of 1 in
a channel. What they make sure of:

- The open card is the strongest one, and those behind it step back towards the page.
- A picked color keeps its hue and strength. Its lightness gives way until every text has a contrast of at least 4.5
  and every button can be seen.
- No color carries a meaning alone: a minus sign, a word or a mark says it. So there is no red for bad and green for good,
  with one exception that the owner asked for: **what is left over is green and what is missing is red** (Free to spend
  with its bar, "Short by", next month's figure, Left over and Short in the reports), and at zero neither. The words stay.
  Dark: `#42D77B` and `#FC4F4E`; light: `#05773B` and `#BE1219`; lighter or darker where a picked background needs it.
- Charts use `needs` and `wants`, which also differ in lightness, and a quiet gray for the rest. Name and amount stand
  next to every color.

**Money** is written `EGP 1,234.50`, negative `−EGP 626.25` with a real minus sign. Always 2 places, Western digits,
tabular. Inside cards and lists `1,234.50` is enough. "You can enjoy" is the only figure in whole pounds.
Dates: `Thu, 24 Dec`, months: `December 2026`.

**Type and shape:** Manrope, the web app's own font, bundled with the app, with digits of one width. Corners 26 for
sheets, 18 to 22 for cards and the main button, 14 to 16 for smaller parts. Touch targets at least 44 points (48 dp on
Android).

**Names and shop titles** can be Arabic inside an English screen: let each text find its own direction, and keep an
amount together with its sign.

**On iOS:** use the system's own bars, sheets, lists and Liquid Glass; put the person's colors on content, tint and
backgrounds, and let bars be glass. Bring Manrope in with `Font.custom(_:size:relativeTo:)`, so that it grows with the
person's text size, and `.monospacedDigit()`. Set `.preferredColorScheme` from "light, dark or like the phone". Put the
palette in the environment once; no screen mixes its own color. Light haptics when a change is saved, a warning one
when refused. Figures change with `.contentTransition(.numericText())`, off with Reduce Motion.

## 9. The amount keypad

Every amount in the app is typed on this keypad, in a sheet: the title says what is being entered, then the sum as
typed, the live result, and the keys.

```
(   )   C   ÷
1   2   3   ×
4   5   6   −
7   8   9   +
.   0   ⌫   =
```

- It works out sums while typing, with × and ÷ before + and −. `120+3×15` shows `EGP 165.00`.
- An unfinished end is ignored for the live result: `50+` shows 50. Open brackets are closed.
- Saving uses the result, rounded to 2 places. The allowed range is the field's own; the ± key appears only where a
  negative amount makes sense (an overdrawn bank).
- Messages: "You can't divide by 0", "That number is too big" (from 1,000,000,000,000), "Check the sum".
- `C` clears, holding ⌫ clears too. A hardware keyboard works the same, Enter saves, and pasting `1,234.50` or Arabic
  digits works.
- Editing shows the current amount, selected, so that typing replaces it. A hint line under the result carries the
  field's help ("↓ EGP 300.00 spent").
- Read the result out for screen readers when typing pauses, not at every key.

Tests to start with: `2+3×4` = 14 · `(2+3)×4` = 20 · `10÷4` = 2.50 · `10÷3` = 3.33 · `0.1+0.2` = 0.30 · `5÷0` →
message · `(5+3` = 8 · `7−` = 7 · `..5` → "Check the sum".

**On iOS:** a SwiftUI grid in a sheet with a medium height, not the system's number pad. Use it on the watch too, with
fewer keys.

## 10. Getting around, on each device

**iPhone.** A tab bar with **Wallet, Bills, Messages, Reports** and a **+** within thumb's reach for adding spending.
The menu at the top right holds every other page in the server's groups, and the alerts with their number stand next to
it. The server's pinned pages (`nav.pins`) belong to the web.

**iPad.** The same `TabView` with `.sidebarAdaptable`: the groups become the sidebar's sections. Debts, credit cards,
accounts, loans, installments, goals, bank SMS and log use `NavigationSplitView`: the list on the left, the detail on
the right. Home shows the wallet beside the bills when there is room. Any window size works, down to the narrowest;
several windows can show different screens. Keyboard: ⌘N add spending, ⌘1 to ⌘4 the places in the bar, ⌘F
search, ⌘R refresh, Return saves, Escape closes. Bank messages can be dropped onto Bank SMS as text.

**Everywhere.** A web path from the server (`/credit-card?card=4`) maps to a native screen in one table; an unknown one
leads nowhere, so its row isn't tappable. The same table serves widgets, notifications and Siri through
`alphaassets://open?path=…`. Remember the open screen for each window.

## 11. The screens

Every screen has the same four states: the last known answer while loading (or grey shapes the first time), empty (one
sentence and one button), can't reach the server (old answer with its time), and the server's sentence when it
refuses. Pull down to refresh. Search and filters work on what is loaded.

Order of the screens, from the server's `nav.groups`: **Money** dashboard, accounts, credit card, debts, installments,
loans, bank SMS · **Plan** budget, next month, life, goals, donations, marriage · **Insights** reports, spending,
alerts, log · **Settings** account. Show only the pages the server lists: Life becomes "Savings" and Marriage
disappears when they are off.

### Sign in and first run
Server address (typed or pasted; `https://` is added when missing), then check it: `GET /api/mobile/welcome` must
answer with `app: "AlphaAssets"`. Then user name and password. Show the server's sentence for a wrong password, a
waiting account or too many tries.

**Create an account:** user name, password twice, the rules from `welcome` under the fields, and "I have read and
accept the privacy policy and the terms", both readable in the app. Then the recovery codes, shown once, with "I saved
them", and "Your account is waiting for approval". **Forgot password:** user name, one recovery code, the new password
twice; or "I have a reset link": paste it, see whose account it is for, set the new password. Say before saving that
every device is signed out and that phones sending bank SMS have to be connected again.

**The second step** comes when the answer says `two_step`: "Enter your code. Open your authenticator app and type the
6 numbers it shows for AlphaAssets." Below it: "Can't get to your authenticator app? Type one of your recovery codes
instead. Each works once." Let the system offer the code. Send name and password again together with the code; keep
the password in memory until then, and nowhere else. A wrong code stays on this step.

After signing in: choose the database if there is more than one, offer the app lock, then the dashboard. If
`GET /api/setup` says `show`, its first steps are a card on top of the dashboard: a native sheet for `cash` and
`payday`, the right screen for the others.

### Home, the wallet · `GET /api/dashboard`
How it looks is in section 8. What it holds:

- **Top:** weekday and date, the database's name when there is more than one, alerts with their number, the menu.
- **Free to spend:** the figure (green, or red as "Short by"), a sentence on whether the month is covered, and what is set aside
  (`disc_breakdown.to_pay.total`). A tap opens "How it adds up": what you have, what is still to pay by category, what
  comes with the next paycheck and isn't counted yet, and the last line "Enjoy the rest" or "You're short by". Take the
  wording from `renderDiscExplain()`. When certificates still pay interest before the next paycheck, one line more says what
  the figure will be with it, and by which day (`coming`, contract section 22). The big figure stays today's.
- **What needs attention:** `moods.attention` (title, text, tap opens `href`) and each card's `warning`, the first one
  shown, "+2" for the others. Then the changes that wait to be sent.
- **The cards** and their buttons.

**The web's dashboard has more:** five views to choose from (**Bills first, Calm, Enjoy, Debt-free, Full map**), each
ordering the same blocks in its own way. The owner approved the wallet instead, so the apps don't have the views. What
their blocks say goes to the page it belongs to; here is where it comes from (`templates/dashboard.html`,
`static/features/moods.js`, `GET /api/account/moods`):

- **Bills to finish:** "3 of 10 budget items finished", the next one with **I paid it** (budget items) or **Open it**,
  then four more, the rest folded. After ticking, offer Undo and remind them to update the bank's balance.
- **What you can enjoy:** `enjoy.today` in whole pounds with "today", or the state's heading ("Not today", "Enjoyed
  for today", "Your number starts here"), the text, the date it can change, `step` as a button, "How this is worked
  out" (`how`), and the planned treat as a ticket.
- **What you owe:** total, "EGP … of it carries riba", when the last payment is, the next to finish, the next step,
  one row per debt.
- **Where your money is:** banks, cash, savings (kept apart), owed to you, less bills and what you owe = Free to
  spend.
- **On hand** tiles (each bank, cash; tap = update), **Credit cards** (available, a bar held/owed/free, "Statement 21
  Jan"), **This cycle** (three rings: budget, donations, next month; green from 99.5 %, amber from 60 %, else red;
  grey with nothing to measure), **Installments** ("month 4 of 12, ends Aug 2027"), **Goals**, **People**, **More
  pages**.

### Sheets that change balances
- **Bank balance:** "New balance", description (optional) → `POST /api/dashboard/payroll`. The other tab is **Add
  paycheck**.
- **Card:** the available credit now, a description (needed when it changed), date. Hint while typing: "↓ EGP 300.00
  spent (Debit will be recorded)" or "↑ … payment / refund".
- **Cash:** how many of each note (200 100 50 20 10 5 1, coins 0.5 and 0.25), a live total. "Add or take out an
  amount" → Cash in or Cash out, amount, then "Work out the notes" (biggest first; if the notes can't make it, say so)
  or "I'll pick the notes".
- **Add paycheck,** three steps:
  1. Load readiness. Say which month it is for: "First paycheck for January 2027: it starts the new budget month…" or
     "Paycheck 2 for … It only adds its donation and Life shares". Paycheck amount; balance after the paycheck, with
     the suggestion "61,250.40 now + 38,000.00 = 99,250.40 · Use it". The person can type something else.
  2. **Before the paycheck** (only when `rows` isn't empty): one row for each figure, ✓ or !, "3 to check" / "All
     set". Bank and card rows: type the real amount or tick "Still correct". Cash: "Count cash", then come back here
     with everything typed kept. Debts: tick. Budget: tick what is already paid, then "The rest is still unpaid".
     Donation: "I gave it, record the donation" or "Not given yet". Save stays disabled until none is open; it says
     how many.
  3. Save. `same_day` → "You already added a paycheck today. Add another one?" Then **Split this paycheck**
     (`templates/_paycheck_split.html`): paycheck, donation, Life share by bucket, for expenses, what each fund
     becomes; "Apply split" or "Not now", which keeps it pending.

### Budget · `budget.html` · `GET /api/budget`
Still to pay and Paid this cycle, a bar of needs/wants/savings, Free to spend, category filters. A card per category:
item, amount, day, a switch, and a menu (pay a part, edit, delete). Parts paid show "2,100.00 of 5,200.00". Below, not
editable here: card statements, installments, the donation. **Coming in:** each interest payment with its day and account,
certificates that end (shown, not counted), and Free to spend then (`coming`). Add item: suggestions from the category's `presets`,
amount, day, "Subscription". **New month:** "Mark all unpaid" now, or by itself on a day (0 = off). On opening, call
`check-auto-reset`; when it says it reset, tell them.

### Credit cards · `credit_card.html` · `GET /api/accounts`, `/api/cc/transactions`, `/api/accounts/{id}/costs`
A card picker; available with Edit; "Expected statement, 21 Jan, in 28 days" with **Pay** (amount filled in with what
is owed, from which bank or "I'll update the bank myself", date; then say what it paid: installments, spending,
credit); used of limit, split into outstanding and on hold; "What this card can cost" (only figures that are known;
"Tell us the bank" when it isn't); transactions with add and undo.

### Accounts · `accounts.html` · `GET /api/accounts`, `/api/banks`, `/api/bank-fees`
Banks and cards with balance, digits, warnings ("under the bank's minimum") and fees expected. Add and edit: name,
bank (searchable, Arabic and English), product, tier, digits for SMS, limit and statement day for cards, who uses each
number, the bank's figures with their source and "as of", each of which the person may overwrite. Remove only at
balance 0.

### Debts · `debts.html` · `GET /api/persons`, `/api/persons/{uid}/transactions`
Two totals: Owed to you, You owe. People sorted by size, archived ones folded. A person: balance in words ("owes you
EGP 1,800.00"), history, **I gave**, **I got**, "Paid a part", "Settle all", archive, delete.

### Installments · `installments.html` · `GET /api/installments`
Active, then finished. Name, "month 4 of 12", monthly amount, what is left, end month, a note. Direct plans: **Pay
month**, undo, settle. Card plans say which statement bills them and can't be paid by hand. Add: product, total,
months, fees, start, already paid, on which card.

### Donations · `donations.html` · `GET /api/donations`
Given this month of target, a ring, add, history with undo, "Set target", and "Start new month" (percent of income or
a fixed amount, preview first: "1,000 + 1,500 left over = 2,500").

### Next month · `next_month.html` · `GET /api/next-month`
One sentence, then **Paycheck you need** and the expected one. "Try another salary"
(`GET /api/paycheck/split?amount=`, nothing is saved).
The list with switches, what is carried over, the interest that comes until then, automatic loans and installments, "Copy
from Budget", and how the paycheck splits.

### Life / Savings · `life.html` · `GET /api/life`, or `/api/savings` without the Life plan
The waterfall in three steps with where it stands now, the backup fund ("off record"), savings, paychecks with their
split and state (apply a pending one, undo the last one), assets, and the plan's settings.

### Goals · `bucket_list.html` · `GET /api/goals`
Savings = set aside + not set aside. Goals by priority: saved of target, "300.00 a month for 7 months", state. Set
aside (never more than is free), **Bought it** (amount, day, paid from, category; may ask for a cash count), edit,
delete, undo. The emergency suggestion says how it was worked out.

### Marriage planner · `marriage.html` · `GET /api/marriage`
Off until turned on. Fund, gap and target; months as a timeline (opening, saving, contributions, purchases, closing;
shortfalls marked); things to buy by category or room; contributions with a "received" switch.

### Spending · `spending.html` · `GET /api/spending`
Month pager; total and the difference from last month; by category (tap to filter); All, Needs, Wants, Not sorted;
entries by day. An entry: category, "always for this shop", note, "the same as…", "doesn't count", delete when added
by hand. Refunds are minus. "What counts here?" explains. Add: the keypad, cash or bank, category, shop; "It may
already be there" when the server says so.

### Loans · `loans.html` · `GET /api/loans`, `/api/loans/{id}`, `/api/loans/plan`
Left to pay, due this month, **Your next step**. A loan: owed, monthly, ends, a riba mark when the server says so,
"real cost a year"; record payment, pay extra, settle early (compare the bank's figure with keeping on paying),
details with history and schedule. "Shut it down": a slider for an extra amount, dearest or smallest first, riba
first, and what that saves. Adding a loan shows only the fields its kind and method need, with a live preview. "About
interest" shows the web app's text word for word.

### Alerts · `alerts.html` · `GET /api/alerts`
**Now:** open, later (1 day, 3 days, a week), mark as read; "Staying in balance" with the wants limit. **Can I buy
it?** amount and category → yes, close or no, the reasons, what fits, the bills ahead, "Wait 24 hours". **Limits:** a
card for each with where it stands, add, edit, switch off, suggestions. **History.** Switches for the automatic
checks.

### Reports · `reports.html` · `GET /api/reports`
Paycheck cycle or month, a period picker. Spent so far against the same day before (a line chart of the days), "What
to do next" (at most 3: I'll do it, Not for me, with "How this is worked out"), what went well, the progress score
with its parts, categories, shops, planned against paid, money in and out, savings rate, loans and riba, bills on
time, subscriptions, "What isn't in these numbers?". Share as CSV or PDF.

### Log · `disc_log.html` · `GET /api/log/disc` and its six sisters (section 19 of the contract)
What changed Free to spend, newest first, with the change and the figure after it; filters by kind; monthly totals;
search.

### Account · `account.html`, `people.html` · section 20 of the contract
Database: switch, new, rename, share, leave, delete. Colors (section 8). Life and marriage switches. Password, recovery
codes, signed-in devices. My data: files, delete my account. Waiting changes. App lock. About.

**Two-step sign-in:** on or off, from `two_step` in the start answer. Setting it up: password, then the key ("Open it
in your authenticator app" uses `link`, "Copy key"), then the 6 numbers, then the recovery codes with "I saved them".
Turning it off needs the password and a code. When `must` is true say "This server needs it for your account".

For owner and admins: people waiting, limits, pause, roles, reset links, "Turn off two-step" for someone who lost
their phone and codes. Only the owner: "Everyone must use it".

**On iOS:** Swift Charts for the lines and bars, with real axis labels and a text summary for VoiceOver. Swipe actions
on rows for the most common action, and the same action in the row's menu. Share files with `ShareLink`. The PDF of a
report is made from its SwiftUI view.

## 12. Bank SMS

The server reads the messages, not the app. The app delivers them, shows what happened, and lets the person correct
it.

**What the server does with one** (`docs/bank-sms-events.md`, `KIBI.md`): it records only what the message states; it
never invents a missing charge. A clear message is recorded at once. One that isn't clear waits and says why: an
unknown card number, money in, a foreign charge without a rate, a new kind of message, an unusual amount. One-time
codes are thrown away unread.

**The screen** · `templates/bank_sms.html` · `GET /api/bank-sms`
- **Waiting / Recorded / Ignored**, with counts. Also "Paste messages", the reader's state, and subscriptions it
  noticed.
- **A waiting message:** what, how much, when, which account; the reason in amber; the message itself folded. Then
  only what is needed: which account (with "Remember 9999 for this card"), whose card, "This is money" or "someone
  paid me back" and who, the real amount for a foreign charge, "Main Bank already shows this". What recording it
  changes: "61,250.40 → 61,125.40". **Apply** and **Ignore**. For a new kind of message: "Is this right?" with **Yes,
  record it** and **Fix it** (the kinds, the numbers found in the text as choices, digits, name).
- **A recorded one:** the sentences that say what it did. Build them exactly like `effectLines()` in `bank_sms.html`,
  which covers every case. Actions by case: use the bank's figure, enter the real amount, update the subscription,
  undo.
- **Many old ones:** "Ignore these 12" for messages older than the last balance check.
- Pasting takes one or more messages; say what came of it: "2 recorded, 1 waiting, 1 already here".

### Getting messages on the iPhone

iOS never lets an app read SMS. The way in is a personal automation that the owner makes once in the Shortcuts app:
"When I receive a message" from the bank, **Run Immediately** → the app's action **Record bank message** with the
message as its input. Today an automation with "Get Contents of URL" does this (its steps are in the iPhone section of
`templates/bank_sms.html`). It has its own key and keeps working beside yours until the owner turns it off.

```swift
struct RecordBankMessage: AppIntent {
    static let title: LocalizedStringResource = "Record bank message"
    static let openAppWhenRun = false
    @Parameter(title: "Message") var text: String
    @Parameter(title: "Sender") var sender: String?
}
```

1. Write the text and the arrival time (now) to its own waiting file. Only then send it.
2. Send with the SMS key (`POST /api/bank-sms/token {"device": "iphone"}` when the person turns the feature on), never
   with the session token.
3. Within about 20 seconds return the server's `summary` as the result and show it as a notification, together with
   each of `alerts`.
4. No answer or 5xx: "Saved. It goes to your server as soon as it can be reached." 401: "Open AlphaAssets to connect
   again." Any other 4xx: drop it and show the sentence.
5. Delete the text as soon as the server has it. Never read, sort or log it in the app: it can be a one-time code.
6. Before the phone's first unlock after a restart the Keychain can't be read. Keep the message in a file that can be
   written then, and send it later.

**The setup screen** explains the automation in numbered steps with pictures, and shows whether it works: "Last
message: today 10:42", from `iphone_token.last_used_at`. Say plainly that iOS can switch automations off and that
pasting always works.

**This is the riskiest part of the project.** Apple documents the automation and the intents, but not that a message's
text reaches an intent while the phone is locked. Prove it first (M0). If it doesn't hold up for two days, keep the
"Get Contents of URL" automation as the way in; everything else stays the same.

## 13. Outside the app: widgets, controls, Siri

| Where | Shows | Does |
|---|---|---|
| Home Screen, small | Free to spend, "as of" when old | opens the dashboard |
| Home Screen, medium | Free to spend and the next three bills | **I paid it** on budget items, without opening the app |
| Home Screen, large; extra large on iPad | the same, "You can enjoy" and the top alert | as above |
| Lock Screen: rectangular, circular, inline | Free to spend; the next bill | opens that screen |
| Control Center, Lock Screen button, Action button | Add spending · Count cash · Can I buy it? | opens that sheet directly |
| Siri, Spotlight, Shortcuts | "How much can I spend in AlphaAssets?", "What do I pay next?", "Add spending in AlphaAssets", Record bank message | answers in a sentence with the time of the figure |

- Widgets read `GET /api/mobile/summary` with its `ETag`, or the shared copy when the app wrote a newer one. Ask for a
  new one about every hour and after every change; the system may do it less often. After three hours without news
  show the time.
- "I paid it" sends `{"to": true}` with a key, shows the tick at once, and takes it back with a sentence if the server
  refuses.
- Small places: whole pounds, rounded **down** so that it never shows more than there is: `72,988`, from 100,000
  `125K`.
- Mark every amount `.privacySensitive()`. One setting, **Hide amounts outside the app**, covers widgets, controls,
  notifications and the watch face.
- Colors are the person's own, which the app already has (`look`), not the summary's `theme`. Support tinted and clear
  Home Screens and StandBy.
- Lists of categories, accounts and people for Siri come from the saved answers.
- Ideas to offer the owner, not to build unasked: on-device Foundation Models to suggest a category for a hand-typed
  purchase; Live Activities.

## 14. Apple Watch

A small app that answers in two seconds. watchOS 26, SwiftUI, five pages:

1. **Free to spend,** big, with "You can enjoy today" under it.
2. **Next bills,** each with **I paid it** (budget items).
3. **Add spending:** amount with the Digital Crown or a small keypad, then the category (the four used last on top),
   cash or bank. Done in three steps.
4. **Can I buy it?** Amount, category, then yes, close or no with the first reason.
5. **Alerts:** the open ones, mark as read.

**The watch asks the server itself,** with Core: the same client, saved answers and outbox as the iPhone. The system
carries its requests through the iPhone when that is near, else over Wi-Fi or cellular. WatchConnectivity only hands
over the sign-in and the newest figures.

- **Signing in happens on the iPhone.** Without a token, or after a 401, the watch app asks with `sendMessage`, which
  wakes the iPhone app in the background. The answer holds the server's address, the token, person, database, colors
  and "Hide amounts". Put the token into the watch's Keychain at once, never into a file or the application context.
  If the iPhone can't answer, or has no newer token: "Open AlphaAssets on your iPhone".
- **Both use one session,** so signing out on the iPhone signs out the watch too.
- **iPhone → watch:** after a change, or when the person chooses another database or other colors, the newest summary as
  the application context, and a complication update when the figure changed (those have a daily limit).
- **A change made on the watch** goes into the watch's own outbox and from there to the server, by the rules of
  section 7. "Saved" means that the server has it; until then it says "Waiting for a connection".
- **Complications:** corner, circular, rectangular (Free to spend and the next bill), inline; offered to the Smart
  Stack in the days before a bill is due. They ask for the summary with its `ETag` about every hour, or as often as
  the system allows. Without news the last figure stays, with its time.
- "Can I buy it?" needs the server and says so. For new terms, or setting up two-step sign-in, the watch says "Open
  AlphaAssets on your iPhone".
- Always-On display: dim, and without amounts when "Hide amounts" is on.

Some developers report that a watch's own requests don't always get through, so M0 tries them on the owner's watch. If
they fail there, the way back is to send everything through the iPhone. The same goes for a server that can only be
reached over a VPN. Either changes this plan, so tell the owner first.

## 15. Notifications

Local ones only; the server sends no push messages. Ask for permission when the person turns on bank SMS or bill
reminders, not at first start.

| Kind | When | Buttons |
|---|---|---|
| Bank message | the intent finished | Open · Undo opens the message |
| Alert | a background refresh, or an answer to a bank message, brings a new one | Open · Mark as read |
| Bill due | 9:00 on its day, planned from the last dashboard answer | I paid it · Open |

Plan the bill reminders again after every refresh: drop those that are paid, never keep more than the next 30. The
number on the icon is the server's unread count. Respect the phone's "Show Previews" and "Hide amounts". Never repeat
an alert the person has seen (keep the last ids shown).

## 16. Security

- **Session token and SMS key** in the Keychain, `AfterFirstUnlockThisDeviceOnly`, shared with the extensions through
  an access group. Keychain items survive deleting the app: on the first start after installing, clear old ones.
- **A lost iPhone or watch:** on any other device, end the app's session in Account under "Signed-in devices". Both
  share it, so the one that is left has to sign in again.
- **Files** with protection "until first user authentication", left out of iCloud backups.
- **App lock:** Face ID, Touch ID or the passcode, on opening and after 1, 5 or 15 minutes away. Offer it at first
  run, on by default. Cover the app in the app switcher.
- **Signing out** ends the session on the server, then clears Keychain, answers, widgets and the watch, after asking
  about waiting changes. Only the `known` mark stays, for the next sign-in.
- **Nothing private** in `print`, `Logger`, crash text, file names or the clipboard. Exported files go to a temporary
  folder and are deleted after sharing.
- A privacy manifest that says: no tracking, no data collected; name the reasons for the system calls that need one.

## 17. Everyone can use it

- **Text sizes** up to the largest accessibility size: rows become stacks, nothing is cut off, figures shrink last.
- **VoiceOver:** each row reads as one sentence ("Rent, 9,000 pounds, due 1 January, not paid"), with its actions.
  Rings and bars read their values. The order follows the screen.
- Respect Reduce Motion, Increase Contrast, Bold Text and Differentiate Without Color. Everything works with Voice
  Control and a keyboard.
- **Arabic:** every text of the app is in a String Catalog from the first day, and every layout works right to left.
  The translation itself is a late milestone, and the owner checks each sentence. Send the app's language with every call
  (`X-Language`): the server then says its own sentences (alerts, reasons, refusals) in it. What still comes in English
  (religious and legal texts, anything its dictionary doesn't know) is shown as it is, left to right; never translate it
  with a machine. Digits stay Western, dates follow the language.

## 18. Testing

**A practice server** with invented data for everything above:

```
python docs/native/server/sandbox.py            # http://127.0.0.1:5099
python docs/native/server/sandbox.py --lan      # for real devices on the same network
python docs/native/server/sandbox.py --code     # lina's sign-in code for now; each works once
```

Three people, all with the password `sandbox-pass-9`: `nour`, the owner, has something on every screen; `sami` has an
empty database; `lina` has two-step sign-in.

It copies the code to a temporary folder and never opens a real database. **Never point a build under test at the
owner's real server** until they say so, and then only read at first.

**What must be tested automatically**

- Money: parsing (`100`, `100.0`, `99.99999999999`, null), rounding, formatting, negative amounts, Arabic digits.
- The keypad's examples in section 9. The colors: every value and rule of `LookTest`.
- Every shape in the contract, against real answers recorded from the practice server. Record them again when the
  server changes. Include null and empty forms: sign in as `sami`.
- The waiting changes: the connection cut before sending, after sending but before the answer, twice at once; the app
  killed in between; every refusal in the contract's table; order kept; a switch of database or person in between. The
  proof each time: read the list back from the practice server and count one entry.
- Sign-in, also as `lina`: no code, a wrong one, a used one, a recovery code. Switching databases, signing out
  elsewhere (401), terms (409), and having to set up two-step first (409): let `nour` turn on "Everyone must use it"
  and sign in as `sami`.
- An answer in HTML, with any status: it counts as "can't reach it", and waiting changes keep waiting.
- Home: what needs attention stands above the cards, unknown figures show a dash, unused cards stay out.
- "Add paycheck" from start to end on the practice server, also with a second one on the same day.

**Compare with the web app.** For each finished screen open the same page of the practice server in a browser and
check every figure and sentence against the app. Different wording needs a reason.

**On iOS:** Swift Testing for Core, XCUITest for the long flows (sign in, add spending offline and send it, add
paycheck, apply a waiting message), and a picture of each finished screen on iPhone, iPad and watch, in a light and a
dark theme, at the largest text size, and right to left. On a real phone: opening shows the last dashboard in under a
second, and lists scroll without stutter with the practice data times ten.

## 19. Milestones

Finish one before the next. After each: tests pass, pictures shown to the owner, `native/ios/README.md` and `KIBI.md`
updated, committed.

| | Build | Done when |
|---|---|---|
| **M0** | A bare app that proves the risky parts **on the owner's own devices**: signing in at the public address, with a code; a message's text reaches the intent, English and Arabic, locked, and after a restart; a widget reads the shared folder; the watch gets a figure and sends a change with the iPhone switched off | A short note says what works, what doesn't, and what changes in this plan. The SMS automation has run for two days |
| **M1** | Core: money, keypad, look, all models, the client with every refusal, answers, outbox | All tests of section 18 that need no screen pass against the practice server |
| **M2** | Sign-in, sign-up, forgotten password, legal texts, two-step set-up, databases, navigation on iPhone and iPad, colors, app lock, waiting changes | A new person gets from the first screen to their dashboard without a browser |
| **M3** | Home, the wallet; update bank, card and cash | Same figures and sentences as the web |
| **M4** | Budget, credit cards, accounts, debts, installments, donations; the + button | Each works offline as section 7 says |
| **M5** | Bank SMS: setup, intent, the three lists, corrections, paste, notifications | A week of real messages without a lost or doubled one |
| **M6** | Add paycheck with check and split; next month; life or savings; goals | A whole pay day done on the practice server, undone, and done again |
| **M7** | Spending, alerts with "Can I buy it?", reports, log | Charts read well with VoiceOver |
| **M8** | Loans, marriage planner, account and people | Every page of the web app has its screen |
| **M9** | Widgets, controls, Siri and Spotlight; iPad windows and keyboard | "I paid it" works from the Home Screen |
| **M10** | Apple Watch and complications | A purchase added on the wrist arrives once, with the iPhone near, switched off, and after an hour without any connection |
| **M11** | Arabic, the accessibility check, speed, TestFlight | Section 1's list is true |

## 20. How to work

1. **Read first:** `KIBI.md` (it says how the owner likes to work), this file, sections 1 to 3 of the contract,
   `server-part.md`. For each screen its template and module page. Don't read the whole code.
2. **Ask at most five questions at the start,** then none that the code, the contract or this file answers.
3. **Plan each milestone in a few lines and wait for the owner's OK.** Inside a milestone, work on without asking,
   except for what rule 12 names.
4. **Show, don't tell:** pictures and test results. Say what you didn't test and what you are unsure about.
5. **Commit small finished pieces** as KIBI says. Before each commit look for real names, digits, addresses and keys
   in the changes.
6. **When the contract is wrong,** believe the running server, fix the contract, and say so.
7. **When Apple's documentation and this file disagree,** believe the documentation. This file is from December 2026.

**Don't:** rebuild money rules in Swift · show made-up data in the app · use force unwraps on anything from the server
· swallow an error · leave "coming soon" screens · invent an endpoint or a field · open a web page inside the app ·
write to the owner's live database in a test · add a feature that isn't here without asking.

## Appendix A: how the money works

You need this to understand screens and to notice a wrong figure while testing. **Don't build it into the app** (rule
1).

- **Free to spend** = bank balances + cash + what people owe you − what you owe people − card statements still owed −
  (unpaid budget + this cycle's installments not on a card + this cycle's loan payments + what is left of the
  donation). Savings, assets and the backup fund are never in it. Credit on a card counts in your favour.
- **Cards** are kept as available credit. Used = limit − available. Part of that is *held* for installments not billed
  yet; the rest is what you owe. The statement day is the bank's (the 21st in months with 31 days, else the 20th) or
  your own. Installments of the next bill don't count until a paycheck arrives or pay day comes. A statement payment
  covers billed installment months first, oldest first, then spending; more than that is credit.
- **Direct installments** are ticked by hand each month.
- **The cycle:** a pay day on the 15th or later pays for the next calendar month. The first paycheck of a cycle needs
  current figures, unticks the budget and opens a donation month (what wasn't given rolls over). Later paychecks only
  add their shares.
- **The split:** donation = paycheck × donation %. Life = the rest × Life %, filling the backup fund to 3 paychecks,
  then to 6 (both are settings), then savings. Expenses get what is left. Only the latest split can be undone.
- **Next month's paycheck needed** = what next month costs ÷ ((1 − donation %) × (1 − Life %)), so that after both
  shares it still fits.
- **Gave** = they owe me. **Got** = I owe them.
- **You can enjoy today** = Free to spend, less what is meant for dated goals, bank minimums, fees, own limits and
  money still with other people, shared over the days to pay day, rounded down. It only ever takes away.
- **Loans** are rebuilt from their payments each time. Riba is said only of a loan whose terms the server says it of.
- **Spending** counts each purchase once, although it may be known from an SMS, a card entry and a budget tick.

## Appendix B: words

| Word | Means |
|---|---|
| WFA, AlphaAssets | The web app and its server; the product's name |
| DISC | The code's name for Free to spend. Never shown to people |
| Workspace | One database: one person's or family's money. Called "database" on screen |
| Cycle | A budget month, from one pay day to the next |
| Statement | A card's monthly bill. `cutoff_day` is the day it closes |
| Held | Part of a card's limit the bank blocks for installments not billed yet |
| Direct plan | An installment plan with a shop, not on a card |
| Life plan, backup fund | The optional saving plan; its first bucket, kept "off record" |
| Mood | One of the five views of the web's dashboard. The apps have the wallet instead |
| Look | The colors a person chose for the app |
| InstaPay | Egypt's instant bank transfers |
| Riba (ربا) | Interest, which the owner avoids. Say it only where the server does |
| Murabaha, qard hasan | A sale-based bank financing; a loan without interest |
| Outbox | The changes waiting to be sent |

## Sources

Checked on 2026-12-24.

- SDK needed from April 2027: https://developer.apple.com/news?id=k1mtkt1k
- iOS 27 release notes: https://developer.apple.com/documentation/ios-ipados-release-notes/ios-ipados-27-release-notes
  · watchOS 27: https://developer.apple.com/documentation/watchos-release-notes/watchos-27-release-notes
- Free and paid accounts: https://developer.apple.com/support/compare-memberships
- GitHub's Xcode 27 machines: https://github.blog/changelog/2026-10-16-xcode-27-runner-image-generally-available/ ·
  free for public repositories: https://docs.github.com/en/billing/concepts/product-billing/github-actions
- Shortcuts and App Intents, WWDC 2026: https://developer.apple.com/videos/play/wwdc2026/310/ · a report of
  automations asking again: https://developer.apple.com/forums/thread/850369
- A watch's own network requests: https://developer.apple.com/videos/play/tech-talks/203/ · reports of trouble:
  https://developer.apple.com/forums/thread/843751 and https://developer.apple.com/forums/thread/107964
