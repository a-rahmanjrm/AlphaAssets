package com.alphaassets.wfa.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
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
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.shadow.Shadow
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Attention
import com.alphaassets.core.Breakdown
import com.alphaassets.core.Dashboard
import com.alphaassets.core.Held
import com.alphaassets.core.Money
import com.alphaassets.core.Shown
import com.alphaassets.core.Spending
import com.alphaassets.core.Spent
import com.alphaassets.core.Unread
import com.alphaassets.core.Waiting
import com.alphaassets.core.held
import com.alphaassets.core.of
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.CardShades
import com.alphaassets.wfa.design.Figure
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.IconButton
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Notice
import com.alphaassets.wfa.design.OneLine
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.Problem
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.fit
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal
import kotlinx.coroutines.launch

/** What a tap on a card's button opens. Kept as text, so that it survives turning the phone. */
private const val SPEND = "spend"
private const val BALANCE = "balance"
private const val COUNT = "count"
private const val PAY = "pay"
private const val UPDATE = "update"
private const val MOVES = "moves"
private const val ATTENTION = "attention"
private const val ALERTS = "alerts"
private const val HOW = "how"
private const val FIRST_BANK = "first"

/** The first screen: what is free to spend, what needs a look, and every account as a card of one wallet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WalletScreen(front: String, onFront: (String) -> Unit, onMessages: () -> Unit) {
    val wallet = LocalWallet.current
    val go = LocalGo.current
    val dashboard = known<Dashboard>("/api/dashboard")
    val spending = known<Spending>("/api/spending")
    val unread = known<Unread>("/api/alerts/unread")
    val count by wallet.unread.collectAsStateWithLifecycle()
    val waiting by wallet.waiting.collectAsStateWithLifecycle()
    LaunchedEffect(unread.at) { unread.value?.let { wallet.unread(it.unread) } }
    var sheet by rememberSaveable { mutableStateOf("") }
    var pulling by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val pull = rememberPullToRefreshState()
    PullToRefreshBox(pulling, {
        scope.launch {
            pulling = true
            wallet.send(atOnce = true)
            wallet.page<Dashboard>("/api/dashboard").refresh(); wallet.page<Spending>("/api/spending").refresh()
            pulling = false
        }
    }, state = pull, indicator = { PullToRefreshDefaults.Indicator(pull, pulling, Modifier.align(Alignment.TopCenter).statusBarsPadding(), containerColor = shades.up, color = shades.ink) }) {
        Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Header(dashboard, count ?: unread.value?.unread ?: 0, { sheet = ALERTS }, { go(Place.Menu) })
            val d = dashboard.value
            if (d == null) { Nothing(dashboard); return@Column }
            Free(d) { sheet = HOW }
            val notes = d.moods?.attention.orEmpty() + d.cards.filter { !it.unused && it.warning.isNotEmpty() }.map { Attention("warn", it.name, it.warning) }
            if (notes.isNotEmpty()) { Notice(notes.first().title, Icons.info, { sheet = ATTENTION }, more = notes.size - 1); Gap(8) }
            if (phoneLine().stopped) { Notice(stringResource(R.string.messages_stopped), Icons.phone, { go(Place.Phone) }, loud = notes.isEmpty()); Gap(8) }
            unsentWords()?.let { Notice(it, Icons.clock, { go(Place.Unsent) }, loud = false); Gap(8) }
            if (d.overview.bankSmsWaiting > 0 && notes.isEmpty()) { Notice(pluralStringResource(R.plurals.messages_waiting, d.overview.bankSmsWaiting, d.overview.bankSmsWaiting), Icons.messages, onMessages, loud = false); Gap(8) }
            Gap(fit(0, 4))
            val cards = d.held(stringResource(R.string.cash), stringResource(R.string.savings))
            val open = cards.find { it.key == front } ?: cards.last()
            if (cards.none { it.place == Held.Place.BANK }) { FirstBank { sheet = FIRST_BANK }; Gap(12) }
            Stack(cards, open.key, onFront) { held ->
                Actions(held, d) { what -> when (what) { SPEND -> go(Place.Add(held.key)); COUNT -> go(Place.Count); else -> sheet = "$what ${held.key}" } }
            }
            /** Entries of this database that the server doesn't have yet, by the card they were paid from. */
            fun unsent(card: Held) = waiting.filter { it.kind == Waiting.SPENDING && it.detail == card.name && it.database == wallet.session.value?.database?.id }.asReversed()
            Movement(unsent(open).firstOrNull(), spending.value?.of(open)?.firstOrNull()) { sheet = "$MOVES ${open.key}" }
            Gap(barRoom().value.toInt())

            val about = cards.find { it.key == sheet.substringAfter(' ') }
            val close = { sheet = "" }
            when (sheet.substringBefore(' ')) {
                HOW -> HowItAddsUp(d.disc, d.discBreakdown, close)
                ATTENTION -> Notes(notes, close)
                ALERTS -> Alerts(unread, close)
                MOVES -> about?.let { Movements(it.name, spending.value?.of(it).orEmpty(), close, unsent = unsent(it)) }
                BALANCE -> about?.let { NewBalance(it, close) }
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
    val online by wallet.online.collectAsStateWithLifecycle()
    val stale = shown.failure != null || !online
    val second = when {
        stale && shown.at > 0 -> stringResource(R.string.offline_as_of, moment(shown.at))
        (session?.databases?.size ?: 0) > 1 -> session?.database?.name.orEmpty()
        else -> ""
    }
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = fit(2, 6).dp).heightIn(fit(48, 52).dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Words(days.full(wallet.today()), 16, 700, line = 22)
            if (second.isNotEmpty()) Words(second, 13, 600, shades.sub, line = 18, lines = 1)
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
        Words(stringResource(R.string.free_to_spend), 15, 600, shades.sub, line = 20)
        Figure(d.disc, fit(46, 54), fit(23, 26))
        Gap(fit(4, 6))
        Row(Modifier.fillMaxWidth().height(8.dp).clearAndSetSemantics { }, Arrangement.spacedBy(3.dp)) {
            if (d.disc.signum() > 0) Box(Modifier.weight(d.disc.toFloat()).fillMaxSize().clip(RoundedCornerShape(4.dp)).background(shades.mark))
            if (d.disc.signum() <= 0 || aside.signum() > 0) Box(Modifier.weight(if (d.disc.signum() > 0) aside.toFloat().coerceAtLeast(d.disc.toFloat() * .01f) else 1f).fillMaxSize().clip(RoundedCornerShape(4.dp)).background(shades.rest))
        }
        Gap(fit(5, 7))
        FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Words(stringResource(if (short) R.string.month_short else R.string.month_covered), 14, 600, shades.sub, Modifier.padding(end = 12.dp), line = 19)
            if (aside.signum() > 0) Words(stringResource(R.string.set_aside, Money.amount(aside)), 14, 600, shades.sub, line = 19, lines = 1)
        }
        Gap(fit(8, 12))
    }
}

