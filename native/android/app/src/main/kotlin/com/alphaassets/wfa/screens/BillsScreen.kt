package com.alphaassets.wfa.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Accepts
import com.alphaassets.core.Added
import com.alphaassets.core.Budget
import com.alphaassets.core.Dashboard
import com.alphaassets.core.Due
import com.alphaassets.core.Failure
import com.alphaassets.core.Loans
import com.alphaassets.core.Money
import com.alphaassets.core.Spending
import com.alphaassets.core.Waiting
import com.alphaassets.core.bills
import com.alphaassets.core.body
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Chip
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Problem
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.Toggle
import com.alphaassets.wfa.design.ToggleRow
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.rememberSum
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive

private val KINDS = listOf(Due.BUDGET to R.string.budget, Due.LOAN to R.string.loans, Due.INSTALLMENT to R.string.installments, Due.CARD to R.string.cards, Due.DONATION to R.string.donation)
private val CHECK = Regex("/api/budget/(\\d+)/check")

/** Every bill of the month as a tile with a switch. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BillsScreen() {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val work = LocalWork.current
    val res = LocalResources.current
    val dashboard = known<Dashboard>("/api/dashboard")
    val budget = known<Budget>("/api/budget")
    val waiting by wallet.waiting.collectAsStateWithLifecycle()
    var kind by rememberSaveable { mutableStateOf("") }
    var asked by rememberSaveable { mutableStateOf("") }
    /** Switched and sent, but the lists on the screen are still the ones from before. */
    var sent by remember { mutableStateOf(emptyMap<Int, Boolean>()) }
    LaunchedEffect(budget.value) { sent = sent.filter { (id, to) -> budget.value?.items?.find { it.id == id }?.isChecked != to } }
    val onTheWay = waiting.filter { it.state == Waiting.State.WAITING }.mapNotNull { change ->
        CHECK.matchEntire(change.path)?.let { it.groupValues[1].toInt() to ((Json.parseToJsonElement(change.body) as JsonObject)["to"]?.jsonPrimitive?.booleanOrNull == true) }
    }.toMap()

    fun tick(bill: Due, to: Boolean, undo: Boolean = false) {
        work.launch {
            try {
                val added = wallet.add(Waiting.BILL, "POST", "/api/budget/${bill.id}/check", body("to" to to), bill.name, res.getString(if (to) R.string.marked_paid else R.string.marked_unpaid))
                if (added is Added.NeedsYou) { voice.say(added.change.refusal); wallet.remove(added.change); return@launch }
                if (added is Added.Sent) sent = sent + (bill.id!! to to)
                if (!undo) voice.say(res.getString(if (to) R.string.is_paid else R.string.is_unpaid, bill.name), res.getString(R.string.undo)) { tick(bill, !to, undo = true) }
            } catch (e: Failure) { voice.say(e.sentence(res)) }
        }
    }

    val d = dashboard.value
    val moods = d?.moods
    val all = if (moods == null) emptyList() else bills(moods.bills, budget.value, sent + onTheWay)
    val shown = all.filter { kind.isEmpty() || it.kind == kind }
    var pulling by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val pull = rememberPullToRefreshState()
    PullToRefreshBox(pulling, { scope.launch { pulling = true; wallet.send(atOnce = true); wallet.page<Dashboard>("/api/dashboard").refresh(); wallet.page<Budget>("/api/budget").refresh(); pulling = false } }, state = pull,
        indicator = { PullToRefreshDefaults.Indicator(pull, pulling, Modifier.align(Alignment.TopCenter).statusBarsPadding(), containerColor = shades.up, color = shades.ink) }) {
        val one = LocalDensity.current.fontScale > 1.5f
        LazyVerticalStaggeredGrid(StaggeredGridCells.Fixed(if (one) 1 else 2), Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = barRoom()),
            verticalItemSpacing = 8.dp, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item("head", span = StaggeredGridItemSpan.FullLine) {
                Column {
                    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 10.dp), Arrangement.spacedBy(12.dp), Alignment.Bottom) {
                        Words(stringResource(R.string.bills), 30, 800, modifier = Modifier.weight(1f).semantics { heading() }, tight = -3f, line = 38)
                        if (moods != null) Words(Money.amount(d.discBreakdown.toPay.total), 24, 800, tight = -2f, line = 34, lines = 1)
                    }
                    if (moods != null) Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), Arrangement.spacedBy(12.dp)) {
                        val count = moods.bills.count
                        Words(if (count > 0) pluralStringResource(R.plurals.budget_finished, count, moods.bills.done, count) else "", 14, 600, shades.sub, Modifier.weight(1f), line = 19)
                        Words(stringResource(R.string.still_to_pay_small), 14, 600, shades.sub, line = 19)
                    }
                    if (d == null) Nothing(dashboard) else if (moods == null) { Gap(20); Words(stringResource(R.string.bills_unknown), 16, 500, shades.sub, line = 23) }
                    val present = KINDS.filter { (k, _) -> all.any { it.kind == k } }
                    if (present.size > 1) Row(Modifier.padding(top = 12.dp).fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                        Chip(stringResource(R.string.all_count, all.size), kind.isEmpty(), { kind = "" })
                        present.forEach { (k, name) -> Chip(stringResource(name), kind == k, { kind = k }) }
                    }
                    if (moods != null && all.isEmpty()) { Gap(20); Words(stringResource(if (budget.value?.items.isNullOrEmpty()) R.string.no_bills_ever else R.string.no_bills), 16, 500, shades.sub, line = 23) }
                    Gap(4)
                }
            }
            items(shown, key = { it.key }) { bill ->
                Tile(bill, bill.kind == Due.BUDGET && bill.id in onTheWay, Modifier.animateItem(), { asked = bill.key }) { to -> if (bill.kind == Due.BUDGET) tick(bill, to) else asked = bill.key }
            }
        }
    }
    all.find { it.key == asked }?.let { bill ->
        val close = { asked = "" }
        when (bill.kind) {
            Due.BUDGET -> BudgetBill(bill, close) { tick(bill, it) }
            Due.LOAN -> PayLoan(bill, close)
            Due.CARD -> d?.let { PayCard(it, bill.id, close) }
            else -> PaySimple(bill, close)
        }
    }
}

