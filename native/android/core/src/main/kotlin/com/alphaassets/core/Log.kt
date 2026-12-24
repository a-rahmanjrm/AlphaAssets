package com.alphaassets.core

import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.serialization.Serializable

/** What the server writes down as it happens. [key]: how the server calls it. */
enum class LogKind(val key: String) { FREE("disc"), CARDS("cc"), BUDGET("budget"), DEBTS("debts"), DONATIONS("donations"), SAVINGS("savings"), ALL("events") }

@Serializable data class Log(val rows: List<LogRow> = emptyList(), val monthly: List<LogMonth> = emptyList()) {
    /** The newest first. Only the savings come the other way round. */
    fun newest(kind: LogKind): List<LogRow> = if (kind == LogKind.SAVINGS) rows.asReversed() else rows
}

/** One line of any of these logs. Each of them fills in the fields it has. */
@Serializable data class LogRow(
    val id: Int, val amount: Amount? = null, val description: String = "", val loggedAt: String = "", val txnDate: String = "", val donationDate: String = "", val recordDate: String = "",
    /** What changed Free to spend. */ val entity: String = "", val balanceBefore: Amount? = null, val balanceAfter: Amount? = null, val txnType: String = "", val cardName: String = "", val fullName: String = "",
    val action: String = "", val category: String = "", val itemDescription: String = "", /** Against the savings before. */ val delta: Amount? = null, val entityType: String = "", val entityName: String = "") {
    private val at get() = loggedAt.ifEmpty { txnDate }.ifEmpty { donationDate }.ifEmpty { recordDate }
    val day: LocalDate? get() = Days.read(at)
    /** Empty where only the day is known. */
    val clock: String get() = Days.clock(at)
    /** How much more there was free to spend. */
    val change: BigDecimal? get() = if (balanceAfter == null || balanceBefore == null) null else balanceAfter - balanceBefore
}

/** What one month of a log comes to. */
@Serializable data class LogMonth(
    val month: Month = null, val eventCount: Int = 0, val finalBalance: Amount? = null, val total: Amount? = null, val totalDebit: Amount? = null, val totalCredit: Amount? = null,
    val totalChecked: Amount? = null, val totalUnchecked: Amount? = null, val totalGave: Amount? = null, val totalGot: Amount? = null)

/** Is every word of [query] in one of the [texts]? An amount is found however it is typed: 1200, 1,200 or ١٢٠٠. */
fun finds(query: String, texts: List<String>): Boolean {
    fun plain(text: String) = Money.western(text).lowercase().replace('-', Money.MINUS)
    val all = plain(texts.joinToString("\n"))
    val bare = all.replace(",", "")
    return plain(query).split(BLANKS).all { it in all || it.replace(",", "") in bare }
}
private val BLANKS = Regex("[\\s\u00A0]+")