/** All cards on top of each other, the open one in front. A tap brings a card to the front, and on a low phone the page moves up until its buttons are in sight. */
@Composable
private fun Stack(cards: List<Held>, open: String, onOpen: (String) -> Unit, actions: @Composable (Held) -> Unit) {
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
    Box(Modifier.fillMaxWidth().bringIntoViewRequester(view).height(strip * (order.size - 1) + high)) {
        for (card in cards) key(card.key) {
            val place = order.indexOfFirst { it.key == card.key }
            val front = place == order.lastIndex
            val y by animateDpAsState(strip * place, spring(.86f, 420f), label = "place")
            val tall by animateDpAsState(if (front) high else strip + hidden, spring(.9f, 420f), label = "height")
            val look = if (front) shades.front else shades.back(order.lastIndex - place, order.lastIndex)
            Box(Modifier.offset { IntOffset(0, y.roundToPx()) }.zIndex(place.toFloat()).fillMaxWidth().height(tall).card(look.bg)) {
                AnimatedContent(front, transitionSpec = { fadeIn(tween(180, 60)) togetherWith fadeOut(tween(90)) }, label = "card") { inFront ->
                    if (inFront) Column(Modifier.wrapContentHeight(Alignment.Top, unbounded = true).onSizeChanged { high = with(density) { it.height.toDp() } }) { Open(card, look, least) { actions(card) } }
                    else Strip(card, look, strip) { open(card) }
                }
            }
        }
    }
}

