package com.alphaassets.core

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/** What a field takes. Whole numbers only, a lowest and highest value, and whether it may be below zero. [places] behind the point: two for money, more for an exchange rate. */
data class Accepts(val min: BigDecimal? = null, val max: BigDecimal? = null, val negative: Boolean = false, val whole: Boolean = false, val places: Int = 2)

enum class SumProblem { DIVIDE_BY_ZERO, TOO_BIG, CHECK_THE_SUM }

sealed interface Total {
    data object Empty : Total
    data class Is(val value: BigDecimal) : Total
    data class Wrong(val problem: SumProblem) : Total
}

/**
 * The amount keypad's sum, with the web app's own rules (static/sheets.js). A key that makes no sense changes nothing
 * and [press] answers null, so the screen can say no. [fresh] is an amount to start from: the next digit replaces it.
 */
data class Sum(val typed: String = "", val fresh: Boolean = false, val accepts: Accepts = Accepts()) {
    val total: Total by lazy(LazyThreadSafetyMode.NONE) { evaluate(typed, accepts.places) }
    val value: BigDecimal? get() = (total as? Total.Is)?.value

    /** Is there more than one number, so that showing the sum says something? */
    val isSum: Boolean get() = typed.any { it in "+*/()" } || typed.indexOf('-', 1) > 0

    /** Brackets still open: the total closes them, the screen shows them faded. */
    val open: Int get() = typed.count { it == '(' } - typed.count { it == ')' }

    /** The sum for the eye: 1,200 + 45 × (2 − 0.5 */
    val shown: String
        get() {
            val tokens = tokens(typed)
            return tokens.mapIndexed { i, t ->
                val sign = SIGNS[t]
                when {
                    sign == null -> if (t[0].isDigit() || t[0] == '.') grouped(t) else t
                    t == "-" && (i == 0 || tokens[i - 1] == "(") -> sign
                    else -> " $sign "
                }
            }.joinToString("")
        }

    fun press(key: Char): Sum? {
        val startsNew = fresh && (key.isDigit() || key == '.' || key == '(')
        var e = if (startsNew) "" else typed
        val last = e.lastOrNull()
        val tail = e.takeLastWhile { it.isDigit() || it == '.' }
        when (key) {
            in '0'..'9' -> {
                if (last == ')') e += '*'
                if ('.' in tail) { if (tail.substringAfter('.').length >= accepts.places) return null } else if (tail.length >= 9) return null
                if (tail == "0") e = e.dropLast(1)
                e += key
            }
            '.' -> {
                if (accepts.whole || '.' in tail) return null
                if (last == ')') e += '*'
                e += if (tail.isEmpty()) "0." else "."
            }
            '(' -> {
                e = e.removeSuffix(".")
                if (e.lastOrNull()?.let { it.isDigit() || it == ')' } == true) e += '*'      // 2(3 + 4) means 2 × (3 + 4)
                e += '('
            }
            ')' -> {
                if (open <= 0 || last == null || !(last.isDigit() || last == '.' || last == ')')) return null
                e = e.removeSuffix(".") + ')'
            }
            '+', '-', '*', '/' -> {
                if (e.isEmpty() || last == '(') {
                    if (key != '-' || (e.isEmpty() && !accepts.negative)) return null
                    e += key
                } else if (last != null && last in OPS) {
                    val before = e.dropLast(1).lastOrNull()
                    if ((before == null || before == '(') && key != '-') return null
                    e = e.dropLast(1) + key
                } else e = e.removeSuffix(".") + key
            }
            BACK -> e = e.dropLast(1)
            CLEAR -> e = ""
            '=' -> e = Money.plain((evaluate(e, accepts.places) as? Total.Is)?.value ?: return null, accepts.places)
            else -> return null
        }
        return copy(typed = e, fresh = false)
    }

    /** Turns the sign, for the fields that may be below zero. */
    fun turned(): Sum? = value?.let { copy(typed = Money.plain(it.negate(), accepts.places), fresh = false) }

    /** Pasted text: one amount, or nothing happens. */
    fun paste(text: String): Sum? = Money.read(text)?.takeIf { accepts.negative || it.signum() >= 0 }?.let { copy(typed = Money.plain(it, accepts.places), fresh = true) }

    /** The value when it may be saved. */
    fun ready(): BigDecimal? = value?.takeIf { v ->
        (accepts.negative || v.signum() >= 0) && (accepts.min == null || v >= accepts.min) && (accepts.max == null || v <= accepts.max) &&
            (!accepts.whole || v.stripTrailingZeros().scale() <= 0)
    }

    companion object {
        const val BACK = '<'
        const val CLEAR = 'C'
        private const val OPS = "+-*/"
        private val SIGNS = mapOf("+" to "+", "-" to "${Money.MINUS}", "*" to "×", "/" to "÷")
        private val TOO_BIG = BigDecimal("1000000000000")

        fun of(value: BigDecimal?, accepts: Accepts = Accepts()) = if (value == null) Sum(accepts = accepts) else Sum(Money.plain(value, accepts.places), true, accepts)

        private fun grouped(number: String): String {
            val whole = number.substringBefore('.')
            return whole.reversed().chunked(3).joinToString(",").reversed() + if ('.' in number) "." + number.substringAfter('.') else ""
        }

        private fun tokens(typed: String): List<String> = buildList {
            var number = ""
            for (c in typed) if (c.isDigit() || c == '.') number += c else { if (number.isNotEmpty()) add(number); number = ""; add(c.toString()) }
            if (number.isNotEmpty()) add(number)
        }

        /** Works the sum out: × and ÷ first. An unfinished end is left out ("850 +" is 850) and open brackets are closed. */
        fun evaluate(typed: String, places: Int = 2): Total {
            val tokens = tokens(typed).toMutableList()
            while (tokens.isNotEmpty() && (tokens.last() in SIGNS || tokens.last() == "(")) tokens.removeAt(tokens.lastIndex)
            if (tokens.isEmpty()) return Total.Empty
            repeat(tokens.count { it == "(" } - tokens.count { it == ")" }) { tokens += ")" }
            return try {
                val value = Reader(tokens).all()
                if (value.abs() >= TOO_BIG) Total.Wrong(SumProblem.TOO_BIG) else Total.Is(value.setScale(places, RoundingMode.HALF_UP))
            } catch (_: DivideByZero) { Total.Wrong(SumProblem.DIVIDE_BY_ZERO) } catch (_: RuntimeException) { Total.Wrong(SumProblem.CHECK_THE_SUM) }
        }
    }

    private class DivideByZero : RuntimeException()

    private class Reader(private val tokens: List<String>) {
        private var at = 0
        private fun next() = tokens.getOrNull(at)

        fun all(): BigDecimal = sum().also { require(at == tokens.size) }

        private fun sum(): BigDecimal {
            var v = product()
            while (next() == "+" || next() == "-") v = if (tokens[at++] == "+") v + product() else v - product()
            return v
        }

        private fun product(): BigDecimal {
            var v = one()
            while (next() == "*" || next() == "/") {
                val times = tokens[at++] == "*"
                val by = one()
                if (!times && by.signum() == 0) throw DivideByZero()
                v = if (times) v.multiply(by, MathContext.DECIMAL128) else v.divide(by, MathContext.DECIMAL128)
            }
            return v
        }

        private fun one(): BigDecimal = when (val t = requireNotNull(next())) {
            "-" -> { at++; one().negate() }
            "(" -> { at++; sum().also { require(next() == ")"); at++ } }
            else -> { at++; BigDecimal(t) }
        }
    }
}
