package com.alphaassets.core

import java.math.BigDecimal
import java.math.RoundingMode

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
