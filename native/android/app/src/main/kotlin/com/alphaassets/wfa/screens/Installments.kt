package com.alphaassets.wfa.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Accepts
import com.alphaassets.core.Accounts
import com.alphaassets.core.Budget
import com.alphaassets.core.Days
import com.alphaassets.core.Installment
import com.alphaassets.core.Money
import com.alphaassets.core.Paths
import com.alphaassets.core.body
import com.alphaassets.core.perMonth
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Act
import com.alphaassets.wfa.design.BigCard
import com.alphaassets.wfa.design.Field
import com.alphaassets.wfa.design.Figure
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Page
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.Pick
import com.alphaassets.wfa.design.Problem
import com.alphaassets.wfa.design.Progress
import com.alphaassets.wfa.design.ToggleRow
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal
import java.time.YearMonth

/** What is paid month by month, from a bank or on a card. */
@Composable
fun Installments(onBack: () -> Unit) {
    val go = LocalGo.current
    val shown = known<List<Installment>>(Paths.INSTALLMENTS)
    val period = period()
    val (running, settled) = shown.value.orEmpty().partition { it.active }
    val add = { go(Place.AddPlan) }
    ListPage(stringResource(R.string.installments), shown, listOf(Paths.INSTALLMENTS, Paths.BUDGET), onBack, { Plus(stringResource(R.string.add_installment), add) }) {
        if (shown.value.isNullOrEmpty()) { item("empty") { Empty(stringResource(R.string.no_installments), stringResource(R.string.add_installment), add) }; return@ListPage }
        items(running, key = { it.id }) { One(it, period, Modifier.animateItem()) { go(Place.Plan(it.id)) } }
        if (settled.isNotEmpty()) item("settled") { Title(stringResource(R.string.settled)) }
        items(settled, key = { it.id }) { One(it, period, Modifier.animateItem()) { go(Place.Plan(it.id)) } }
    }
}

/** The month that is being paid now. With a pay day it runs from one paycheck to the next, and the server says which one it is. */
@Composable
private fun period(): YearMonth = known<Budget>(Paths.BUDGET).value?.installmentPeriod ?: YearMonth.from(LocalWallet.current.today())

@Composable
private fun name(month: YearMonth): String = days.month(month, LocalWallet.current.today())

@Composable
private fun One(plan: Installment, period: YearMonth, modifier: Modifier, onOpen: () -> Unit) = Panel(modifier.fillMaxWidth(), onClick = onOpen) {
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Words(plan.product, 16, 700, if (plan.active) shades.ink else shades.sub, Modifier.weight(1f), line = 22, lines = 2)
        Words(stringResource(R.string.a_month, Money.amount(plan.monthlyAmount)), 15, 700, if (plan.active) shades.ink else shades.sub, lines = 1)
    }
    Words(listOf(plan.cardName, if (plan.active) left(plan) else "").filter { it.isNotEmpty() }.joinToString(", "), 13, 500, shades.sub, line = 18)
    if (!plan.active) return@Panel
    Gap(8)
    Progress(plan.done.toFloat() / plan.months)
    Gap(8)
    Words(standing(plan, period), 13, 600, shades.sub, line = 18)
}

@Composable
private fun left(plan: Installment): String = pluralStringResource(R.plurals.months_left, plan.remainingMonths, plan.remainingMonths, plan.months)

/** Where a plan stands this month. A card bills its months by itself and they are paid with its statement. */
@Composable
private fun standing(plan: Installment, period: YearMonth): String {
    val last = plan.lastPaidMonth?.let { name(it) }.orEmpty()
    val next = plan.nextBillingDate?.takeIf { plan.active }?.let { stringResource(R.string.month_bills, plan.nextMonthNo ?: 1, days.short(it, LocalWallet.current.today())) }
    return when {
        !plan.active && (!plan.onCard || plan.billingStage != "billed") -> stringResource(R.string.settled)
        !plan.onCard -> stringResource(if (paid(plan, period)) R.string.month_is_paid else R.string.month_not_paid, name(if (paid(plan, period)) plan.lastPaidMonth!! else period))
        plan.billingStage == "billed" -> stringResource(R.string.month_billed, last)
        plan.billingStage == "paid" -> listOfNotNull(plan.statementPaidOn?.let { stringResource(R.string.month_paid_on, last, near(it)) } ?: stringResource(R.string.month_is_paid, last), next).joinToString(" ")
        else -> next.orEmpty()
    }
}

