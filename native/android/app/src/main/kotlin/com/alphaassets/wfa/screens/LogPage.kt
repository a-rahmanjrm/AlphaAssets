package com.alphaassets.wfa.screens

import android.content.res.Resources
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.alphaassets.core.GAVE
import com.alphaassets.core.Log
import com.alphaassets.core.LogKind
import com.alphaassets.core.LogMonth
import com.alphaassets.core.LogRow
import com.alphaassets.core.Money
import com.alphaassets.core.Paths
import com.alphaassets.core.finds
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Field
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth

private val KINDS = listOf(LogKind.FREE to R.string.free_to_spend, LogKind.CARDS to R.string.cards, LogKind.BUDGET to R.string.budget, LogKind.DEBTS to R.string.debts, LogKind.DONATIONS to R.string.donations, LogKind.SAVINGS to R.string.savings, LogKind.ALL to R.string.everything)
private fun nothing(kind: LogKind) = when (kind) {
    LogKind.FREE -> R.string.no_changes; LogKind.CARDS -> R.string.no_card_entries; LogKind.BUDGET -> R.string.nothing_ticked; LogKind.DEBTS -> R.string.no_debts_recorded
    LogKind.DONATIONS -> R.string.no_donations_yet; LogKind.SAVINGS -> R.string.no_savings_records; LogKind.ALL -> R.string.nothing_logged
}
/** The most lines the server sends of one log. */
private const val MOST = 2000

/** What the server wrote down as it happened, month by month, and a way to find one line again. */
@Composable
fun LogPage(onBack: () -> Unit) {
    val res = LocalResources.current
    val today = LocalWallet.current.today()
    var kind by rememberSaveable { mutableStateOf(LogKind.FREE) }
    val query = rememberTextFieldState()
    val shown = known<Log>(Paths.log(kind))
    val hide = balanceHidden()
    val log = shown.value
    val lines = remember(log, kind, res) { log?.newest(kind).orEmpty().map { line(kind, it, today, res) } }
    val asked = query.text.toString().trim()
    val found = remember(lines, asked) { if (asked.isEmpty()) lines else lines.filter { finds(asked, it.texts) } }
    ListPage(stringResource(R.string.log), shown, listOf(Paths.log(kind)), onBack, head = {
        Strip(KINDS.map { (what, name) -> what to stringResource(name) }, kind) { kind = it }
        if (lines.isNotEmpty() || asked.isNotEmpty()) { Gap(8); Field(query, stringResource(R.string.find), keyboard = KeyboardOptions(imeAction = ImeAction.Search), limit = 60, hint = stringResource(R.string.find_hint)) }
    }) {
        if (log == null) return@ListPage
        if (hide && kind == LogKind.FREE) { item("hidden") { HiddenNote() }; return@ListPage }
        if (found.isEmpty()) item("none") { Words(stringResource(if (asked.isEmpty()) nothing(kind) else R.string.nothing_found), 16, 500, shades.sub, Modifier.padding(4.dp, 10.dp), line = 23) }
        val months = log.monthly.associateBy { it.month }
        for ((month, some) in found.groupBy { it.day?.let(YearMonth::from) }) {
            if (month != null) item("month $month") {
                Column {
                    Title(days.month(month, today))
                    val total = months[month]?.takeIf { asked.isEmpty() }?.let { total(kind, it, res) }.orEmpty()
                    if (total.isNotEmpty()) Words(total, 14, 600, shades.sub, Modifier.padding(start = 4.dp, bottom = 2.dp), line = 19)
                }
            }
            items(some, key = { it.id }) { Item(it.title, it.sub, it.amount, Modifier.animateItem(), small = it.small, lines = 8) }
        }
        if (log.rows.size >= MOST) item("most") { Words(stringResource(R.string.only_the_latest, Money.amount(BigDecimal(MOST), 0)), 14, 500, shades.sub, Modifier.padding(4.dp, 10.dp), line = 20) }
    }
}

/** One line as it is shown, and as it is searched. */
private class Line(val id: Int, val day: LocalDate?, val title: String, val sub: String, val amount: String = "", val small: String = "") { val texts = listOf(title, sub, amount, small) }

/** +6,715.00, −300.00, 0.00 */
private fun signed(value: BigDecimal): String = (if (value.signum() > 0) "+" else "") + Money.amount(value)