fun icon(bill: Due): ImageVector = when (bill.kind) { Due.LOAN -> Icons.loan; Due.INSTALLMENT -> Icons.installment; Due.CARD -> Icons.wallet; Due.DONATION -> Icons.donation; else -> Icons.category(bill.category) }

/** When it is due, and what else there is to know. */
@Composable
private fun words(bill: Due): String = listOfNotNull(
    when {
        bill.done -> stringResource(R.string.paid)
        bill.due != null -> if (bill.overdue) stringResource(R.string.was_due, days.due(bill.due!!)) else days.due(bill.due!!)
        bill.closes != null -> stringResource(R.string.next_statement, days.due(bill.closes!!))
        else -> stringResource(R.string.any_day)
    },
    if (!bill.done && bill.paid != null && bill.total != null) stringResource(R.string.part_paid, Money.amount(bill.paid!!), Money.amount(bill.total!!)) else null,
    if (!bill.done && !bill.covered) stringResource(R.string.not_covered) else null).joinToString("\n")

@Composable
private fun Tile(bill: Due, waits: Boolean, modifier: Modifier, onOpen: () -> Unit, onSwitch: (Boolean) -> Unit) = Box(modifier.clip(RoundedCornerShape(18.dp)).background(shades.panel).clickable(role = Role.Button, onClick = onOpen).fillMaxWidth().heightIn(122.dp)) {
    Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 12.dp)) {
        Sign(icon(bill), 24, shades.word)
        Gap(10)
        Words(bill.name, 15, 700, line = 20, lines = 2)
        Words(words(bill), 13, 500, shades.sub, line = 18)
        if (waits) Words(stringResource(R.string.not_sent), 13, 700, shades.word, line = 18)
        Gap(2)
        Words(Money.amount(bill.amount), 18, 800, if (bill.done) shades.sub else shades.ink, tight = -1f, line = 24, lines = 1)
    }
    Toggle(bill.done, onSwitch, stringResource(R.string.paid_switch, bill.name), Modifier.align(Alignment.TopEnd).offset((-4).dp, 2.dp), track = shades.up)
}

