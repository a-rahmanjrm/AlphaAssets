package com.alphaassets.wfa.screens

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Accepts
import com.alphaassets.core.Failure
import com.alphaassets.core.Loan
import com.alphaassets.core.LoanDetail
import com.alphaassets.core.LoanPayment
import com.alphaassets.core.Loans
import com.alphaassets.core.Money
import com.alphaassets.core.Paths
import com.alphaassets.core.Payoff
import com.alphaassets.core.Reply
import com.alphaassets.core.Settlement
import com.alphaassets.core.SpendingBank
import com.alphaassets.core.Twin
import com.alphaassets.core.Wallet
import com.alphaassets.core.body
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Act
import com.alphaassets.wfa.design.Beside
import com.alphaassets.wfa.design.BigCard
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.MenuRow
import com.alphaassets.wfa.design.Page
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.Pick
import com.alphaassets.wfa.design.Progress
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.ToggleRow
import com.alphaassets.wfa.design.Two
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.rememberSum
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal
import java.time.YearMonth
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject

private const val PAY = "pay"
private const val MORE = "extra"

/** What is owed over time, how each of it stands this month, and the one thing to do next. */
@Composable
fun LoansPage(onBack: () -> Unit) {
    val go = LocalGo.current
    val shown = known<Loans>(Paths.LOANS)
    val all = shown.value
    var sheet by rememberSaveable { mutableStateOf("") }
    val add = { go(Place.LoanForm()) }
    val riba = seesRiba
    val asked = LocalWallet.current.session.collectAsStateWithLifecycle().value?.ribaAsked != false
    ListPage(stringResource(R.string.loans), shown, listOf(Paths.LOANS), onBack, { Plus(stringResource(R.string.add_a_loan), add) }) {
        if (all == null) return@ListPage
        if (!asked) item("ask") { RibaQuestion() }
        if (all.summary.loans.isEmpty()) item("none") { Empty(stringResource(R.string.no_loans), stringResource(R.string.add_a_loan), add) }
        else {
            item("card") {
                val (due, counted) = Money.amount(all.due) to Money.amount(all.summary.monthlyDue)
                BigCard(stringResource(R.string.left_to_pay), Icons.loan, all.summary.totalOwed, listOfNotNull(
                    pluralStringResource(R.plurals.open_loans, all.open.size, all.open.size),
                    when { all.due.signum() == 0 -> null; due == counted -> stringResource(R.string.due_and_counted, due); else -> stringResource(R.string.loans_due, due) },
                    stringResource(R.string.counted_in_free, counted).takeIf { all.due.signum() != 0 && due != counted }).joinToString("\n"))
            }
            all.plan?.nextStep?.let { step ->
                item("step") {
                    NextStep(step) { when (step.action) { "pay" -> sheet = PAY; "extra", "raise" -> sheet = MORE; "ask" -> go(Place.SettleLoan(step.loanId)); else -> go(Place.Payoff) } }
                }
            }
            items(all.open, key = { it.id }) { OneLoan(it, Modifier.animateItem()) { go(Place.Loan(it.id)) } }
            if (all.open.isNotEmpty()) item("way") {
                val ends = all.plan?.ends
                Leads(Icons.goal, stringResource(R.string.shut_it_down), if (ends == null) stringResource(R.string.never_at_this_pace) else stringResource(R.string.free_by, days.short(ends))) { go(Place.Payoff) }
            }
            if (all.closed.isNotEmpty()) item("closed") { Title(stringResource(R.string.closed)) }
            items(all.closed, key = { it.id }) { OneLoan(it, Modifier.animateItem()) { go(Place.Loan(it.id)) } }
        }
        if (riba) item("interest") { Leads(Icons.info, stringResource(R.string.about_interest), stringResource(R.string.about_interest_what)) { go(Place.AboutInterest) } }
    }
    val loan = all?.open?.find { it.id == all.plan?.nextStep?.loanId } ?: return
    if (sheet.isNotEmpty()) PayLoan(loan, all.banks, sheet == MORE) { sheet = "" }
}