private fun line(kind: LogKind, r: LogRow, today: LocalDate, res: Resources): Line {
    val at = listOfNotNull(r.day?.let { days.short(it, today) }, r.clock.ifEmpty { null }).joinToString(" ")
    fun sub(vararg more: String) = (listOf(at) + more).filter { it.isNotEmpty() }.joinToString(", ")
    fun one(title: String, sub: String, amount: BigDecimal? = r.amount, small: String = "") = Line(r.id, r.day, title, sub, amount?.let(Money::amount).orEmpty(), small)
    return when (kind) {
        LogKind.FREE -> Line(r.id, r.day, plain(r.entity, res), sub(r.description), r.change?.let(::signed).orEmpty(), r.balanceAfter?.let { res.getString(R.string.then_amount, Money.amount(it)) }.orEmpty())
        LogKind.CARDS -> { val spent = r.txnType == "Debit"; Line(r.id, r.day, r.description.ifEmpty { res.getString(if (spent) R.string.purchase else R.string.payment_or_refund) }, sub(r.cardName), r.amount?.let { signed(if (spent) it.negate() else it) }.orEmpty()) }
        LogKind.BUDGET -> one(r.itemDescription.ifEmpty { res.called(r.category) }, sub(res.called(r.category).takeIf { r.itemDescription.isNotEmpty() }.orEmpty()), small = res.getString(if (r.action == "checked") R.string.paid_small else R.string.unpaid_again))
        LogKind.DEBTS -> one(r.fullName, sub(r.description), small = res.getString(if (r.txnType == GAVE) R.string.you_gave_small else R.string.you_got_small))
        LogKind.DONATIONS -> one(r.description.ifEmpty { res.getString(R.string.donation) }, sub())
        LogKind.SAVINGS -> Line(r.id, r.day, r.amount?.let(Money::amount).orEmpty(), sub(), r.delta?.takeIf { it.signum() != 0 }?.let(::signed).orEmpty())
        LogKind.ALL -> one(listOf(plain(r.entityType, res), r.entityName).filter { it.isNotEmpty() }.joinToString(", "), sub(r.action.replace('_', ' '), r.description.takeIf { it != r.entityName }.orEmpty()))
    }
}

/** What one month comes to. */
private fun total(kind: LogKind, m: LogMonth, res: Resources): String {
    fun changes() = res.getQuantityString(R.plurals.changes_count, m.eventCount, m.eventCount)
    fun BigDecimal?.some(text: Int) = this?.takeIf { it.signum() != 0 }?.let { res.getString(text, Money.amount(it)) }
    fun both(vararg parts: String?) = parts.filterNotNull().joinToString(", ").replaceFirstChar(Char::uppercase)
    return when (kind) {
        LogKind.FREE -> both(changes(), m.finalBalance?.let { res.getString(R.string.then_amount, Money.amount(it)) })
        LogKind.CARDS -> both(m.totalDebit.some(R.string.amount_spent), m.totalCredit.some(R.string.amount_paid_back))
        LogKind.BUDGET -> both(m.totalChecked.some(R.string.amount_paid_small), m.totalUnchecked.some(R.string.amount_unpaid_again))
        LogKind.DEBTS -> both(m.totalGave.some(R.string.gave_amount), m.totalGot.some(R.string.got_amount))
        LogKind.DONATIONS -> both(m.total.some(R.string.amount_in_all))
        LogKind.SAVINGS -> both(m.finalBalance?.let { res.getString(R.string.then_amount, Money.amount(it)) })
        LogKind.ALL -> changes()
    }
}

/** The names the server keeps, as people read them. */
private fun plain(name: String, res: Resources): String = NAMES[name]?.let(res::getString) ?: name
private val NAMES = mapOf(
    "Budget Add" to R.string.log_bill_added, "Budget Delete" to R.string.log_bill_deleted, "Budget Update" to R.string.log_bill_changed, "Budget Partial Pay" to R.string.log_part_payment,
    "CC Transaction" to R.string.log_card, "CC Undo" to R.string.log_card_undone, "CC Balance Update" to R.string.log_card_updated, "CC Statement Payment" to R.string.log_statement_paid, "Card Bill Hold" to R.string.log_next_bill,
    "Asset Add" to R.string.log_asset_added, "Asset Delete" to R.string.log_asset_deleted, "Installment Add" to R.string.log_installment_added, "Installment Delete" to R.string.log_installment_deleted, "Installment Pay" to R.string.log_installment_paid,
    "Installment Undo" to R.string.log_installment_undone, "Installment Settle" to R.string.log_installment_settled, "Installment Auto-Billed" to R.string.log_installment_billed, "Installment Early Bill Undone" to R.string.log_billing_undone,
    "Donation Reversed" to R.string.log_donation_undone, "Person Delete" to R.string.log_person_deleted, "BucketList" to R.string.a_goal, "Payroll" to R.string.log_bank, "BankSMS" to R.string.log_message, "CreditCard" to R.string.log_card)
