package com.alphaassets.wfa.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Attention
import com.alphaassets.core.Breakdown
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
import com.alphaassets.core.held
import com.alphaassets.core.of
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Act
import com.alphaassets.wfa.design.Beside
import com.alphaassets.wfa.design.CardFace
import com.alphaassets.wfa.design.CardShades
import com.alphaassets.wfa.design.CardShadow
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
import com.alphaassets.wfa.design.cardEdge
import com.alphaassets.wfa.design.fit
import com.alphaassets.wfa.design.movingCard
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal
import java.time.LocalDate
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

/** The first screen: what is free to spend, what needs a look, and every account as a card of one wallet. */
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
    Pull(listOf(Paths.DASHBOARD, Paths.SPENDING, Paths.UNREAD, Paths.SETUP)) {
        Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Header(dashboard, count ?: unread.value?.unread ?: 0, { go(Place.Alerts()) }, { go(Place.Menu) })
            val d = dashboard.value
            if (d == null) { Nothing(dashboard); return@Column }
            Free(d) { sheet = HOW }
            val notes = d.moods?.attention.orEmpty() + d.cards.filter { !it.unused && it.warning.isNotEmpty() }.map { Attention("warn", it.name, it.warning) }
            if (notes.isNotEmpty()) { Notice(notes.first().title, Icons.info, { sheet = ATTENTION }, more = notes.size - 1); Gap(8) }
            if (phoneLine().stopped) { Notice(stringResource(R.string.messages_stopped), Icons.phone, { go(Place.Phone) }, loud = notes.isEmpty()); Gap(8) }
            unsentWords()?.let { Notice(it, Icons.clock, { go(Place.Unsent) }, loud = false); Gap(8) }
            if (visitors.people > 0) { Notice(pluralStringResource(R.plurals.people_waiting, visitors.people, visitors.people), Icons.person, { go(Place.People) }, loud = false); Gap(8) }
            visitors.invites.firstOrNull()?.let { Notice(stringResource(R.string.invite_from, it.fromName, it.workspaceName), Icons.base, { go(Place.Databases) }, loud = false, more = visitors.invites.size - 1); Gap(8) }
            if (d.overview.bankSmsWaiting > 0 && notes.isEmpty()) { Notice(pluralStringResource(R.plurals.messages_waiting, d.overview.bankSmsWaiting, d.overview.bankSmsWaiting), Icons.messages, onMessages, loud = false); Gap(8) }
            Gap(fit(0, 4))
            val cards = d.held(stringResource(R.string.cash), stringResource(R.string.savings))
            val open = cards.find { it.key == front } ?: cards.last()
            // Until the first answer about the steps nothing is asked for, so that one box doesn't turn into another.
            if (steps.value?.show == true) { FirstStepsCard(steps.value!!) { sheet = FIRST_BANK }; Gap(12) }
            else if (cards.none { it.place == Held.Place.BANK } && (steps.value != null || steps.failure != null)) { FirstBank { sheet = FIRST_BANK }; Gap(12) }
            val counted = steps.value?.steps?.any { it.key == "cash" && !it.done } != true
            Stack(cards, open.key, onFront, counted) { held -> acts(held, d) { what -> when (what) { SPEND -> go(Place.Add(held.key)); COUNT -> go(Place.Count); RECEIVED -> go(Place.CashIn); else -> sheet = "$what ${held.key}" } } }
            /** Entries of this database that the server doesn't have yet, by the card they were paid from. */
            fun unsent(card: Held) = entries.filter { it.detail == card.name }
            Movement(unsent(open).firstOrNull(), spending.value?.of(open)?.firstOrNull()) { sheet = "$MOVES ${open.key}" }
            Gap(barRoom().value.toInt())

            val about = cards.find { it.key == sheet.substringAfter(' ') }
            val close = { sheet = "" }
            when (sheet.substringBefore(' ')) {
                HOW -> HowItAddsUp(d.disc, d.discBreakdown, close)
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

/** The day, where the figures come from when that isn't obvious, the alerts, and the menu. */
@Composable
private fun Header(shown: Shown<*>, alerts: Int, onAlerts: () -> Unit, onMenu: () -> Unit) {
    val wallet = LocalWallet.current
    val session by wallet.session.collectAsStateWithLifecycle()
    val old = asOf(shown)
    val second = old ?: session?.takeIf { it.databases.size > 1 }?.database?.name.orEmpty()
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = fit(2, 6).dp).heightIn(fit(48, 52).dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Words(days.full(wallet.today()), 16, 700, line = 22)
            if (second.isNotEmpty()) Words(second, 13, 600, shades.sub, line = 18, lines = if (old != null) 2 else 1)
        }
        IconButton(Icons.bell, if (alerts > 0) pluralStringResource(R.plurals.alerts_unread, alerts, alerts) else stringResource(R.string.alerts), onAlerts, badge = alerts)
        IconButton(Icons.person, stringResource(R.string.menu), onMenu)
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
        Box(Modifier.fillMaxWidth(.6f).height(58.dp).clip(RoundedCornerShape(16.dp)).background(shades.panel)); Gap(20)
        Box(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(shades.panel)); Gap(28)
        repeat(3) { Box(Modifier.fillMaxWidth().height(if (it == 2) 196.dp else 60.dp).clip(RoundedCornerShape(18.dp)).background(shades.panel)); Gap(8) }
    }
}

