package com.alphaassets.wfa.screens

import android.content.res.Resources
import androidx.compose.ui.graphics.vector.ImageVector
import com.alphaassets.core.Advice
import com.alphaassets.core.Days
import com.alphaassets.core.Money
import com.alphaassets.core.Report
import com.alphaassets.core.ScorePart
import com.alphaassets.core.Spent
import com.alphaassets.core.Taken
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Icons
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth

/** One part of a report, in the words and figures that its page and a shared file both show. [brief]: the one thing to know about it. */
class Chapter(val key: String, val icon: ImageVector, val title: String, val brief: String, val pieces: List<Piece>)

sealed interface Piece {
    /** The figure it is all about, and what it says. */
    class Big(val figure: String, val under: String = "") : Piece
    class Say(val text: String, val strong: Boolean = false) : Piece
    class Head(val text: String) : Piece
    /** [left]: what the figure is when it says what is left over or missing, so that it gets its color. */
    class Line(val name: String, val figure: String = "", val small: String = "", val strong: Boolean = false, val left: BigDecimal? = null) : Piece
    /** [share]: how full its bar is, from 0 to 1. */
    class Meter(val name: String, val figure: String, val share: Float, val small: String = "") : Piece
    /** One figure for each period, or two, drawn as columns. Null isn't known. */
    class Columns(val name: String, val labels: List<String>, val series: List<Series>, val none: String, /** How a line of the scale is written, and how a figure is. */ val scale: (Long) -> String, val value: (BigDecimal) -> String) : Piece {
        private fun word(series: Series, at: Int) = series.values[at]?.let(value) ?: none
        /** The same as a list, for whoever doesn't read columns. */
        val lines: List<Line> get() = labels.indices.map { i -> if (series.size == 1) Line(labels[i], word(series[0], i)) else Line(labels[i], "${series[0].name} ${word(series[0], i)}", series.drop(1).joinToString(", ") { "${it.name} ${word(it, i)}" }) }
        fun read(at: Int): String = "${labels[at]}: " + if (series.size == 1) word(series[0], at) else series.joinToString(", ") { "${it.name} ${word(it, at)}" }
    }
    /** The day-by-day chart. A file has the list under it instead. */
    data object Pace : Piece
    /** Leads to another page of the app, so it isn't in a file. */
    class Way(val text: String, val place: Place) : Piece
}
class Series(val name: String, val values: List<BigDecimal?>)

/** A report taken apart, with the web page's own sentences. */
class Chapters(private val r: Report, private val from: Resources, private val today: LocalDate, /** See [seesRiba]. */ private val riba: Boolean) {
    private fun say(id: Int, vararg with: Any): String = if (with.isEmpty()) from.getString(id) else from.getString(id, *with)
    private fun count(id: Int, many: Int, vararg with: Any): String = from.getQuantityString(id, many, *with)
    private fun List<String?>.sentences() = filterNot { it.isNullOrEmpty() }.joinToString(" ")
    private val nothing get() = say(R.string.not_recorded)

    private fun title(period: String): String = periodName(period, r.cycle, today, from)
    /** The same inside a sentence. */
    private fun named(period: String): String = (Days.month(period)?.let { days.month(it, today) } ?: period).let { if (r.cycle) say(R.string.cycle_name, it) else it }
    /** The one this report is held against. */
    private val last: String? = r.periods.indexOfFirst { it.period == r.period }.takeIf { it >= 0 }?.let { r.periods.getOrNull(it + 1)?.period } ?: r.period.takeIf { !r.cycle }?.let { Days.month(it)?.minusMonths(1)?.toString() }
    val name: String = title(r.period)
    val before: String? = last?.let(::title)

    /** From when to when. A month says that by its name. */
    val range: String = listOfNotNull(
        r.start?.let { a -> r.end?.let { b -> say(if (r.endIsGuess) R.string.from_to_guess else R.string.from_to, days.short(a, today), days.short(b, today)) } }.takeIf { r.cycle },
        say(R.string.not_from_start).takeIf { r.hasSpending && !r.fullPeriod }).joinToString(". ")

