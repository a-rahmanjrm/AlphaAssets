package com.alphaassets.wfa.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.ui.NavDisplay
import com.alphaassets.core.BankMessages
import com.alphaassets.core.Dashboard
import com.alphaassets.core.Failure
import com.alphaassets.core.Money
import com.alphaassets.core.Paths
import com.alphaassets.core.Session
import com.alphaassets.core.WebLink
import com.alphaassets.core.questions
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Badge
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.LocalAsTab
import com.alphaassets.wfa.design.LocalFeet
import com.alphaassets.wfa.design.OneLine
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.UpTo
import com.alphaassets.wfa.design.shades
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Everywhere the app can go. */
@Serializable
sealed interface Place : NavKey {
    @Serializable data object Home : Place
    /** [from]: the card it is paid from, as [com.alphaassets.core.Held.key]. Empty: the one used last. */
    @Serializable data class Add(val from: String = "") : Place
    @Serializable data class AddDebt(val uid: String = "") : Place
    @Serializable data object AddDonation : Place
    @Serializable data object Count : Place
    @Serializable data object Menu : Place
    /** What waits to be confirmed, one at a time. [first]: the message it starts with. */
    @Serializable data class Confirm(val first: Int = 0) : Place
    @Serializable data object Debts : Place
    /** [ask]: the account that has their number, to offer keeping the debt together. */
    @Serializable data class Person(val uid: String, val ask: String = "") : Place
    @Serializable data object Installments : Place
    @Serializable data class Plan(val id: Int) : Place
    @Serializable data object AddPlan : Place
    @Serializable data object Donations : Place
    @Serializable data object Budget : Place
    /** Adds an item to the budget, or to [next] month's plan, or changes the one with [id]. */
    @Serializable data class Item(val id: Int? = null, val next: Boolean = false) : Place
    @Serializable data object NextMonth : Place
    /** Adds a paycheck. [bank]: where it arrived, when that is known. */
    @Serializable data class Paycheck(val bank: Int? = null) : Place
    /** Splits the paycheck [run]. [into]: the bank it was added to just now. */
    @Serializable data class Split(val run: Int, val amount: String, val into: String = "") : Place
    @Serializable data object Life : Place
    @Serializable data object LifeSettings : Place
    /** How the person is paid, and when their month starts. */
    @Serializable data object PayDays : Place
    @Serializable data object AddAsset : Place
    /** Gold and silver today. */
    @Serializable data object Metals : Place
    @Serializable data object Goals : Place
    /** Adds a goal, or changes the one with [id]. [emergency]: it starts as the emergency fund the app worked out. */
    @Serializable data class GoalForm(val id: Int? = null, val emergency: Boolean = false) : Place
    @Serializable data class BuyGoal(val id: Int) : Place
    /** [month]: as 2026-11, this month when empty. [need]: only needs, only wants, or only what isn't sorted. */
    @Serializable data class Spending(val month: String = "", val need: String = "") : Place
    /** [tab]: which part of the page, by its name in the web page's addresses. */
    @Serializable data class Alerts(val tab: String = "") : Place
    /** Sets a limit, or changes the one with [id]. [kind]: what it watches. [idea]: one of the app's ideas to start from. */
    @Serializable data class LimitForm(val id: Int? = null, val kind: String = "", val idea: String = "") : Place
    @Serializable data object Log : Place
    @Serializable data object Loans : Place
    @Serializable data class Loan(val id: Int) : Place
    /** Every payment of a loan that is still ahead. */
    @Serializable data class LoanMonths(val id: Int) : Place
    /** Adds a loan, or changes the terms of the one with [id]. */
    @Serializable data class LoanForm(val id: Int? = null) : Place
    /** Closes a loan with the lender's own figure. */
    @Serializable data class SettleLoan(val id: Int) : Place
    /** The way out of all loans. */
    @Serializable data object Payoff : Place
    @Serializable data object AboutInterest : Place
    @Serializable data object Marriage : Place
    /** Adds something to the wedding's checklist, or changes the thing with [id]. */
    @Serializable data class ToBuy(val id: Int? = null) : Place
    /** Adds what somebody gives for the wedding, or changes the one with [id]. */
    @Serializable data class Gift(val id: Int? = null) : Place
    @Serializable data object Accounts : Place
    @Serializable data class Bank(val id: Int) : Place
    /** [id]: null for the first card. */
    @Serializable data class Card(val id: Int? = null) : Place
    /** Adds a bank account or a card, or changes the one with [id]. [pick]: it starts with the question which bank that is. */
    @Serializable data class Account(val card: Boolean, val id: Int? = null, val pick: Boolean = false) : Place
    /** The bank's certificates. The next three are about one of them. */
    @Serializable data object Certificates : Place
    @Serializable data class Certificate(val id: Int) : Place
    /** Adds a certificate, or changes the one with [id]. */
    @Serializable data class CertificateForm(val id: Int? = null) : Place
    @Serializable data class EndCertificate(val id: Int) : Place
    /** Everything there is with each bank. */
    @Serializable data object Banks : Place
    @Serializable data object FullReport : Place
    /** Cash that was received, in banknotes. */
    @Serializable data object CashIn : Place
    /** The currency everything is counted in. */
    @Serializable data object Currency : Place
    /** What stands in the bar at the bottom. */
    @Serializable data object Bar : Place
    @Serializable data object Databases : Place
    @Serializable data class Database(val id: Int) : Place
    /** The person's own account on the server. The next five belong to it. */
    @Serializable data object MyAccount : Place
    @Serializable data object Number : Place
    @Serializable data object Password : Place
    @Serializable data object Codes : Place
    @Serializable data object Devices : Place
    /** Who uses this server, for whoever runs it. */
    @Serializable data object People : Place
    @Serializable data object Unsent : Place
    @Serializable data object Phone : Place
    @Serializable data object Reminders : Place
    @Serializable data object Colors : Place
    @Serializable data object AppLock : Place
    @Serializable data object TwoStep : Place
    @Serializable data object MyCopy : Place
    @Serializable data class Text(val privacy: Boolean) : Place
    @Serializable data object About : Place
    /** One chapter of a report. [period]: as 2026-11, empty for the one that runs now. */
    @Serializable data class ReportPart(val kind: String, val period: String, val part: String) : Place
    /** One of the main screens. It is never on top of another page: the ones over it are closed. */
    @Serializable data class Main(val tab: Tab) : Place
}