private fun paid(plan: Installment, period: YearMonth) = plan.lastPaidMonth?.let { it >= period } == true

/** One plan: what it costs a month, how far it is, and what can be done with it. */
@Composable
fun PlanPage(id: Int, onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val today = wallet.today()
    val shown = known<List<Installment>>(Paths.INSTALLMENTS)
    val period = period()
    val doing = rememberDoing()
    var sheet by rememberSaveable { mutableStateOf("") }
    val plan = shown.value?.find { it.id == id }
    val close = { sheet = ""; doing.problem = null }
    fun undo() = doing.go({ wallet.change("POST", "/api/installments/$id/unpay-month") }) { answer ->
        val month = Days.month(answer.json.word("period"))?.let { days.month(it, today) }.orEmpty()
        voice.say(res.getString(if (plan?.onCard == true) R.string.undid_on_card else R.string.undid, month)); close()
    }
    val last = plan?.lastPaidMonth?.let { name(it) }.orEmpty()
    ListPage(plan?.product.orEmpty(), shown, listOf(Paths.INSTALLMENTS, Paths.BUDGET), onBack, {
        if (plan != null) More(plan.product, listOfNotNull(
            Option(stringResource(R.string.undo_month, last), Icons.undo) { sheet = "undo" }.takeIf { plan.canUndo },
            Option(stringResource(R.string.mark_settled), Icons.settle) { sheet = "settle" }.takeIf { plan.active },
            Option(stringResource(R.string.delete), Icons.trash) { sheet = "delete" }))
    }) {
        if (plan == null) return@ListPage
        item("card") {
            BigCard(stringResource(R.string.each_month), Icons.installment, plan.monthlyAmount, listOf(if (plan.active) left(plan) else "", standing(plan, period)).filter { it.isNotEmpty() }.joinToString("\n"),
                listOfNotNull(Act(stringResource(R.string.pay_month, name(period))) { sheet = "pay" }.takeIf { plan.active && !plan.onCard && !paid(plan, period) }), plan.done.toFloat() / plan.months)
            Problem(doing.problem?.takeIf { sheet.isEmpty() }, Modifier.padding(top = 8.dp))
        }
        item("facts") {
            Panel(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                Fact(stringResource(R.string.total), Money.amount(plan.totalAmount))
                Fact(stringResource(R.string.interest_and_fees), plan.feeAmount?.takeIf { it.signum() > 0 }?.let { Money.amount(it) } ?: stringResource(R.string.none))
                if (plan.cardName.isNotEmpty()) Fact(stringResource(R.string.on_card), plan.cardName)
                if (plan.onCard) Fact(stringResource(R.string.billed), stringResource(R.string.n_of_months, plan.billedCount, plan.months))
                if (plan.onCard && plan.active) plan.heldBalance?.let { Fact(stringResource(R.string.held_on_card), Money.amount(it)) }
                plan.finalAmount?.takeIf { it.compareTo(plan.monthlyAmount) != 0 }?.let { Fact(stringResource(R.string.last_month), Money.amount(it)) }
                plan.startDate?.let { Fact(stringResource(R.string.started), days.short(it, today)) }
                if (!plan.onCard) Fact(stringResource(R.string.payment_day), "${plan.paymentDay}")
                (if (plan.onCard) plan.lastStatementPeriod?.let { name(it) } else plan.endDate?.let { days.short(it, today) })?.let { Fact(stringResource(if (plan.onCard) R.string.last_statement else R.string.ends), it) }
            }
        }
        item("note") {
            Panel(Modifier.fillMaxWidth().padding(top = 4.dp), onClick = { sheet = "note" }) {
                Words(stringResource(R.string.note), 13, 600, shades.sub, line = 18)
                if (plan.note.isEmpty()) Words(stringResource(R.string.add_note), 16, 600, shades.word, line = 23) else Words(plan.note, 16, 500, line = 23)
            }
        }
    }
    if (plan == null) return
    val month = name(period)
    when (sheet) {
        "pay" -> Sure(stringResource(R.string.pay_month, month), stringResource(R.string.pay_month_text, Money.egp(plan.monthlyAmount), plan.product), stringResource(R.string.i_paid_it), doing, close, stringResource(R.string.not_now)) {
            doing.go({ wallet.change("POST", "/api/installments/$id/pay-month") }) { answer ->
                val new = answer.json.word("recorded") == "true"
                if (new) voice.say(res.getString(R.string.month_marked_paid, month), res.getString(R.string.undo), ::undo) else voice.say(res.getString(R.string.month_already_paid, month))
                close()
            }
        }
        "undo" -> Sure(stringResource(R.string.undo_month_ask, plan.product, last), stringResource(if (plan.onCard) R.string.undo_month_card else R.string.undo_month_text), stringResource(R.string.undo), doing, close, onYes = ::undo)
        "settle" -> Sure(stringResource(R.string.settle_plan), stringResource(R.string.settle_plan_text, plan.product), stringResource(R.string.mark_settled), doing, close, stringResource(R.string.not_now)) {
            doing.go({ wallet.change("POST", "/api/installments/$id/settle") }) { voice.say(res.getString(R.string.marked_settled)); close() }
        }
        "delete" -> Sure(stringResource(R.string.delete_name, plan.product), stringResource(R.string.delete_plan_text), stringResource(R.string.delete), doing, close) {
            doing.go({ wallet.change("DELETE", "/api/installments/$id") }) { voice.say(res.getString(R.string.deleted)); close(); onBack() }
        }
        "note" -> NoteSheet(stringResource(if (plan.note.isEmpty()) R.string.add_note else R.string.edit_note), plan.note, close, 2000, plan.product, stringResource(R.string.save), empty = true, lines = 4, needsServer = true) { note ->
            doing.go({ wallet.change("POST", "/api/installments/$id/note", body("note" to note)) }) { voice.say(res.getString(if (note.isEmpty()) R.string.note_removed else R.string.note_saved)) }
        }
    }
}

