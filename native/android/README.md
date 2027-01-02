# AlphaAssets for Android

The native app, in Kotlin and Jetpack Compose. No web page is shown anywhere in it. It will replace the app in
[`android/`](../../android/), which puts the web pages in a frame. Until then both can be installed side by side: this
one is called "AlphaAssets new".

| Step | What | State (2026-12-27) |
|---|---|---|
| 1 | Server part: [`features/mobile.py`](../../features/mobile.py), [server-part.md](../../docs/native/server-part.md) | live |
| 2 | Wallet, Bills, Add spending, Bank messages, Month report, and everything around them: accounts, two-step sign-in, databases, colors, app lock, unsent changes, the full copy | built, tried on a virtual phone |
| 3 | Reading bank SMS on the phone | built, tried on a virtual phone |
| 4 | All the other pages: debts, donations, installments, accounts, credit cards, budget, next month, paychecks, savings and the Life plan, goals, spending, alerts, the log, loans, the wedding planner, the whole report (also as a PDF, a table or all data), account and people, sharing databases, the first steps of a new one and the lists for a spreadsheet. And what the phone tells by itself: the bills of the day and new alerts | built, tried on a virtual phone |
| 4b | The fourteen wishes of 2026-12-25: other currencies, savings accounts, cash received, certificates, my banks, the full report on one page, budget prices in another currency, Bills in three views, two bottom buttons of one's own, riba wording as a choice, bank sender names, Arabic and Spanish | built, tried on a Galaxy S8 with invented data |
| 4c | 2.5 (2026-12-26): interest from certificates in the balance by itself, in Wallet, Budget and Next month before it comes, this month and this year for each certificate, and what to do with one that ends | built, tried on a Galaxy S8 with invented data |
| 4d | 2.5.1 (2026-12-27): bank messages are offered on phones that get them but don't declare `telephony.messaging` | seen on a Realme 10 (Android 14) |
| 4e | 2.6 (2026-12-27): the + does what the open page is about, one button for the ways to show the bills, a month from one paycheck to the next, debts two people keep together (phone numbers, contacts, a day to pay back, reminders by WhatsApp) | built, tried on a Galaxy S8 with invented data; not yet: choosing a contact, a real WhatsApp message |
| 4f | 2.6.1 (2026-12-27): the list of paychecks is in the menu, with a pencil on each, and "Edit or add" opens it from "Add paycheck" | built, tried on a Galaxy S8 with invented data |
| 4g | 2.7 to 2.15 (2027-01-01 to 2027-01-02): InstaPay that waits for its person, next month around debts and cards, the card holder, faces, brand and bank icons, five buttons at most, a debt report for WhatsApp and a new form for a debt; each in the Session Log of `KIBI.md` | built, tried on a Galaxy S8 with invented data |
| 5 | Tablet layout, widgets, watch | the watch needs the server's public address |

**Bank messages come from one app only.** Turn them on in the menu under "Bank messages from this phone". From then on
the old app sends none, and says that it was disconnected. After a week in which nothing was missed the old app can go.
With more than one phone, turn them on only on the one the bank texts; the app asks first when it finds no message from
the bank there.

The brief is [android-prompt.md](../../docs/native/android-prompt.md), the server's calls are in
[api-contract.md](../../docs/native/api-contract.md).

## Build, test, install

Needs JDK 17 or newer and the Android SDK; Android Studio brings both. The first build downloads the libraries and the
SDK platform 37.1.

```
cd native/android
./gradlew :core:test                       # all the logic, on the PC, in seconds
./gradlew :app:installDebug                # on the connected phone or emulator
./gradlew :app:assembleTrial               # app/build/outputs/apk/trial/app-trial.apk
./gradlew :app:lintDebug :data:lintDebug
```

| Build | For | Id |
|---|---|---|
| `debug` | working on it | `com.alphaassets.wfa.dev` |
| `trial` | a real phone: small (3 MB) and as fast as a release, signed with this PC's debug key | `com.alphaassets.wfa.dev` |
| `release` | later, in place of the old app. It has no key yet: the owner makes it, and it never enters this repository | `com.alphaassets.wfa` |

- **Certificate error while downloading** (a virus scanner that reads HTTPS): put
  `org.gradle.jvmargs=-Xmx3g -Djavax.net.ssl.trustStoreType=Windows-ROOT` into the `gradle.properties` in your own
  `.gradle` folder.
- **Practice server** with invented people and money: `python docs/native/server/sandbox.py`. In the emulator its
  address is `http://10.0.2.2:5099`. For a real phone start it with `--lan`. With `--rates` it also has (invented)
  exchange rates, for the currency converter on the card page. With `--payday` it stands just before the month's
  paycheck, with figures that nobody checked for a while: that is when the app has the most to ask. With `--months`
  four months were already used, so the reports have something to compare. With `--more` it has savings, dollars,
  certificates and a card over its limit. With `--shared` two people keep debts together, with questions waiting on both
  sides.