    /** What was spent, next to the period before and to this person's average. */
    fun compared(): List<String> {
        val now = r.spent.amount
        if (now == null || !r.fullPeriod) return if (r.hasSpending && !r.fullPeriod) emptyList() else listOf(last?.let { say(R.string.nothing_before, named(it)) } ?: say(R.string.to_compare))
        val some = r.compared.days != null
        fun against(then: BigDecimal, name: String, same: Int, more: Int, less: Int): String { val gap = (now - then).setScale(2, RoundingMode.HALF_UP); return when (gap.signum()) { 0 -> say(same, name); 1 -> say(more, Money.amount(gap), name); else -> say(less, Money.amount(gap.abs()), name) } }
        return listOfNotNull(
            r.spent.prev?.let { then -> last?.let { if (some) against(then, named(it), R.string.same_by_day, R.string.more_by_day, R.string.less_by_day) else against(then, named(it), R.string.same_as_in, R.string.more_than, R.string.less_than) } },
            r.spent.avg?.let { then ->
                val of = r.compared.averageOf
                val average = count(if (r.cycle) R.plurals.average_of_cycles else R.plurals.average_of_months, of, of).let { if (some) say(R.string.up_to_this_day, it) else it }
                against(then, average, R.string.same_as_average, R.string.more_than_average, R.string.less_than_average)
            }).ifEmpty { listOf(if (last != null) say(R.string.nothing_before, named(last)) else say(R.string.to_compare)) }
    }

    private fun aDay(): String = r.pace?.let { p -> if (p.early(r.open)) say(R.string.pace_early) else p.perDay?.let { say(R.string.pace_a_day, Money.egp(it)) } }.orEmpty()
    /** What the plan still allows each day. */
    fun aDayLeft(): String {
        val p = r.pace ?: return ""
        val (n, much) = (p.leftDays?.takeIf { it > 0 } ?: return "") to p.leftPerDay
        return if (much != null && much.signum() > 0) count(R.plurals.pace_left, n, Money.egp(much), n) else count(R.plurals.pace_used, n, n)
    }

    private fun category(name: String) = if (name.isEmpty() || name == Spent.NO_CATEGORY) say(R.string.not_sorted) else from.called(name)
    /** "average 916, before 1,356", or how many entries it was. */
    fun usual(name: String): String {
        val share = r.byCategory.find { it.name == name } ?: return ""
        return listOfNotNull(share.avg?.let { say(R.string.average_of_this, Money.amount(it, 0)) }, share.prev?.let { say(R.string.before_this, Money.amount(it, 0)) }).joinToString(", ").ifEmpty { count(R.plurals.entries_count, share.count, share.count) }
    }

    /** All of them, in the web page's order. */
    val all: List<Chapter> by lazy { listOfNotNull(spent(), advice(), well(), score(), split(), shops(), pace(), budget(), money(), savings(), loans(), bills(), subscriptions(), taken(), missing()) }
    /** Those with a page of their own. The others are on the report itself. */
    val pages: List<Chapter> get() = all.filter { it.key in PAGES }

    private fun spent(): Chapter {
        val parts = r.byNeed.filter { it.amount.signum() > 0 }
        val total = parts.sumOf { it.amount }
        return Chapter(SPENT, Icons.spending, say(if (r.open) R.string.spent_so_far else R.string.spent), "", if (!r.hasSpending) listOf(Piece.Say(say(R.string.no_spending_here))) else listOf(Piece.Big(r.spent.amount?.let(Money::egp) ?: "–", compared().joinToString("\n"))) +
            parts.map { Piece.Meter(say(when (it.name) { "need" -> R.string.needs; "want" -> R.string.wants; "save" -> R.string.savings; else -> R.string.not_sorted }), Money.amount(it.amount), it.amount.toFloat() / total.toFloat()) })
    }

    private fun advice(): Chapter? {
        val coach = r.coach ?: return null
        val pieces = coach.items.flatMap { a: Advice -> listOf(Piece.Say(a.title, strong = true), Piece.Say(a.text)) + a.figures.map { Piece.Line(it.label, it.value) } }
        return Chapter(ADVICE, Icons.goal, say(R.string.what_next), r.periods.firstOrNull()?.let { say(R.string.for_this, title(it.period)) }.orEmpty(), pieces.ifEmpty { listOf(Piece.Say(quiet())) })
    }
    /** Why there is no advice. */
    fun quiet(): String = say(if (r.hasSpending && r.compared.averageOf > 0) R.string.nothing_stands_out else R.string.advice_needs_history)