/** Something new that is paid month by month. */
@Composable
fun AddPlan(onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val cards = known<Accounts>(Paths.ACCOUNTS).value?.cards?.filterNot { it.unused }.orEmpty()
    val product = rememberTextFieldState()
    var total by rememberSaveable { mutableStateOf<BigDecimal?>(null) }
    var months by rememberSaveable { mutableStateOf<BigDecimal?>(null) }
    var withFees by rememberSaveable { mutableStateOf(false) }
    var fees by rememberSaveable { mutableStateOf<BigDecimal?>(null) }
    var start by rememberSaveable { mutableStateOf(wallet.today()) }
    var payDay by rememberSaveable { mutableStateOf(BigDecimal.ONE) }
    var ahead by rememberSaveable { mutableStateOf<BigDecimal?>(null) }
    var card by rememberSaveable { mutableStateOf<Int?>(null) }
    var asked by rememberSaveable { mutableStateOf("") }
    val named = product.text.isNotBlank()
    val plan = total?.let { t -> months?.let { m -> perMonth(t, fees?.takeIf { withFees } ?: BigDecimal.ZERO, m.toInt(), card != null) } }
    val saved = stringResource(R.string.installment_saved)
    Page(stringResource(R.string.add_installment), leaving(named || total != null || months != null, onBack), Modifier.imePadding(), foot = {
        Problem(doing.problem, Modifier.padding(top = 8.dp))
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(top = 8.dp))
        Gap(8)
        MainButton(stringResource(R.string.save), {
            doing.go({
                wallet.change("POST", Paths.INSTALLMENTS, body("product" to product.text.toString().trim(), "total_amount" to total, "months" to months?.toInt(), "plan_type" to if (withFees) "with_fees" else "triple_zero", "fee_amount" to (fees?.takeIf { withFees } ?: 0),
                    "start_date" to start, "payment_day" to payDay.toInt(), "months_paid_advance" to (ahead?.toInt() ?: 0), "amount_paid_advance" to 0, "is_cc" to (card != null), "card_id" to card))
            }) { voice.say(saved); onBack() }
        }, enabled = online && named && plan != null, busy = doing.busy)
        Gap(12)
    }) {
        Field(product, stringResource(R.string.what_is_it), keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done), limit = 80, hint = stringResource(R.string.product_hint))
        Gap(8)
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
            Pick(stringResource(R.string.total_amount), total?.let(Money::amount).orEmpty(), { asked = "total" }, Modifier.weight(1f), "0.00")
            Pick(stringResource(R.string.months), months?.let(Money::plain).orEmpty(), { asked = "months" }, Modifier.weight(1f), "12")
        }
        Gap(4)
        ToggleRow(stringResource(R.string.with_interest), withFees, { withFees = it })
        if (withFees) { Pick(stringResource(R.string.total_fees), fees?.let(Money::amount).orEmpty(), { asked = "fees" }, hint = "0.00"); Gap(12) }
        if (cards.isNotEmpty()) Choices(stringResource(R.string.charged_to), listOf<Pair<Int?, String>>(null to stringResource(R.string.no_card)) + cards.map { it.id to it.name }, card) { card = it }
        if (card != null) Words(stringResource(R.string.on_card_text), 14, 500, shades.sub, Modifier.padding(start = 4.dp, end = 4.dp, bottom = 12.dp), line = 20)
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
            Pick(stringResource(if (card == null) R.string.start_date else R.string.purchase_date), days.short(start, wallet.today()), { asked = "start" }, Modifier.weight(1f))
            if (card == null) Pick(stringResource(R.string.payment_day), Money.plain(payDay), { asked = "day" }, Modifier.weight(1f))
        }
        Gap(8)
        Pick(stringResource(if (card == null) R.string.months_ahead else R.string.months_billed), Money.plain(ahead ?: BigDecimal.ZERO), { asked = "ahead" })
        Gap(8)
        Panel(Modifier.fillMaxWidth()) {
            Words(stringResource(R.string.monthly_payment), 14, 600, shades.sub, line = 19)
            Figure(plan?.first, 30, 17, tight = -3f)
            if (plan != null && plan.first.compareTo(plan.second) != 0) Words(stringResource(R.string.last_month_is, Money.egp(plan.second)), 14, 500, shades.sub, line = 20)
        }
        Gap(8)
    }
    val close = { asked = "" }
    when (asked) {
        "total" -> AskNumber(stringResource(R.string.total_amount), total, close, Accepts(min = BigDecimal("0.01"))) { total = it }
        "months" -> AskNumber(stringResource(R.string.months), months, close, Accepts(BigDecimal.ONE, BigDecimal(120), whole = true), stringResource(R.string.unit_months)) { months = it; if (ahead != null && ahead!! > it) ahead = it }
        "fees" -> AskNumber(stringResource(R.string.total_fees), fees, close) { fees = it }
        "day" -> AskNumber(stringResource(R.string.payment_day), payDay, close, Accepts(BigDecimal.ONE, BigDecimal(28), whole = true), stringResource(R.string.unit_of_month)) { payDay = it }
        "ahead" -> AskNumber(stringResource(if (card == null) R.string.months_ahead else R.string.months_billed), ahead, close, Accepts(BigDecimal.ZERO, months ?: BigDecimal(120), whole = true), stringResource(R.string.unit_months)) { ahead = it }
        "start" -> DaySheet(start, close, later = true) { start = it }
    }
}