/** A card's own body: rounded, lit along its top edge, with a soft shadow on the card behind it. */
@Composable
fun Modifier.card(fill: Color, round: Dp = 18.dp): Modifier {
    val color by animateColorAsState(fill, tween(260), label = "card")
    val night = shades.night
    val shape = RoundedCornerShape(round)
    return dropShadow(shape, if (night) Shadow(16.dp, Color.Black.copy(alpha = .28f), offset = DpOffset(0.dp, (-8).dp)) else Shadow(12.dp, Color(20, 24, 28).copy(alpha = .10f), offset = DpOffset(0.dp, (-6).dp)))
        .clip(shape).background(color).border(1.dp, Brush.verticalGradient(0f to Color.White.copy(alpha = if (night) .14f else .70f), 1f to Color.Transparent, endY = with(LocalDensity.current) { 14.dp.toPx() }), shape)
}

@Composable
private fun Strip(card: Held, look: CardShades, high: Dp, onClick: () -> Unit) {
    val label = stringResource(R.string.bring_to_front)
    Row(Modifier.fillMaxWidth().clickable(onClickLabel = label, role = Role.Button, onClick = onClick).height(high).padding(horizontal = 18.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Row(Modifier.weight(1f), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Words(card.name, 16, 700, look.ink, Modifier.weight(1f, fill = false), lines = 1)
            if (card.place == Held.Place.CARD && LocalDensity.current.fontScale < 1.4f) Words(stringResource(R.string.left_to_use), 13, 600, look.sub, lines = 1)
        }
        Words(Money.amount(card.amount), 16, 700, look.ink, lines = 1)
    }
}

@Composable
private fun Open(card: Held, look: CardShades, least: Dp, actions: @Composable () -> Unit) = Column(Modifier.fillMaxWidth().heightIn(least).padding(18.dp, fit(12, 16).dp)) {
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Row(Modifier.weight(1f), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Words(card.name, 18, 800, look.ink, Modifier.weight(1f, fill = false).semantics { heading() }, lines = 2, tight = -1f)
            if (card.digits.isNotEmpty()) { val ends = stringResource(R.string.ends_in, card.digits); Words("•• ${card.digits}", 14, 700, look.sub, Modifier.semantics { contentDescription = ends }, lines = 1, tight = 4f) }
        }
        Sign(when (card.place) { Held.Place.BANK -> Icons.bank; Held.Place.CARD -> Icons.wallet; Held.Place.CASH -> Icons.cash; Held.Place.SAVINGS -> Icons.category("Savings") }, 26, look.sub)
    }
    Spacer(Modifier.weight(1f))
    Figure(card.amount, 40, 22, color = look.ink, tight = -3f)
    Words(about(card), 14, 600, look.sub, line = 19)
    Spacer(Modifier.weight(1f))
    Gap(8)
    actions()
}

/** One line under the amount: what is left of what, and when it was checked. */
@Composable
private fun about(card: Held): String {
    val checked = card.checked?.let { stringResource(R.string.checked, near(it)) }
    return when (card.place) {
        Held.Place.CARD -> listOfNotNull(card.limit?.let { stringResource(R.string.left_of, Money.amount(it, 0)) }, card.due?.let { stringResource(R.string.due_on_card, Money.amount(it)) } ?: checked).joinToString(". ")
        Held.Place.BANK -> checked ?: stringResource(R.string.not_checked)
        Held.Place.CASH -> stringResource(R.string.by_last_count)
        Held.Place.SAVINGS -> stringResource(R.string.kept_apart)
    }
}

/** Up to three buttons, for what can be done with this card. */
@Composable
private fun Actions(card: Held, d: Dashboard, onAsk: (String) -> Unit) {
    val spend = R.string.spend to SPEND
    val all = when (card.place) {
        Held.Place.BANK -> listOfNotNull(spend, R.string.new_balance to BALANCE, (R.string.pay_a_card to PAY).takeIf { d.cards.any { !it.unused } })
        Held.Place.CARD -> listOf(spend, R.string.pay_the_card to PAY, R.string.update to UPDATE)
        Held.Place.CASH -> listOf(spend, R.string.count_cash to COUNT)
        Held.Place.SAVINGS -> emptyList()
    }
    if (all.isEmpty()) return
    val look = shades.front
    val big = LocalDensity.current.fontScale
    @Composable fun one(text: Int, what: String, modifier: Modifier) = Box(modifier.heightIn(48.dp).padding(vertical = 2.dp).clip(RoundedCornerShape(13.dp)).background(look.act).clickable(role = Role.Button) { onAsk(what) }.heightIn(44.dp).padding(horizontal = 4.dp), Alignment.Center) {
        // On one line, a little smaller where three of them share a narrow phone. Bigger text may take two lines.
        if (big <= 1.1f) OneLine(stringResource(text), 14, 11, 700, look.ink)
        else Words(stringResource(text), 14, 700, look.ink, align = TextAlign.Center, lines = 2)
    }
    if (big < 1.6f) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) { all.forEach { (text, what) -> one(text, what, Modifier.weight(1f)) } }
    else Column { all.forEach { (text, what) -> one(text, what, Modifier.fillMaxWidth()) } }
}