    private fun well(): Chapter? = r.good?.let { good -> Chapter(WELL, Icons.check, say(R.string.went_well), r.goodPeriod, listOf(Piece.Say(good.text)) + good.figures.map { Piece.Line(it.label, it.value) }) }

    private fun score(): Chapter {
        val s = r.score
        val value = s?.score ?: return Chapter(SCORE, Icons.goal, say(R.string.score), say(R.string.history_short), listOf(Piece.Say(say(if (r.cycle) R.string.score_needs_cycle else R.string.score_needs_month))))
        val before = s.before
        val change = when { before == null -> null; value == before -> say(R.string.points_same, s.beforeLabel); value > before -> say(R.string.points_up, value - before, s.beforeLabel); else -> say(R.string.points_down, before - value, s.beforeLabel) }
        fun small(text: String) = text.replaceFirstChar(Char::lowercase)
        val out = s.parts.filter { !it.counted }
        val past = s.history.filter { it.score != null }
        return Chapter(SCORE, Icons.goal, say(R.string.score), listOfNotNull(say(R.string.of_hundred, value), s.period.takeIf { it.isNotEmpty() }).joinToString(", "),
            listOf(Piece.Head(s.period), Piece.Big(say(R.string.of_hundred, value), listOf(change, say(R.string.best_so_far).takeIf { s.best != null && value > s.best!! }, say(R.string.own_past), say(R.string.other_parts).takeIf { !s.sameParts }).sentences())) +
                s.parts.filter(ScorePart::counted).map { Piece.Meter(it.label, "${it.value ?: 0}", (it.value ?: 0) / 100f, say(R.string.counts_so_much, it.weight, it.why)) } +
                listOfNotNull(Piece.Say(say(R.string.left_out, out.joinToString(", ") { say(R.string.left_out_why, small(it.label), small(it.why.removeSuffix("."))) })).takeIf { out.isNotEmpty() }) +
                history(say(R.string.score), past.map { it.label }, listOf(Series(say(R.string.score), past.map { it.score?.toBigDecimal() })), { "$it" }) { it.toPlainString() } +
                Piece.Head(say(R.string.how_worked_out)) + s.parts.flatMap { listOf(Piece.Say(say(R.string.part_of_hundred, it.label, it.weight), strong = true), Piece.Say(it.how)) })
    }

    private fun history(name: String, labels: List<String>, series: List<Series>, scale: (Long) -> String = { Money.amount(it.toBigDecimal(), 0) }, value: (BigDecimal) -> String): List<Piece> =
        if (labels.size < 2) emptyList() else listOf(Piece.Head(say(if (r.cycle) R.string.by_cycles else R.string.by_months)), Piece.Columns(name, labels, series, nothing, scale, value))

    private fun split(): Chapter? {
        if (!r.hasSpending) return null
        val top = r.byCategory.maxOfOrNull { it.amount }?.toFloat()?.coerceAtLeast(1f) ?: 1f
        return Chapter(SPLIT, Icons.reports, say(R.string.where_it_went), "", r.byCategory.map { Piece.Meter(category(it.name), Money.amount(it.amount), it.amount.toFloat() / top, usual(it.name)) })
    }

    private fun shops(): Chapter? {
        if (!r.hasSpending) return null
        val rows = r.merchants.rows
        return Chapter(SHOPS, Icons.category("Groceries"), say(R.string.shops), rows.firstOrNull()?.let { say(R.string.shop_and_amount, it.name, Money.amount(it.amount)) } ?: say(R.string.no_subscriptions_brief),
            if (rows.isEmpty()) listOf(Piece.Say(say(R.string.no_shops))) else rows.map { Piece.Line(it.name, Money.amount(it.amount), listOf(count(R.plurals.times_count, it.count, it.count), category(it.category)).joinToString(", ")) } +
                listOfNotNull(Piece.Say(say(R.string.and_more, r.merchants.more)).takeIf { r.merchants.more > 0 }))
    }

