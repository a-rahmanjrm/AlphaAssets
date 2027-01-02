package com.alphaassets.wfa.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Attention
import com.alphaassets.core.Breakdown
import com.alphaassets.core.Budget
import com.alphaassets.core.Coming
import com.alphaassets.core.Dashboard
import com.alphaassets.core.FirstSteps
import com.alphaassets.core.Held
import com.alphaassets.core.Money
import com.alphaassets.core.Paths
import com.alphaassets.core.Shown
import com.alphaassets.core.Spending
import com.alphaassets.core.Spent
import com.alphaassets.core.Unread
import com.alphaassets.core.Waiting
import com.alphaassets.core.bills
import com.alphaassets.core.held
import com.alphaassets.core.hideBanks
import com.alphaassets.core.of
import com.alphaassets.wfa.LocalPace
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Act
import com.alphaassets.wfa.design.Beside
import com.alphaassets.wfa.design.CardFace
import com.alphaassets.wfa.design.Figure
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.IconButton
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Notice
import com.alphaassets.wfa.design.OneLine
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.Problem
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.card
import com.alphaassets.wfa.design.fit
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What a tap on a card's button opens. Kept as text, so that it survives turning the phone. */
private const val SPEND = "spend"
private const val BALANCE = "balance"
private const val COUNT = "count"
private const val RECEIVED = "received"
private const val PAY = "pay"
private const val UPDATE = "update"
private const val MOVES = "moves"
private const val ATTENTION = "attention"
private const val HOW = "how"
private const val FIRST_BANK = "first"