/** Asked once, before anything here is called riba or not. */
@Composable
private fun RibaQuestion() = Panel(Modifier.fillMaxWidth()) {
    val wallet = LocalWallet.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    Words(stringResource(R.string.riba_ask), 16, 800, line = 23)
    Words(stringResource(R.string.riba_ask_text), 15, 500, shades.sub, Modifier.padding(top = 4.dp, bottom = 12.dp), line = 21)
    QuietButton(stringResource(R.string.riba_ask_yes), { doing.go({ wallet.ribaView(true) }) }, Modifier.fillMaxWidth(), fill = shades.up, enabled = online && !doing.busy)
    Gap(8)
    QuietButton(stringResource(R.string.riba_ask_no), { doing.go({ wallet.ribaView(false) }) }, Modifier.fillMaxWidth(), fill = shades.up, enabled = online && !doing.busy)
    Refusal(doing)
}

/** A line that leads to another page. */
@Composable
private fun Leads(icon: ImageVector, title: String, sub: String, modifier: Modifier = Modifier, onClick: () -> Unit) = Panel(modifier.fillMaxWidth(), PaddingValues()) { MenuRow(icon, title, sub, onClick) }

/** The server's own sentence about what to do now, and the button for it. */
@Composable
private fun NextStep(step: Payoff.Step, onGo: () -> Unit) = Panel(Modifier.fillMaxWidth()) {
    Words(stringResource(R.string.your_next_step), 14, 600, shades.sub, line = 19)
    Words(step.text, 16, 700, line = 23)
    Gap(12)
    MainButton(stringResource(when (step.action) { "pay" -> R.string.record_payment; "extra", "raise" -> R.string.pay_extra; "ask" -> R.string.compare_figure; else -> R.string.choose_amount }), onGo, high = 48.dp)
}

/** "Bank loan, riba (ربا)" */
@Composable
private fun about(loan: Loan): String = listOfNotNull(
    loan.kindLabel, stringResource(R.string.agreed_price).takeIf { loan.sale },
    if (!loan.riba || !seesRiba) null else stringResource(if (loan.sale) R.string.late_riba else R.string.riba),
    stringResource(R.string.information_only).takeIf { loan.open && !loan.inDisc }).joinToString(", ")

/** Where it stands this month. */
@Composable
private fun standing(loan: Loan): String {
    val today = LocalWallet.current.today()
    val day = loan.dueDate
    return when {
        loan.due.signum() > 0 && day != null -> stringResource(if (day < today) R.string.loan_was_due else R.string.loan_due, Money.amount(loan.due), days.short(day, today))
        loan.paidThisMonth -> stringResource(R.string.this_month_paid)
        else -> stringResource(R.string.next_payment, Money.amount(loan.monthly))
    }
}

@Composable
private fun OneLoan(loan: Loan, modifier: Modifier, onOpen: () -> Unit) = Panel(modifier.fillMaxWidth(), onClick = onOpen) {
    val ink = if (loan.open) shades.ink else shades.sub
    Row(Modifier, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        BankMark(loan.mark, person = loan.kind == Loan.QARD)
        Beside({ Words(Money.amount(loan.owed), 16, 800, ink, line = 22, lines = 1) }, Modifier.weight(1f), middle = true) {
            Column {
                Words(loan.name, 16, 700, ink, line = 22, lines = 3)
                Words(about(loan), 13, 500, shades.sub, line = 18)
            }
        }
    }
    if (!loan.open) { Words(stringResource(R.string.behind_you), 13, 600, shades.sub, line = 18); return@Panel }
    Gap(8)
    Progress(loan.progress.toFloat() / 100)
    Gap(8)
    Beside({ Words(loan.ends?.let { stringResource(R.string.ends_month, days.short(it)) } ?: stringResource(R.string.never_ends), 13, 600, shades.sub, line = 18) }, Modifier.fillMaxWidth()) { Words(standing(loan), 13, 700, line = 18) }
    for (one in warnings(loan, loan.duplicates)) Row(Modifier.padding(top = 8.dp), Arrangement.spacedBy(8.dp)) { Sign(Icons.info, 18, shades.word); Words(one.text, 14, 600, line = 19) }
}

/** Something about a debt that needs a look. [act]: what can be done about it, [href]: where else to look. */
private class Warning(val text: String, val button: String = "", val act: String = "", val href: String = "", val where: String = "")