    private fun pace(): Chapter? {
        val p = r.pace?.takeIf { r.hasSpending && it.days.isNotEmpty() } ?: return null
        val (first, final) = (p.start ?: r.start ?: return null) to p.days.lastIndex
        val rows = (0 until maxOf(p.length, p.days.size)).filter { it % 5 == 4 || it == final || it == p.length - 1 }.mapNotNull { i ->
            val (now, then) = p.days.getOrNull(i) to p.prev?.getOrNull(i)
            if (now == null && then == null) null
            else Piece.Line(days.short(first.plusDays(i.toLong())).let { if (r.cycle) say(R.string.day_count, i + 1, it) else it }, now?.let(Money::amount) ?: "–", then?.let { say(R.string.name_and_amount, before.orEmpty(), Money.amount(it)) }.orEmpty())
        }
        return Chapter(PACE, Icons.log, say(R.string.pace), aDay().removeSuffix("."), listOf(Piece.Say(listOf(aDay(), aDayLeft()).sentences()), Piece.Pace, Piece.Head(say(R.string.added_up))) + rows)
    }

    private fun budget(): Chapter {
        val b = r.budget ?: return Chapter(BUDGET, Icons.bills, say(R.string.planned_paid), say(R.string.none_yet), if (r.open) listOf(Piece.Say(say(R.string.no_budget_now)), Piece.Way(say(R.string.make_budget), Place.Main(Tab.BILLS))) else listOf(Piece.Say(say(R.string.no_budget_then))))
        fun small(planned: BigDecimal, paid: BigDecimal, over: BigDecimal, left: BigDecimal) = Money.amount(planned).let { of -> when { over.signum() > 0 -> say(R.string.of_and_over, of, Money.amount(over)); left.signum() == 0 -> say(R.string.of_and_paid, of); paid.signum() > 0 -> say(R.string.of_and_to_go, of, Money.amount(left)); else -> say(R.string.of_and_not_paid, of) } }
        return Chapter(BUDGET, Icons.bills, say(R.string.planned_paid), say(R.string.paid_of_planned, Money.amount(b.paid), Money.amount(b.planned)),
            listOf(Piece.Line(say(R.string.planned), Money.amount(b.planned), strong = true), Piece.Line(say(R.string.paid), Money.amount(b.paid), strong = true)) +
                b.rows.map { Piece.Meter(it.name, Money.amount(it.paid), if (it.planned.signum() > 0) it.paid.toFloat() / it.planned.toFloat() else if (it.paid.signum() > 0) 1f else 0f, small(it.planned, it.paid, it.over, it.left)) } + Piece.Say(say(R.string.savings_left_out)))
    }

    private fun money(): Chapter {
        val m = r.money
        fun gone(value: BigDecimal) = Money.amount(value.negate())
        fun more(value: BigDecimal) = "+" + Money.amount(value)
        val left = m.leftOver
        val some = r.history.filter { it.income != null || it.out != null }
        val brief = when { m.income == null -> say(R.string.no_paycheck_yet); left == null -> ""; else -> say(if (left.signum() < 0) R.string.short_brief else R.string.left_over_brief, Money.amount(left.abs())).let { if (r.open) say(R.string.amount_so_far, it) else it } }
        val lines = if (m.income == null) listOf(Piece.Say(say(R.string.no_paycheck_text)), Piece.Way(say(R.string.add_paycheck), Place.Paycheck())) else listOfNotNull(
            Piece.Line(say(R.string.paychecks_name), Money.amount(m.income!!), m.paychecks?.takeIf { it > 0 }?.let { count(R.plurals.paychecks_count, it, it) } ?: say(R.string.none_in_period)),
            Piece.Line(say(R.string.spending), m.spent?.let(::gone) ?: "–"),
            m.installmentsPaid?.takeIf { it.signum() != 0 }?.let { Piece.Line(say(R.string.installments), gone(it)) },
            m.donations?.takeIf { it.signum() != 0 }?.let { Piece.Line(say(R.string.donations), gone(it)) },
            m.loanPrincipalPaid?.takeIf { it.signum() != 0 }?.let { Piece.Line(say(R.string.loans_paid_back), gone(it), say(R.string.interest_in_spending)) },
            m.saved?.let { Piece.Line(say(R.string.added_to_savings), if (it.signum() >= 0) gone(it) else more(it.negate())) },
            left?.let { Piece.Line(say(if (it.signum() < 0) R.string.short_name else R.string.left_over_name), Money.amount(it), if (r.open) say(R.string.so_far) else "", strong = true, left = it) },
            Piece.Say(say(R.string.only_recorded)))
        return Chapter(MONEY, Icons.cash, say(R.string.money_in_out), brief, lines +
            history(say(R.string.money_in_out), some.map { it.label }, listOf(Series(say(R.string.money_in), some.map { it.income }), Series(say(R.string.money_out), some.map { it.out })), value = Money::amount) +
            listOf(Piece.Head(say(R.string.also_recorded)), Piece.Line(say(R.string.donations_given), m.donations?.let(Money::amount) ?: "–"), Piece.Line(say(R.string.bank_fees), m.bankFees?.let(Money::amount) ?: "–")))
    }

