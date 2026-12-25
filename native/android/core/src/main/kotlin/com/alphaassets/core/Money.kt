package com.alphaassets.core

import java.math.BigDecimal
import java.math.RoundingMode

/** Money the way the web app writes it: 1,234.50 and EGP 1,234.50, with a real minus sign. Never a binary float. */
object Money {
    const val MINUS = '\u2212'

    /** The whole part and the cents apart, for the big figures: "72,988" and ".71". */
    fun parts(value: BigDecimal): Pair<String, String> {
        val text = amount(value)
        return text.substringBefore('.') to "." + text.substringAfter('.')
    }

    fun amount(value: BigDecimal, places: Int = 2): String {
        val rounded = value.setScale(places, RoundingMode.HALF_UP)
        val plain = rounded.abs().toPlainString()
        val whole = plain.substringBefore('.')
        val grouped = whole.reversed().chunked(3).joinToString(",").reversed()
        return (if (rounded.signum() < 0) "$MINUS" else "") + grouped + if (places > 0) "." + plain.substringAfter('.') else ""
    }

    /** The main currency of the database on screen: set from the server's answer, EGP until then. */
    @Volatile var main: String = "EGP"

    /** The main currency's amount, as before the currencies came: the name is kept so that the screens don't change. */
    fun egp(value: BigDecimal): String = of(main, value)

    /** The same without ".00", as the server writes it in its sentences: EGP 4,000 but EGP 5,432.29. */
    fun brief(value: BigDecimal): String = egp(value).removeSuffix(".00")

    /** The space between the two never breaks, so that a line doesn't end with a lonely "EGP". */
    fun of(currency: String, value: BigDecimal): String = amount(value).let { if (it[0] == MINUS) "$MINUS$currency\u00A0${it.drop(1)}" else "$currency\u00A0$it" }

    /** The server's sentences have plain spaces: "EGP 2,199" must not be torn apart at the end of a line. */
    fun tied(sentence: String): String = if (' ' in sentence) sentence.replace(TORN, "$1\u00A0") else sentence
    private val TORN = Regex("\\b([A-Z]{3}) (?=\\d)")

    /** An Arabic word pulls the figures behind it in an English line to its other side: "60.1 ,18,000.00%". An unseen mark at the end of the Arabic part, with a number that belongs to it, keeps the rest in its order. */
    fun inOrder(line: String): String = when {
        Tongue.now.rtl -> if (line.none(::arabic)) line else line.replace(", ", "، ").replace(FIGURE) { "$ISOLATED${it.value}$TOGETHER" }
        line.none { it in 'A'..'Z' || it in 'a'..'z' } -> line
        else -> line.replace(ARABIC) { it.value + LEFT_TO_RIGHT }
    }
    fun arabic(letter: Char): Boolean = letter in '\u0600'..'\u08FF' || letter in '\uFB50'..'\uFDFF' || letter in '\uFE70'..'\uFEFC'

    /** On an Arabic page: does this text run from right to left? One Arabic word is enough, unless it is only quoted in a long sentence in Latin letters. */
    fun runsArabic(text: String): Boolean { val own = text.count(::arabic); return own > 0 && text.count { it in 'a'..'z' || it in 'A'..'Z' } <= own * 12 }
    /** In an Arabic line a figure keeps its sign, its currency and its percent on the side they are read from: −512.10, EGP 1,200.00, 50%, 3-5, •• 4444. */
    private val FIGURE = Regex("(?<![A-Za-z\\d])(?:(?:≈ )?[−+]?(?:[A-Z]{3}[ \u00A0])?[−+]?\\d(?:[\\d,.:/–-]*\\d)?%?|•+[ \u00A0]?\\d+)")
    private const val ISOLATED = '\u2066'
    private const val TOGETHER = '\u2069'
    private const val LEFT_TO_RIGHT = '\u200E'
    private val ARABIC = "[\\u0590-\\u08FF\\uFB1D-\\uFDFF\\uFE70-\\uFEFC]".let { letter ->
        val number = "[0-9]+%?(?![0-9.,:]*[0-9])"            // 10 in a name, but not the 1 of 1,234.50
        Regex("$letter(?:(?:[^\\n,;:()·•–|A-Za-z0-9.]|[.,:;](?=\\S)|$number)*(?:$letter|$number))?")
    }

    /** 6 for 6.00, 6.25 for 6.250: for a figure that goes back into the keypad. */
    fun plain(value: BigDecimal, places: Int = 2): String = value.setScale(places, RoundingMode.HALF_UP).stripTrailingZeros().let { if (it.scale() < 0) it.setScale(0) else it }.toPlainString()

    /** 24%, 26.8%: one place is enough to compare two offers. */
    fun percent(value: BigDecimal): String = plain(value.setScale(1, RoundingMode.HALF_UP)) + "%"

    /** What someone pasted: "1,234.50", "EGP 1,234.50", Arabic digits. Null when it isn't one number. */
    fun read(text: String): BigDecimal? {
        val clean = western(text).replace(Regex("(?i)egp|le|جنيه|ج\\.م\\.?"), "").replace(Regex("[\\s,\u200E\u200F\u00A0]"), "").replace(MINUS, '-')
        return if (Regex("-?(\\d+(\\.\\d*)?|\\.\\d+)").matches(clean)) clean.toBigDecimal() else null
    }

    /** Arabic and Persian digits as Western ones. */
    fun western(text: String): String = buildString {
        for (c in text) append(when (c) {
            in '\u0660'..'\u0669' -> '0' + (c - '\u0660')
            in '\u06F0'..'\u06F9' -> '0' + (c - '\u06F0')
            '\u066B' -> '.'
            '\u066C' -> ','
            else -> c
        })
    }
}