/** The first screen: the wallet with every account in it and what is free to spend on it, what needs a look, and what is to be paid next. [front]: the card that was taken out, empty when they are all in the wallet. */
@Composable
fun WalletScreen(front: String, onFront: (String) -> Unit, onMessages: () -> Unit) {
    val wallet = LocalWallet.current
    val go = LocalGo.current
    val dashboard = known<Dashboard>(Paths.DASHBOARD)
    val spending = known<Spending>(Paths.SPENDING)
    val unread = known<Unread>(Paths.UNREAD)
    val steps = known<FirstSteps>(Paths.SETUP)
    val count by wallet.unread.collectAsStateWithLifecycle()
    val visitors by wallet.visitors.collectAsStateWithLifecycle()
    val entries = unsent(Waiting.SPENDING)
    AllSet(steps.value)
    LaunchedEffect(unread.at) { unread.value?.let { wallet.unread(it.unread) } }
    var sheet by rememberSaveable { mutableStateOf("") }
    val scroll = rememberScrollState()
    val hide = balanceHidden()
    val (cash, saved) = stringResource(R.string.cash) to stringResource(R.string.savings)
    val cards = remember(dashboard.value, cash, saved, hide) { dashboard.value?.held(cash, saved).orEmpty().let { if (hide) it.hideBanks() else it } }
    val out = cards.find { it.key == front }
    BackHandler(out != null) { onFront("") }
    LaunchedEffect(out?.key) { if (out != null) scroll.animateScrollTo(0) }
    Pull(listOf(Paths.DASHBOARD, Paths.SPENDING, Paths.UNREAD, Paths.SETUP, Paths.BUDGET)) {
        Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(scroll).padding(horizontal = 16.dp)) {
            Header(dashboard, count ?: unread.value?.unread ?: 0, out?.name, { go(Place.Alerts()) }, { onFront("") })
            val d = dashboard.value
            if (d == null) { Nothing(dashboard); return@Column }
            // Until the first answer about the steps nothing is asked for, so that one box doesn't turn into another.
            if (steps.value?.show == true) { FirstStepsCard(steps.value!!) { sheet = FIRST_BANK }; Gap(12) }
            else if (cards.none { it.place == Held.Place.BANK } && (steps.value != null || steps.failure != null)) { FirstBank { sheet = FIRST_BANK }; Gap(12) }
            val counted = steps.value?.steps?.any { it.key == "cash" && !it.done } != true
            /** Entries of this database that the server doesn't have yet, by the card they were paid from. */
            fun unsent(card: Held) = entries.filter { it.detail == card.name }
            Gap(fit(2, 6))
            Holder(cards, out?.key.orEmpty(), onFront, counted, remember(d, go) { Acts(d) { held, what -> when (what) { SPEND -> go(Place.Add(held.key)); COUNT -> go(Place.Count); RECEIVED -> go(Place.CashIn); else -> sheet = "$what ${held.key}" } } },
                { Lip(d, hide, onMessages, { sheet = HOW }) { go(Place.NextMonth) } }) {
                landed(out)?.let { card -> Crossfade(card, Modifier.fillMaxWidth(), tween(180), "about") { Moves(unsent(it), spending.value?.of(it).orEmpty()) { sheet = "$MOVES ${it.key}" } } }
            }
            Gap(fit(10, 14))
            val notes = d.moods?.attention.orEmpty() + d.cards.filter { !it.unused && it.warning.isNotEmpty() }.map { Attention("warn", it.name, it.warning) }
            if (notes.isNotEmpty()) { Notice(notes.first().title, Icons.info, { sheet = ATTENTION }, more = notes.size - 1); Gap(8) }
            if (phoneLine().stopped) { Notice(stringResource(R.string.messages_stopped), Icons.phone, { go(Place.Phone) }, loud = notes.isEmpty()); Gap(8) }
            unsentWords()?.let { Notice(it, Icons.clock, { go(Place.Unsent) }, loud = false); Gap(8) }
            if (visitors.people > 0) { Notice(pluralStringResource(R.plurals.people_waiting, visitors.people, visitors.people), Icons.person, { go(Place.People) }, loud = false); Gap(8) }
            visitors.invites.firstOrNull()?.let { Notice(stringResource(R.string.invite_from, it.fromName, it.workspaceName), Icons.base, { go(Place.Databases) }, loud = false, more = visitors.invites.size - 1); Gap(8) }
            if (d.overview.bankSmsWaiting > 0 && notes.isEmpty() && !hide) { Notice(pluralStringResource(R.plurals.messages_waiting, d.overview.bankSmsWaiting, d.overview.bankSmsWaiting), Icons.messages, onMessages, loud = false); Gap(8) }
            if (out == null) NextToPay(d)
            Gap(barRoom().value.toInt())

            val about = cards.find { it.key == sheet.substringAfter(' ') }
            val close = { sheet = "" }
            when (sheet.substringBefore(' ')) {
                HOW -> if (!hide) HowItAddsUp(d.disc, d.discBreakdown, d.coming, close)
                ATTENTION -> Notes(notes, close)
                MOVES -> about?.let { Movements(it.name, spending.value?.of(it).orEmpty(), close, unsent = unsent(it)) }
                BALANCE -> about?.let { if (it.place == Held.Place.SAVINGS && it.id == null) SavingsBalance(it.amount, close) else NewBalance(it, close) }
                UPDATE -> about?.let { UpdateCard(it, close) }
                PAY -> PayCard(d, about?.takeIf { it.place == Held.Place.CARD }?.id, close, bank = about?.takeIf { it.place == Held.Place.BANK }?.id)
                FIRST_BANK -> AddBank(d.banks.firstOrNull()?.id, close)
            }
        }
    }
}

/** The day, where the figures come from when that isn't obvious, and the alerts. Over a card that was taken [out], its name and the way back into the wallet. */
@Composable
private fun Header(shown: Shown<*>, alerts: Int, out: String?, onAlerts: () -> Unit, onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val session by wallet.session.collectAsStateWithLifecycle()
    val old = asOf(shown)
    val second = old ?: session?.takeIf { it.databases.size > 1 }?.database?.name.orEmpty()
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = fit(2, 6).dp).heightIn(fit(48, 52).dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            if (out != null) { Words(stringResource(R.string.taken_out), 13, 600, shades.sub, line = 18, lines = 1); OneLine(out, 18, 14, 800, Color.Unspecified, align = TextAlign.Start); return@Column }
            Words(days.full(wallet.today()), 16, 700, line = 22)
            if (second.isNotEmpty()) Words(second, 13, 600, shades.sub, line = 18, lines = if (old != null) 2 else 1)
        }
        if (out != null) IconButton(Icons.close, stringResource(R.string.put_back), onBack)
        else IconButton(Icons.bell, if (alerts > 0) pluralStringResource(R.plurals.alerts_unread, alerts, alerts) else stringResource(R.string.alerts), onAlerts, badge = alerts)
    }
}