/** Where one of the server's web addresses leads in this app. Null: it has no page here, so what carries it can't be tapped. */
fun lead(href: String): Place? {
    val link = WebLink.read(href) ?: return null
    return when (link.page) {
        "", "dashboard" -> Place.Main(Tab.WALLET)
        "budget" -> Place.Main(Tab.BILLS)
        "bank-sms" -> Place.Main(Tab.MESSAGES)
        "reports" -> Place.Main(Tab.REPORTS)
        "debts" -> Place.Debts
        "installments" -> Place.Installments
        "donations" -> Place.Donations
        "accounts" -> Place.Accounts
        "next-month" -> Place.NextMonth
        "life", "savings-assets" -> Place.Life
        "metals" -> Place.Metals
        "paydays" -> Place.PayDays
        "bucket-list" -> Place.Goals
        "spending" -> Place.Spending(link.asks["month"].orEmpty())
        "alerts" -> Place.Alerts(link.part)
        "disc-log" -> Place.Log
        "loans" -> Place.Loans
        "marriage" -> Place.Marriage
        "certificates" -> Place.Certificates
        "banks" -> Place.Banks
        "full-report" -> Place.FullReport
        "credit-card" -> Place.Card(link.number("card"))
        "account" -> Place.MyAccount
        "account/people" -> Place.People
        "account/two-step" -> Place.TwoStep
        else -> null
    }
}