    /** 19.7%, as the web page rounds it. */
    private fun rate(value: BigDecimal): String = value.movePointRight(2).setScale(1, RoundingMode.HALF_UP).toPlainString().replace('-', Money.MINUS) + "%"

    private fun savings(): Chapter {
        val m = r.money
        val saved = m.saved ?: return Chapter(SAVINGS, Icons.category("Savings"), say(R.string.savings_rate), say(R.string.history_short), listOf(Piece.Say(say(R.string.savings_unknown)), Piece.Way(say(R.string.open_savings), Place.Life)))
        val share = m.savingsRate
        val some = r.history.filter { it.savingsRate != null }
        return Chapter(SAVINGS, Icons.category("Savings"), say(R.string.savings_rate), if (share != null) say(R.string.rate_brief, rate(share)) else say(R.string.saved_brief, Money.amount(saved)),
            listOf(Piece.Big(if (share != null) rate(share) else Money.egp(saved), listOf(if (share != null) say(R.string.rate_of_income, Money.egp(saved)) else say(R.string.saved_text),
                m.savingsStart?.let { a -> m.savingsEnd?.let { b -> say(R.string.savings_went, Money.amount(a), Money.amount(b)) } }, m.emergencyMonths?.let { say(R.string.savings_cover, it.setScale(1, RoundingMode.HALF_UP).toPlainString()) }).sentences())) +
                history(say(R.string.savings_rate), some.map { it.label }, listOf(Series(say(R.string.savings_rate), some.map { it.savingsRate?.movePointRight(2) })), { "$it%".replace('-', Money.MINUS) }) { rate(it.movePointLeft(2)) })
    }

    private fun loans(): Chapter {
        val m = r.money
        val people = m.peopleOwedEnd?.takeIf { it.signum() > 0 }?.let { listOf(Piece.Say(say(R.string.owe_people, Money.egp(it))), Piece.Way(say(R.string.debts), Place.Debts)) }.orEmpty()
        val title = say(if (riba) R.string.loans_riba else R.string.loans)
        val (end, change) = (m.debtEnd ?: return Chapter(LOANS, Icons.loan, title, say(R.string.no_loans_brief), listOf(Piece.Say(say(R.string.no_loans_text)), Piece.Way(say(R.string.add_a_loan), Place.LoanForm())) + people)) to (m.paidDown ?: BigDecimal.ZERO)
        val some = r.history.filter { it.debt != null }
        val paid = m.ribaPaid?.takeIf { it.signum() > 0 }
        return Chapter(LOANS, Icons.loan, title, say(R.string.still_owed_brief, Money.amount(end)), listOfNotNull(
            Piece.Line(say(R.string.at_the_start), m.debtStart?.let(Money::amount) ?: "–"), m.debtNew?.takeIf { it.signum() != 0 }?.let { Piece.Line(say(R.string.added_name), "+" + Money.amount(it)) },
            Piece.Line(say(if (change.signum() >= 0) R.string.paid_down else R.string.grew_by), Money.amount(change.abs())), Piece.Line(say(R.string.still_owed_name), Money.amount(end), strong = true),
            Piece.Say(if (paid != null) say(if (riba) R.string.paid_as_riba else R.string.paid_as_interest, Money.egp(paid)) else say(if (riba) R.string.no_riba_paid else R.string.no_interest_paid)), Piece.Way(say(R.string.end_riba), Place.Loans).takeIf { paid != null }) + people +
            history(say(R.string.owed_on_loans), some.map { it.label }, listOf(Series(say(R.string.owed_on_loans), some.map { it.debt })), value = Money::amount))
    }

