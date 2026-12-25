package com.alphaassets.wfa.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.alphaassets.core.Category
import com.alphaassets.core.Converted
import com.alphaassets.core.Dashboard
import com.alphaassets.core.Held
import com.alphaassets.core.Money
import com.alphaassets.core.Paths
import com.alphaassets.core.Rates
import com.alphaassets.core.Spending
import com.alphaassets.core.Sum
import com.alphaassets.core.Waiting
import com.alphaassets.core.body
import com.alphaassets.core.held
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Beside
import com.alphaassets.wfa.design.Busy
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.Toggle
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.fit
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal
import kotlin.math.absoluteValue

/** What was bought, and with which card. */
@Composable
fun AddSpending(from: String, onClose: () -> Unit) {
    val shown = known<Dashboard>(Paths.DASHBOARD)
    // The cards are read from the phone first, a blink. Starting with fewer of them could leave the entry on the wrong one.
    if (shown.value == null && shown.failure == null) Busy(Modifier.background(shades.bg)) else Purchase(shown.value, from, onClose)
}

/** The card a purchase is paid from is swiped to, not chosen from a list. */
@Composable
private fun Purchase(dashboard: Dashboard?, from: String, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val go = LocalGo.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val spending = known<Spending>(Paths.SPENDING).value
    val (cash, saved) = stringResource(R.string.cash) to stringResource(R.string.savings)
    val cards = remember(dashboard, cash) {
        dashboard?.held(cash, saved)?.filter { it.place != Held.Place.SAVINGS && it.currency.isEmpty() }?.asReversed() ?: listOf(Held(Held.Place.CASH, null, cash, BigDecimal.ZERO))
    }
    /** Kept by its name, not by its place in the row: after the app was closed in between, the row may have changed. */
    var chosen by rememberSaveable { mutableStateOf(from.ifEmpty { wallet.settings.value.lastPaidFrom }) }
    val size by rememberUpdatedState(cards.size)
    val pager = remember { PagerState(cards.indexOfFirst { it.key == chosen }.coerceAtLeast(0)) { size } }
    LaunchedEffect(pager.settledPage, cards) { cards.getOrNull(pager.settledPage)?.let { chosen = it.key } }
    val entry = rememberEntry()
    var category by rememberSaveable { mutableStateOf("") }
    var lower by rememberSaveable(chosen) { mutableStateOf<Boolean?>(null) }
    val card = cards[pager.currentPage.coerceAtMost(cards.lastIndex)]
    val bank = spending?.banks?.find { it.id == card.id }.takeIf { card.place == Held.Place.BANK }
    /** A bank that sends messages takes its money off by itself; the others only when the person leaves this on. */
    val takeOff = card.place == Held.Place.BANK && (lower ?: (bank?.sms == false))
    var converting by rememberSaveable { mutableStateOf(false) }
    /** What was paid in another currency, and the card it was worked out for: another one may take another fee. */
    var foreign by remember { mutableStateOf<Pair<Converted, String>?>(null) }

    Adding(stringResource(R.string.add_spending), Place.Add(), entry, onClose, hint = if (cards.size > 1) stringResource(R.string.swipe_to_change) else "", limit = 300, extra = Option(stringResource(R.string.paid_in_other), Icons.globe) { converting = true }, said = {
        if (card.place == Held.Place.CASH) voice.say(res.getString(R.string.saved_recount), res.getString(R.string.count_cash)) { go(Place.Count) } else voice.say(res.getString(R.string.saved))
    }, add = { amount ->
        val (day, note) = entry.day.value to entry.note.value
        wallet.set { it.copy(lastPaidFrom = card.key) }
        val title = res.getString(R.string.entry_title, note.ifEmpty { res.called(category) }.ifEmpty { res.getString(R.string.spending) }, Money.egp(amount))
        if (card.place == Held.Place.CARD) {
            val words = note.ifEmpty { category }.ifEmpty { res.getString(R.string.card_purchase) }
            wallet.add(Waiting.SPENDING, "POST", "/api/cc/transaction", body("card_id" to card.id, "amount" to amount, "type" to "Debit", "description" to words, "date" to day), title, card.name, category)
        } else {
            val fromCash = card.place == Held.Place.CASH
            wallet.add(Waiting.SPENDING, "POST", Paths.SPENDING, body("source" to if (fromCash) "cash" else "bank", "account_id" to card.id, "amount" to amount, "day" to day, "category" to category,
                "merchant" to note.take(80), "note" to if (note.length > 80) note else "", "take_off" to takeOff), title, card.name)
        }
    }) {
        HorizontalPager(pager, Modifier.fillMaxWidth(), PaddingValues(horizontal = 28.dp), pageSpacing = 10.dp, key = { cards[it].key }) { page ->
            val away = ((pager.currentPage - page) + pager.currentPageOffsetFraction).absoluteValue.coerceIn(0f, 1f)
            Face(cards[page], entry.sum.value, away, if (cards[page].key == card.key) takeOff else null) { lower = it }
        }
        foreign?.takeIf { (_, key) -> key == card.key && entry.sum.value.fresh }?.let { (c) ->
            Words(stringResource(if (c.feeKnown && (c.fee ?: BigDecimal.ZERO).signum() > 0) R.string.foreign_with_fee else R.string.foreign_is, Money.of(c.currency, c.amount), Money.egp(c.total), c.rateDay?.let { days.short(it, wallet.today()) }.orEmpty(), c.sourceName),
                13, 600, shades.sub, Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp), line = 18)
        }
        Gap(fit(8, 12))
        Categories(spending?.categories.orEmpty(), category) { category = if (category == it) "" else it }
    }
    if (converting) AskForeign(stringResource(R.string.paid_in_other), card.name, card.id.takeIf { card.place == Held.Place.CARD }, known<Rates>(Paths.RATES).value?.currencies.orEmpty(), foreign?.first, { converting = false }) {
        foreign = it to card.key
        entry.sum.value = Sum.of(it.total, entry.sum.value.accepts)
    }
}

