package com.alphaassets.wfa.screens

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.FullReport
import com.alphaassets.core.Look
import com.alphaassets.core.Money
import com.alphaassets.core.OverviewLoan
import com.alphaassets.core.Paths
import com.alphaassets.wfa.OnePage
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Beside
import com.alphaassets.wfa.design.BigCard
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.IconButton
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.OneLine
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.Progress
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades
import com.alphaassets.wfa.outbox
import com.alphaassets.wfa.share
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The eight parts of the full report, in the web page's own words: the page and the sheet of paper both show these. */
class Whole(private val r: FullReport, private val from: Resources, private val today: LocalDate) {
    private fun say(id: Int, vararg with: Any): String = if (with.isEmpty()) from.getString(id) else from.getString(id, *with)
    private fun day(d: LocalDate?) = d?.let { days.short(it, today) }.orEmpty()
    private fun month(m: YearMonth?) = m?.let(days::short).orEmpty()
    private fun some(vararg parts: String?) = parts.filterNot { it.isNullOrEmpty() }.joinToString(", ")
    private fun sentences(vararg parts: String?) = parts.filterNot { it.isNullOrEmpty() }.joinToString(". ")
    private fun part(of: BigDecimal, all: BigDecimal) = if (all.signum() > 0) (of.toFloat() / all.toFloat()).coerceIn(0f, 1f) else 0f
    private fun until(l: OverviewLoan) = say(R.string.a_month, Money.egp(l.payment)).let { if (l.ends == null) it else say(R.string.until_month, it, month(l.ends)) }
    private fun total(name: Int, value: BigDecimal) = Piece.Line(say(name), Money.egp(value), strong = true)
    private fun head(name: Int, lines: List<Piece>) = if (lines.isEmpty()) lines else listOf(Piece.Head(say(name))) + lines
    private fun List<Piece>.or(none: Int) = ifEmpty { listOf(Piece.Say(say(none))) }

    /** What the person has, what they owe, and the difference. */
    val sums = listOf(say(R.string.you_have) to r.have, say(R.string.you_owe) to r.owe, say(R.string.the_difference) to r.net)
    val from_when = say(R.string.full_report_when, days.known(r.today.toString()), r.main)
    val parts = listOf(owed(), people(), certificates(), cards(), cash(), bills(), donations(), plans())

    private fun owed(): Chapter = r.bankDebts.let { b ->
        Chapter("bank", Icons.bank, say(R.string.owed_to_banks), Money.egp(b.total), (head(R.string.loans, b.loans.map { Piece.Line(it.name, Money.egp(it.owed), some(it.bank, until(it))) }) +
            head(R.string.credit_cards, b.cards.map { Piece.Line(it.name, Money.egp(it.owed), it.bank) }) + head(R.string.overdrawn, b.overdrawn.map { Piece.Line(it.name, Money.egp(it.owed), it.bank) })).or(R.string.owe_no_bank))
    }

    private fun people(): Chapter = r.people.let { p ->
        fun side(name: Int, all: List<FullReport.OneBalance>, sum: BigDecimal) = head(name, all.map { Piece.Line(it.name, Money.egp(it.balance)) } + if (all.size > 1) listOf(total(R.string.total, sum)) else emptyList())
        Chapter("people", Icons.debts, say(R.string.people_part), Money.egp(p.oweMeTotal - p.iOweTotal), (side(R.string.i_owe, p.iOwe, p.iOweTotal) + side(R.string.owed_to_me, p.oweMe, p.oweMeTotal)).or(R.string.nobody_owes))
    }

    private fun certificates(): Chapter = r.certificates.let { c ->
        Chapter("certificate", Icons.certificate, say(R.string.certificates), Money.egp(c.principal), if (c.rows.isEmpty()) listOf(Piece.Say(say(R.string.no_certificates_short))) else c.rows.map { x ->
            val rates = x.rates.map { "${Money.plain(it)}%" }.reduceOrNull { all, one -> say(R.string.rate_then, all, one) }.orEmpty()
            Piece.Line(x.name, Money.of(x.currency, x.principal), sentences(some(x.bank, say(R.string.a_year_rate, rates)), x.payoutLabel, some(x.nextPayment?.let { say(R.string.cd_next, Money.of(x.currency, it.amount), day(it.dueOn)) },
                x.accountName.ifEmpty { null }?.let { say(R.string.into_account, it) }), if (x.matured) say(R.string.has_ended) else say(R.string.ends_on, day(x.maturity)), x.atMaturityLabel.ifEmpty { null }?.let { say(R.string.at_the_end_is, it.replaceFirstChar(Char::lowercase)) }))
        } + total(R.string.interest_to_come, c.interestLeft))
    }

