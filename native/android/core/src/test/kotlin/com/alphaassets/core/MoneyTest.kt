package com.alphaassets.core

import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MoneyTest {
    private fun d(text: String) = BigDecimal(text)

    @Test fun `money is written like on the web`() {
        assertEquals("1,234.50", Money.amount(d("1234.5")))
        assertEquals("EGP\u00A00.00", Money.egp(d("0")))
        assertEquals("EGP\u00A0100.00", Money.egp(d("99.99999999999")))
        assertEquals("\u2212EGP\u00A0626.25", Money.egp(d("-626.25")))
        assertEquals("\u22121,000,000.01", Money.amount(d("-1000000.005")))
        assertEquals("0.00", Money.amount(d("-0.004")))
        assertEquals("72,988" to ".71", Money.parts(d("72988.71")))
        assertEquals(listOf("EGP\u00A04,000", "\u2212EGP\u00A01,432.29", "EGP\u00A02,044.50"), listOf("4000.0", "-1432.29", "2044.5").map { Money.brief(d(it)) })
        assertEquals("Most of it was Other (EGP\u00A02,199). Change the EGP amount.", Money.tied("Most of it was Other (EGP 2,199). Change the EGP amount."))
        assertEquals("125", Money.amount(d("125.4"), 0))
        assertEquals("6", Money.plain(d("6.00")))
        assertEquals("100", Money.plain(d("100")))
        assertEquals("6.25", Money.plain(d("6.250")))
    }

    @Test fun `figures behind an Arabic word keep their order`() {
        val lines = listOf("Riba (ربا|), 18,000.00, 60.1% a year", "شركة 10|, 500.00 left", "Paid to كارفور| 1,234.50", "ش.م.م|, EGP 5", "كارفور مصر|, paid", "خصم 10%| off", "Sofa, 500.00", "قرض حسن, 500.00")
        for (line in lines) assertEquals(line.replace("|", "\u200E"), Money.inOrder(line.replace("|", "")))
    }

    @Test fun `pasted amounts are read, anything else is not`() {
        for (text in listOf("1,234.50", " EGP 1,234.50 ", "١٬٢٣٤٫٥٠", "۱۲۳۴٫۵", "1234.5", "1 234.50")) assertEquals(text, 0, Money.read(text)!!.compareTo(d("1234.5")))
        assertEquals(d("-5"), Money.read("\u22125"))
        for (text in listOf("", "abc", "1.2.3", "12/24", "call 123 or 456")) assertNull(text, Money.read(text))
    }

    private fun total(typed: String) = when (val t = Sum.evaluate(typed)) { is Total.Is -> t.value.toPlainString(); is Total.Wrong -> t.problem.name; Total.Empty -> "empty" }

    @Test fun `the keypad works sums out`() {
        val sums = mapOf("2+3*4" to "14.00", "(2+3)*4" to "20.00", "10/4" to "2.50", "10/3" to "3.33", "0.1+0.2" to "0.30", "5/0" to "DIVIDE_BY_ZERO", "(5+3" to "8.00", "7-" to "7.00",
            "..5" to "CHECK_THE_SUM", "120+3*15" to "165.00", "50+" to "50.00", "" to "empty", "(" to "empty", "850*(" to "850.00", "999999999*9999" to "TOO_BIG", "-5+2" to "-3.00", "2*(3-(4" to "-2.00",
            "(10/3)*3" to "10.00", "1000000*1000000" to "TOO_BIG", "0.005" to "0.01", ")2(" to "CHECK_THE_SUM")
        for ((typed, result) in sums) assertEquals(typed, result, total(typed))
    }

    private fun keys(keys: String, start: Sum = Sum()) = keys.fold(start) { sum, key -> sum.press(key) ?: sum }

    @Test fun `keys follow the web keypad`() {
        assertEquals("120 + 45", keys("120+45").shown)
        assertEquals("0.5", keys("..5").typed)
        assertEquals("1.25", keys("1.259").typed)
        assertEquals("2*(3+4", keys("2(3+4").typed)
        assertEquals("2 × (3 + 4", keys("2(3+4").shown)
        assertEquals(1, keys("2(3+4").open)
        assertEquals("(2+3)*4", keys("(2+3)4").typed)
        assertEquals("5+", keys("5-+").typed)
        assertEquals("7", keys("007").typed)
        assertEquals("123456789", keys("1234567890").typed)
        assertEquals("1,234,567", keys("1234567").shown)
        assertEquals("165", keys("120+45=").typed)
        assertNull(Sum("5/0").press('='))
        assertNull(Sum().press('-'))
        assertEquals("-", Sum(accepts = Accepts(negative = true)).press('-')!!.typed)
        assertNull(Sum().press(')'))
        assertNull(Sum(accepts = Accepts(whole = true)).press('.'))
        assertEquals("12", keys("123<").typed)
        assertEquals("", keys("12+3C").typed)
        assertEquals("(\u22122 + 5", keys("(-2+5").shown)
    }

    @Test fun `an amount to start from is replaced by a digit and kept by an operator`() {
        val start = Sum.of(d("4707.94"))
        assertEquals("5", start.press('5')!!.typed)
        assertEquals("4707.94+", start.press('+')!!.typed)
        assertEquals("1234.5", start.paste("1,234.50")!!.typed)
        assertEquals(start, start.paste("nothing") ?: start)
        assertNull(start.paste("-5"))
    }

    @Test fun `only values the field takes can be saved`() {
        assertNull(Sum("").ready())
        assertNull(Sum("5/0").ready())
        assertNull(Sum("0", accepts = Accepts(min = d("0.01"))).ready())
        assertEquals(d("0.00"), Sum("0").ready())
        assertNull(Sum("2-5").ready())
        assertEquals(d("-3.00"), Sum("2-5", accepts = Accepts(negative = true)).ready())
        assertNull(Sum("101", accepts = Accepts(max = d("100"))).ready())
        assertNull(Sum("1.5", accepts = Accepts(whole = true)).ready())
    }

    @Test fun `dates read and write like the web`() {
        val days = Days()
        val day = LocalDate.of(2026, 12, 24)
        assertEquals("Thursday, 24 December", days.full(day))
        assertEquals("Thursday 24 December", days.due(day))
        assertEquals("24 Dec", days.short(day))
        assertEquals("24 Dec", days.short(day, day))
        assertEquals("24 Dec 2026", days.short(day, day.plusDays(9)))
        assertEquals("Thu, 24 Dec", days.weekday(day))
        assertEquals("December", days.month(YearMonth.of(2026, 12), day))
        assertEquals("December 2025", days.month(YearMonth.of(2025, 12), day))
        assertEquals(day, Days.read("2026-12-24 10:42:00"))
        assertNull(Days.read(""))
        assertEquals("00:15", Days.clock("2026-12-24 00:15"))
    }

    @Test fun `addresses become https unless they are private`() {
        fun read(text: String) = Address.read(text).let { it.address ?: it.problem!!.name }
        val expected = mapOf(
            "alpha-pc" to "http://alpha-pc:5050", "100.64.0.5" to "http://100.64.0.5:5050", "100.64.0.5:8080" to "http://100.64.0.5:8080", "192.168.1.7:80/" to "http://192.168.1.7",
            "http://10.0.2.2:5099" to "http://10.0.2.2:5099", "money.example.com" to "https://money.example.com", "money.example.com/login" to "https://money.example.com",
            "https://money.example.com:8443" to "https://money.example.com:8443", "http://money.example.com" to "NEEDS_HTTPS", "http://8.8.8.8" to "NEEDS_HTTPS", "8.8.8.8" to "https://8.8.8.8",
            "https://alpha-pc.tail1234.ts.net" to "https://alpha-pc.tail1234.ts.net", "alpha-pc.tail1234.ts.net" to "http://alpha-pc.tail1234.ts.net:5050", "" to "EMPTY", "  " to "EMPTY", "two words" to "NOT_AN_ADDRESS",
            "ftp://alpha-pc" to "NOT_AN_ADDRESS", "http://user:pass@10.0.0.1" to "NOT_AN_ADDRESS")
        for ((typed, address) in expected) assertEquals(typed, address, read(typed))
        for (host in listOf("100.63.0.1", "100.128.0.1", "172.15.0.1", "172.32.0.1", "11.0.0.1", "example.com", "fe.example.com", "2001:db8::1")) assertTrue(host, !Address.private(host))
        for (host in listOf("100.127.1.1", "172.16.0.1", "192.168.0.1", "127.0.0.1", "169.254.1.1", "::1", "fd7a:115c:a1e0::1", "fe80::1", "nas.local")) assertTrue(host, Address.private(host))
    }
}