/** The pages with a list, and the menu with the page about the bar itself. They keep the bar, and its + adds what the list is about. */
private val Place.listed get() = when (this) {
    Place.Debts, Place.Installments, Place.Donations, Place.Budget, Place.NextMonth, Place.Life, Place.Metals, Place.Goals, is Place.Spending, is Place.Alerts,
    Place.Log, Place.Loans, Place.Marriage, Place.Accounts, Place.Certificates, Place.Banks, Place.FullReport, Place.Menu, Place.Bar -> true
    else -> false
}

private val stackSaver = Saver<SnapshotStateList<Place>, String>({ Json.encodeToString(it.toList()) }, { Json.decodeFromString<List<Place>>(it).toMutableStateList() })

/** The app of someone who is signed in. */
@Composable
fun Pages(session: Session) {
    val now by rememberUpdatedState(session)                 // an open page keeps the content it was made with, so it has to look here for what changed
    val stack = rememberSaveable(saver = stackSaver) { mutableStateListOf(Place.Home) }
    val door = LocalDoor.current
    val voice = LocalVoice.current
    val go: (Place) -> Unit = { voice.hush(); if (it is Place.Main) door.tab = it.tab else if (stack.last() != it) stack.add(it) }
    val back: () -> Unit = { if (stack.size > 1) stack.removeAt(stack.lastIndex) }
    var tab by rememberSaveable { mutableStateOf(Tab.WALLET) }
    var front by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(door.tab) { door.tab?.let { tab = it; while (stack.size > 1) stack.removeAt(stack.lastIndex); door.tab = null } }
    LaunchedEffect(door.page) { door.page?.let { go(it); door.page = null } }
    val over = stack.size > 1
    DisposableEffect(over) { voice.low = over; onDispose { voice.low = false } }
    val top = stack.last()
    val barred = !over || top.listed
    val feet = LocalFeet.current
    val high = with(LocalDensity.current) { 78.dp.roundToPx() }
    DisposableEffect(barred, high) { feet.bar = if (barred) high else 0; onDispose { feet.bar = 0 } }
    val pluses = remember { Pluses() }
    NewMonth(now)
    ToConfirm("${now.who} ${now.database?.id}", !over) { go(Place.Confirm()) }
    // Another main currency writes every amount on the screen anew.
    key(known<Dashboard>(Paths.DASHBOARD).value?.mainCurrency ?: Money.main) { CompositionLocalProvider(LocalGo provides go, LocalBack provides back) {
        Box(Modifier.fillMaxSize()) {
            NavDisplay(stack, Modifier.fillMaxSize().background(shades.bg).semantics { isTraversalGroup = true }, onBack = back, transitionSpec = { forward() }, popTransitionSpec = { backward() }, predictivePopTransitionSpec = { backward() }) { place ->
                NavEntry(place) {
                    when {
                        place == Place.Home || place is Place.Main -> Home(now, tab, { tab = it }, front, { front = it }, pluses)
                        place.listed -> CompositionLocalProvider(LocalPlus provides (place to pluses)) { AboveBar { Open(place, now, back) } }
                        else -> Open(place, now, back)
                    }
                }
            }
            // It stays where it is while the pages over it change.
            AnimatedVisibility(barred, Modifier.align(Alignment.BottomCenter), enter = fadeIn(tween(200)), exit = fadeOut(tween(120))) {
                val open = if (over) Tab.entries.find { it.page == top } else tab
                Recent(open)
                Bar(open, top == Place.Menu, pluses[if (over) top else tab], { voice.hush(); if (over) go(Place.Main(it)) else tab = it }, { go(Place.Menu) }) { act -> if (barred) { voice.hush(); act?.act?.invoke() ?: go(Place.Add(front)) } }
            }
        }
    } }
}

/** Room for a page that ends above the bar, with its own buttons still in sight. */
@Composable
private fun AboveBar(content: @Composable () -> Unit) {
    val room = barRoom() - 30.dp
    Box(Modifier.fillMaxSize().padding(bottom = room).consumeWindowInsets(PaddingValues(bottom = room))) { content() }
}

