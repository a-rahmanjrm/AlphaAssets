package com.alphaassets.wfa.screens

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Accepts
import com.alphaassets.core.Accounts
import com.alphaassets.core.Banks
import com.alphaassets.core.CardEntry
import com.alphaassets.core.Converted
import com.alphaassets.core.Costs
import com.alphaassets.core.CreditCard
import com.alphaassets.core.Dashboard
import com.alphaassets.core.Money
import com.alphaassets.core.Paths
import com.alphaassets.core.Rates
import com.alphaassets.core.Shown
import com.alphaassets.core.Waiting
import com.alphaassets.core.body
import com.alphaassets.core.held
import com.alphaassets.core.years
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Act
import com.alphaassets.wfa.design.BigCard
import com.alphaassets.wfa.design.Figure
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.Problem
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.rememberSum
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal
import java.time.YearMonth

/** How many transactions stand on the page before the rest is asked for. */
private const val FIRST = 5

/** The credit cards, one at a time: what is left to use, the coming statement, where the used limit went, and what the card can cost. */
@Composable
fun CardPage(id: Int?, onBack: () -> Unit) {
    val go = LocalGo.current
    val online by LocalWallet.current.online.collectAsStateWithLifecycle()
    val shown = known<Accounts>(Paths.ACCOUNTS)
    val cards = shown.value?.cards.orEmpty().filterNot { it.unused }
    var open by rememberSaveable { mutableStateOf(id) }
    val card = cards.find { it.id == open } ?: cards.firstOrNull()
    val names = rememberScrollState()
    if (card != null) return key(card.id) { OneCard(card, cards, shown, names, onBack, { open = it }) { if (cards.size > 1) open = null else onBack() } }
    ListPage(stringResource(R.string.cards), shown, listOf(Paths.ACCOUNTS), onBack) {
        item("empty") { Empty(stringResource(R.string.no_card_here), stringResource(R.string.add_a_card), { go(Place.Account(card = true)) }, online) }
    }
}

@Composable
private fun OneCard(card: CreditCard, cards: List<CreditCard>, shown: Shown<Accounts>, names: ScrollState, onBack: () -> Unit, onOther: (Int) -> Unit, onGone: () -> Unit) {
    val go = LocalGo.current
    val dashboard = known<Dashboard>(Paths.DASHBOARD).value
    val banks = known<Banks>(Paths.BANKS).value
    val entries = known<List<CardEntry>>(Paths.entries(card.id)).value
    val costs = known<Costs>(Paths.costs(card.id)).value
    val rates = known<Rates>(Paths.RATES).value
    val unsent = unsent(Waiting.SPENDING).filter { it.detail == card.name }
    var sheet by rememberSaveable { mutableStateOf("") }
    var all by rememberSaveable { mutableStateOf(false) }
    var entry by remember { mutableStateOf<CardEntry?>(null) }
    ListPage(stringResource(R.string.cards), shown, listOf(Paths.ACCOUNTS, Paths.DASHBOARD, Paths.entries(card.id), Paths.costs(card.id)), onBack, {
        AccountMore(card, listOf(Option(stringResource(R.string.statement_day), Icons.clock) { sheet = "day" })) { sheet = "remove" }
    }) {
        if (cards.size > 1) item("cards") { Strip(cards.map { it.id to it.name }, card.id, scroll = names, onPick = onOther) }
        item("card") {
            BigCard(card.name, Icons.wallet, card.available, stringResource(R.string.left_of, Money.amount(card.creditLimit, 0)) + ". " + stringResource(R.string.percent_used, Money.amount(card.used * BigDecimal(100), 1)), listOf(
                Act(stringResource(R.string.spend)) { go(Place.Add(card.held().key)) }, Act(stringResource(R.string.pay_the_card)) { sheet = "pay" }, Act(stringResource(R.string.update)) { sheet = "update" }), card.used.toFloat())
        }
        if (card.warning.isNotEmpty()) item("warning") { Problem(card.warning, Modifier.padding(top = 4.dp)) }
        item("statement") { Statement(card) { sheet = "day" } }
        item("used") { Used(card) }
        item("transactions") { Title(stringResource(R.string.transactions)) }
        items(unsent, key = { it.key }) { Unsaved(it, Modifier.animateItem()) }
        if (entries?.isEmpty() == true && unsent.isEmpty()) item("no transactions") { Words(stringResource(R.string.no_transactions), 16, 500, shades.sub, Modifier.padding(horizontal = 4.dp), line = 23) }
        items(entries.orEmpty().let { if (all) it else it.take(FIRST) }, key = { it.id }) { one -> Item(name(one), "${near(one.txnDate)}, ${stringResource(if (one.spent) R.string.spent else R.string.paid_back).lowercase()}".replaceFirstChar(Char::uppercase),
            (if (one.spent) "${Money.MINUS}" else "+") + Money.amount(one.amount), Modifier.animateItem(), { entry = one }) }
        if (!all && entries.orEmpty().size > FIRST) item("all") { QuietButton(stringResource(R.string.all_transactions, entries.orEmpty().size), { all = true }, Modifier.fillMaxWidth(), Icons.down) }
        item("costs") { Title(stringResource(R.string.card_costs)); Gap(4); if (costs != null) CanCost(costs) { go(Place.Account(true, card.id)) } }
        if (rates != null) item("foreign") { Foreign(card, rates.currencies) }
        item("this card") { Title(stringResource(R.string.about_this_card)) }
        aboutAccount(card, banks) { go(Place.Account(true, card.id, pick = true)) }
    }
    val close = { sheet = "" }
    when (sheet) {
        "pay" -> dashboard?.let { PayCard(it, card.id, close) }
        "update" -> UpdateCard(card.held(), close)
        "day" -> ChangeDay(card, close)
        "remove" -> Remove(card, close, onGone)
    }
    entry?.let { one ->
        Recorded(name(one), listOfNotNull(one.txnDate?.let(days::full), Money.egp(one.amount)).joinToString(", "), "/api/cc/transaction/${one.id}", stringResource(R.string.undo),
            stringResource(R.string.undo_transaction), stringResource(R.string.undo_transaction_text), stringResource(R.string.transaction_undone), Icons.undo) { entry = null }
    }
}