/** The newest movement of the open card, or the one that still waits to be sent. */
@Composable
private fun Movement(unsent: Waiting?, spent: Spent?, onClick: () -> Unit) {
    if (unsent == null && spent == null) return
    val label = stringResource(R.string.all_this_month)
    Row(Modifier.fillMaxWidth().padding(top = 4.dp).clip(RoundedCornerShape(14.dp)).clickable(onClickLabel = label, role = Role.Button, onClick = onClick).heightIn(48.dp).padding(horizontal = 6.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        if (unsent != null) {
            Sign(Icons.clock, 18, shades.word)
            Words(unsent.title, 15, 600, modifier = Modifier.weight(1f), lines = 1)
            Words(stringResource(R.string.not_sent), 15, 600, shades.sub, lines = 1)
        } else if (spent != null) {
            Row(Modifier.weight(1f), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Words(spent.label, 15, 600, modifier = Modifier.weight(1f, fill = false), lines = 1)
                Words(near(spent.day), 15, 600, shades.sub, lines = 1)
            }
            Words(signed(spent), 15, 600, lines = 1)
        }
    }
}

/** −125.00 for something bought, +125.00 for money back. */
fun signed(spent: Spent): String = if (spent.direction == "refund") "+${Money.amount(spent.amount.abs())}" else "${Money.MINUS}${Money.amount(spent.amount.abs())}"

@Composable
private fun FirstBank(onAdd: () -> Unit) = Panel(Modifier.fillMaxWidth()) {
    Words(stringResource(R.string.your_bank), 18, 800, tight = -1f)
    Words(stringResource(R.string.your_bank_text), 15, 500, shades.sub, line = 21)
    Gap(12)
    MainButton(stringResource(R.string.add_it), onAdd, high = 50.dp)
}

/** Everything the person should look at, in the server's own words. */
@Composable
private fun Notes(notes: List<Attention>, onClose: () -> Unit) = Sheet(onClose, stringResource(R.string.needs_a_look)) {
    notes.forEach { Panel(Modifier.fillMaxWidth()) { Words(it.title, 16, 700, line = 22); if (it.text.isNotEmpty()) Words(it.text, 15, 500, shades.sub, line = 21) }; Gap(8) }
}

@Composable
private fun Alerts(shown: Shown<Unread>, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val doing = rememberDoing()
    val all = shown.value?.alerts.orEmpty()
    Sheet(onClose, stringResource(R.string.alerts)) {
        if (all.isEmpty()) Words(stringResource(if (shown.value == null) R.string.loading else R.string.no_alerts), 16, 500, shades.sub, line = 23)
        Problem(doing.problem)
        for (alert in all) key(alert.id) {
            Panel(Modifier.fillMaxWidth()) {
                Words(alert.title, 16, 700, line = 22)
                if (alert.text.isNotEmpty()) Words(alert.text, 15, 500, shades.sub, line = 21)
                Gap(10)
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    Words(near(com.alphaassets.core.Days.read(alert.createdAt)), 13, 600, shades.sub, Modifier.weight(1f))
                    QuietButton(stringResource(R.string.mark_read), { doing.go({ wallet.change("POST", "/api/alerts/${alert.id}/read") }) }, fill = shades.up)
                }
            }
            Gap(8)
        }
        if (all.size > 1) QuietButton(stringResource(R.string.mark_all_read), { doing.go({ wallet.change("POST", "/api/alerts/read-all") }) { onClose() } }, Modifier.fillMaxWidth(), Icons.check)
    }
}

