package com.alphaassets.wfa.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Accepts
import com.alphaassets.core.Answers
import com.alphaassets.core.BankPick
import com.alphaassets.core.Loan
import com.alphaassets.core.LoanTerms
import com.alphaassets.core.Loans
import com.alphaassets.core.Money
import com.alphaassets.core.Offer
import com.alphaassets.core.Paths
import com.alphaassets.core.body
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Drawn
import com.alphaassets.wfa.design.Field
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Page
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.Pick
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.ToggleRow
import com.alphaassets.wfa.design.Two
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal

/** What a debt can be, in the web page's order: its name, and what it means. */
private val KINDS = listOf(
    Triple(Loan.BANK, R.string.debt_bank, R.string.debt_bank_note), Triple(Loan.CONSUMER, R.string.debt_consumer, R.string.debt_consumer_note), Triple(Loan.CARD, R.string.debt_card, R.string.debt_card_note),
    Triple(Loan.OVERDRAFT, R.string.debt_overdraft, R.string.debt_overdraft_note), Triple(Loan.MURABAHA, R.string.debt_murabaha, R.string.debt_murabaha_note), Triple(Loan.QARD, R.string.debt_qard, R.string.debt_qard_note),
    Triple(Loan.OTHER, R.string.debt_other, R.string.debt_other_note))

/** How interest is charged. */
fun way(method: String): Int = when (method) { Loan.FLAT -> R.string.way_flat; Loan.REVOLVING -> R.string.way_revolving; Loan.SALE -> R.string.agreed_profit; Loan.FREE -> R.string.way_free; else -> R.string.way_reducing }

private val termsSaver = Saver<LoanTerms, String>({ Answers.encodeToString(it) }, { Answers.decodeFromString(it) })

/** Adds a debt, or changes the terms of the one with [id]. */
@Composable
fun LoanForm(id: Int?, onBack: () -> Unit) {
    val shown = known<Loans>(Paths.LOANS)
    val all = shown.value
    val loan = all?.summary?.loans?.find { it.id == id }
    if (all == null || id != null && loan == null) Page(stringResource(if (id == null) R.string.add_a_loan else R.string.edit_terms), onBack) { Nothing(shown) } else Terms(loan, all, onBack)
}

private const val TWICE = "twice"
private const val RIBA = "riba"