- With `SANDBOX=http://127.0.0.1:5099` set, `:core:test` also runs `PracticeServerTest` against it. Without it those
  fourteen tests are skipped. They need a server that was just started, because they change its data. Late in a month the
  practice paycheck opens the next one; the test of the day's bills then needs `--payday` and is skipped without it.
- `python tools/record_samples.py` records the practice server's answers for the tests again. Do it when the server's
  answers change. With `codes` it records what the server's own rule says about one-time codes, with `known` the
  answers for accounts whose bank publishes its fees (the server must run with `--rates`, and gets those accounts),
  with `payday` a whole pay day (the server must run with `--payday`, and goes through it), with `used` goals,
  spending and alerts after someone worked with them, and with `debts` loans and the wedding planner after that (the
  server must run with `--payday`). With `months` it records two reports and with `people` the accounts, invitations and
  devices (the server must run with `--months`), with `shared` the debts two people keep together (`--shared`). `PRACTICE=http://127.0.0.1:5098` asks a server on another port.
- What the app says about interest is the Loans page's own text, word for word. `tests/test_native_texts.py` in the
  web app's tests compares them, so a change there has to be made here too.
- **Language:** English, Arabic and Spanish: like the phone, or the one picked in the menu
  ([`Speech.kt`](app/src/main/kotlin/com/alphaassets/wfa/Speech.kt), `Tongue.kt` in `core/`). A new text goes into
  `values/`, `values-ar/` and `values-es/`; `tests/test_native_languages.py` finds what is missing. Digits stay 0 to 9. The
  server's own sentences come in the language too (`X-Language`). Religious texts stay in English until someone who knows
  them has checked a translation.
- **A bank message for the emulator:** `adb emu sms send CIB "Your credit card ending with#1111 was charged for EGP
  120.00 at SAMPLE CAFE on 24/12/26 at 11:30."`

## How it fits together

```
core/   Kotlin without Android, so all of it is tested on the PC
          Wallet    everything between the screens and the server: who is signed in, the last answers, the changes
                    that wait, the full copy
          Client    the only code that talks to the server      Address   which addresses may be used without https
          Waiting   a change that isn't confirmed yet           Keep      what stays on the phone (an interface)
          BankLine  the bank's messages on their way            Sms       which of them were dealt with; one-time codes
          Reminders the bills of the day and new alerts, each told once and taken back when it is settled
          Look      the colors, Tone the color maths            Keypad    the calculator behind every amount
          Paths     every page's address on the server, and what the full copy fetches
          Links     where the server's web addresses lead       Plans     small previews while something is typed
          Log       the server's seven logs as one kind of line
          Report    a month or a paycheck cycle looked back on, and where a chart draws its lines
          People    who is on the server, who shares what, and where this person is signed in
          Deposits  currencies, certificates, the banks together, the full report
          Together  phone numbers, debts two people keep together, the questions between them, WhatsApp links
          DebtReport  the message with everything open between two people; who a new debt is likely with
          Tongue    the three languages: names of days, direction
          Models, Reading, Messages, Held, Money, Days
data/   Android's side of it
          PhoneKeep one SQLite file whose rows are sealed, their names too, and the full copy next to it
          Vault     the keys, held by the Android Keystore
          Background  sending when the app is closed, the daily copy, nine in the morning, and a look every six hours
app/    design/ (theme, icons, parts, cards, keypad), screens/ (one file per page) and sms/ (getting messages)
          Notes           every notification, and "I paid it" on the one about a bill
          screens/MyAccount  the person: password, codes, devices. A bank account is screens/AccountPage
          screens/MyNumber  the person's phone number, and one number picked in the phone's contacts (no permission needed)
          screens/Together  the other person's questions, and asking them to keep a debt together
          screens/CardStack  the Wallet's cards and how they change places     Pace  whether the app moves at all
          screens/Lists   what every page with a list shares: pulled down it asks again, how old it is, delete and undo
          screens/Shared  one thing being done with the server (Doing), and what was said against it (Refusal)
          screens/Adding  the page every addition is made on (spending, money with someone, a donation)
          screens/ReportParts  what each chapter of a report says, once, for its page and for the PDF
          ReportFile      the report as a PDF, made on the phone     Outbox  files on their way to another app; they go after half an hour
```

**A new page** needs: its answer in `Models.kt` with a test on a recorded sample, its address in `Paths.kt` (then it is in
the full copy too), a `Place` and its links in `Pages.kt`, and a tile in `Menu.kt`. A page that isn't built is left out of
the menu, and what would lead to it can't be tapped.

- **The server works out all money.** The app shows its answers and never repeats one of its rules.
- **Reading:** a page shows the last answer at once, asks for a new one, and says how old it is when none comes.
- **Changing:** a simple addition is written down on the phone first, then sent with a key that makes the server count
  it once. Without a connection it waits, also through a restart. What replaces a figure (a balance, a cash count, a
  statement payment) needs the server at that moment.
- **The phone has a full copy** of the person's data: the answers its pages need, and the server's own export file. It
  is renewed once a day and with "Copy now", is sealed like everything else, and goes when the person signs out.