/** The page behind a place. */
@Composable
private fun Open(place: Place, now: Session, back: () -> Unit) {
    when (place) {
        Place.Home, is Place.Main -> {}                      // the main screens: see Home
        is Place.Add -> AddSpending(place.from, back)
        is Place.AddDebt -> AddDebt(place.uid, back)
        Place.AddDonation -> AddDonation(back)
        Place.Debts -> Debts(back)
        is Place.Person -> PersonPage(place.uid, place.ask, back)
        Place.Installments -> Installments(back)
        is Place.Plan -> PlanPage(place.id, back)
        Place.AddPlan -> AddPlan(back)
        Place.Donations -> DonationsPage(back)
        Place.Budget -> BudgetPage(back)
        is Place.Item -> ItemPage(place.id, place.next, back)
        Place.NextMonth -> NextMonthPage(back)
        is Place.Paycheck -> PaycheckPage(place.bank, back)
        is Place.Split -> SplitPage(place.run, place.amount.toBigDecimal(), place.into, back)
        Place.Life -> LifePage(back)
        Place.Metals -> MetalsPage(back)
        Place.LifeSettings -> LifeSettingsPage(back)
        Place.PayDays -> PayDaysPage(back)
        Place.AddAsset -> AddAsset(back)
        Place.Goals -> GoalsPage(back)
        is Place.GoalForm -> GoalForm(place.id, place.emergency, back)
        is Place.BuyGoal -> BuyGoal(place.id, back)
        is Place.Spending -> SpendingPage(place.month, place.need, back)
        is Place.Alerts -> AlertsPage(place.tab, back)
        is Place.LimitForm -> LimitForm(place.id, place.kind, place.idea, back)
        Place.Log -> LogPage(back)
        Place.Loans -> LoansPage(back)
        is Place.Loan -> LoanPage(place.id, back)
        is Place.LoanMonths -> LoanMonthsPage(place.id, back)
        is Place.LoanForm -> LoanForm(place.id, back)
        is Place.SettleLoan -> SettleLoan(place.id, back)
        Place.Payoff -> PayoffPage(back)
        Place.AboutInterest -> AboutInterest(back)
        Place.Marriage -> MarriagePage(back)
        is Place.ToBuy -> ToBuyForm(place.id, back)
        is Place.Gift -> GiftForm(place.id, back)
        Place.Accounts -> AccountsPage(back)
        is Place.Bank -> BankPage(place.id, back)
        is Place.Card -> CardPage(place.id, back)
        is Place.Account -> AccountPage(place.card, place.id, place.pick, back)
        Place.Certificates -> CertificatesPage(back)
        is Place.Certificate -> CertificatePage(place.id, back)
        is Place.CertificateForm -> CertificateForm(place.id, back)
        is Place.EndCertificate -> EndCertificate(place.id, back)
        Place.Count -> CountCash(back)
        Place.Menu -> Menu(now, back)
        is Place.Confirm -> ConfirmPage(place.first, "${now.who} ${now.database?.id}", back)
        Place.Banks -> BanksPage(back)
        Place.FullReport -> FullReportPage(back)
        Place.CashIn -> CashIn(back)
        Place.Currency -> CurrencyPage(back)
        Place.Bar -> BarPage(back)
        Place.Databases -> ChooseDatabase(now, back)
        is Place.Database -> DatabasePage(place.id, now, back)
        Place.MyAccount -> MyAccount(now, back)
        Place.Number -> NumberPage(now, back)
        Place.Password -> PasswordPage(now, back)
        Place.Codes -> CodesPage(now, back)
        Place.Devices -> DevicesPage(back)
        Place.People -> PeoplePage(now, back)
        Place.Unsent -> Unsent(back)
        Place.Phone -> PhoneMessages(now, back)
        Place.Reminders -> RemindersPage(back)
        Place.Colors -> Colors(back)
        Place.AppLock -> AppLock(back)
        Place.TwoStep -> TwoStep(now, back)
        Place.MyCopy -> MyCopy(back)
        is Place.Text -> Reading(now.server, place.privacy, back)
        Place.About -> About(now, back)
        is Place.ReportPart -> ChapterPage(place.kind, place.period, place.part, back)
    }
}