/** A budget item: paid in full, or a part of it. */
@Composable
private fun BudgetBill(bill: Due, onClose: () -> Unit, onTick: (Boolean) -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val doing = rememberDoing()
    var part by rememberSaveable { mutableStateOf(false) }
    if (part) {
        val sum = rememberSum(accepts = Accepts(min = BigDecimal("0.01"), max = bill.amount))
        val saved = stringResource(R.string.part_saved, bill.name)
        val left = sum.value.ready()?.let { stringResource(R.string.leaves_to_pay, Money.egp(bill.amount - it)) } ?: sum.value.value?.takeIf { it > bill.amount }?.let { stringResource(R.string.no_more_than, Money.egp(bill.amount)) }.orEmpty()
        return AmountSheet(stringResource(R.string.pay_part), bill.name, sum, stringResource(R.string.save), doing, onClose, left) { amount ->
            doing.go({ wallet.change("POST", "/api/budget/${bill.id}/pay", body("amount" to amount)) }) { voice.say(saved); onClose() }
        }
    }
    Sheet(onClose, bill.name, listOf(bill.category, words(bill).replace("\n", ", ")).filter { it.isNotEmpty() }.joinToString(", ")) {
        Words(Money.egp(bill.amount), 30, 800, tight = -3f, line = 38)
        Gap(16)
        if (bill.done) MainButton(stringResource(R.string.not_paid_after_all), { onTick(false); onClose() })
        else {
            MainButton(stringResource(R.string.i_paid_it), { onTick(true); onClose() })
            Gap(8)
            QuietButton(stringResource(R.string.pay_part), { part = true }, Modifier.fillMaxWidth())
        }
    }
}

/** This month's payment of a loan. */
@Composable
private fun PayLoan(bill: Due, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val doing = rememberDoing()
    val loans = known<Loans>("/api/loans")
    val banks = known<Spending>("/api/spending").value?.banks.orEmpty()
    val loan = loans.value?.summary?.loans?.find { it.id == bill.id }
    val sum = rememberSum(bill.amount, Accepts(min = BigDecimal("0.01")))
    var bankId by rememberSaveable { mutableStateOf<Int?>(null) }
    var lower by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var day by rememberSaveable { mutableStateOf(wallet.today()) }
    var dating by remember { mutableStateOf(false) }
    LaunchedEffect(loan?.accountId, banks.size) { if (bankId == null) bankId = loan?.accountId?.takeIf { id -> banks.any { it.id == id } } ?: banks.singleOrNull()?.id }
    val bank = banks.find { it.id == bankId }
    val takeOff = lower ?: (bank?.sms == false)
    val amount = sum.value.value
    val line = when {
        bank == null -> stringResource(R.string.choose_bank)
        lower == null && bank.sms -> stringResource(R.string.bank_does_it, bank.name)
        takeOff && amount != null -> stringResource(R.string.after_payment, bank.name, Money.egp(bank.balance - amount))
        else -> stringResource(R.string.bank_stays, bank.name)
    }
    val saved = stringResource(R.string.recorded)
    AmountSheet(stringResource(R.string.payment_of, bill.name), words(bill), sum, stringResource(R.string.record), doing, onClose, line, enabled = bank != null, small = true, extras = {
        if (banks.size > 1) Choices(stringResource(R.string.paid_from), banks.map { it.id to it.name }, bankId, row = true) { bankId = it; lower = null }
        if (bank != null) ToggleRow(stringResource(R.string.take_it_off, bank.name), takeOff, { lower = it })
        QuietButton(dayName(day), { dating = true }, Modifier.fillMaxWidth(), Icons.clock, high = 46.dp); Gap(12)
    }) { paid ->
        doing.go({ wallet.change("POST", "/api/loans/${bill.id}/pay", body("kind" to "due", "amount" to paid, "day" to day, "account_id" to bankId, "lower_bank" to takeOff)) }) { voice.say(saved); onClose() }
    }
    if (dating) DaySheet(day, { dating = false }) { day = it }
}

/** An installment's month and what is left of the donation: the server knows the amount, it only needs a yes. */
@Composable
private fun PaySimple(bill: Due, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val doing = rememberDoing()
    val online by wallet.online.collectAsStateWithLifecycle()
    val donation = bill.kind == Due.DONATION
    val saved = stringResource(if (donation) R.string.donation_saved else R.string.is_paid, bill.name)
    Sheet(onClose, bill.name, stringResource(if (donation) R.string.donation_text else R.string.installment_text)) {
        Words(Money.egp(bill.amount), 30, 800, tight = -3f, line = 38)
        Gap(14)
        Problem(doing.problem)
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub)
        Gap(10)
        MainButton(stringResource(if (donation) R.string.i_gave_it else R.string.i_paid_it), {
            doing.go({ wallet.change("POST", if (donation) "/api/budget/donation/pay" else "/api/installments/${bill.id}/pay-month") }) { voice.say(saved); onClose() }
        }, enabled = online, busy = doing.busy)
    }
}