@Composable
private fun warnings(loan: Loan, twins: List<Twin>): List<Warning> = listOfNotNull(
    if (loan.paymentBelowInterest) Warning(stringResource(R.string.never_ends_at, Money.egp(loan.monthInterest), Money.egp(loan.payment))) else if (loan.neverEnds) Warning(stringResource(R.string.over_fifty_years)) else null,
    loan.missed.filterNotNull().takeIf { loan.open && it.isNotEmpty() }?.let { months -> Warning(stringResource(R.string.no_payment_for, months.joinToString(", ") { days.short(it) }), stringResource(R.string.record_month, days.short(months[0])), "missed") },
    if (loan.unexplainedExtra.signum() > 0) Warning(stringResource(R.string.pays_back_more, Money.egp(loan.unexplainedExtra))) else null) +
    twins.map { Warning(stringResource(R.string.also_in, it.where, it.name, Money.egp(it.amount)), stringResource(R.string.dont_count_here), "uncount", it.href, it.where) }

/** One debt in full: what it costs, what is ahead, and what was paid. */
@Composable
fun LoanPage(id: Int, onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val go = LocalGo.current
    val today = wallet.today()
    val online by wallet.online.collectAsStateWithLifecycle()
    val shown = known<LoanDetail>(Paths.loan(id))
    val list = known<Loans>(Paths.LOANS).value
    val listed = list?.summary?.loans?.find { it.id == id }
    val doing = rememberDoing()
    val counting = rememberDoing()
    var sheet by rememberSaveable { mutableStateOf("") }
    val page = shown.value
    val loan = page?.loan
    val close = { sheet = ""; doing.problem = null }
    val looks = if (loan == null) emptyList() else warnings(loan, listed?.duplicates.orEmpty().takeIf { loan.inDisc }.orEmpty())
    fun count(on: Boolean) = counting.go({ wallet.change("POST", "${Paths.loan(id)}/counting", body("on" to on)) }) { voice.say(res.getString(if (on) R.string.counts_now else R.string.counts_no_more)) }
    ListPage((loan ?: listed)?.name.orEmpty(), shown, listOf(Paths.loan(id), Paths.LOANS), onBack, {
        if (loan != null) More(loan.name, listOfNotNull(
            Option(stringResource(R.string.edit_terms), Icons.edit) { go(Place.LoanForm(id)) },
            Option(stringResource(R.string.update_balance), Icons.loan) { sheet = "balance" }.takeIf { loan.open && !loan.carried },
            Option(stringResource(R.string.close_it), Icons.settle) { go(Place.SettleLoan(id)) }.takeIf { loan.open && loan.carried },
            Option(stringResource(R.string.undo_last), Icons.undo) { sheet = "undo" }.takeIf { page.history.isNotEmpty() },
            Option(stringResource(R.string.delete), Icons.trash) { sheet = "delete" }))
    }) {
        if (page == null || loan == null) return@ListPage
        val gain = if (loan.sale) R.string.profit_small else R.string.interest_small
        item("card") {
            BigCard(stringResource(R.string.left_to_pay), Icons.loan, loan.owed, listOf(about(loan), if (loan.open) standing(loan) else stringResource(R.string.behind_you)).joinToString("\n"), if (!loan.open) emptyList() else listOfNotNull(
                Act(stringResource(R.string.record_payment)) { sheet = PAY }.takeIf { loan.due.signum() > 0 },
                Act(stringResource(R.string.pay_extra)) { sheet = MORE },
                if (loan.carried) Act(stringResource(R.string.update_balance)) { sheet = "balance" } else Act(stringResource(R.string.settle_early)) { go(Place.SettleLoan(id)) }), loan.progress.toFloat() / 100, corner(loan.mark))
        }
        items(looks) { one ->
            Attention(one.text) {
                val there = lead(one.href)
                if (one.act.isNotEmpty()) QuietButton(one.button, { if (one.act == "missed") sheet = "missed" else count(false) }, Modifier.fillMaxWidth().padding(top = 10.dp), fill = shades.up, enabled = online && !counting.busy)
                if (there != null) QuietButton(stringResource(R.string.open_it, one.where), { go(there) }, Modifier.fillMaxWidth().padding(top = 8.dp), fill = shades.up)
            }
        }
        if (loan.method == Loan.FLAT) loan.apr?.let { item("flat") { Attention(stringResource(R.string.flat_costs, Money.percent(loan.annualRate), Money.percent(it))) } }
        item("facts") {
            Panel(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                Fact(stringResource(if (loan.sale) R.string.cash_price else R.string.borrowed), Money.amount(loan.principal))
                if (loan.annualRate.signum() > 0) Fact(stringResource(R.string.rate_in_contract), Money.percent(loan.annualRate), stringResource(way(loan.method)))
                Fact(stringResource(R.string.real_cost), loan.ear?.let(Money::percent) ?: "–", stringResource(R.string.fees_and_compounding))
                Fact(stringResource(R.string.monthly_payment), Money.amount(loan.monthly))
                Fact(stringResource(if (loan.sale) R.string.profit_paid else R.string.interest_paid), Money.amount(loan.interestPaid), stringResource(R.string.recorded_here))
                Fact(stringResource(if (loan.sale) R.string.profit_ahead else R.string.interest_ahead), loan.interestLeft?.let(Money::amount) ?: stringResource(R.string.no_limit))
                if (loan.open) Fact(stringResource(R.string.ends), loan.ends?.let { days.short(it) } ?: stringResource(R.string.never_at_this_pace))
                Fact(stringResource(R.string.payment_day), "${loan.dueDay}")
                if (loan.lender.isNotEmpty()) Fact(stringResource(if (loan.kind == Loan.QARD) R.string.from_whom else R.string.lender), loan.lender)
                list?.banks?.find { it.id == loan.accountId }?.let { Fact(stringResource(R.string.paid_from), it.name) }
            }
        }
        if (page.growth.isNotEmpty()) item("growth") {
            Panel(Modifier.fillMaxWidth()) {
                Words(stringResource(if (seesRiba) R.string.costs_a_day else R.string.interest_a_day, Money.egp(page.perDay)), 16, 700, line = 23)
                Gap(8)
                Words(stringResource(R.string.if_nothing_paid), 14, 600, shades.sub, line = 19)
                page.growth.forEach { Fact(pluralStringResource(R.plurals.after_years, it.years, it.years), Money.amount(it.owed)) }
            }
        }
        if (loan.open) item("counts") {
            Panel(Modifier.fillMaxWidth(), PaddingValues(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)) {
                ToggleRow(stringResource(R.string.count_in_free), loan.inDisc, ::count, 16, 700, stringResource(if (loan.carried) R.string.count_interest_only else R.string.count_until_recorded), online && !counting.busy)
                Refusal(counting)
            }
        }
        if (page.schedule.isNotEmpty()) item("ahead") {
            Leads(Icons.installment, stringResource(if (loan.neverEnds) R.string.next_months else R.string.payments_ahead), if (loan.neverEnds) "" else span(page.schedule.size)) { go(Place.LoanMonths(id)) }
        }
        if (loan.note.isNotEmpty()) item("note") { Panel(Modifier.fillMaxWidth()) { Words(stringResource(R.string.note), 13, 600, shades.sub, line = 18); Words(loan.note, 16, 500, line = 23) } }
        if (page.history.isNotEmpty()) item("history") { Title(stringResource(R.string.history)) }
        items(page.history, key = { "p${it.id}" }) { one ->
            Item(stringResource(kind(one)), about(one, gain), Money.amount(one.amount), Modifier.animateItem(), if (one == page.history[0]) ({ sheet = "undo" }) else null, lines = 5)
        }
    }
    if (loan == null) return
    val banks = list?.banks.orEmpty()
    when (sheet) {
        PAY, MORE -> if (loan.open) PayLoan(loan, banks, sheet == MORE, onClose = close)
        "missed" -> loan.missed.firstOrNull()?.let { PayLoan(loan, banks, false, it, close) }
        "balance" -> {
            val sum = rememberSum(loan.owed, Accepts(min = BigDecimal("0.01")))
            AmountSheet(stringResource(R.string.what_you_owe_now), stringResource(R.string.lenders_own_figure, loan.name), sum, stringResource(R.string.set_it), doing, close) { amount ->
                doing.go({ wallet.change("POST", "${Paths.loan(id)}/balance", body("amount" to amount)) }) { voice.say(res.getString(R.string.saved)); close() }
            }
        }
        "undo" -> page.history.firstOrNull()?.let { last ->
            Sure(stringResource(R.string.undo_title, Money.egp(last.amount)), "${stringResource(kind(last))}, ${last.day?.let { days.short(it, today) }.orEmpty()}. " + stringResource(if (last.tookBank.signum() != 0) R.string.undo_into_bank else R.string.undo_debt_back), stringResource(R.string.undo), doing, close) {
                doing.go({ wallet.change("DELETE", "${Paths.LOANS}/payments/${last.id}") }) { voice.say(undone(it, res)); close() }
            }
        }
        "delete" -> Sure(stringResource(R.string.delete_name, loan.name), stringResource(R.string.delete_loan_text), stringResource(R.string.delete), doing, close) {
            doing.go({ wallet.change("DELETE", Paths.loan(id)) }) { voice.say(res.getString(R.string.deleted)); close(); onBack() }
        }
    }
}