/** Something waits that only the person can answer: straight there, as soon as no other page is open. Whoever said "later" is asked again after an hour, or when there is something new. */
@Composable
private fun ToConfirm(whose: String, free: Boolean, onOpen: () -> Unit) {
    val messages = known<BankMessages>(BANK_SMS)
    val life = LocalLifecycleOwner.current
    val began = remember { System.currentTimeMillis() }
    val open by rememberUpdatedState(onOpen)
    LaunchedEffect(whose, free, messages.value, messages.at) {
        val now = messages.value?.questions().orEmpty()
        if (!free || now.isEmpty() || messages.at < began || messages.failure != null) return@LaunchedEffect          // an old answer may ask what was answered elsewhere
        life.repeatOnLifecycle(Lifecycle.State.STARTED) { if (Asked.again(whose, now)) open() }
    }
}

/** On the day the person chose, every budget item goes back to unpaid. The first visit from then on does it, as on the web. */
@Composable
private fun NewMonth(session: Session) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val life = LocalLifecycleOwner.current
    val done = stringResource(R.string.new_month_done)
    LaunchedEffect(session.database?.id, online) {
        if (online) life.repeatOnLifecycle(Lifecycle.State.STARTED) { try { if (wallet.newMonth() || wallet.reminders.began()) voice.say(done) } catch (_: Failure) { /* the next visit asks again */ } }
    }
}

private fun <T> AnimatedContentTransitionScope<T>.forward(): ContentTransform = (fadeIn(tween(200)) + slideInVertically(tween(260)) { it / 12 }) togetherWith fadeOut(tween(120))
private fun <T> AnimatedContentTransitionScope<T>.backward(): ContentTransform = fadeIn(tween(200)) togetherWith (fadeOut(tween(160)) + slideOutVertically(tween(220)) { it / 12 })

/** What can stand in the bar at the bottom. The wallet always does, the person picks up to four others, see [BottomBar]. [page]: what it shows, when that isn't a main screen. */
enum class Tab(val icon: ImageVector, val title: Int, val page: Place? = null) {
    WALLET(Icons.purse, R.string.wallet), BILLS(Icons.bills, R.string.bills), MESSAGES(Icons.messages, R.string.messages), REPORTS(Icons.reports, R.string.reports),
    FULL_REPORT(Icons.page, R.string.full_report, Place.FullReport), BANKS(Icons.bank, R.string.my_banks, Place.Banks), CERTIFICATES(Icons.certificate, R.string.certificates, Place.Certificates), SAVINGS(Icons.category("Savings"), R.string.savings, Place.Life),
    SPENDING(Icons.spending, R.string.spending, Place.Spending()), BUDGET(Icons.bills, R.string.budget, Place.Budget), NEXT_MONTH(Icons.nextMonth, R.string.next_month, Place.NextMonth), DEBTS(Icons.debts, R.string.debts, Place.Debts),
    INSTALLMENTS(Icons.installment, R.string.installments, Place.Installments), LOANS(Icons.loan, R.string.loans, Place.Loans), GOALS(Icons.goal, R.string.goals, Place.Goals), DONATIONS(Icons.donation, R.string.donations, Place.Donations), ALERTS(Icons.bell, R.string.alerts, Place.Alerts())
}

/** The four main screens. [front]: the card at the front of the wallet. */
@Composable
private fun Home(session: Session, tab: Tab, onTab: (Tab) -> Unit, front: String, onFront: (String) -> Unit, pluses: Pluses) {
    val kept = rememberSaveableStateHolder()
    BackHandler(tab != Tab.WALLET) { onTab(Tab.WALLET) }
    Box(Modifier.fillMaxSize(), Alignment.TopCenter) {
        Box(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
            kept.SaveableStateProvider(tab.name) {
                CompositionLocalProvider(LocalPlus provides (tab to pluses)) {
                    when (tab) {
                        Tab.WALLET -> WalletScreen(front, onFront)
                        Tab.BILLS -> BillsScreen()
                        Tab.MESSAGES -> MessagesScreen()
                        Tab.REPORTS -> ReportScreen()
                        else -> AboveBar { CompositionLocalProvider(LocalAsTab provides true) { Open(tab.page!!, session) { onTab(Tab.WALLET) } } }
                    }
                }
            }
        }
    }
}

