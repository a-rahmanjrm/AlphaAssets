package com.alphaassets.core

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.YearMonth
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * What a new installment plan costs a month, and its last month. Only for the form while it is filled in: the server works it out again when the plan is saved.
 * On a card the bank rounds the month down to the piaster, and the last one takes the rest.
 */
fun perMonth(total: BigDecimal, fees: BigDecimal, months: Int, onCard: Boolean): Pair<BigDecimal, BigDecimal> {
    val (all, count) = (total + fees).setScale(2, RoundingMode.HALF_UP) to BigDecimal(months)
    val month = all.divide(count, 2, if (onCard) RoundingMode.DOWN else RoundingMode.HALF_UP)
    return month to if (onCard) all - month * (count - BigDecimal.ONE) else month
}

/** A part of an income, for the same kind of form. */
fun percentOf(income: BigDecimal, percent: BigDecimal): BigDecimal = income.multiply(percent).divide(BigDecimal(100), 2, RoundingMode.HALF_UP)

/** A plan's lines by category, in the server's order. A name it doesn't know comes last, as a need. */
fun <T> List<T>.byCategory(all: List<Category>, category: (T) -> String): List<Pair<Category, List<T>>> {
    val lines = groupBy(category)
    return all.mapNotNull { c -> lines[c.name]?.let { c to it } } + lines.filterKeys { name -> all.none { it.name == name } }.map { (name, some) -> Category(name, "need") to some }
}

/** How much of the monthly budget is for needs, wants and savings. */
fun List<BudgetItem>.byNeed(all: List<Category>): List<Share> {
    val kinds = all.associate { it.name to it.need }
    return listOf("need", "want", "save").map { kind -> Share(kind, filter { (kinds[it.category] ?: "need") == kind }.sumOf { it.amount }) }.filter { it.amount.signum() > 0 }
}

/** What the savings have for this goal: what isn't set aside yet, and what it has itself. */
fun Goals.room(goal: Goal): BigDecimal = (free + goal.saved).max(BigDecimal.ZERO)

/** What can be set aside for a goal with one tap: with this month's part, and all of it. Null where that says nothing new, or where the savings don't have it. */
fun Goals.offers(goal: Goal): Pair<BigDecimal?, BigDecimal?> {
    val all = goal.target.takeIf { it.signum() > 0 && it <= room(goal) }
    val month = goal.monthly?.let { (goal.saved + it).min(room(goal)) }?.takeIf { it > goal.saved && it.compareTo(goal.target) != 0 }
    return month to all
}

/** The months before this one, from the first one that anything was spent in. */
fun Spending.earlier(): List<YearMonth> {
    val (first, now) = (firstDay?.let(YearMonth::from) ?: return emptyList()) to (Days.month(month) ?: return emptyList())
    return generateSequence(now.minusMonths(1)) { it.minusMonths(1) }.takeWhile { it >= first }.toList().asReversed()
}

/** What was spent, less what came back. */
fun List<Spent>.net(): BigDecimal = sumOf { if (it.refund) it.amount.negate() else it.amount }

/** Where the early warning of a limit starts: above a floor, under a ceiling. Null: there is none. Only for the form, the server works it out itself. */
fun warnsFrom(way: String, amount: BigDecimal, warnAt: Int): BigDecimal? {
    val (hundred, share) = BigDecimal(100) to BigDecimal(warnAt)
    return if (warnAt !in 1..99 || amount.signum() <= 0 || way == Limit.PURCHASE) null
        else if (way == Limit.FLOOR) amount.multiply(hundred).divide(share, 2, RoundingMode.HALF_UP) else amount.multiply(share).divide(hundred, 2, RoundingMode.HALF_UP)
}

/** What the person said about the rows of a [Readiness]: "still correct", or another amount. The same rules as on the web page. */
@Serializable data class Checked(val ticks: Set<String> = emptySet(), val typed: Map<String, Amount> = emptyMap()) {
    /** The amount that was typed for this row, when it isn't the one the row has. */
    fun typed(row: Check): BigDecimal? = typed[row.key]?.takeIf { row.typed && it.compareTo(row.amount) != 0 }
    fun done(row: Check): Boolean = row.status == "ok" || row.status == "info" || row.key in ticks || typed(row) != null
    fun open(rows: List<Check>): Int = rows.count { !done(it) }
    fun tick(row: Check, on: Boolean): Checked = Checked(if (on) ticks + row.key else ticks - row.key, typed - row.key)
    /** Typing what is there already is a yes too. */
    fun type(row: Check, amount: BigDecimal): Checked = if (amount.compareTo(row.amount) == 0) tick(row, true) else Checked(ticks - row.key, typed + (row.key to amount))

    /** What goes with the paycheck. */
    fun body(rows: List<Check>): JsonObject {
        fun amounts(kind: String) = rows.filter { it.kind == kind }.mapNotNull { row -> typed(row)?.let { row.id.toString() to it } }.toMap()
        return body("banks" to amounts(Check.BANK), "cards" to amounts(Check.CARD), "confirmed" to rows.map { it.key }.filter { it in ticks })
    }
}

/** 1st, 2nd, 3rd, 11th */
fun nth(n: Int): String = "$n" + if (Tongue.now != Tongue.EN) "" else if (n % 100 in 11..13) "th" else when (n % 10) { 1 -> "st"; 2 -> "nd"; 3 -> "rd"; else -> "th" }

/** What someone is called, however it was typed: "  mona EXAMPLE" is Mona Example. The server looks for people the same way. */
fun sameName(a: String, b: String): Boolean = a.trim().replace(SPACES, " ").equals(b.trim().replace(SPACES, " "), ignoreCase = true)
private val SPACES = Regex("\\s+")

/** Who owes the most first, whoever is settled last. */
fun List<Person>.bySize(): List<Person> = sortedWith(compareByDescending<Person> { it.balance.abs() }.thenBy { it.fullName })

/** What all of them owe, and what is owed to all of them. */
fun List<Person>.between(): Pair<BigDecimal, BigDecimal> = sumOf { it.balance.max(BigDecimal.ZERO) } to sumOf { it.balance.negate().max(BigDecimal.ZERO) }

/** For the square next to a name: ME for Mona Example. The letters of other alphabets change next to each other, so there one is enough. */
fun initials(name: String): String {
    val words = name.trim().split(SPACES).map { w -> w.dropWhile { !it.isLetterOrDigit() } }.filter { it.isNotEmpty() }
    val letters = listOfNotNull(words.firstOrNull(), words.lastOrNull().takeIf { words.size > 1 }).map { String(Character.toChars(it.codePointAt(0))).uppercase() }
    return if (letters.all { it[0] < '\u0250' }) letters.joinToString("") else letters.first()
}