/** Something about this debt that needs a look, and what can be done about it. */
@Composable
private fun Attention(text: String, acts: @Composable ColumnScope.() -> Unit = {}) = Panel(Modifier.fillMaxWidth(), PaddingValues(14.dp, 12.dp)) {
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) { Sign(Icons.info, 22, shades.word); Words(text, 15, 600, modifier = Modifier.weight(1f), line = 21) }
    acts()
}

private fun kind(one: LoanPayment): Int = when (one.kind) { Loan.EXTRA -> R.string.extra_payment; Loan.SETTLE -> R.string.settled_early; Loan.BALANCE -> R.string.balance_set; else -> R.string.a_payment }

/** "25 Dec for Dec 2026, 2,108.82 interest, off the bank balance" */
@Composable
private fun about(one: LoanPayment, gain: Int): String {
    val day = one.day?.let { days.short(it, LocalWallet.current.today()) }.orEmpty()
    return listOfNotNull(
        one.period?.takeIf { one.kind == Loan.DUE }?.let { stringResource(R.string.day_for_month, day, days.short(it)) } ?: day,
        stringResource(gain, Money.amount(one.interest)).takeIf { one.interest.signum() > 0 },
        one.saved?.takeIf { it.signum() > 0 }?.let { stringResource(R.string.saved_small, Money.amount(it)) },
        stringResource(R.string.off_the_bank).takeIf { one.tookBank.signum() != 0 },
        one.note.ifEmpty { null }).joinToString(", ")
}