@Composable
private fun name(entry: CardEntry) = entry.description.ifEmpty { stringResource(if (entry.spent) R.string.purchase else R.string.payment_or_refund) }

@Composable
private fun monthOf(month: YearMonth?): String = month?.let { days.month(it, LocalWallet.current.today()) }.orEmpty()

/** The coming statement: every line that is on it by now, and the day it is made. */
@Composable
private fun Statement(card: CreditCard, onDay: () -> Unit) = Panel(Modifier.fillMaxWidth().padding(top = 4.dp)) {
    Words(stringResource(R.string.expected_statement, cutoff(card)), 14, 600, shades.sub, line = 19)
    Figure(card.statementEstimate, 30, 17, tight = -3f)
    Gap(6)
    val due = card.statementDue
    due.installments.forEach { Fact(it.product, Money.amount(it.amount), stringResource(R.string.month_was_billed, monthOf(it.period))) }
    if (due.spending.signum() > 0) Fact(stringResource(R.string.purchases_on_card), Money.amount(due.spending))
    card.statementInstallments.forEach { Fact(it.product, Money.amount(it.amount), stringResource(R.string.bills_on_day, monthOf(card.statementPeriod))) }
    if (due.installments.isEmpty() && due.spending.signum() <= 0 && card.statementInstallments.isEmpty()) Words(stringResource(R.string.nothing_on_statement), 15, 500, shades.sub, line = 21)
    Gap(8)
    Words(stringResource(R.string.pay_any_day), 13, 500, shades.sub, line = 18)
    Gap(10)
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Words(stringResource(R.string.statement_day), 13, 600, shades.sub, line = 18)
            Words(dayText(card.cutoffDay), 15, 600, line = 21)
        }
        QuietButton(stringResource(R.string.change), onDay, fill = shades.up)
    }
    Words(stringResource(R.string.purchases_today_go, monthOf(card.statementPeriod)), 13, 500, shades.sub, Modifier.padding(top = 6.dp), line = 18)
    if (card.cutoffDay == 0) Words(stringResource(R.string.default_day_text), 13, 600, modifier = Modifier.padding(top = 6.dp), line = 18)
}

/** Where the used limit is: owed now, or blocked for months that come later. */
@Composable
private fun Used(card: CreditCard) = Panel(Modifier.fillMaxWidth().padding(top = 4.dp)) {
    Words(stringResource(R.string.used_limit), 14, 600, shades.sub, line = 19)
    Figure(card.rawOutstanding, 30, 17, tight = -3f)
    Gap(6)
    val credit = card.outstanding.signum() < 0
    Fact(stringResource(R.string.outstanding), if (credit) stringResource(R.string.amount_credit, Money.amount(card.outstanding.negate())) else Money.amount(card.outstanding),
        if (card.credit.signum() > 0) stringResource(R.string.credit_text, Money.egp(card.credit)) else stringResource(R.string.outstanding_text))
    Fact(stringResource(R.string.on_hold), Money.amount(card.amountOnHold), if (card.holdMonthsCount > 0) pluralStringResource(R.plurals.on_hold_text, card.holdMonthsCount, card.holdMonthsCount) else stringResource(R.string.on_hold_none))
}