@Composable
private fun ColumnScope.Free(d: Dashboard, onHow: () -> Unit) {
    val aside = d.discBreakdown.toPay.total.max(BigDecimal.ZERO)
    val short = d.disc.signum() < 0
    val how = stringResource(R.string.how_it_adds_up)
    // Nothing entered yet: that is unknown, not zero, and nothing is "covered" either.
    if (d.disc.signum() == 0 && aside.signum() == 0 && d.discBreakdown.have.total.signum() == 0 && d.banks.all { it.unused }) return Column(Modifier.padding(horizontal = 4.dp)) {
        Words(stringResource(R.string.free_to_spend), 15, 600, shades.sub, line = 20)
        Figure(null, fit(46, 54), fit(23, 26))
        Gap(12)
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(onClickLabel = how, role = Role.Button, onClick = onHow).padding(horizontal = 4.dp)) {
        // Below zero the label says so, and the amount is what is missing (never a bare minus under "Free to spend").
        Words(stringResource(if (short) R.string.short_by_label else R.string.free_to_spend), 15, 600, shades.sub, line = 20)
        Figure(if (short) d.disc.abs() else d.disc, fit(46, 54), fit(23, 26))
        Gap(fit(4, 6))
        Row(Modifier.fillMaxWidth().height(8.dp).clearAndSetSemantics { }, Arrangement.spacedBy(3.dp)) {
            if (d.disc.signum() > 0) Box(Modifier.weight(d.disc.toFloat()).fillMaxSize().clip(RoundedCornerShape(4.dp)).background(shades.mark))
            if (d.disc.signum() <= 0 || aside.signum() > 0) Box(Modifier.weight(if (d.disc.signum() > 0) aside.toFloat().coerceAtLeast(d.disc.toFloat() * .01f) else 1f).fillMaxSize().clip(RoundedCornerShape(4.dp)).background(shades.rest))
        }
        Gap(fit(5, 7))
        FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Words(stringResource(if (short) R.string.month_short else R.string.month_covered), 14, 600, shades.sub, Modifier.padding(end = 12.dp), line = 19)
            if (aside.signum() > 0) Words(stringResource(R.string.set_aside, Money.amount(aside)), 14, 600, shades.sub, line = 19)
        }
        Gap(fit(8, 12))
    }
}

/** All cards on top of each other, the open one in front. A tap brings a card to the front, and on a low phone the page moves up until its buttons are in sight. */
@Composable
private fun Stack(cards: List<Held>, open: String, onOpen: (String) -> Unit, counted: Boolean, acts: @Composable (Held) -> List<Act>) {
    val density = LocalDensity.current
    val strip = with(density) { 22.sp.toDp() } + fit(20, 27).dp              // 49 as designed, 42 on a low phone, more for bigger text
    val hidden = 22.dp
    val least = fit(176, 196).dp
    var high by remember { mutableStateOf(least) }
    val order = cards.filter { it.key != open } + cards.filter { it.key == open }
    val view = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    val under = barRoom()
    fun open(card: Held) {
        onOpen(card.key)
        scope.launch { view.bringIntoView(with(density) { Rect(0f, (strip * (order.size - 1)).toPx(), 1f, (strip * (order.size - 1) + high + under).toPx()) }) }
    }
    // The whole stack glides to its new height, so opening a card never jumps the cards under it.
    // What moves is read only where it is placed or drawn: nothing is built again on the way, which an older phone could not keep up with.
    val stackHeight = animateDpAsState(strip * (order.size - 1) + high, spring(.9f, 420f), label = "stack")
    val edge = cardEdge
    Box(Modifier.fillMaxWidth().bringIntoViewRequester(view).layout { it, room ->
        val all = it.measure(room.copy(minHeight = 0, maxHeight = Constraints.Infinity))
        layout(all.width, stackHeight.value.roundToPx()) { all.place(0, 0) }
    }) {
        for (card in cards) key(card.key) {
            val place = order.indexOfFirst { it.key == card.key }
            val front = place == order.lastIndex
            val y = animateDpAsState(strip * place, spring(.86f, 420f), label = "place")
            val tall = animateDpAsState(if (front) high else strip + hidden, spring(.9f, 420f), label = "height")
            val look = if (front) shades.front else shades.back(order.lastIndex - place, order.lastIndex)
            val fill = animateColorAsState(look.bg, tween(260), label = "card")
            val finger = remember { MutableInteractionSource() }
            Box(Modifier.zIndex(place.toFloat()).graphicsLayer { translationY = y.value.toPx() }.fillMaxWidth()) {
                CardShadow()
                AnimatedContent(front, Modifier.movingCard(fill, tall, if (front) 0.dp else strip + hidden, finger.collectIsPressedAsState(), edge), { (fadeIn(tween(220, 90)) + scaleIn(tween(260), initialScale = .985f)) togetherWith fadeOut(tween(110)) using null }, label = "card") { inFront ->
                    if (inFront) Column(Modifier.onSizeChanged { high = with(density) { it.height.toDp() } }) { Open(card, least, counted, acts(card)) }
                    else Strip(card, look, strip, counted, finger) { open(card) }
                }
            }
        }
    }
}