@Composable
private fun Terms(loan: Loan?, all: Loans, onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val adding = loan == null
    val riba = seesRiba
    val name = rememberTextFieldState(loan?.name.orEmpty())
    val lender = rememberTextFieldState(loan?.lender.orEmpty())
    val note = rememberTextFieldState(loan?.note.orEmpty())
    var terms by rememberSaveable(stateSaver = termsSaver) { mutableStateOf(if (loan != null) LoanTerms.of(loan) else LoanTerms(start = wallet.today(), bank = all.banks.singleOrNull()?.id)) }
    val clean = rememberSaveable(saver = termsSaver) { terms }
    var more by rememberSaveable { mutableStateOf(false) }
    var asked by rememberSaveable { mutableStateOf("") }
    val list = Drawn.banks
    var choice by rememberSaveable(stateSaver = pickSaver) { mutableStateOf(BankPick(loan?.bankIcon.orEmpty(), loan?.lender.orEmpty())) }
    val icon = choice.now(lender.text.toString(), list)
    /** What it shows without a choice: the lender that is written, else the bank of its card or its account. */
    val own = list?.shown("", lender.text.toString(), name.text.toString(), Money.main, terms.from(all)).orEmpty()
    if (asked == "bank") return BankPicker(icon, own, { asked = "" }) { code -> choice = lender.take(code); asked = "" }
    val fields = terms.body(name.text.toString(), lender.text.toString(), note.text.toString(), adding, icon)
    val changed = terms != clean || icon != loan?.bankIcon.orEmpty() || !name.text.contentEquals(loan?.name.orEmpty()) || !lender.text.contentEquals(loan?.lender.orEmpty()) || !note.text.contentEquals(loan?.note.orEmpty())
    val trial = trying("${Paths.LOANS}/preview", fields.takeIf { terms.principal != null }) { it.read<Offer>() }
    fun save() = doing.go({ if (loan == null) wallet.change("POST", Paths.LOANS, fields) else wallet.change("PUT", Paths.loan(loan.id), fields) }) { voice.say(res.getString(if (adding) R.string.loan_added else R.string.terms_saved)); asked = ""; onBack() }
    /** A new debt that is in the app already, or one with interest, is asked about first. The server knows which it is, also when the preview is still on its way. */
    fun check(sure: Boolean = false) {
        if (!adding) return save()
        if (sure) { if (terms.riba && riba) asked = RIBA else save(); return }
        doing.go({ wallet.question("${Paths.LOANS}/preview", fields).read<Offer>() }) { if (it.duplicates.isNotEmpty()) asked = TWICE else if (terms.riba && riba) asked = RIBA else save() }
    }
    Page(stringResource(if (adding) R.string.add_a_loan else R.string.edit_terms), leaving(changed, onBack), Modifier.imePadding(), foot = {
        if (asked != TWICE && asked != RIBA) Refusal(doing, Modifier.padding(top = 8.dp))
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(top = 8.dp))
        Gap(8)
        MainButton(stringResource(R.string.save), { check() }, enabled = online && terms.principal != null && name.text.isNotBlank(), busy = doing.busy)
        Gap(12)
    }) {
        val kind = KINDS.find { it.first == terms.kind } ?: KINDS.last()
        Pick(stringResource(R.string.what_is_it), stringResource(kind.second), { asked = "kind" }, small = stringResource(if (kind.first == Loan.MURABAHA && !riba) R.string.debt_murabaha_plain else kind.third))
        Gap(8)
        if (terms.kind == Loan.CARD && all.cards.isNotEmpty()) Choices(stringResource(R.string.which_card), all.cards.map { it.id to it.name }, terms.card) { id -> all.cards.find { it.id == id }.let { terms = if (adding) terms.on(it) else terms.copy(card = id) } }
        val words = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next)
        Field(name, stringResource(R.string.name), keyboard = words, limit = 80, hint = stringResource(if (terms.carried) R.string.card_balance_hint else R.string.loan_hint))
        Gap(8)
        if (terms.kind == Loan.QARD) Field(lender, stringResource(R.string.from_whom), keyboard = words.copy(imeAction = ImeAction.Done), limit = 80)
        else BankField(lender, stringResource(R.string.lender), icon.ifEmpty { own }, words.copy(imeAction = ImeAction.Done)) { asked = "bank" }
        Gap(12)
        if (terms.methods.size > 1) Choices(stringResource(R.string.how_charged), terms.methods.map { it to stringResource(way(it)) }, terms.method) { terms = terms.copy(method = it) }
        val money = @Composable { label: Int, value: BigDecimal?, what: String, hint: String, modifier: Modifier -> Pick(stringResource(label), value?.let(Money::amount).orEmpty(), { asked = what }, modifier, hint) }
        Two({ money(if (terms.method == Loan.SALE) R.string.cash_price else if (terms.revolving) R.string.balance else R.string.amount_borrowed, terms.principal, "principal", "0.00", it) },
            if (terms.hasRate) ({ Pick(stringResource(R.string.yearly_rate), terms.rate?.let { "${Money.plain(it)}%" }.orEmpty(), { asked = "rate" }, it, stringResource(R.string.from_contract)) })
            else if (terms.method == Loan.SALE) ({ money(R.string.agreed_profit, terms.profit, "profit", "0.00", it) }) else null)
        val worked = if (terms.revolving) "0.00" else stringResource(R.string.worked_out)
        Two(if (terms.revolving) null else ({ Pick(stringResource(R.string.months_in_all), terms.months?.toString().orEmpty(), { asked = "months" }, it, "24") }),
            { money(if (terms.revolving) R.string.you_pay_a_month else R.string.monthly_payment, terms.payment, "payment", worked, it) })
        Two({ Pick(stringResource(R.string.start_date), terms.start?.let { days.short(it, wallet.today()) }.orEmpty(), { asked = "start" }, it) }, { Pick(stringResource(R.string.payment_day), terms.dueDay?.toString().orEmpty(), { asked = "day" }, it, stringResource(R.string.one_to_31)) })
        Two(if (terms.revolving) null else ({ Pick(stringResource(R.string.payments_made), terms.paid?.toString().orEmpty(), { asked = "paid" }, it, "0") }),
            { money(if (adding) R.string.owed_now_label else R.string.owed_when_added, terms.owed, "owed", stringResource(R.string.banks_figure), it) })
        Gap(4)
        if (!terms.carried && all.banks.isNotEmpty()) Choices(stringResource(R.string.paid_from), all.banks.map { it.id to it.name } + (0 to stringResource(R.string.not_set)), terms.bank ?: 0) { terms = terms.copy(bank = it.takeIf { id -> id != 0 }) }
        if (adding) ToggleRow(stringResource(R.string.month_is_settled), terms.thisMonth, { terms = terms.copy(thisMonth = it) })
        ToggleRow(stringResource(R.string.count_in_free), terms.counts, { terms = terms.copy(counts = it) }, sub = stringResource(if (terms.carried) R.string.count_interest_only else R.string.count_until_recorded))
        Gap(8)
        val extras = listOfNotNull(terms.upfront?.let(Money::amount), terms.fee?.let { stringResource(R.string.a_month, Money.amount(it)) }).joinToString(", ")
        Fold(more, { more = !more }, start = null, title = stringResource(R.string.fees_late_note), sub = extras, figure = "") {
            Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp)) {
                Two({ Pick(stringResource(R.string.fee_at_start), terms.upfront?.let(Money::amount).orEmpty(), { asked = "upfront" }, it, "0.00", shades.up) }, { Pick(stringResource(R.string.fee_every_month), terms.fee?.let(Money::amount).orEmpty(), { asked = "fee" }, it, "0.00", shades.up) })
                ToggleRow(stringResource(R.string.charges_for_late), terms.late, { terms = terms.copy(late = it) })
                Gap(4)
                Field(note, stringResource(R.string.note), keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences), lines = 2, limit = 500, fill = shades.up)
            }
        }
        if (terms.riba && riba) {
            Gap(8)
            Panel(Modifier.fillMaxWidth()) {
                Words(stringResource(R.string.riba_notice), 16, 800, line = 23)
                Gap(6)
                Words(stringResource(R.string.riba_not_signed), 15, 500, line = 21)
                Gap(6)
                Words(stringResource(R.string.riba_in_it), 15, 500, line = 21)
            }
        }
        if (terms.principal != null) { Gap(8); Preview(trial, adding, online) }
        Gap(16)
    }
    val close = { asked = "" }
    val above = Accepts(min = BigDecimal("0.01"))
    fun some(value: BigDecimal) = value.takeIf { it.signum() > 0 }
    fun whole(least: Int, most: Int) = Accepts(BigDecimal(least), BigDecimal(most), whole = true)
    when (asked) {
        "kind" -> OneOf(stringResource(R.string.what_is_it), "", KINDS.map { it.first to stringResource(it.second) }, terms.kind, close) { kind ->
            if (kind != terms.kind) terms = terms.of(kind, if (adding) all.cards else emptyList())
        }
        "principal" -> AskNumber(stringResource(if (terms.method == Loan.SALE) R.string.cash_price else if (terms.revolving) R.string.balance else R.string.amount_borrowed), terms.principal, close, above) { terms = terms.copy(principal = it) }
        "rate" -> AskNumber(stringResource(R.string.yearly_rate), terms.rate, close, Accepts(BigDecimal.ZERO, BigDecimal(300)), "%") { terms = terms.copy(rate = some(it)) }
        "profit" -> AskNumber(stringResource(R.string.agreed_profit), terms.profit, close) { terms = terms.copy(profit = some(it)) }
        "months" -> AskNumber(stringResource(R.string.months_in_all), terms.months?.toBigDecimal(), close, whole(0, 600), stringResource(R.string.unit_months)) { terms = terms.copy(months = some(it)?.toInt()) }
        "payment" -> AskNumber(stringResource(if (terms.revolving) R.string.you_pay_a_month else R.string.monthly_payment), terms.payment, close) { terms = terms.copy(payment = some(it)) }
        "day" -> AskNumber(stringResource(R.string.payment_day), terms.dueDay?.toBigDecimal(), close, whole(1, 31), stringResource(R.string.unit_of_month)) { terms = terms.copy(dueDay = it.toInt()) }
        "paid" -> AskNumber(stringResource(R.string.payments_made), terms.paid?.toBigDecimal(), close, whole(0, 600), stringResource(R.string.unit_months)) { terms = terms.copy(paid = some(it)?.toInt()) }
        "owed" -> AskNumber(stringResource(if (adding) R.string.owed_now_label else R.string.owed_when_added), terms.owed, close) { terms = terms.copy(owed = some(it)) }
        "upfront" -> AskNumber(stringResource(R.string.fee_at_start), terms.upfront, close) { terms = terms.copy(upfront = some(it)) }
        "fee" -> AskNumber(stringResource(R.string.fee_every_month), terms.fee, close) { terms = terms.copy(fee = some(it)) }
        "start" -> DaySheet(terms.start, close, later = true, past = 40) { terms = terms.copy(start = it) }
        TWICE -> Sure(stringResource(R.string.same_debt), stringResource(R.string.same_debt_text), stringResource(R.string.save_anyway), doing, close, stringResource(R.string.not_now)) { check(sure = true) }
        RIBA -> Sure(stringResource(R.string.carries_riba), stringResource(R.string.carries_riba_text), stringResource(R.string.i_owe_it), doing, close, stringResource(R.string.not_now)) { save() }
    }
}