    private fun cards(): Chapter = r.cards.let { k ->
        Chapter("card", Icons.wallet, say(R.string.credit_cards), say(R.string.amount_left, Money.egp(k.available)), if (k.rows.isEmpty()) listOf(Piece.Say(say(R.string.no_credit_cards))) else k.rows.map {
            Piece.Meter(it.name, say(R.string.amount_due, Money.egp(it.due)), part(it.limit - it.available, it.limit), sentences(some(say(R.string.limit_is, Money.egp(it.limit)), say(R.string.available_is, Money.egp(it.available))), if (it.overLimit) say(R.string.over_its_limit) else null))
        } + total(R.string.due_on_all, k.due))
    }

    private fun cash(): Chapter = r.cash.let { m ->
        Chapter("cash", Icons.cash, say(R.string.cash_and_accounts), Money.egp(m.cash + m.accountsTotal + m.savings), listOf(Piece.Line(say(R.string.cash_in_hand), Money.egp(m.cash))) +
            m.accounts.map { Piece.Line(it.name, Money.of(it.currency, it.balance), sentences(some(it.bank, it.inMain?.takeIf { _ -> it.currency != r.main }?.let { worth -> say(R.string.about_amount, Money.egp(worth)) }), if (it.countsInFree) null else say(R.string.not_in_free))) } +
            (if (m.savings.signum() == 0) emptyList() else listOf(Piece.Line(say(R.string.savings), Money.egp(m.savings), if (m.forGoals.signum() > 0) say(R.string.for_goals, Money.egp(m.forGoals)) else ""))) +
            Piece.Head(say(R.string.after_it_all)) + Piece.Line(say(if (r.free.signum() >= 0) R.string.free_to_spend else R.string.short_by_label), Money.egp(r.free.abs()), strong = true, left = r.free))
    }

    private fun bills(): Chapter = r.bills.let { i ->
        val (paid, open) = i.rows.partition { it.done }
        Chapter("bills", Icons.bills, say(R.string.bills_this_cycle), say(R.string.n_of_paid, i.paidCount, i.count), if (i.count == 0) listOf(Piece.Say(say(R.string.no_bills_cycle))) else
            listOf(Piece.Meter(say(R.string.paid_name), say(R.string.x_of_y, Money.amount(i.paid), Money.amount(i.total)), part(i.paid, i.total))) +
            head(R.string.left_to_pay_short, open.map { Piece.Line(it.name, Money.egp(it.left), some(if (it.day > 0) say(R.string.day_n, it.day) else null, if (it.paid.signum() > 0) say(R.string.paid_so_far, Money.egp(it.paid)) else null)) } + total(R.string.total, i.left)) +
            head(R.string.paid_name, paid.map { Piece.Line("✓ ${it.name}", Money.egp(it.amount)) }))
    }

    private fun donations(): Chapter = r.donation.let { d ->
        Chapter("give", Icons.donation, say(R.string.donations), if (d.target.signum() > 0) say(R.string.amount_to_give, Money.egp(d.left)) else "–", if (d.target.signum() == 0 && d.given.signum() == 0) listOf(Piece.Say(say(R.string.no_donation_target))) else
            listOf(Piece.Meter(say(R.string.given_name), say(R.string.x_of_y, Money.amount(d.given), Money.amount(d.target)), part(d.given, d.target)), total(R.string.still_to_give, d.left)))
    }

