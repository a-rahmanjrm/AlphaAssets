package com.alphaassets.core

import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Next month around the debts, and gold and silver, from the server's own answers. */
class AheadTest {
    private inline fun <reified T> sample(name: String): T = Answers.decodeFromString(checkNotNull(javaClass.getResource("/samples/$name.json")) { name }.readText())
    private fun d(text: String) = BigDecimal(text)
    private fun BigDecimal.eq(text: String) = assertEquals(text, 0, compareTo(d(text)))

    @Test fun `debts in installments`() {
        val n = sample<NextMonth>("nour-next-month-debts")
        val (karim, ali) = n.debts.rows
        assertTrue(n.debts.inParts && karim.own && !ali.own)
        karim.pay.eq("656"); karim.cost.eq("56"); assertEquals(4, karim.ahead.months)
        n.debts.parts!!.newDisc.eq(n.newDisc.toPlainString())
        n.carried.eq((n.disc + d("2050")).toPlainString())
        n.planned.eq((n.itemsTotal + n.installmentsTotal + n.loansTotal + d("56")).toPlainString())
        n.expensesNeeded.eq((n.planned - n.carried - n.coming.total).toPlainString())
        assertTrue(n.forecast.months >= 2 && n.forecast.rows.isNotEmpty() && n.forecast.left != null)
    }

    @Test fun `the phone's own sum is the server's`() {
        for (one in sample<NextMonth>("nour-next-month-debts").debts.rows) {
            val mine = payBack(one.owed - one.thisMonth, one.monthly, one.fee, one.rate)!!
            assertEquals(one.ahead.months, mine.months); mine.cost.eq(one.ahead.cost.toPlainString())
        }
        monthlyFor(d("1000"), 3).eq("333.34")
        assertEquals(3, payBack(d("1000"), d("333.34"), BigDecimal.ZERO, BigDecimal.ZERO)!!.months)
        assertNull(payBack(d("1000"), d("1"), BigDecimal.ZERO, BigDecimal.ZERO))
        assertNull(payBack(d("1000"), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO))
    }

    @Test fun `a server from before knows neither`() {
        val n = sample<NextMonth>("nour-next-month")
        assertTrue(n.debts.rows.isEmpty() && n.forecast.months == 0)
        n.carried.eq(n.disc.toPlainString())
    }

    @Test fun `gold and silver`() {
        val m = sample<Metals>("nour-metals")
        assertTrue(m.known && m.mine.single().metal!!.let { it.metal == Metals.GOLD && it.purity.isEmpty() && it.now == null })
        m.rows.first { it.purity == "21" }.gram!!.eq("4923.08"); m.ounce.gold!!.usd.eq("3500"); m.dollar!!.rate.eq("50")
        assertTrue(m.rows.all { it.purity in Metals.PURE.getValue(it.metal) })
        assertFalse(Metals().known)
    }
}