/** What paying only the smallest amount would mean. All of it is the server's: without the bank's figures there is nothing to say. */
@Composable
private fun CanCost(costs: Costs, onAdd: () -> Unit) = Panel(Modifier.fillMaxWidth()) {
    val online by LocalWallet.current.online.collectAsStateWithLifecycle()
    val only = costs.minimumOnly
    when {
        costs.islamic -> Words(stringResource(R.string.cost_islamic), 15, 500, line = 21)
        costs.balance.signum() <= 0 -> Words(stringResource(R.string.cost_nothing_due), 15, 500, line = 21)
        costs.interestFree -> Words(stringResource(R.string.cost_no_interest), 15, 500, line = 21)
        only == null -> {
            Words(stringResource(R.string.cost_missing, costs.missing.joinToString(", ") { it.lowercase() }), 15, 500, shades.sub, line = 21)
            Gap(10)
            QuietButton(stringResource(R.string.add_them), onAdd, Modifier.fillMaxWidth(), Icons.edit, fill = shades.up, enabled = online)
        }
        else -> {
            Words(stringResource(R.string.cost_minimum, Money.egp(costs.balance)), 15, 600, line = 21)
            Gap(4)
            Fact(stringResource(R.string.minimum_now), Money.amount(only.firstPayment))
            Fact(stringResource(R.string.interest_next), Money.amount(only.firstInterest))
            val months = only.months
            Fact(stringResource(R.string.until_cleared), when {
                only.neverClears -> stringResource(R.string.never_clears)
                months == null -> stringResource(R.string.add_smallest)
                else -> years(months)?.let { stringResource(R.string.years_count, it) } ?: pluralStringResource(R.plurals.months_count, months, months)
            })
            only.totalInterest?.let { Fact(stringResource(R.string.interest_by_then), Money.amount(it), strong = true) }
            Words(stringResource(R.string.cost_estimate), 13, 500, shades.sub, Modifier.padding(top = 4.dp), line = 18)
        }
    }
    Gap(6)
    Fact(stringResource(R.string.late_fee), costs.lateFee?.let(Money::amount) ?: stringResource(R.string.not_known))
    if (!costs.islamic) Words(costs.graceDays?.let { stringResource(R.string.avoid_it_days, Money.plain(it)) } ?: stringResource(R.string.avoid_it), 14, 600, modifier = Modifier.padding(top = 4.dp), line = 20)
}

/** What something in another currency comes to on this card. The server knows the rates, so it needs a connection. */
@Composable
private fun Foreign(card: CreditCard, currencies: List<String>) {
    val wallet = LocalWallet.current
    var asking by rememberSaveable { mutableStateOf(false) }
    var currency by rememberSaveable { mutableStateOf(currencies.find { it == "USD" } ?: currencies.firstOrNull().orEmpty()) }
    var result by remember { mutableStateOf<Converted?>(null) }
    val doing = rememberDoing()
    Panel(Modifier.fillMaxWidth().padding(top = 4.dp), onClick = if (currencies.isEmpty()) null else ({ asking = true })) {
        Words(stringResource(R.string.other_currency), 15, 700, line = 21)
        val r = result
        if (r == null) Words(stringResource(if (currencies.isEmpty()) R.string.no_rates else R.string.other_currency_text), 13, 500, shades.sub, line = 18)
        else {
            Gap(4)
            Fact("${Money.of(r.currency, r.amount)} × ${r.rate.stripTrailingZeros().toPlainString()}", Money.amount(r.egp))
            Fact(if (r.feePercent != null && r.feeKnown) stringResource(R.string.foreign_fee_percent, Money.plain(r.feePercent!!)) else stringResource(R.string.foreign_fee), r.fee?.takeIf { r.feeKnown }?.let(Money::amount) ?: stringResource(R.string.not_known))
            Fact(stringResource(R.string.about_total), Money.egp(r.total), strong = true)
            Words(stringResource(R.string.rate_text, r.rateDay?.let { days.short(it, wallet.today()) }.orEmpty(), r.sourceName), 13, 500, shades.sub, Modifier.padding(top = 4.dp), line = 18)
        }
    }
    if (!asking) return
    val sum = rememberSum(result?.amount, Accepts(min = BigDecimal("0.01")))
    AmountSheet(stringResource(R.string.other_currency), card.name, sum, stringResource(R.string.done), doing, { asking = false; doing.problem = null }, unit = currency, small = true, extras = {
        Choices("", currencies.map { it to it }, currency, row = true) { currency = it }
    }) { amount -> doing.go({ wallet.ask("/api/fx/convert?amount=${amount.toPlainString()}&currency=$currency&card_id=${card.id}").read<Converted>() }) { result = it; asking = false } }
}

/** The day the bank makes this card's statement. */
@Composable
private fun ChangeDay(card: CreditCard, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    var day by rememberSaveable { mutableIntStateOf(card.cutoffDay) }
    OneOf(stringResource(R.string.statement_day), stringResource(R.string.find_statement_day), listOf(0 to stringResource(R.string.usual_day)) + (1..31).map { it to "$it" }, day, onClose, {
        Problem(doing.problem, Modifier.padding(bottom = 10.dp))
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(bottom = 8.dp))
        MainButton(stringResource(R.string.save), {
            doing.go({ wallet.change("PUT", "/api/accounts/${card.id}", body("name" to card.name, "credit_limit" to card.creditLimit, "cutoff_day" to day)) }) { voice.say(res.getString(R.string.statement_day_saved)); onClose() }
        }, enabled = online && day != card.cutoffDay, busy = doing.busy)
    }) { day = it }
}