@Composable
private fun Strip(card: Held, look: CardShades, high: Dp, counted: Boolean, finger: MutableInteractionSource, onClick: () -> Unit) {
    val label = stringResource(R.string.bring_to_front)
    Row(Modifier.fillMaxWidth().clickable(finger, LocalIndication.current, onClickLabel = label, role = Role.Button, onClick = onClick).height(high).padding(horizontal = 18.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Row(Modifier.weight(1f), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            OneLine(card.name, 16, 12, 700, look.ink, Modifier.weight(1f, fill = false), TextAlign.Start)
            if (card.place == Held.Place.CARD && LocalDensity.current.fontScale < 1.4f) Words(stringResource(if (card.amount.signum() < 0) R.string.over_the_limit else R.string.left_to_use), 13, 600, look.sub, lines = 1)
        }
        Words(card.figure(counted)?.let { if (card.currency.isEmpty()) Money.amount(it) else Money.of(card.currency, it) } ?: "–", 16, 700, look.ink, lines = 1)
    }
}

/** What is on the card. Cash that nobody ever counted is unknown, not zero. */
private fun Held.figure(counted: Boolean): BigDecimal? = amount.takeIf { counted || place != Held.Place.CASH || it.signum() != 0 }

@Composable
private fun Open(card: Held, least: Dp, counted: Boolean, acts: List<Act>) = CardFace(card.name, when (card.place) { Held.Place.BANK -> Icons.bank; Held.Place.CARD -> Icons.wallet; Held.Place.CASH -> Icons.cash; Held.Place.SAVINGS -> Icons.category("Savings") }, card.figure(counted), about(card, counted), acts, least, more = itsPage(card)) {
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
    val worth = if (card.currency.isEmpty()) null else if (card.inMain == null) stringResource(R.string.no_rate_yet) else worth(card.currency, card.inMain)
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
private fun acts(card: Held, d: Dashboard, onAsk: (String) -> Unit): List<Act> {
    val spend = R.string.spend to SPEND
    return when (card.place) {
        Held.Place.BANK -> listOfNotNull(spend, R.string.new_balance to BALANCE, (R.string.pay_a_card to PAY).takeIf { card.currency.isEmpty() && d.cards.any { !it.unused } }).let { if (card.currency.isEmpty()) it else it - spend }
        Held.Place.CARD -> listOf(spend, R.string.pay_the_card to PAY, R.string.update to UPDATE)
        Held.Place.CASH -> listOf(spend, R.string.received_cash to RECEIVED, R.string.count_cash to COUNT)
        Held.Place.SAVINGS -> listOf(R.string.new_balance to BALANCE)
    }.map { (name, what) -> Act(stringResource(name)) { onAsk(what) } }
}

/** The newest movement of the open card, or the one that still waits to be sent. */
@Composable
private fun Movement(unsent: Waiting?, spent: Spent?, onClick: () -> Unit) {
    if (unsent == null && spent == null) return
    val label = stringResource(R.string.all_this_month)
    Row(Modifier.fillMaxWidth().padding(top = 4.dp).clip(RoundedCornerShape(14.dp)).clickable(onClickLabel = label, role = Role.Button, onClick = onClick).heightIn(48.dp).padding(horizontal = 6.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        if (unsent != null) {
            Sign(Icons.clock, 18, shades.word)
            OneLine(unsent.title, 15, 12, 600, Color.Unspecified, Modifier.weight(1f), TextAlign.Start)
            Words(stringResource(R.string.not_sent), 15, 600, shades.sub, lines = 1)
        } else if (spent != null) {
            Row(Modifier.weight(1f), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                OneLine(spent.label, 15, 12, 600, Color.Unspecified, Modifier.weight(1f, fill = false), TextAlign.Start)
                Words(near(spent.day), 15, 600, shades.sub, lines = 1)
            }
            Words(signed(spent), 15, 600, lines = 1)
        }
    }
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
private fun HowItAddsUp(free: BigDecimal, b: Breakdown, onClose: () -> Unit) = Sheet(onClose, stringResource(R.string.how_it_adds_up)) {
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
        Figure(free.abs(), 34, 18, tight = -3f)
        if (free.signum() >= 0) Words(stringResource(R.string.taken_care_of), 14, 500, shades.sub, line = 20)
    }
    Gap(8)
}

@Composable
private fun Part(title: String, total: String, lines: @Composable ColumnScope.() -> Unit) = Panel(Modifier.fillMaxWidth()) {
    Beside({ if (total.isNotEmpty()) Words(total, 16, 800, line = 22, lines = 1) }, Modifier.fillMaxWidth().padding(bottom = 4.dp)) { Words(title, 16, 800, modifier = Modifier.semantics { heading() }, line = 22) }
    lines()
}