/** Nothing to show yet: still asking, or the first answer never came. */
@Composable
fun ColumnScope.Nothing(shown: Shown<*>) {
    val wallet = LocalWallet.current
    if (shown.failure == null) { Waiting(); return }
    Gap(24)
    Problem(shown.failure!!.sentence(androidx.compose.ui.platform.LocalResources.current))
    Gap(12)
    val scope = rememberCoroutineScope()
    MainButton(stringResource(R.string.try_again), { scope.launch { try { wallet.start() } catch (_: com.alphaassets.core.Failure) { } } })
}

/** The shapes of what is coming. */
@Composable
private fun ColumnScope.Waiting() {
    val says = stringResource(R.string.loading)
    Column(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = says }) {
        Gap(12)
        Box(Modifier.fillMaxWidth().height(320.dp).clip(RoundedCornerShape(26.dp)).background(shades.panel)); Gap(20)
        repeat(3) { Box(Modifier.fillMaxWidth().height(58.dp).clip(RoundedCornerShape(16.dp)).background(shades.panel)); Gap(6) }
    }
}

/**
 * What is written on the wallet under the cards: what is free to spend or missing, and how much is set aside. A tap tells how it adds up.
 * Next to it the way to next month's plan: red when something is missing, and there as well when money is left that could be saved.
 */
@Composable
private fun Lip(d: Dashboard, hide: Boolean, onMessages: () -> Unit, onHow: () -> Unit, onPlan: () -> Unit) {
    val aside = d.discBreakdown.toPay.total.max(BigDecimal.ZERO)
    val short = d.disc.signum() < 0
    // Nothing entered yet: that is unknown, not zero.
    val empty = d.disc.signum() == 0 && aside.signum() == 0 && d.discBreakdown.have.total.signum() == 0 && d.banks.all { it.unused }
    val (ink, sub) = shades.onLeather to shades.onLeatherSub
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 20.dp, top = 6.dp, bottom = 16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).then(if (empty) Modifier else Modifier.clickable(onClickLabel = if (hide) null else stringResource(R.string.how_it_adds_up), role = Role.Button, onClick = if (hide) onMessages else onHow)).padding(horizontal = 10.dp, vertical = 4.dp)) {
            if (hide) {
                val count = messagesWaiting().coerceAtLeast(1)
                Words(stringResource(R.string.free_to_spend), 15, 700, ink, line = 20)
                Words(stringResource(R.string.hidden), fit(28, 32), 800, ink, tight = -3f, line = fit(36, 40))
                Words(pluralStringResource(R.plurals.confirm_to_see, count, count), 14, 600, sub, line = 19)
                return@Column
            }
            // Below zero the label says so, and the amount is what is missing (never a bare minus under "Free to spend").
            Words(stringResource(if (short) R.string.short_by_label else R.string.free_to_spend), 15, 700, ink, line = 20)
            Figure(if (empty) null else d.disc.abs(), fit(34, 40), fit(18, 21), color = shades.leftOnLeather(d.disc), tight = -3f)
            if (aside.signum() > 0) Words(stringResource(R.string.set_aside, Money.amount(aside)), 14, 600, sub, line = 19)
            val later = laterFree(d.coming)
            if (later.isNotEmpty()) Words(later, 14, 600, sub, line = 19)
        }
        if (!empty && !hide) {
            val says = stringResource(R.string.plan_next_month)
            val (fill, sign) = if (short) Color(0xFFC8322B) to Color.White else shades.accent to shades.onAccent
            Box(Modifier.size(52.dp).clip(RoundedCornerShape(17.dp)).background(fill).clickable(onClickLabel = says, role = Role.Button, onClick = onPlan).semantics { contentDescription = says }, Alignment.Center) { Sign(Icons.nextMonth, 25, sign) }
        }
    }
}

/** The next three bills. A tap on one opens it on the page with all of them. */
@Composable
private fun NextToPay(d: Dashboard) {
    val moods = d.moods ?: return
    val budget = known<Budget>(Paths.BUDGET)
    val next = bills(moods.bills, budget.value, rememberTicks(budget.value).all).filter { !it.done }.take(3)
    if (next.isEmpty()) return
    val go = LocalGo.current
    val door = LocalDoor.current
    Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Words(stringResource(R.string.next_to_pay), 17, 800, modifier = Modifier.weight(1f).semantics { heading() }, line = 24)
        Box(Modifier.clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button) { go(Place.Main(Tab.BILLS)) }.heightIn(44.dp).padding(horizontal = 8.dp), Alignment.Center) { Words(stringResource(R.string.all_bills), 14, 700, shades.word, lines = 1) }
    }
    for (bill in next) Item(bill.name, whenDue(bill), Money.amount(bill.amount), Modifier.padding(bottom = 6.dp), { door.bill = bill.key; go(Place.Main(Tab.BILLS)) }) { Sign(icon(bill), 22, shades.word) }
}

