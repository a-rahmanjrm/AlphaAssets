package com.alphaassets.core

import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlinx.serialization.Serializable

/** One month, or one cycle from paycheck to paycheck, looked back on. The server works out every figure in it. */
@Serializable data class Report(
    val kind: String = MONTH, val kinds: List<String> = emptyList(), val period: String, val label: String = "", val open: Boolean = false, val today: Day = null,
    val start: Day = null, val end: Day = null, /** It ends on the next pay day, which is only expected. */ val endIsGuess: Boolean = false, /** The newest first. */ val periods: List<Period> = emptyList(),
    val hasSpending: Boolean = false, /** False: spending wasn't recorded from its first day. */ val fullPeriod: Boolean = true, val compared: Compared = Compared(),
    val spent: SpentTotals = SpentTotals(), val pace: Pace? = null, val byNeed: List<Share> = emptyList(), val byCategory: List<Share> = emptyList(), val unsorted: Unsorted = Unsorted(), val merchants: Shops = Shops(),
    /** Null when no plan was kept for it. */ val budget: PlanKept? = null, val bills: List<BillKept> = emptyList(), val money: MoneyMoved = MoneyMoved(), /** The periods up to this one, the oldest first. */ val history: List<PastPeriod> = emptyList(),
    val subscriptions: Subscriptions = Subscriptions(), /** Null until a period is over. */ val score: Score? = null, /** Null for old periods. */ val coach: Coach? = null, val good: WentWell? = null, val goodPeriod: String = "") {
    val cycle: Boolean get() = kind == CYCLE
    /** The months it lies in, for the entries behind a figure. */
    val months: List<YearMonth> get() {
        val last = YearMonth.from((end ?: return emptyList()).let { if (open && today != null) minOf(it, today) else it })
        return generateSequence(YearMonth.from(start ?: return emptyList())) { it.plusMonths(1) }.takeWhile { it <= last }.toList()
    }
    operator fun contains(day: LocalDate?): Boolean = day != null && (start == null || day >= start) && (end == null || day <= end)

    companion object { const val MONTH = "month"; const val CYCLE = "cycle" }
}

@Serializable data class Period(val period: String, val label: String = "", val open: Boolean = false)

/** What this one is held against: [prev], and the average of so many periods. [days]: it isn't over, so only so many days of the others count. */
@Serializable data class Compared(val averageOf: Int = 0, val days: Int? = null, val prev: String = "")
@Serializable data class SpentTotals(val amount: Amount? = null, val avg: Amount? = null, val prev: Amount? = null)

/** Spending added up day by day. [prev]: the whole period before. */
@Serializable data class Pace(
    val days: List<Amount> = emptyList(), val prev: List<Amount>? = null, val prevLabel: String = "", /** How many days the period has, and how many of them are gone. */ val length: Int = 0, val gone: Int = 0, val start: Day = null,
    val planned: Amount? = null, val perDay: Amount? = null, /** What is left of the plan for each day still to come. */ val leftPerDay: Amount? = null, val leftDays: Int? = null) {
    /** Two days are too few to speak of a pace. */
    fun early(open: Boolean): Boolean = open && days.size < 3
}
@Serializable data class Share(val name: String, val amount: Amount, val count: Int = 0, val avg: Amount? = null, val prev: Amount? = null)
@Serializable data class Unsorted(val amount: Amount? = null, val count: Int = 0)
/** [more]: how many shops aren't in [rows]. */
@Serializable data class Shops(val rows: List<Shop> = emptyList(), val more: Int = 0)
@Serializable data class Shop(val name: String, val category: String = "", val count: Int = 0, val amount: Amount)

/** The budget as it was planned, next to what was paid. */
@Serializable data class PlanKept(val planned: Amount, val paid: Amount, val rows: List<PlanLine> = emptyList())
@Serializable data class PlanLine(val name: String, val category: String = "", val planned: Amount, val paid: Amount) {
    val over: BigDecimal get() = (paid - planned).max(BigDecimal.ZERO)
    val left: BigDecimal get() = (planned - paid).max(BigDecimal.ZERO)
}
/** A bill that came due. [paid] is empty when nobody recorded it. */
@Serializable data class BillKept(val name: String, val due: Day = null, val paid: Day = null, val onTime: Boolean = false, val from: String = "")