    private fun bills(): Chapter {
        if (r.bills.isEmpty()) return Chapter(BILLS, Icons.clock, say(R.string.bills_on_time), say(R.string.no_bill_brief), listOf(Piece.Say(say(if (r.open) R.string.no_bill_now else R.string.no_bill_then))))
        return Chapter(BILLS, Icons.clock, say(R.string.bills_on_time), say(R.string.count_of, r.money.billsOnTime, r.money.billsDue), r.bills.map { b ->
            val due = b.due?.let { days.short(it, today) }.orEmpty()
            Piece.Line(b.name, say(if (b.onTime) R.string.on_time else if (b.paid != null) R.string.late else R.string.not_recorded), b.paid?.let { say(R.string.bill_due_paid, due, days.short(it, today)) } ?: say(R.string.bill_due_day, due))
        } + Piece.Say(say(R.string.cards_not_followed)))
    }

    private fun subscriptions(): Chapter {
        val s = r.subscriptions
        val yearly = s.yearly.takeIf { s.rows.isNotEmpty() } ?: return Chapter(SUBSCRIPTIONS, Icons.category("Subscriptions"), say(R.string.subscriptions), say(R.string.no_subscriptions_brief), listOf(Piece.Say(say(R.string.no_subscriptions))))
        return Chapter(SUBSCRIPTIONS, Icons.category("Subscriptions"), say(R.string.subscriptions), say(R.string.a_year_brief, Money.amount(yearly)), listOf(Piece.Big(Money.egp(yearly), say(R.string.a_year_text))) + s.rows.map { x ->
            val amount = say(R.string.amount_and_every, Money.amount(x.amount), x.every)
            Piece.Line(x.name, Money.amount(x.yearly), if (x.planned) say(R.string.from_your_budget, amount) else if (x.guessed) say(R.string.after_one_charge, amount) else amount)
        })
    }

    private fun taken(): Chapter? {
        val past = r.coach?.past?.takeIf { it.isNotEmpty() } ?: return null
        return Chapter(TAKEN, Icons.settle, say(R.string.taken_before), count(R.plurals.suggestions_count, past.size, past.size), past.flatMap { listOf(Piece.Say(say(when (it.outcome) { Taken.BETTER -> R.string.it_helped; Taken.WORSE -> R.string.it_went_other_way; else -> R.string.it_changed_nothing }), strong = true), Piece.Say(it.text)) })
    }

    private fun missing() = Chapter(MISSING, Icons.info, say(R.string.not_in_these), "", listOf(R.string.not_in_spent to R.string.not_in_spent_text, R.string.not_known_here to R.string.not_known_here_text, R.string.may_count_twice to R.string.may_count_twice_text)
        .flatMap { (what, why) -> listOf(Piece.Say(say(what), strong = true), Piece.Say(say(why))) } + Piece.Say(say(R.string.stays_in_it)))

    companion object {
        const val SPENT = "spent"; const val ADVICE = "advice"; const val WELL = "well"; const val SPLIT = "split"
        const val SCORE = "score"; const val SHOPS = "shops"; const val PACE = "pace"; const val BUDGET = "budget"; const val MONEY = "money"; const val SAVINGS = "savings"; const val LOANS = "loans"
        const val BILLS = "bills"; const val SUBSCRIPTIONS = "subscriptions"; const val TAKEN = "taken"; const val MISSING = "missing"
        private val PAGES = setOf(SCORE, SHOPS, PACE, BUDGET, MONEY, SAVINGS, LOANS, BILLS, SUBSCRIPTIONS, TAKEN, MISSING)
    }
}

/** December or, for a cycle, December cycle. */
fun periodName(period: String, cycle: Boolean, today: LocalDate, from: Resources): String = (Days.month(period)?.let { days.month(it, today) } ?: period).let { if (cycle) from.getString(R.string.cycle_title, it) else it }

/** What each month's list of spending says about one category of this report. */
fun Report.within(all: List<Spent>, category: String): List<Spent> = all.filter { it.category == category && it.day in this }.sortedByDescending { it.day }

/** The month a report's own list of spending starts with. */
val Report.firstMonth: YearMonth? get() = start?.let(YearMonth::from)