/** What these terms come to. A half-filled form isn't a mistake: the server's reason stands there quietly. */
@Composable
private fun Preview(trial: Trial<Offer>, adding: Boolean, online: Boolean) = Panel(Modifier.fillMaxWidth()) {
    val offer = trial.answer
    if (offer == null) { Words(trial.refusal.ifEmpty { stringResource(if (online) R.string.working_it_out else R.string.needs_server) }, 15, 500, shades.sub, line = 21); return@Panel }
    val (loan, whole) = offer.loan to offer.contract
    val total = whole.total
    Fact(stringResource(R.string.monthly_payment), Money.amount(loan.monthly), strong = true)
    if (total != null) whole.interest?.let { Fact(stringResource(if (loan.sale) R.string.profit else R.string.interest_in_all), Money.amount(it)) }
    whole.fees?.takeIf { it.signum() > 0 }?.let { Fact(stringResource(R.string.fees_in_all), Money.amount(it)) }
    if (total != null) Fact(stringResource(R.string.pay_in_all), Money.amount(total), strong = true)
    // This answer doesn't know the payments recorded since, so for a debt that is here already it can't say when it ends.
    Fact(stringResource(if (adding) R.string.owed_now_label else R.string.owed_when_added), Money.amount(loan.owed))
    if (adding) Fact(stringResource(R.string.ends), loan.ends?.let { days.short(it) } ?: stringResource(R.string.never_at_this_pace))
    loan.ear?.takeIf { it.signum() > 0 }?.let { Fact(stringResource(R.string.real_cost), Money.percent(it), if (loan.sale) stringResource(R.string.only_to_compare) else "") }
    val apr = loan.apr
    val says = listOfNotNull(
        if (loan.method == Loan.FLAT && apr != null) stringResource(R.string.flat_costs_more, Money.percent(loan.annualRate), Money.percent(apr), Money.percent(loan.ear ?: apr)) else null,
        if (loan.paymentBelowInterest) stringResource(R.string.interest_alone, Money.egp(loan.monthInterest)) else null,
        if (loan.unexplainedExtra.signum() > 0) stringResource(R.string.pays_back_check, Money.egp(loan.unexplainedExtra)) else null) +
        if (adding) offer.duplicates.map { stringResource(R.string.already_have, it.name, Money.egp(it.amount), it.where) } else emptyList()
    for (one in says) Row(Modifier.padding(top = 10.dp), Arrangement.spacedBy(10.dp)) { Sign(Icons.info, 20, shades.word); Words(one, 15, 600, line = 21) }
}