/** Whatever isn't known is null, never zero. */
@Serializable data class MoneyMoved(
    val income: Amount? = null, val paychecks: Int? = null, val spent: Amount? = null, val installmentsPaid: Amount? = null, val donations: Amount? = null, /** Without the interest, which is in the spending. */ val loanPrincipalPaid: Amount? = null,
    val saved: Amount? = null, val leftOver: Amount? = null, /** 0.2 is a fifth of the income. */ val savingsRate: Amount? = null, val savingsStart: Amount? = null, val savingsEnd: Amount? = null, val emergencyMonths: Amount? = null, val bankFees: Amount? = null,
    val debtStart: Amount? = null, val debtNew: Amount? = null, val debtEnd: Amount? = null, val ribaPaid: Amount? = null, val peopleOwedEnd: Amount? = null, val billsDue: Int = 0, val billsOnTime: Int = 0) {
    /** What was paid off the loans. Below zero: they grew. */
    val paidDown: BigDecimal? get() = if (debtEnd == null) null else (debtStart ?: BigDecimal.ZERO) + (debtNew ?: BigDecimal.ZERO) - debtEnd
}
@Serializable data class PastPeriod(val period: String, val label: String = "", val open: Boolean = false, val income: Amount? = null, val out: Amount? = null, val savingsRate: Amount? = null, val debt: Amount? = null, val riba: Amount? = null)

@Serializable data class Subscriptions(val rows: List<Subscription> = emptyList(), val yearly: Amount? = null)
/** [planned]: only in the budget so far. [guessed]: taken as monthly after one charge. [was]: its price before, when it changed. */
@Serializable data class Subscription(val name: String, val amount: Amount, val every: String = "", val yearly: Amount, val planned: Boolean = false, val guessed: Boolean = false, val was: Amount? = null, val last: Day = null)

/** How the last closed period went, from 0 to 100, against this person's own past only. [score] is null until two parts can be worked out. */
@Serializable data class Score(
    val score: Int? = null, val period: String = "", val before: Int? = null, val beforeLabel: String = "", val best: Int? = null, /** The same parts were counted last time. */ val sameParts: Boolean = true,
    val parts: List<ScorePart> = emptyList(), val history: List<PastScore> = emptyList())
/** [why]: what it is worked out from, or why it can't be [counted]. [how]: the rule. */
@Serializable data class ScorePart(val key: String, val label: String, val weight: Int = 0, val value: Int? = null, val counted: Boolean = false, val why: String = "", val how: String = "")
@Serializable data class PastScore(val period: String, val label: String = "", val score: Int? = null)

@Serializable data class WentWell(val text: String, val figures: List<Told> = emptyList())
/** A figure in the server's own words. */
@Serializable data class Told(val label: String, val value: String)

/** At most three things to do. [hidden]: the ones this person sent away. */
@Serializable data class Coach(val items: List<Advice> = emptyList(), val hidden: List<Int> = emptyList(), val past: List<Taken> = emptyList())
@Serializable data class Advice(
    val id: Int, val rule: String = "", val title: String, val text: String, val figures: List<Told> = emptyList(), val href: String = "", val action: String = "", val status: String = SHOWN,
    /** The month in which advice like this helped, or empty. */ val worked: String = "") {
    val taken: Boolean get() = status == ACCEPTED
    companion object { const val SHOWN = "shown"; const val ACCEPTED = "accepted"; const val DISMISSED = "dismissed" }
}
/** What became of advice this person took on: better, same or worse. */
@Serializable data class Taken(val text: String, val outcome: String = "", val period: Month = null) {
    companion object { const val BETTER = "better"; const val WORSE = "worse" }
}

/** Where a chart draws its lines: whole round steps, about three of them, from zero or under the lowest value to the highest or just over it. */
fun marks(values: List<BigDecimal>): List<Long> {
    val (least, most) = minOf(0.0, values.minOfOrNull { it.toDouble() } ?: 0.0) to maxOf(0.0, values.maxOfOrNull { it.toDouble() } ?: 0.0)
    val third = (if (most > least) most - least else 1.0) / 3
    val unit = 10.0.pow(floor(log10(third)))
    val step = listOfNotNull(1.0, 2.0, 2.5.takeIf { unit >= 10 }, 5.0, 10.0).map { it * unit }.first { it >= third * .9999 }.coerceAtLeast(1.0).toLong()
    return generateSequence(floor(least / step).toLong() * step) { it + step }.takeWhile { it < most + step * .999 }.toList()
}
