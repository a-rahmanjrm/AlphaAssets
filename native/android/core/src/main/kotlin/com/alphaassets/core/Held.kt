package com.alphaassets.core

import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** One card in the wallet: a bank, a credit card, cash, or the savings that are kept apart. */
data class Held(
    val place: Place, val id: Int?, val name: String, val amount: BigDecimal, val digits: String = "", val checked: LocalDate? = null,
    /** Credit cards only: how much of it is left is [amount]. */ val limit: BigDecimal? = null, val warning: String = "",
    /** Credit cards only: what the last statement and the purchases since then ask for, when that is something. */ val due: BigDecimal? = null,
    /** Its own currency, when that isn't the main one, and what [amount] is in the main one. */ val currency: String = "", val inMain: BigDecimal? = null, /** It is part of Free to spend. */ val counts: Boolean = true, /** Its amount isn't shown: a bank message waits. */ val hidden: Boolean = false) {
    enum class Place { BANK, CARD, CASH, SAVINGS }

    /** How the app remembers this card: "bank:3", "cash". */
    val key: String get() = if (id == null) place.name.lowercase() else "${place.name.lowercase()}:$id"
}

/**
 * Everything in the wallet, from the back to the open card: savings and savings accounts, credit cards, cash, banks, and the main bank in
 * front. Accounts nobody uses yet are left out, so without a bank the wallet starts with cash.
 */
fun Dashboard.held(cash: String, saved: String): List<Held> = buildList {
    savings?.takeIf { it.signum() != 0 }?.let { add(Held(Held.Place.SAVINGS, null, saved, it, counts = false)) }
    banks.filter { it.isSavings && !it.unused }.forEach { add(it.held()) }
    cards.filterNot { it.unused }.sortedBy { it.isPrimary }.forEach { add(it.held()) }
    add(Held(Held.Place.CASH, null, cash, this@held.cash))
    banks.filterNot { it.unused || it.isSavings }.sortedBy { it.isPrimary }.forEach { add(it.held()) }
}

/** Nobody knows what is in a bank while one of its messages waits for the person. Cash and what cards have left are known. */
fun List<Held>.hideBanks(): List<Held> = map { if (it.place != Held.Place.CARD && it.id != null) it.copy(hidden = true) else it }

/** A savings account sits with the savings. */
fun BankAccount.held() = Held(if (isSavings) Held.Place.SAVINGS else Held.Place.BANK, id, name, balance, numbers.lastOrNull().orEmpty(), lastVerified, currency = if (foreign) currency else "", inMain = inMain, counts = countsInDisc)
fun CreditCard.held() = Held(Held.Place.CARD, id, name, available, numbers.lastOrNull().orEmpty(), lastVerified, creditLimit, warning, statementDue.total.takeIf { it.signum() > 0 })

/** What is spent from this card this month, newest first. */
fun Spending.of(held: Held): List<Spent> = items.filter { if (held.place == Held.Place.CASH) it.source == "cash" else held.id != null && it.accountId == held.id }

/** One bill of the month, still to pay or paid. */
data class Due(
    val kind: String, val id: Int?, val name: String, val amount: BigDecimal, val category: String = "", val due: LocalDate? = null, val overdue: Boolean = false, val covered: Boolean = true,
    /** A part of it is paid already: [paid] of [total]. */ val paid: BigDecimal? = null, val total: BigDecimal? = null, val closes: LocalDate? = null, val done: Boolean = false, /** As in [BudgetItem]. */ val icon: String = "") {
    val key: String get() = "$kind:${id ?: name}"
    companion object { const val BUDGET = "budget"; const val LOAN = "loan"; const val INSTALLMENT = "installment"; const val CARD = "card"; const val DONATION = "donation" }
}

private val CHECK = Regex("/api/budget/(\\d+)/check")

/** Budget items that were ticked or unticked on this phone and aren't on the server yet. */
fun ticks(changes: List<Waiting>): Map<Int, Boolean> = changes.filter { it.kind == Waiting.BILL && it.state == Waiting.State.WAITING }.sortedBy { it.made }.mapNotNull { change ->
    CHECK.matchEntire(change.path)?.let { it.groupValues[1].toInt() to (((Json.parseToJsonElement(change.body) as JsonObject)["to"] as? JsonPrimitive)?.booleanOrNull == true) }
}.toMap()

/** The items with what was ticked or unticked on this phone. An item that was paid in parts until it was full has nothing paid once it is unticked, like on the server. */
fun List<BudgetItem>.with(ticked: Map<Int, Boolean>): List<BudgetItem> = map { item ->
    when (val to = ticked[item.id]) { null, item.isChecked -> item; else -> item.copy(isChecked = to, paidAmount = item.paidAmount?.takeUnless { !to && it >= item.amount }) }
}

/** The month's bills in the server's order, then the budget items that are ticked. [ticked]: switched just now, not confirmed yet. */
fun bills(bills: Bills, budget: Budget?, ticked: Map<Int, Boolean> = emptyMap()): List<Due> {
    val items = budget?.items.orEmpty().associateBy { it.id }
    val open = bills.items.map { b ->
        Due(b.kind, b.id, b.name, b.amount, if (b.kind == Due.BUDGET) items[b.id]?.category.orEmpty() else "", b.due, b.overdue, b.covered, b.paid?.takeIf { it.signum() > 0 }, b.total, b.closes,
            done = b.kind == Due.BUDGET && ticked[b.id] == true, icon = if (b.kind == Due.BUDGET) items[b.id]?.icon.orEmpty() else "")
    }
    val paid = budget?.items.orEmpty().filter { (it.isChecked || ticked[it.id] == true) && open.none { o -> o.kind == Due.BUDGET && o.id == it.id } }.map {
        Due(Due.BUDGET, it.id, it.description.ifEmpty { it.category }, it.amount, it.category, done = ticked[it.id] != false, icon = it.icon.orEmpty())
    }
    return open + paid
}
