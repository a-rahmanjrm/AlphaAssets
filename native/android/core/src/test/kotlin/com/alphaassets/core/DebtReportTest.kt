package com.alphaassets.core

import java.io.File
import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The same cases as the web page's (tests/test_debt_report.py), with the app's own sentences. */
class DebtReportTest {
    private val cases = OnPhone.parseToJsonElement(File("../../../tests/debt_reports.json").readText()).jsonObject
    private val today = LocalDate.parse(cases.getValue("today").jsonPrimitive.content)
    private val JsonObject.lent get() = getValue("entries").jsonArray.mapIndexed { id, row ->
        val (type, amount, day, what, due) = row.jsonArray.map { it.jsonPrimitive.content }
        Lent(id, BigDecimal(amount), type, Days.read(day), what, Days.read(due))
    }

    private fun words(tongue: Tongue): DebtReport.Words {
        val said = Regex("<string name=\"report_(\\w+)\">(.*?)</string>").findAll(File("../app/src/main/res/values${if (tongue == Tongue.EN) "" else "-" + tongue.code}/strings.xml").readText()).associate { it.groupValues[1] to it.groupValues[2] }
        fun of(name: String) = said.getValue(name)
        return DebtReport.Words(of("title"), of("hi"), of("you_got"), of("you_paid"), of("i_got"), of("i_paid"), of("up_to"), of("total"), of("left"), of("left_for_me"), of("even"), of("by"), of("was_due"), of("thanks"))
    }

    @After fun english() { Tongue.now = Tongue.EN }

    @Test fun `the message is the web page's, in every language`() {
        for (tongue in Tongue.entries) {
            Tongue.now = tongue
            val said = cases.getValue("reports").jsonArray.map { it.jsonObject }.filter { tongue.code in it }
            assertTrue(said.size >= 2)
            for (case in said) for (entries in listOf(case.lent, case.lent.reversed()))
                assertEquals(case.getValue(tongue.code).jsonArray.joinToString("\n") { it.jsonPrimitive.content }, DebtReport.text(case.getValue("name").jsonPrimitive.content, entries, today, words(tongue)))
        }
    }

    @Test fun `a long account says the older ones in one line`() {
        val entries = (0 until 100).map { Lent(it, BigDecimal("10"), GAVE, LocalDate.of(2026, 1 + it / 28, 1 + it % 28), "Coffee") }
        val said = DebtReport.text("Mona", entries, today, words(Tongue.EN)).lines()
        assertEquals("• Up to 5 Mar 2026 (61): *EGP 610.00*", said[4]); assertEquals("• 6 Mar 2026: *EGP 10.00*", said[5])
        assertEquals(40, said.count { it.startsWith("• ") }); assertTrue("Total: *EGP 1,000.00*" in said)
    }

    @Test fun `the likely people are the web page's`() {
        val people = cases.getValue("people").jsonArray.map { row -> row.jsonArray.map { it.jsonPrimitive.content }.let { Person(it[0], it[0], BigDecimal(it[1]), it.size > 3, lastDay = Days.read(it[2])) } }
        for (case in (cases.getValue("likely") as JsonArray).map { it.jsonObject })
            assertEquals(case.getValue("people").jsonArray.map { it.jsonPrimitive.content }, people.likely(case.getValue("gave").jsonPrimitive.boolean, people.find { it.uid == case.getValue("chosen").jsonPrimitive.content }).map { it.uid })
    }

    @Test fun `half a name keeps the next word`() {
        assertEquals("عبد الرحمن", firstName("عبد الرحمن Example")); assertEquals("Um Kareem", firstName("Um  Kareem")); assertEquals("Abd", firstName("Abd")); assertEquals("Umar", firstName("Umar Example"))
    }
}
