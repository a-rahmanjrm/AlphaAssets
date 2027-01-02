package com.alphaassets.core

import java.math.BigDecimal
import java.math.RoundingMode
import kotlinx.serialization.Serializable

/** What the person owes people, as next month's plan sees it: paid at once, or in installments. Free to spend always takes off all of it. */
@Serializable data class Owing(
    /** [PARTS] or all at once. */ val mode: String = "all", val owed: Amount = BigDecimal.ZERO, /** What next month pays. */ val pay: Amount = BigDecimal.ZERO,
    /** Owed, but not asked of next month. */ val later: Amount = BigDecimal.ZERO, /** Next month's fees and interest. */ val cost: Amount = BigDecimal.ZERO,
    val all: Way? = null, val parts: Way? = null, val rows: List<Owed> = emptyList()) {
    val inParts get() = mode == PARTS

    /** What one of the two ways asks of next month, and what it leaves. */
    @Serializable data class Way(val pay: Amount, val needed: Amount, val newDisc: Amount)
    companion object { const val PARTS = "parts"; const val ALL = "all"; const val MOST_MONTHS = 120 }
}

/** One person who gets money back. [part]: off the debt next month, [cost]: its fees and interest, [pay]: both. [own]: the person chose this, it isn't the app's six months. */
@Serializable data class Owed(
    val uid: String, val name: String, val owed: Amount, val own: Boolean = false, val monthly: Amount, val fee: Amount = BigDecimal.ZERO, /** Percent a month of what is left. */ val rate: Amount = BigDecimal.ZERO,
    /** Still to pay out of this month's money. */ val thisMonth: Amount = BigDecimal.ZERO, val part: Amount, val cost: Amount = BigDecimal.ZERO, val pay: Amount, val ahead: Ahead = Ahead(), /** Has to be back by a day. */ val due: Due? = null, val face: String = "") {
    @Serializable data class Ahead(val months: Int = 0, /** All fees and interest together. */ val cost: Amount = BigDecimal.ZERO)
    @Serializable data class Due(val amount: Amount, val day: Day = null)
    /** The day asks for more than the plan pays until then. */
    val tooLate get() = due?.takeIf { it.amount > thisMonth + part }
}

/** How a debt goes when [monthly] is paid off it every month: the same sum as the server's (features/debt_plan.py). Null when it takes too long. */
fun payBack(owed: BigDecimal, monthly: BigDecimal, fee: BigDecimal, rate: BigDecimal): Owed.Ahead? {
    if (monthly.signum() <= 0) return null
    var (left, cost, months) = Triple(owed, BigDecimal.ZERO, 0)
    while (left.signum() > 0) {
        if (++months > Owing.MOST_MONTHS) return null
        cost += fee + (left * rate).movePointLeft(2).setScale(2, RoundingMode.HALF_UP)
        left -= monthly
    }
    return Owed.Ahead(months, cost)
}

/** What a debt takes a month to be gone in so many [months]. */
fun monthlyFor(owed: BigDecimal, months: Int): BigDecimal = owed.divide(BigDecimal(months), 2, RoundingMode.CEILING)

/** A usual month of this person beside the plan, counted from their own closed months. [months]: how many; 0 when there are too few. */
@Serializable data class Forecast(
    val months: Int = 0, val usual: Amount = BigDecimal.ZERO, /** Usual, and not in the plan yet. */ val extra: Amount = BigDecimal.ZERO, /** What stays after it. Null without an expected paycheck. */ val left: Amount? = null,
    val short: Amount = BigDecimal.ZERO, /** What the aims give. */ val saved: Amount = BigDecimal.ZERO, val stillShort: Amount = BigDecimal.ZERO, /** Over so many months the debts would fit. */ val fitMonths: Int? = null, val rows: List<Usual> = emptyList()) {
    @Serializable data class Usual(val category: String, val usual: Amount, val planned: Amount = BigDecimal.ZERO, val extra: Amount = BigDecimal.ZERO, val need: String = "", /** What to spend on it instead. */ val aim: Amount? = null) {
        val less get() = aim?.takeIf { it < usual.max(planned) }
    }
}

