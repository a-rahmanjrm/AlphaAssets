package com.alphaassets.core

import java.math.BigDecimal
import java.math.BigDecimal.ZERO
import java.time.LocalDate

// Who a new entry is most likely with, and the report someone is sent. The website works both out the same way in
// static/features/debt_report.js, and tests/debt_reports.json tests both.

/** The people, [most] of them, a new entry is most likely with: first those it would pay back, who owes the most first, then whoever there was money with last. The [chosen] one is always among them. */
fun List<Person>.likely(gave: Boolean, chosen: Person? = null, most: Int = 3): List<Person> {
    val pays = { p: Person -> p.balance.signum() == if (gave) -1 else 1 }
    val row = filter { !it.isArchived || it == chosen }
        .sortedWith(compareByDescending<Person> { pays(it) }.thenByDescending { if (pays(it)) LocalDate.MAX else it.lastDay ?: LocalDate.MIN }.thenByDescending { it.balance.abs() }.thenBy { it.fullName }).take(most)
    return if (chosen == null || chosen in row) row else listOf(chosen) + row.take(most - 1)
}

private val Lent.signed get() = if (gave) amount else amount.negate()
private fun List<Lent>.total() = sumOf { it.amount }

/** The entries since nothing was open between the two, the oldest first. When nothing is open now: those of the account they closed last. */
fun List<Lent>.account(): List<Lent> {
    val all = sortedWith(compareBy<Lent> { it.txnDate ?: LocalDate.MIN }.thenBy { it.id })
    var sum = ZERO
    var from = 0
    all.forEachIndexed { i, one -> sum += one.signed; if (sum.signum() == 0 && i < all.lastIndex) from = i + 1 }
    return all.drop(from)
}

/** What is still to be paid back, day by day. What came back is taken off the nearest day first, as on the server. */
private fun List<Lent>.dues(left: BigDecimal): Map<LocalDate, BigDecimal> {
    val open = filter { it.signed.signum() == left.signum() }.sortedWith(compareBy<Lent> { it.dueDate ?: LocalDate.MAX }.thenBy { it.txnDate ?: LocalDate.MIN }.thenBy { it.id })
    val days = linkedMapOf<LocalDate, BigDecimal>()
    var paid = open.total() - left.abs()
    for (one in open) {
        val off = paid.min(one.amount)
        paid -= off
        if (one.amount > off) one.dueDate?.let { days[it] = (days[it] ?: ZERO) + one.amount - off }
    }
    return days
}

/** The message with somebody's debts, for WhatsApp: *…* is bold there. */
object DebtReport {
    /** The app's own sentences, with %s where something goes in. */
    class Words(
        val title: String, val hi: String, val youGot: String, val youPaid: String, val iGot: String, val iPaid: String, /** What came before the entries that are written out. */ val upTo: String,
        val total: String, val left: String, val leftForMe: String, val even: String, val by: String, val wasDue: String, val thanks: String)

    /** Entries of one kind that are written out. The older ones are one line. */
    private const val MOST = 40
    private val FROM_A_MESSAGE = Regex("\\s*\\(SMS\\)$")
    private val GAPS = Regex("\\s+")

    /** In Arabic the pound is ج.م, as people there write it. */
    private fun money(amount: BigDecimal) = if (Tongue.now.rtl && Money.main == "EGP") Money.amount(amount) + " ج.م" else Money.egp(amount).replace('\u00A0', ' ')
    private fun bold(amount: BigDecimal) = "*${money(amount)}*"

    fun text(name: String, entries: List<Lent>, today: LocalDate, words: Words): String {
        val all = entries.account()
        if (all.isEmpty()) return ""
        val days = Tongue.now.days
        val steps = all.runningFold(ZERO) { sum, one -> sum + one.signed }
        val left = steps.last()
        val theyOwe = if (left.signum() != 0) left.signum() > 0 else all[0].gave
        /** Each owed the other at some time, so nothing in it is just paid back. */
        val turned = steps.any { it.signum() > 0 } && steps.any { it.signum() < 0 }

        fun part(gave: Boolean): String {
            val those = all.filter { it.gave == gave }
            if (those.isEmpty()) return ""
            val back = gave != theyOwe && !turned
            val older = if (those.size > MOST) those.dropLast(MOST - 1) else emptyList()
            return buildList {
                add("${if (back) "✅" else "💸"} *${if (gave) { if (back) words.iPaid else words.youGot } else if (back) words.youPaid else words.iGot}*")
                if (older.isNotEmpty()) add("• ${words.upTo.format(older.last().txnDate?.let(days::dated).orEmpty())} (${older.size}): ${bold(older.total())}")
                for (one in those.drop(older.size)) {
                    val what = one.description.replace(FROM_A_MESSAGE, "").replace(GAPS, " ").trim()
                    add("• " + one.txnDate?.let { days.dated(it) + ": " }.orEmpty() + bold(one.amount) + if (what.isEmpty()) "" else "\n  $what")
                }
                if (those.size > 1) add("${words.total}: ${bold(those.total())}")
            }.joinToString("\n")
        }

        val dues = if (left.signum() == 0) emptyMap() else all.dues(left)
        val whole = dues.size == 1 && dues.values.first().compareTo(left.abs()) == 0
        val end = listOf(if (left.signum() == 0) "🎉 *${words.even}*" else "💰 *${if (theyOwe) words.left else words.leftForMe}: ${money(left.abs())}*") +
            dues.map { (day, rest) -> "📅 " + (if (day < today) words.wasDue else words.by).format(days.long(day)) + if (whole) "" else ": ${bold(rest)}" }
        return listOf("🧾 *${words.title.format(days.long(today))}*\n${words.hi.format(firstName(name))} 👋", part(theyOwe), part(!theyOwe), end.joinToString("\n"), "${words.thanks} 🙏").filter { it.isNotEmpty() }.joinToString("\n\n")
    }
}