/** What was spent from one card, or in one category, this month. */
@Composable
fun Movements(title: String, moves: List<Spent>, onClose: () -> Unit, sub: String = stringResource(R.string.this_month), unsent: List<Waiting> = emptyList()) = Sheet(onClose, title, sub) {
    for (change in unsent) Row(Modifier.fillMaxWidth().padding(bottom = 6.dp).clip(RoundedCornerShape(16.dp)).background(shades.panel).heightIn(58.dp).padding(14.dp, 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Sign(Icons.clock, 22, shades.word)
        Column(Modifier.weight(1f)) { Words(change.title, 15, 700, line = 20, lines = 2); Words(stringResource(R.string.not_sent), 13, 500, shades.sub, line = 18) }
    }
    if (moves.isEmpty() && unsent.isEmpty()) Words(stringResource(R.string.no_moves), 16, 500, shades.sub, line = 23)
    var day: java.time.LocalDate? = null
    for (move in moves) {
        if (move.day != day) { day = move.day; Words(near(day).replaceFirstChar(Char::uppercase), 14, 700, shades.sub, Modifier.padding(start = 4.dp, top = 10.dp, bottom = 6.dp)) }
        Row(Modifier.fillMaxWidth().padding(bottom = 6.dp).clip(RoundedCornerShape(16.dp)).background(shades.panel).heightIn(58.dp).padding(14.dp, 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Sign(Icons.category(move.category), 22, shades.word)
            Column(Modifier.weight(1f)) {
                Words(move.label, 15, 700, line = 20, lines = 2)
                Words(listOf(move.category, move.account, move.note).filter { it.isNotEmpty() && it != move.label }.joinToString(", "), 13, 500, shades.sub, line = 18, lines = 2)
            }
            Words(signed(move), 15, 700, lines = 1)
        }
    }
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
        b.have.banks.forEach { Line(it.name, Money.amount(it.amount)) }
        if (b.have.cash.some()) Line(stringResource(R.string.cash), Money.amount(b.have.cash!!))
        b.have.peopleNet?.takeIf { it.signum() != 0 }?.let { Line(stringResource(if (it.signum() > 0) R.string.owed_to_you else R.string.you_owe_people), Money.amount(it)) }
    }
    Gap(10)
    val t = b.toPay
    Part(stringResource(R.string.still_to_pay), Money.egp(t.total)) {
        t.budget.forEach { Line(it.category, Money.amount(it.amount)) }
        if (t.installmentsTotal.some()) Line(stringResource(R.string.installments), Money.amount(t.installmentsTotal!!), t.installments.joinToString(", ") { it.name })
        if (t.loansTotal.some()) Line(stringResource(R.string.loan_payments), Money.amount(t.loansTotal!!), t.loans.joinToString(", ") { it.name })
        if (t.donation.some()) Line(stringResource(R.string.donation), Money.amount(t.donation!!))
        t.cardOwed?.takeIf { it.signum() != 0 }?.let { if (it.signum() > 0) Line(stringResource(R.string.card_statements), Money.amount(it), stringResource(R.string.card_statements_what)) else Line(stringResource(R.string.card_credit), Money.amount(it)) }
        if (t.total.signum() == 0 && t.budget.isEmpty()) Words(stringResource(R.string.nothing_to_pay), 15, 500, shades.sub)
    }
    if (t.cardHeld.isNotEmpty()) {
        Gap(10)
        Part(stringResource(R.string.next_paycheck), "") {
            t.cardHeld.forEach { h -> Line(stringResource(R.string.card_bill, h.card), Money.amount(h.amount), h.statementDate?.let { stringResource(R.string.statement_on, days.short(it)) }.orEmpty()) }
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
    Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), Arrangement.spacedBy(10.dp)) { Words(title, 16, 800, modifier = Modifier.weight(1f).semantics { heading() }, line = 22); if (total.isNotEmpty()) Words(total, 16, 800, line = 22) }
    lines()
}

@Composable
private fun Line(name: String, amount: String, small: String = "") = Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).semantics(mergeDescendants = true) { }, Arrangement.spacedBy(12.dp)) {
    Column(Modifier.weight(1f)) { Words(name, 15, 500, line = 20); if (small.isNotEmpty()) Words(small, 13, 500, shades.sub, line = 18) }
    Words(amount, 15, 600, line = 20)
}