/** What was taken back, and where its money went. */
private fun undone(answer: Reply, res: Resources): String = answer.json.amount("returned")?.takeIf { it.signum() > 0 }?.let { res.getString(R.string.undone_into, Money.egp(it), answer.json.word("account")) } ?: res.getString(R.string.undone)

/** Every payment that is still ahead. */
@Composable
fun LoanMonthsPage(id: Int, onBack: () -> Unit) {
    val shown = known<LoanDetail>(Paths.loan(id))
    val loan = shown.value?.loan
    ListPage(stringResource(if (loan?.neverEnds == true) R.string.next_months else R.string.payments_ahead), shown, listOf(Paths.loan(id)), onBack) {
        val page = shown.value ?: return@ListPage
        item("name") { Words(page.loan.name, 16, 600, shades.sub, Modifier.padding(start = 4.dp, bottom = 4.dp), line = 22) }
        items(page.schedule) { month ->
            Item(month.period?.let { days.short(it) }.orEmpty(), listOfNotNull(
                stringResource(if (page.loan.sale) R.string.profit_small else R.string.interest_small, Money.amount(month.interest)).takeIf { month.interest.signum() > 0 },
                stringResource(R.string.fee_small, Money.amount(month.fees)).takeIf { month.fees.signum() > 0 },
                stringResource(R.string.brief_left, Money.amount(month.balance))).joinToString(", "), Money.amount(month.payment))
        }
    }
}

/** Which bank something was paid from, and whether its balance goes down here. Where the bank's own messages do that already it stays off, or it would count twice. */
class FromBank(val banks: List<SpendingBank>, id: MutableState<Int?>, private val said: MutableState<Boolean?>) {
    /** 0: from none of them. Null: not picked yet, and whose money moves is not for the app to guess. */
    var id by id; private set
    val bank get() = banks.find { it.id == id }
    val off get() = bank?.let { said.value ?: !it.sms } == true
    val ready get() = banks.isEmpty() || id != null

    @Composable
    fun line(amount: BigDecimal?): String {
        val payer = bank
        return when {
            banks.isEmpty() -> ""
            payer == null -> stringResource(if (id == null) R.string.choose_bank else R.string.no_bank_changes)
            off && balanceHidden() -> ""
            off && amount != null -> stringResource(R.string.after_payment, payer.name, Money.egp(payer.balance - amount))
            said.value == null && payer.sms -> stringResource(R.string.bank_does_it, payer.name)
            else -> stringResource(R.string.bank_stays, payer.name)
        }
    }