    private fun plans(): Chapter = r.installments.let { n ->
        Chapter("plan", Icons.installment, say(R.string.installments), say(R.string.amount_left, Money.egp(n.left)), if (n.rows.isEmpty()) listOf(Piece.Say(say(R.string.no_plans_running))) else n.rows.map {
            Piece.Meter(it.name, say(R.string.amount_left, Money.egp(it.left)), part(it.paid, it.original), some(say(R.string.in_all, Money.egp(it.original)), say(R.string.amount_paid, Money.egp(it.paid)), say(R.string.a_month, Money.egp(it.monthly)),
                say(R.string.months_left_of, it.monthsLeft, it.months).let { left -> if (it.ends == null) left else say(R.string.until_month, left, month(it.ends)) }, it.cardName.ifEmpty { null }?.let { c -> say(R.string.on_a_card, c) }))
        } + total(R.string.left_to_pay_short, n.left))
    }
}

/** Everything on one page: debts to banks, people, certificates, cards, cash, bills, donations and installments. It can be shared as one sheet of paper. */
@Composable
fun FullReportPage(onBack: () -> Unit) {
    val shown = known<FullReport>(Paths.FULL_REPORT)
    val (from, today) = LocalResources.current to LocalWallet.current.today()
    val report = shown.value
    val whole = remember(report, from, today) { report?.let { Whole(it, from, today) } }
    val doing = rememberDoing()
    val context = LocalContext.current
    val settings by LocalWallet.current.settings.collectAsStateWithLifecycle()
    val title = stringResource(R.string.full_report)
    val hide = balanceHidden()
    val file = stringResource(R.string.file_report, today.toString())
    fun send() { if (whole != null) doing.go({ context.outbox.put("$file.pdf", withContext(Dispatchers.Default) { OnePage(context, title, whole.from_when, whole.sums.map { (name, sum) -> name to Money.egp(sum) }, whole.parts, (settings.look?.read() ?: Look()).day.mark.rgb).write() }) }) { context.share(it, "application/pdf") } }
    ListPage(title, shown, listOf(Paths.FULL_REPORT), onBack, { if (whole != null && !hide) IconButton(Icons.send, stringResource(R.string.share_pdf), ::send, enabled = !doing.busy) }) {
        if (whole == null) return@ListPage
        if (hide) { item("hidden") { HiddenNote() }; return@ListPage }
        item("when") { Words(whole.from_when, 14, 500, shades.sub, Modifier.padding(horizontal = 4.dp), line = 20); Refusal(doing) }
        item("sums") {
            val (have, owe, net) = whole.sums
            BigCard(net.first, Icons.reports, net.second, listOf(have, owe).joinToString("\n") { (name, sum) -> "$name ${Money.egp(sum)}" })
        }
        items(whole.parts, key = { it.key }) { OnePart(it) }
        item("share") { QuietButton(stringResource(R.string.share_pdf), ::send, Modifier.fillMaxWidth().padding(top = 8.dp), Icons.send, enabled = !doing.busy, high = 56.dp) }
    }
}

@Composable
private fun OnePart(c: Chapter) = Panel(Modifier.fillMaxWidth().padding(top = 4.dp)) {
    Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Sign(c.icon, 26, shades.mark)
        Beside({ Words(c.brief, 15, 800, line = 21, align = TextAlign.End) }, Modifier.weight(1f), middle = true) { Words(c.title, 17, 800, modifier = Modifier.semantics { heading() }, line = 24) }
    }
    c.pieces.forEach { Simple(it) }
}

/** One piece of a report that needs nothing but its own words. */
@Composable
fun ColumnScope.Simple(piece: Piece) {
    when (piece) {
        is Piece.Big -> { OneLine(piece.figure, 30, 16, 800, shades.ink, align = TextAlign.Start, tight = -3f); if (piece.under.isNotEmpty()) Words(piece.under, 14, 600, shades.sub, line = 20) }
        is Piece.Head -> Words(piece.text, 13, 700, shades.sub, Modifier.padding(top = 10.dp, bottom = 2.dp).semantics { heading() }, line = 18)
        is Piece.Say -> Words(piece.text, 15, 500, shades.sub, line = 21)
        is Piece.Line -> Fact(piece.name, piece.figure, piece.small, piece.strong, piece.left?.let(shades::left) ?: Color.Unspecified)
        is Piece.Meter -> Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).semantics(mergeDescendants = true) { }) {
            Fact(piece.name, piece.figure, piece.small)
            Gap(4)
            Progress(piece.share)
        }
        is Piece.Columns, is Piece.Way, Piece.Pace -> { }
    }
}