- **Bank messages:** the phone reads only those of the senders that the server names. Each one is written down first,
  then sent with a key that opens nothing else. They have a queue of their own, so they never hold up what the person
  does, and go out even when the sign-in has ended. At every opening and once a day the app compares the phone's list
  with fingerprints of what was dealt with, and sends what it missed. The server knows a message that comes twice.
- **Reminders** are the phone's own; the server pushes nothing. At nine in the morning it tells the bills of the day,
  also without a connection, and about every six hours it asks what the server noticed. Both are off until the person
  turns them on. Nothing is told twice, and what was paid or read elsewhere is taken back. "The day" is the server's.
- **Large text** tears no word and cuts no amount: a figure moves under its words, buttons stand under each other, and a
  text gets a little smaller before one of its words would break. `Words`, `Heading`, `Beside` and `Abreast` in `Parts.kt`
  do this by themselves. On a small phone the amount that is typed stays right above the keys.
- **When the phone can't save** (its storage is full), nothing is shown as saved and the page says so. When its key or
  its database is lost, the app starts over and says that too.

## Where it differs from the brief, and why

| The brief says | The app does | Because |
|---|---|---|
| Room, KSP and DataStore | Android's own SQLite with three small tables | every row is sealed, so there is nothing to query, and three dependencies fewer |
| One ViewModel per screen, `AppGraph` | `Wallet` holds the pages and outlives the screens; what is typed is kept by `rememberSaveable` | the same object serves the screens and the background work, and it is tested without a phone |
| Colors from the web theme | the Wallet design with three sets, or two or three colors of one's own ([`Look.kt`](core/src/main/kotlin/com/alphaassets/core/Look.kt)) | the owner's choice |
| Pinned pages at the bottom | Wallet, Bills, + and two the person picks (Messages and Reports at first); the menu is at the top right | the design the owner approved |
| A message the server refuses is dropped | it waits for the person, with the server's sentence | nothing gets lost in silence |
| "Undo" and "Mark as read" on notifications | tapping one opens the message or the alert | an undo changes money, so it belongs where the figures are, and an alert has more than one answer (read, later) |
| "I paid it" on the reminder of every bill | only for what is in the budget, and not while the app's own lock is on | a loan, an installment or a card needs an account or an amount; and nobody should change figures past the lock |
| Planning the reminders again after every refresh | each morning at nine looks at what is due then | nothing was planned that could be out of date. The last answer the phone has is good enough |
| The light call for the check every six hours | the alerts page's own | the light one names only the first five |
| No plain http in release builds | only to private addresses: the home network, Tailscale, names such as `server.local` | that is how the server is reached until it has a public address |

## Good to know

- **Plain http at home:** whoever controls that network could pretend to be the server. Over Tailscale or https
  nobody can.
- **SMS on Android 15 and newer:** Android refuses this permission to apps that didn't come from a store, until the
  person opens the app's settings and picks "Allow restricted settings" in the menu with the three dots. The app shows
  these steps when it is refused. Installing with `adb` or Android Studio avoids it.
- **Some makers stop apps in the background** (Realme, Xiaomi, Oppo and others). Then messages arrive only when the
  app is opened; it notices that, and shows which settings to change. Reminders come late there too, or not at all.
- **Before Android 12** a button on a notification works on a locked phone too. So there "I paid it" opens a page that
  nobody sees (`Unlocks`), because then the phone asks for its code first.
- **Nine o'clock is about nine:** Android lets a phone that lies still finish its sleep first. Mornings on which it was
  off are caught up, a week at most.
- The design showed "Money in" and "Move" on a bank's card. The server has no such calls, so the buttons are Spend, New
  balance and Pay a card.
- Every text is in `strings.xml`, every layout uses start and end. In an Arabic line an English piece with an amount keeps
  its order through `Money.inOrder`; look at a new page in Arabic too.
- **"Remove animations"** in the phone's accessibility settings turns movement off everywhere. The app moves all the same,
  because the owner wants its cards to glide on such a phone too; whom that disturbs turns it off under Colors, where the
  switch shows only on such a phone. `Pace` is what every animation asks for its speed.
- **The Wallet's cards** ([`CardStack.kt`](app/src/main/kotlin/com/alphaassets/wfa/screens/CardStack.kt)): each card has a
  strip and a face, built once the page stands, and a tap only moves, shows and hides them. Places, colors and heights are
  read while they are drawn (`movingCard` in `Cards.kt`), so nothing is built or laid out again on the way. The way starts
  two pictures after the tap, because taking in the tap is the slow part, and the row under the stack changes only when the
  card has landed. Keep it so: older phones stutter otherwise. The old card's words fade while the new card comes over it,
  because both have the same color; and a card takes no taps before it has arrived, or a double tap would open its page.
- **The PDF** is laid out eight times larger and scaled back (`ReportFile.kt`), because older Androids round the gaps
  between words.
- The server lets each person export their data ten times an hour. "Copy now" counts.
- Only invented names, digits and amounts belong in the tests and samples: this repository is public.
