# AlphaAssets for Android

The native app, in Kotlin and Jetpack Compose. No web page is shown anywhere in it. It will replace the app in
[`android/`](../../android/), which puts the web pages in a frame. Until then both can be installed side by side: this
one is called "AlphaAssets new".

| Step | What | State (2026-12-24) |
|---|---|---|
| 1 | Server part: [`features/mobile.py`](../../features/mobile.py), [server-part.md](../../docs/native/server-part.md) | live |
| 2 | Wallet, Bills, Add spending, Bank messages, Month report, and everything around them: accounts, two-step sign-in, databases, colors, app lock, unsent changes, the full copy | built, tried on a virtual phone |
| 3 | Reading bank SMS on the phone. Then the old app can go | next |
| 4 | All the other pages: accounts, cards, debts, loans, installments, donations, goals, savings, alerts, log, people | |
| 5 | Tablet layout, widgets, watch | the watch needs the server's public address |

**Until step 3 the old app has to stay installed:** it is the one that sends the bank messages.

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
  address is `http://10.0.2.2:5099`. For a real phone start it with `--lan`.
- With `SANDBOX=http://127.0.0.1:5099` set, `:core:test` also runs `PracticeServerTest` against it. Without it those
  five tests are skipped.
- `python tools/record_samples.py` records the practice server's answers for the tests again. Do it when the server's
  answers change.

## How it fits together

```
core/   Kotlin without Android, so all of it is tested on the PC
          Wallet    everything between the screens and the server: who is signed in, the last answers, the changes
                    that wait, the full copy
          Client    the only code that talks to the server      Address   which addresses may be used without https
          Waiting   a change that isn't confirmed yet           Keep      what stays on the phone (an interface)
          Look      the colors, Tone the color maths            Keypad    the calculator behind every amount
          Models, Reading, Messages, Held, Money, Days
data/   Android's side of it
          PhoneKeep one SQLite file whose rows are sealed, their names too, and the full copy next to it
          Vault     the keys, held by the Android Keystore
          Background  sending when the app is closed, and the daily copy
app/    design/ (theme, icons, parts, keypad) and screens/ (one file per page)
```

- **The server works out all money.** The app shows its answers and never repeats one of its rules.
- **Reading:** a page shows the last answer at once, asks for a new one, and says how old it is when none comes.
- **Changing:** a simple addition is written down on the phone first, then sent with a key that makes the server count
  it once. Without a connection it waits, also through a restart. What replaces a figure (a balance, a cash count, a
  statement payment) needs the server at that moment.
- **The phone has a full copy** of the person's data: the answers its pages need, and the server's own export file. It
  is renewed once a day and with "Copy now", is sealed like everything else, and goes when the person signs out.
- **When the phone can't save** (its storage is full), nothing is shown as saved and the page says so. When its key or
  its database is lost, the app starts over and says that too.

## Where it differs from the brief, and why

| The brief says | The app does | Because |
|---|---|---|
| Room, KSP and DataStore | Android's own SQLite with three small tables | every row is sealed, so there is nothing to query, and three dependencies fewer |
| One ViewModel per screen, `AppGraph` | `Wallet` holds the pages and outlives the screens; what is typed is kept by `rememberSaveable` | the same object serves the screens and the background work, and it is tested without a phone |
| Colors from the web theme | the Wallet design with three sets, or two or three colors of one's own ([`Look.kt`](core/src/main/kotlin/com/alphaassets/core/Look.kt)) | the owner's choice |
| Pinned pages at the bottom | Wallet, Bills, +, Messages, Reports; the menu is at the top right | the design the owner approved |
| No plain http in release builds | only to private addresses: the home network, Tailscale, names such as `server.local` | that is how the server is reached until it has a public address |

## Good to know

- **Plain http at home:** whoever controls that network could pretend to be the server. Over Tailscale or https
  nobody can.
- The design showed "Money in" and "Move" on a bank's card. The server has no such calls, so the buttons are Spend, New
  balance and Pay a card.
- Every text is in `strings.xml`, every layout uses start and end. Arabic can come later without touching the pages.
- The server lets each person export their data ten times an hour. "Copy now" counts.
- Only invented names, digits and amounts belong in the tests and samples: this repository is public.