    @Composable
    fun Rows(row: Boolean = true) {
        if (banks.isEmpty()) return
        Choices(stringResource(R.string.paid_from), banks.map { it.id to it.name } + (0 to stringResource(R.string.something_else)), id, row) { id = it; said.value = null }
        bank?.let { ToggleRow(stringResource(R.string.take_it_off, it.name), off, { on -> said.value = on }) }
    }
}

/** [usual]: the bank it is paid from as a rule. */
@Composable
fun rememberFromBank(banks: List<SpendingBank>, usual: Int?): FromBank {
    val id = rememberSaveable { mutableStateOf<Int?>(null) }
    val said = rememberSaveable { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(usual, banks.size) { if (id.value == null) id.value = usual?.takeIf { one -> banks.any { it.id == one } } ?: banks.singleOrNull()?.id }
    return remember(banks) { FromBank(banks, id, said) }
}

/** A payment of [loan]: this month's, that of an earlier [month] nobody recorded, or money on top of it. */
@Composable
fun PayLoan(loan: Loan, banks: List<SpendingBank>, extra: Boolean, month: YearMonth? = null, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val (doing, undoing) = rememberDoing() to rememberDoing()
    val sum = rememberSum(if (extra) null else if (month != null) loan.monthly else loan.due, Accepts(min = BigDecimal("0.01")))
    val from = rememberFromBank(if (loan.carried) emptyList() else banks, loan.accountId)
    var day by rememberSaveable { mutableStateOf(wallet.today()) }
    var dating by remember { mutableStateOf(false) }
    val name = if (month == null) loan.name else "${loan.name}, ${days.short(month)}"
    val note = when {
        extra && loan.fixed -> stringResource(R.string.extra_on_fixed)
        extra -> stringResource(R.string.extra_comes_off)
        loan.carried -> stringResource(R.string.only_moves_debt)
        month == null -> standing(loan)
        else -> ""
    }
    AmountSheet(stringResource(if (extra) R.string.extra_on else R.string.payment_of, name), note, sum, stringResource(R.string.record), doing, onClose, from.line(sum.value.value), enabled = from.ready, small = true, extras = {
        from.Rows()
        QuietButton(dayName(day), { dating = true }, Modifier.fillMaxWidth(), Icons.clock, high = 46.dp); Gap(12)
    }) { paid ->
        doing.go({
            val answer = wallet.change("POST", "${Paths.loan(loan.id)}/pay", JsonObject(body("kind" to if (extra) Loan.EXTRA else Loan.DUE, "amount" to paid, "day" to day, "account_id" to from.bank?.id, "lower_bank" to from.off) + if (month != null) body("period" to month) else emptyMap()))
            answer.json.word("payment_id") to (paid >= loan.owed && closed(wallet, loan.id))
        }) { (payment, closed) ->
            voice.say(if (closed) res.getString(R.string.is_closed, loan.name) else res.getString(R.string.recorded), res.getString(R.string.undo)) { undoing.go({ voice.say(undone(wallet.change("DELETE", "${Paths.LOANS}/payments/$payment"), res)) }) }
            onClose()
        }
    }
    if (dating) DaySheet(day, { dating = false }) { day = it }
}

/** Was that its last payment? When nobody can say now, its page will. */
private suspend fun closed(wallet: Wallet, id: Int): Boolean = try { !wallet.ask(Paths.loan(id)).read<LoanDetail>().loan.open } catch (_: Failure) { false }

/** What the server says to a form while it is filled in. It records nothing. [refusal]: why there is no answer, which is no mistake yet. */
class Trial<T>(val answer: T? = null, val refusal: String = "")

/** Asks once the person stops typing. An answer to what was there before never takes the place of a newer one. Without a [body] there is nothing to ask yet. */
@Composable
fun <T> trying(path: String, body: JsonObject?, read: (Reply) -> T): Trial<T> {
    val wallet = LocalWallet.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    var trial by remember { mutableStateOf(Trial<T>()) }
    LaunchedEffect(path, body, online) {
        if (body == null) trial = Trial()
        if (body == null || !online) return@LaunchedEffect
        delay(350)
        trial = try { Trial(read(wallet.question(path, body))) } catch (e: Failure) { Trial(refusal = if (e is Failure.Refused) e.sentence(res) else "") }
    }
    return trial
}

/** Closes a debt with the lender's own figure, next to what paying it to the end would cost. */
@Composable
fun SettleLoan(id: Int, onBack: () -> Unit) {
    val shown = known<Loans>(Paths.LOANS)
    val loan = shown.value?.summary?.loans?.find { it.id == id }
    if (loan == null) Page(stringResource(R.string.settle_early), onBack) { Nothing(shown) } else Settling(loan, shown.value?.banks.orEmpty(), onBack)
}

@Composable
private fun Settling(loan: Loan, banks: List<SpendingBank>, onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val (doing, undoing) = rememberDoing() to rememberDoing()
    val path = "${Paths.loan(loan.id)}/settle"
    var figure by rememberSaveable { mutableStateOf<BigDecimal?>(null) }
    var fee by rememberSaveable { mutableStateOf<BigDecimal?>(null) }
    var day by rememberSaveable { mutableStateOf(wallet.today()) }
    var asked by rememberSaveable { mutableStateOf("") }
    val from = rememberFromBank(if (loan.carried) emptyList() else banks, loan.accountId)
    val trial = trying(path, figure?.let { body("figure" to it, "fee" to fee, "preview" to true) }) { it.read<Settlement>() }
    Page(stringResource(R.string.settle_name, loan.name), leaving(figure != null || fee != null, onBack), foot = {
        Refusal(doing, Modifier.padding(top = 8.dp))
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(top = 8.dp))
        Gap(8)
        MainButton(stringResource(R.string.close_this_debt), {
            doing.go({ wallet.change("POST", path, body("figure" to figure, "fee" to fee, "day" to day, "account_id" to from.bank?.id, "lower_bank" to from.off)) }) { answer ->
                voice.say(res.getString(R.string.is_closed, loan.name), res.getString(R.string.undo)) { undoing.go({ voice.say(undone(wallet.change("DELETE", "${Paths.LOANS}/payments/${answer.json.word("payment_id")}"), res)) }) }
                onBack()
            }
        }, enabled = online && figure != null && from.ready && loan.open, busy = doing.busy)
        Gap(12)
    }) {
        Words(stringResource(R.string.settle_text), 15, 500, shades.sub, Modifier.padding(start = 4.dp, end = 4.dp, bottom = 12.dp), line = 21)
        Pick(stringResource(R.string.lenders_figure), figure?.let(Money::amount).orEmpty(), { asked = "figure" }, hint = stringResource(R.string.ask_in_writing))
        Gap(8)
        Two({ Pick(stringResource(R.string.settle_fee), fee?.let(Money::amount).orEmpty(), { asked = "fee" }, it, "0.00") }, { Pick(stringResource(R.string.day), dayName(day), { asked = "day" }, it) })
        if (figure != null) Panel(Modifier.fillMaxWidth()) {
            val now = trial.answer
            if (now == null) Words(trial.refusal.ifEmpty { stringResource(if (online) R.string.working_it_out else R.string.needs_server) }, 15, 500, shades.sub, line = 21)
            else {
                Fact(stringResource(R.string.close_it_now), Money.amount(now.total), strong = true)
                Fact(stringResource(R.string.keep_paying), now.keepPaying?.let(Money::amount) ?: stringResource(R.string.never_ends))
                now.saved?.let { Fact(stringResource(if (it.signum() >= 0) R.string.you_save else R.string.you_pay_more), Money.amount(it.abs()), strong = true) }
            }
        }
        Gap(14)
        if (from.banks.isNotEmpty()) {
            from.Rows(row = false)
            Words(from.line(figure?.let { it + (fee ?: BigDecimal.ZERO) }), 14, 500, shades.sub, Modifier.padding(horizontal = 4.dp), line = 20)
        } else if (loan.carried) Words(stringResource(R.string.only_moves_debt), 14, 500, shades.sub, Modifier.padding(horizontal = 4.dp), line = 20)
        Gap(16)
    }
    val close = { asked = "" }
    when (asked) {
        "figure" -> AskNumber(stringResource(R.string.lenders_figure), figure, close, Accepts(min = BigDecimal("0.01"))) { figure = it }
        "fee" -> AskNumber(stringResource(R.string.settle_fee), fee, close) { fee = it.takeIf { much -> much.signum() > 0 } }
        "day" -> DaySheet(day, close) { day = it }
    }
}

/** 4 months, 2 years, 2 years 7 mo */
@Composable
fun span(months: Int): String {
    val (years, rest) = months / 12 to months % 12
    return if (years == 0) pluralStringResource(R.plurals.months_count, months, months) else pluralStringResource(R.plurals.whole_years, years, years).let { if (rest == 0) it else stringResource(R.string.years_and_months, it, rest) }
}
