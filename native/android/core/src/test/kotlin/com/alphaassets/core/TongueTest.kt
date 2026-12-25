package com.alphaassets.core

import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import org.junit.After
import org.junit.Test
import org.junit.Assert.assertEquals

/** What changes with the language, and what doesn't: the figures. */
class TongueTest {
    @After fun back() { Tongue.now = Tongue.EN }
    private val day = LocalDate.of(2026, 12, 24)

    @Test fun datesInEveryLanguage() {
        assertEquals("Thursday, 24 December", Tongue.EN.days.full(day))
        assertEquals("الخميس، 24 ديسمبر", Tongue.AR.days.full(day))
        assertEquals("Jueves, 24 de diciembre", Tongue.ES.days.full(day))
        assertEquals("jueves 24 de diciembre", Tongue.ES.days.due(day))
        assertEquals("24 dic", Tongue.ES.days.short(day)); assertEquals("jue, 24 dic", Tongue.ES.days.weekday(day))
        assertEquals("يناير 2027", Tongue.AR.days.month(YearMonth.of(2027, 1), day))
        assertEquals("enero de 2027", Tongue.ES.days.month(YearMonth.of(2027, 1), day))
    }

    @Test fun figuresKeepTheirDigitsAndTheirOrderInArabic() {
        Tongue.now = Tongue.AR
        assertEquals("EGP\u00A01,200.50", Money.egp(BigDecimal("1200.5")))
        fun shown(line: String) = Money.inOrder(line).replace('\u2066', '[').replace('\u2069', ']')
        assertEquals("ادفع [EGP\u00A04,707.94] قبل [5] يناير", shown("ادفع EGP\u00A04,707.94 قبل 5 يناير"))
        assertEquals("المتاح [−EGP\u00A0512.10]", shown("المتاح −EGP\u00A0512.10"))
        assertEquals("[−512.10]، [50%] من الحد", shown("−512.10, 50% من الحد"))
        assertEquals("بطاقة [•• 4444]. باقي [3-5] أيام", shown("بطاقة •• 4444. باقي 3-5 أيام"))
        assertEquals("الرصيد المتاح [EGP99000.40].", shown("الرصيد المتاح EGP99000.40."))      // as a bank writes it
        assertEquals("ربا\u200E: A certificate pays interest, as the major bodies rule on it.", shown("ربا: A certificate pays interest, as the major bodies rule on it."))
        // without an Arabic word a line is left alone: it runs from left to right
        assertEquals("−512.10", shown("−512.10")); assertEquals("Main Bank, 3", shown("Main Bank, 3"))
    }

    @Test fun onlyEnglishCountsDaysWithLetters() {
        assertEquals("22nd", nth(22))
        Tongue.now = Tongue.ES
        assertEquals("22", nth(22))
    }

    @Test
    fun aWordQuotedInAnEnglishSentenceDoesNotTurnIt() {
        assertEquals(true, Money.runsArabic("Gold Card، المتاح 46,626.25"))
        assertEquals(false, Money.runsArabic("Main Bank"))
        assertEquals(false, Money.runsArabic("ربا: A certificate pays interest. Major fiqh bodies rule on it."))
    }
}
