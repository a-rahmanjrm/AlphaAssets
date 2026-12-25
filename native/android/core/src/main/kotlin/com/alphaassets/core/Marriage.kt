package com.alphaassets.core

import java.math.BigDecimal
import java.time.YearMonth
import kotlinx.serialization.Serializable

/** The wedding planner: a checklist with prices, the help that is expected, and what every month until then holds. It is apart from the daily money. */
@Serializable data class Marriage(val settings: Settings, val summary: Summary, val purchases: List<Item> = emptyList(), val contributions: List<Gift> = emptyList(), val months: List<WeddingMonth> = emptyList()) {
    @Serializable data class Settings(/** The wedding month, null until it is set. */ val target: Month = null, val budget: Amount, val fundBalance: Amount, val monthlySaving: Amount)
    @Serializable data class Summary(
        val budget: Amount, val budgetRemaining: Amount, val currentFund: Amount, val currentMonth: Month = null, val expectedTotal: Amount, val fundingGap: Amount, val itemsBought: Int, val itemsTotal: Int, /** Still to buy and without a price. */ val itemsUnpriced: Int,
        val leftToBuy: Amount, val projectedFunds: Amount, /** What the Savings account holds. It isn't part of this plan. */ val savingsAccount: Amount, val shortfallMonths: List<Month> = emptyList(), val spent: Amount, val totalPlanned: Amount,
        val unscheduledCount: Int, val unscheduledTotal: Amount)
    @Serializable data class Item(
        val id: Int, val name: String, val category: String, val room: String = "", /** 0: no price yet. */ val estimate: Amount, /** What was paid for it. */ val actual: Amount? = null, /** Null: not scheduled. */ val plannedMonth: Month = null,
        val isPurchased: Flag = false, val overdue: Flag = false) {
        val bought get() = isPurchased
        val cost: BigDecimal get() = if (bought) actual ?: estimate else estimate
    }
    @Serializable data class Gift(val id: Int, val name: String, val amount: Amount, val expectedMonth: Month = null, val isReceived: Flag = false, val overdue: Flag = false)

    val unscheduled get() = purchases.filter { !it.bought && it.plannedMonth == null }
    /** The words that were used before, for the next item. */
    val categories get() = purchases.map { it.category }.distinct()
    val rooms get() = purchases.map { it.room }.filter { it.isNotEmpty() }.distinct()
    /** The month the forecast ends with. */
    val last: YearMonth? get() = months.lastOrNull()?.month
}
/** One month of the forecast. [savedCustom]: that month alone has another amount than the usual one. */
@Serializable data class WeddingMonth(
    val month: Month = null, val opening: Amount, val saved: Amount, val savedCustom: Flag = false, val contributions: List<Marriage.Gift> = emptyList(), val purchases: List<Marriage.Item> = emptyList(), val closing: Amount, val shortfall: Flag = false)