/** How much room the bar at the bottom takes, for what scrolls under it. */
@Composable
fun barRoom(): Dp = 96.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

/** Remembers the page that was opened last, for an empty place in the bar. Only pages that aren't there by choice. */
@Composable
private fun Recent(open: Tab?) {
    val wallet = LocalWallet.current
    LaunchedEffect(open) {
        val now = wallet.settings.value
        if (open != null && open != Tab.WALLET && open !in now.own() && now.recent != open.name) try { wallet.set { it.copy(recent = open.name) } } catch (_: Failure) { /* only a convenience */ }
    }
}

/** The bar at the bottom, the + in its exact middle. [tab]: the one that is open, null on a page that isn't in the bar. [menu]: the menu is. [plus]: what the + adds here, spending when the page has nothing of its own to add. */
@Composable
private fun Bar(tab: Tab?, menu: Boolean, plus: Pluses.One?, onTab: (Tab) -> Unit, onMenu: () -> Unit, onAdd: (Pluses.One?) -> Unit) {
    val waiting = messagesWaiting()
    val settings by LocalWallet.current.settings.collectAsStateWithLifecycle()
    val (before, after) = settings.sides()
    val many = before.size > 1
    @Composable fun RowScope.place(it: Tab) = One(it.icon, stringResource(it.title), it == tab, many, if (it == Tab.MESSAGES) waiting else 0) { onTab(it) }
    // Up to seven places share one row, and each has its icon.
    UpTo(1.3f) {
        Box(Modifier.fillMaxWidth(), Alignment.TopCenter) {
            Row(Modifier.fillMaxWidth().padding(top = 20.dp).background(shades.panel).navigationBarsPadding().heightIn(66.dp), Arrangement.Center, Alignment.CenterVertically) {
                Row(Modifier.widthIn(max = 560.dp).padding(horizontal = if (many) 2.dp else 6.dp)) {
                    before.forEach { place(it) }
                    place(Tab.WALLET)
                    Box(if (many) Modifier.width(72.dp) else Modifier.weight(1f))
                    One(Icons.menu, stringResource(R.string.menu), menu, many, onClick = onMenu)
                    after.forEach { place(it) }
                }
            }
            val says = plus?.says ?: stringResource(R.string.add_spending)
            Box(Modifier.size(76.dp).offset(y = (-6).dp).clip(RoundedCornerShape(28.dp)).background(shades.bg), Alignment.Center) {
                Box(Modifier.size(64.dp).clip(RoundedCornerShape(22.dp)).background(shades.accent).clickable(role = Role.Button) { onAdd(plus) }.semantics { contentDescription = says }, Alignment.Center) { Sign(Icons.plus, 28, shades.onAccent) }
            }
        }
    }
}

@Composable
private fun RowScope.One(icon: ImageVector, name: String, on: Boolean, many: Boolean, badge: Int = 0, onClick: () -> Unit) {
    val waits = if (badge > 0) stringResource(R.string.waiting_count, badge) else ""
    Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).selectable(on, remember { MutableInteractionSource() }, androidx.compose.material3.ripple(bounded = true, color = shades.ink), role = Role.Tab, onClick = onClick)
        .heightIn(58.dp).padding(horizontal = if (many) 0.dp else 2.dp, vertical = 6.dp).semantics(mergeDescendants = true) { }, Arrangement.Center, Alignment.CenterHorizontally) {
        Box {
            Sign(icon, if (many) 22 else 24, if (on) shades.ink else shades.sub)
            if (badge > 0) Badge(badge, Modifier.align(Alignment.TopEnd).offset(13.dp, (-7).dp), waits)
        }
        OneLine(name, if (many) 11 else 13, if (many) 8 else 9, if (on) 800 else 600, if (on) shades.ink else shades.sub)
    }
}