/** What is on the card. Cash that nobody ever counted is unknown, not zero. */
internal fun Held.figure(counted: Boolean): BigDecimal? = amount.takeIf { !hidden }?.takeIf { counted || place != Held.Place.CASH || it.signum() != 0 }

@Composable
internal fun Open(card: Held, least: Dp, counted: Boolean, acts: List<Act>) = CardFace(card.name, when (card.place) { Held.Place.BANK -> Icons.bank; Held.Place.CARD -> Icons.wallet; Held.Place.CASH -> Icons.cash; Held.Place.SAVINGS -> Icons.category("Savings") }, card.figure(counted), about(card, counted), acts, least, more = itsPage(card)) {
    if (card.currency.isNotEmpty()) Words(card.currency, 14, 800, shades.front.sub, lines = 1)
    if (card.digits.isNotEmpty()) { val ends = stringResource(R.string.ends_in, card.digits); Words("•• ${card.digits}", 14, 700, shades.front.sub, Modifier.semantics { contentDescription = ends }, lines = 1, tight = 4f) }
}

/** Everything about this account, on a page of its own. */
@Composable
private fun itsPage(card: Held): Act? {
    val go = LocalGo.current
    val place = when (card.place) { Held.Place.BANK -> card.id?.let { Place.Bank(it) }; Held.Place.CARD -> card.id?.let { Place.Card(it) }; Held.Place.SAVINGS -> card.id?.let { Place.Bank(it) } ?: Place.Life; Held.Place.CASH -> null } ?: return null
    return Act(stringResource(R.string.open_it, card.name)) { go(place) }
}

/** One line under the amount: what is left of what, and when it was checked. [counted]: the cash was, at least once. */
@Composable
private fun about(card: Held, counted: Boolean): String {
    val checked = card.checked?.let { stringResource(R.string.checked, near(it)) }
    val worth = if (card.hidden) stringResource(R.string.hidden) else if (card.currency.isEmpty()) null else if (card.inMain == null) stringResource(R.string.no_rate_yet) else worth(card.currency, card.inMain)
    val apart = if (card.counts) null else stringResource(R.string.not_in_free)
    return when (card.place) {
        Held.Place.CARD -> listOfNotNull(card.limit?.let { if (card.amount.signum() < 0) stringResource(R.string.over_limit_of, Money.amount(it, 0)) else stringResource(R.string.left_of, Money.amount(it, 0)) }, card.due?.let { stringResource(R.string.due_on_card, Money.amount(it)) } ?: checked).joinToString(". ")
        Held.Place.BANK -> listOfNotNull(worth, apart, checked ?: stringResource(R.string.not_checked)).joinToString(". ")
        Held.Place.CASH -> stringResource(if (counted) R.string.by_last_count else R.string.cash_not_counted)
        Held.Place.SAVINGS -> if (card.id == null) stringResource(R.string.kept_apart) else listOfNotNull(worth, apart ?: checked).joinToString(". ")
    }
}

/** What can be done with this card. */
@Composable
internal fun acts(card: Held, d: Dashboard, onAsk: (String) -> Unit): List<Act> {
    val spend = R.string.spend to SPEND
    return when (card.place) {
        Held.Place.BANK -> listOfNotNull(spend, R.string.new_balance to BALANCE, (R.string.pay_a_card to PAY).takeIf { card.currency.isEmpty() && d.cards.any { !it.unused } }).let { if (card.currency.isEmpty()) it else it - spend }
        Held.Place.CARD -> listOf(spend, R.string.pay_the_card to PAY, R.string.update to UPDATE)
        Held.Place.CASH -> listOf(spend, R.string.received_cash to RECEIVED, R.string.count_cash to COUNT)
        Held.Place.SAVINGS -> listOf(R.string.new_balance to BALANCE)
    }.map { (name, what) -> Act(stringResource(name)) { onAsk(what) } }
}