/** Gold and silver today. */
@Serializable data class Metals(
    /** The currency of every price here. */ val main: String = "EGP", val rows: List<Gram> = emptyList(), val ounce: Ounces = Ounces(), val dollar: Dollar? = null, val source: Named = Named(), /** When the prices are from. */ val at: String = "", val mine: List<Asset> = emptyList()) {
    /** [gram]: what one costs. Null until the first price came. */
    @Serializable data class Gram(val metal: String, val purity: String, val gram: Amount? = null)
    @Serializable data class Ounces(val gold: Ounce? = null, val silver: Ounce? = null)
    @Serializable data class Ounce(val usd: Amount)
    @Serializable data class Dollar(val rate: Amount, val day: Day = null, val sourceName: String = "")
    @Serializable data class Named(val name: String = "")
    val known get() = rows.any { it.gram != null }
    companion object {
        const val GOLD = "gold"
        /** How pure each can be: gold in karats, silver in parts of a thousand. */
        val PURE = mapOf(GOLD to listOf("24", "22", "21", "18", "14"), "silver" to listOf("999", "925", "800"))
    }
}

/** What a piece of gold or silver is worth today. [purity]: empty until the person says it. [now]: null when it can't be known. */
@Serializable data class OwnMetal(val metal: String, val purity: String = "", val now: Amount? = null)

/** The credit cards in next month's plan. "Free to spend" takes off each one's whole statement: [later] is what of it waits, [cost] the interest and fees next month pays. */
@Serializable data class CardsDue(val rows: List<CardDue> = emptyList(), val owed: Amount = BigDecimal.ZERO, val pay: Amount = BigDecimal.ZERO, val later: Amount = BigDecimal.ZERO, val cost: Amount = BigDecimal.ZERO) {
    companion object { const val FULL = "full"; const val MINIMUM = "minimum"; const val PARTS = "parts"; const val MOST_MONTHS = 60 }
}
@Serializable data class CardDue(
    val id: Int, val name: String, /** On its next statement. */ val owed: Amount, /** What of it can be put in installments. */ val purchases: Amount = BigDecimal.ZERO, val islamic: Flag = false, val way: String = CardsDue.FULL,
    val pay: Amount, val later: Amount = BigDecimal.ZERO, val cost: Amount = BigDecimal.ZERO, /** Null when nobody knows the day. */ val due: Until? = null, val lateFee: Amount? = null, val minimum: Low = Low(), val parts: Parts = Parts()) {
    @Serializable data class Until(val day: Day = null, val amount: Amount = BigDecimal.ZERO, val late: Flag = false)
    /** [amount] and [rate]: null when the bank doesn't say them and the person didn't either. [interest]: what the bank adds to the rest. [months], [total]: until it is gone, paying only the minimum. */
    @Serializable data class Low(val amount: Amount? = null, val own: Flag = false, val rate: Amount? = null, val interest: Amount? = null, val months: Int? = null, val total: Amount? = null, val never: Flag = false)
    /** [monthly] and [total], all interest and fees, are null until the other three are known. */
    @Serializable data class Parts(val months: Int? = null, val rate: Amount? = null, val fee: Amount? = null, val monthly: Amount? = null, val total: Amount? = null)
}

/** Purchases in installments, as banks count them: the interest is on the whole [amount] every month. Each month, and all of the interest with the [fee]. The server's sum too (features/card_plan.py). */
fun inMonths(amount: BigDecimal, months: Int, rate: BigDecimal, fee: BigDecimal): Pair<BigDecimal, BigDecimal> =
    percentOf(amount, rate).let { interest -> monthlyFor(amount, months) + interest to interest * BigDecimal(months) + fee }
