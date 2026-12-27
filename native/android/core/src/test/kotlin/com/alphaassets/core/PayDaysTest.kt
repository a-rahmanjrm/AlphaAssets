package com.alphaassets.core

import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** How the person is paid, and the months that follow from it. */
class PayDaysTest {
    private fun text(name: String) = checkNotNull(javaClass.getResource("/samples/$name.json")) { name }.readText()
    private fun JsonObject.word(name: String) = getValue(name).jsonPrimitive.content
    private inline fun <reified T> read(name: String): T = Reply(text(name), null, null).read()

    @Test fun `the person's months have the address the page asks for`() {
        val calendar = Reply(text("nour-spending-calendar"), null, null)
        val before = calendar.read<Spending>()
        assertTrue(before.pay!!.ask && before.mine!!.months.size == 5 && before.mine.months.all { it.whole })
        assertEquals("a month of the calendar is kept under its own address already", emptyList<String>(), Paths.inside(Paths.SPENDING_NOW, calendar))
        assertEquals("/api/spending?month=2026-11", Paths.spending(Stretch(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30))))

        val answer = Reply(text("nour-spending-paid"), null, null)
        val paid = answer.read<Spending>()
        val mine = paid.mine!!
        assertEquals(mine.from to mine.until, mine.months[0].let { it.from to it.until })
        assertTrue("the paycheck is late, so the month goes on", mine.open && mine.due!! < mine.until!!)
        assertTrue("less went out since the other paycheck than in the whole month", mine.since!!.total < paid.total && mine.since.day!! > mine.from!!)
        assertFalse(paid.pay!!.ask)
        val kept = Paths.inside(Paths.SPENDING_NOW, answer)
        assertEquals(mine.months.drop(1).map(Paths::spending), kept)
        assertEquals("/api/spending?at=${mine.months[1].from}", kept[0])
        for ((later, earlier) in mine.months.zipWithNext()) assertEquals("no day is missing between two months", later.from!!.minusDays(1), earlier.until)
        assertNull("a calendar month asked for by its name has none of this", read<Spending>("nour-spending").mine)
    }

    @Test fun `what is a month of the calendar`() {
        fun whole(from: String, until: String) = Stretch(LocalDate.parse(from), LocalDate.parse(until)).whole
        assertTrue(whole("2026-12-01", "2026-12-31") && whole("2028-02-01", "2028-02-29"))
        assertFalse(whole("2026-12-01", "2026-12-30") || whole("2026-11-25", "2026-12-24") || whole("2028-02-01", "2028-02-28") || Stretch().whole)
    }

    @Test fun `the form knows what is missing`() {
        val new = PayDays()
        assertEquals("a day nobody chose isn't offered as theirs", 0, new.toEdit().day)
        assertEquals("the old pay day is", 25, PayDays(day = 25, daySet = true).toEdit().day)
        assertFalse(new.toEdit().whole || new.toEdit().copy(times = PayDays.ONCE).whole)
        assertTrue(new.copy(times = PayDays.ONCE, day = 25).whole)
        val (salary, flat) = PaySource(name = "Salary", day = 25, main = true) to PaySource(name = "Flat")
        val many = PayDays(times = PayDays.MANY, day = 0, sources = listOf(salary))
        assertFalse("one paycheck isn't several", many.whole)
        assertTrue(many.copy(sources = listOf(salary, flat)).whole)
        assertFalse("the main one has to have a day", many.copy(sources = listOf(salary.copy(day = 0), flat)).whole)
        assertFalse("without a main one the month needs a day", many.copy(sources = listOf(salary.copy(main = false), flat)).whole)
        assertTrue(many.copy(sources = listOf(salary.copy(main = false), flat), day = 10).whole)
    }

    @Test fun `what the server is told`() {
        val saved = read<PayDays>("nour-paydays-many")
        assertEquals(listOf("Salary", "Flat", "Lessons"), saved.sources.map { it.name })
        assertTrue(saved.whole && !saved.byDay && saved.sources[0].main && !saved.sources[2].shares && saved.sources[2].day == 0)
        val sent = saved.toSend(saved)
        assertEquals("many" to saved.sources[0].day.toString(), sent.word("times") to sent.word("day"))
        assertEquals(saved.sources, Answers.decodeFromJsonElement(ListSerializer(PaySource.serializer()), sent.getValue("sources").jsonArray))
        assertEquals(setOf("id", "name", "day", "main", "shares"), sent.getValue("sources").jsonArray[0].jsonObject.keys)
        assertFalse("the share nobody touched isn't sent", "give" in sent)
        assertEquals("12.5", saved.copy(give = BigDecimal("12.5")).toSend(saved).word("give"))
        val once = saved.copy(times = PayDays.ONCE, day = 27).toSend(saved)
        assertTrue("paid once: the list isn't sent, and the main one's day doesn't get in the way", "sources" !in once && once.word("day") == "27")
        assertEquals("the chosen day", "10", saved.copy(day = 10, sources = saved.sources.map { it.copy(main = false) }).toSend(saved).word("day"))
    }

    @Test fun `a paycheck that only adds to the money`() {
        val ready = read<Readiness>("nour-readiness-side")
        val one = ready.sources.single { it.id == ready.source }
        assertTrue("it opens no month and asks nothing", ready.times == PayDays.MANY && !ready.cycle.first && ready.rows.isEmpty())
        assertTrue(one.name == "Lessons" && !one.shares)
        val split = read<Split>("nour-split-side")
        assertTrue(!split.shares && split.lifePlan && split.donation.signum() == 0 && split.life.signum() == 0 && split.expenses.compareTo(split.paycheck) == 0)
        assertEquals("/api/paycheck/readiness?account_id=1&source=3" to "/api/paycheck/readiness?account_id=1", Paths.readiness(1, 3) to Paths.readiness(1))
        assertEquals("/api/paycheck/split?amount=4000&run_id=7" to "/api/paycheck/split?amount=4000", Paths.split(BigDecimal("4000"), 7) to Paths.split(BigDecimal("4000")))
        assertEquals("an answer of before this is paid once", "" to null, read<Readiness>("nour-readiness").let { it.times to it.source })
        assertTrue(read<Split>("nour-split").shares)
    }
}