/** The card that was taken out, once it has arrived: what is said under it changes then, not while the cards are moving. */
@Composable
private fun landed(out: Held?): Held? {
    val pace = LocalPace.current
    var there by remember { mutableStateOf(out) }
    LaunchedEffect(out) {
        val before = there
        if (out == null) { delay((500 * pace.scaleFactor).toLong()); there = null }
        else { if (before != null && before.key != out.key) delay((350 * pace.scaleFactor).toLong()); there = out }
    }
    return there ?: out
}

/** The newest movements of the card that was taken out, and what still waits to be sent. */
@Composable
private fun Moves(unsent: List<Waiting>, spent: List<Spent>, onAll: () -> Unit) = Column(Modifier.fillMaxWidth()) {
    val label = stringResource(R.string.all_this_month)
    Words(stringResource(if (unsent.isEmpty() && spent.isEmpty()) R.string.no_moves else R.string.this_month), 15, 700, if (unsent.isEmpty() && spent.isEmpty()) shades.sub else Color.Unspecified, Modifier.padding(start = 4.dp, bottom = 6.dp), line = 21)
    for (change in unsent.take(2)) Item(change.title, stringResource(R.string.not_sent), modifier = Modifier.padding(bottom = 6.dp), onClick = onAll) { Sign(Icons.clock, 22, shades.word) }
    for (move in spent.take(3 - unsent.size.coerceAtMost(2))) Item(move.label, near(move.day).replaceFirstChar(Char::uppercase), signed(move), Modifier.padding(bottom = 6.dp), onAll) { Sign(Icons.category(move.category), 22, shades.word) }
    if (spent.size + unsent.size > 3) Box(Modifier.clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onAll).heightIn(44.dp).padding(horizontal = 8.dp), Alignment.CenterStart) { Words(label, 14, 700, shades.word, lines = 1) }
}

/** −125.00 for something bought, +125.00 for money back. */
fun signed(spent: Spent): String = (if (spent.refund) "+" else Money.MINUS.toString()) + Money.amount(spent.amount.abs())

@Composable
private fun FirstBank(onAdd: () -> Unit) = Panel(Modifier.fillMaxWidth()) {
    Words(stringResource(R.string.your_bank), 18, 800, tight = -1f)
    Words(stringResource(R.string.your_bank_text), 15, 500, shades.sub, line = 21)
    Gap(12)
    MainButton(stringResource(R.string.add_it), onAdd, high = 50.dp)
}

/** Everything the person should look at, in the server's own words. One that has a page leads there. */
@Composable
private fun Notes(notes: List<Attention>, onClose: () -> Unit) = Sheet(onClose, stringResource(R.string.needs_a_look)) {
    val go = LocalGo.current
    for (note in notes) {
        val place = lead(note.href)
        Panel(Modifier.fillMaxWidth(), onClick = place?.let { { onClose(); go(it) } }) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) { Words(note.title, 16, 700, modifier = Modifier.weight(1f), line = 22); if (place != null) Sign(Icons.right, 18, shades.sub) }
            if (note.text.isNotEmpty()) Words(note.text, 15, 500, shades.sub, line = 21)
        }
        Gap(8)
    }
}

/** What was spent from one card, or in one category, this month. A tap on one shows what it counts as, where that can be changed. */
@Composable
fun Movements(title: String, moves: List<Spent>, onClose: () -> Unit, sub: String = stringResource(R.string.this_month), unsent: List<Waiting> = emptyList(), none: String = stringResource(R.string.no_moves)) = Sheet(onClose, title, sub) {
    var open by rememberSaveable { mutableStateOf<Int?>(null) }
    for (change in unsent) Item(change.title, stringResource(R.string.not_sent), modifier = Modifier.padding(bottom = 6.dp)) { Sign(Icons.clock, 22, shades.word) }
    if (moves.isEmpty() && unsent.isEmpty()) Words(none, 16, 500, shades.sub, line = 23)
    var day: LocalDate? = null
    for (move in moves) {
        if (move.day != day) { day = move.day; Words(near(day).replaceFirstChar(Char::uppercase), 14, 700, shades.sub, Modifier.padding(start = 4.dp, top = 10.dp, bottom = 6.dp)) }
        Item(move.label, listOf(categoryName(move.category), move.account, move.note).filter { it.isNotEmpty() && it != move.label && it != title }.joinToString(", "), signed(move), Modifier.padding(bottom = 6.dp), move.id?.let { { open = it } }) { Sign(Icons.category(move.category), 22, shades.word) }
    }
    moves.find { it.id == open && open != null }?.let { SpentSheet(it) { open = null } }
}