/** One card to pay with, and the amount on it. [away]: 0 for the one in the middle, 1 for its neighbors. */
@Composable
private fun Face(card: Held, sum: Sum, away: Float, takeOff: Boolean?, onTakeOff: (Boolean) -> Unit) {
    val (front, back) = shades.front to shades.back(1, 5)
    val ink = lerp(front.ink, back.ink, away)
    val sub = lerp(front.sub, back.sub, away)
    val amount = sum.value
    val line = when {
        card.place == Held.Place.CASH -> stringResource(R.string.has_by_count, Money.amount(card.amount))
        card.place == Held.Place.CARD -> if (amount == null) stringResource(R.string.has_left, Money.amount(card.amount)) else stringResource(R.string.has_left_leaves, Money.amount(card.amount), Money.amount(card.amount - amount))
        takeOff == true && amount != null -> stringResource(R.string.has_leaves, Money.amount(card.amount), Money.amount(card.amount - amount))
        else -> stringResource(R.string.has, Money.amount(card.amount))
    }
    AddCard(card.name, when (card.place) { Held.Place.BANK -> Icons.bank; Held.Place.CARD -> Icons.wallet; else -> Icons.cash }, sum, Modifier.graphicsLayer { scaleY = 1f - .136f * away }, lerp(front.bg, back.bg, away), ink, sub) {
        Beside({
            if (takeOff != null && card.place == Held.Place.BANK) Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Words(stringResource(R.string.take_off), 14, 700, ink, Modifier.clearAndSetSemantics { }, line = 19)
                Toggle(takeOff, onTakeOff, stringResource(R.string.take_it_off, card.name), track = front.act, edge = front.sub, knob = front.sub)
            }
        }, Modifier.fillMaxWidth().heightIn(48.dp), middle = true) { Words(line, 14, 600, sub, Modifier.padding(vertical = 6.dp), line = 19) }
    }
}

@Composable
private fun Categories(all: List<Category>, picked: String, onPick: (String) -> Unit) {
    if (all.isEmpty()) return
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        // The app's own names are pairs, "Transport & Fuel": the first half is enough next to its picture.
        items(all, key = { it.name }) { c -> Square(brief(c.name), c.name == picked, { onPick(c.name) }, categoryName(c.name)) { Sign(Icons.category(c.name), 26, it) } }
    }
    Gap(fit(4, 8))
}