/** "How it adds up", with the web page's own sentences: what there is, what is still to pay, and what is left. */
@Composable
private fun HowItAddsUp(free: BigDecimal, b: Breakdown, coming: Coming, onClose: () -> Unit) = Sheet(onClose, stringResource(R.string.how_it_adds_up)) {
    fun BigDecimal?.some() = this != null && signum() != 0
    val pay = b.paycheck
    if (pay.amount.some()) {
        val (amount, day) = Money.egp(pay.amount!!) to pay.date?.let { days.short(it) }
        Words(when {
            pay.count > 1 && day != null -> stringResource(R.string.paychecks_first, pay.count, amount, day)
            pay.count > 1 -> stringResource(R.string.paychecks, pay.count, amount)
            day != null -> stringResource(R.string.paycheck_on, amount, day)
            else -> stringResource(R.string.paycheck, amount)
        }, 15, 500, shades.sub, line = 22)
        Gap(14)
    }
    Part(stringResource(R.string.you_have), Money.egp(b.have.total)) {
        b.have.banks.forEach { Fact(it.name, Money.amount(it.amount)) }
        if (b.have.cash.some()) Fact(stringResource(R.string.cash), Money.amount(b.have.cash!!))
        b.have.peopleNet?.takeIf { it.signum() != 0 }?.let { Fact(stringResource(if (it.signum() > 0) R.string.owed_to_you else R.string.you_owe_people), Money.amount(it)) }
    }
    Gap(10)
    val t = b.toPay
    Part(stringResource(R.string.still_to_pay), Money.egp(t.total)) {
        t.budget.forEach { Fact(categoryName(it.category), Money.amount(it.amount)) }
        if (t.installmentsTotal.some()) Fact(stringResource(R.string.installments), Money.amount(t.installmentsTotal!!), t.installments.joinToString(", ") { it.name })
        if (t.loansTotal.some()) Fact(stringResource(R.string.loan_payments), Money.amount(t.loansTotal!!), t.loans.joinToString(", ") { it.name })
        if (t.donation.some()) Fact(stringResource(R.string.donation), Money.amount(t.donation!!))
        t.cardOwed?.takeIf { it.signum() != 0 }?.let { if (it.signum() > 0) Fact(stringResource(R.string.card_statements), Money.amount(it), stringResource(R.string.card_statements_what)) else Fact(stringResource(R.string.card_credit), Money.amount(it)) }
        if (t.total.signum() == 0 && t.budget.isEmpty()) Words(stringResource(R.string.nothing_to_pay), 15, 500, shades.sub)
    }
    if (t.cardHeld.isNotEmpty()) {
        Gap(10)
        Part(stringResource(R.string.next_paycheck), "") {
            t.cardHeld.forEach { h -> Fact(stringResource(R.string.card_bill, h.card), Money.amount(h.amount), h.statementDate?.let { stringResource(R.string.statement_on, days.short(it)) }.orEmpty()) }
            Words(stringResource(R.string.counts_later, t.cardHeld.mapNotNull { it.heldUntil }.distinct().joinToString(" / ") { days.short(it) }), 13, 500, shades.sub, Modifier.padding(top = 6.dp), line = 18)
        }
    }
    Gap(14)
    Panel(Modifier.fillMaxWidth()) {
        Words(stringResource(if (free.signum() >= 0) R.string.enjoy_the_rest else R.string.short_by), 15, 600, shades.sub)
        Figure(free.abs(), 34, 18, color = shades.left(free), tight = -3f)
        if (free.signum() >= 0) Words(stringResource(R.string.taken_care_of), 14, 500, shades.sub, line = 20)
    }
    if (coming.by != null) { Title(stringResource(R.string.coming_in)); ComingIn(coming) { FreeThen(coming) } }
    Gap(8)
}

@Composable
private fun Part(title: String, total: String, lines: @Composable ColumnScope.() -> Unit) = Panel(Modifier.fillMaxWidth()) {
    Beside({ if (total.isNotEmpty()) Words(total, 16, 800, line = 22, lines = 1) }, Modifier.fillMaxWidth().padding(bottom = 4.dp)) { Words(title, 16, 800, modifier = Modifier.semantics { heading() }, line = 22) }
    lines()
}

