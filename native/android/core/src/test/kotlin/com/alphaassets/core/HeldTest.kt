package com.alphaassets.core

import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeldTest {
    private inline fun <reified T> sample(name: String): T = Answers.decodeFromString(javaClass.getResource("/samples/$name.json")!!.readText())

    @Test fun `the wallet runs from savings to the main bank`() {
        val held = sample<Dashboard>("nour-dashboard").held("Cash", "Savings")
        assertEquals(listOf("Savings", "Store Card", "Gold Card", "Cash", "Second Bank", "Main Bank"), held.map { it.name })
        assertEquals(listOf("savings", "card:4", "card:2", "cash", "bank:3", "bank:1"), held.map { it.key })
        assertEquals("5555", held.last().digits)
        assertEquals(BigDecimal("60000.0"), held[2].limit)
    }

    @Test fun `accounts nobody uses stay out`() = assertEquals(listOf("cash"), sample<Dashboard>("sami-dashboard").held("Cash", "Savings").map { it.key })

    @Test fun `each card shows its own movements`() {
        val spending = sample<Spending>("nour-spending")
        val held = sample<Dashboard>("nour-dashboard").held("Cash", "Savings").associateBy { it.key }
        assertEquals("SAMPLE BAKERY", spending.of(held.getValue("bank:1")).first().label)
        assertTrue(spending.of(held.getValue("cash")).all { it.source == "cash" })
        assertTrue(spending.of(held.getValue("savings")).isEmpty())
        assertEquals(5, spending.of(held.getValue("card:2")).size)
    }

    @Test fun `bills keep the server's order and add the ticked ones`() {
        val bills = sample<Dashboard>("nour-dashboard").moods!!.bills
        val budget = sample<Budget>("nour-budget")
        val all = bills(bills, budget)
        assertEquals(bills.items.map { it.name }, all.take(bills.items.size).map { it.name })
        assertEquals("Housing & Rent", all.first().category)
        assertEquals(bills.items.size + budget.items.count { it.isChecked }, all.size)
        assertFalse(all.first().done)
        assertTrue(bills(bills, budget, mapOf(all.first().id!! to true)).first().done)          // switched a moment ago
        val ticked = budget.copy(items = budget.items.map { if (it.id == 1) it.copy(isChecked = true) else it })
        val without = bills.copy(items = bills.items.drop(1))
        assertEquals("Rent", bills(without, ticked).last().name)
        assertTrue(bills(without, ticked).last().done)
        assertFalse(bills(without, ticked, mapOf(1 to false)).last().done)
        assertTrue("the wallet's answer came before the budget's", bills(without, budget, mapOf(1 to true)).last().let { it.name == "Rent" && it.done })
    }

    @Test fun `the breakdown can be read in full`() {
        val b = sample<Dashboard>("nour-dashboard").discBreakdown
        assertEquals(2, b.have.banks.size)
        assertEquals(b.have.total.compareTo(BigDecimal("108720.4")), 0)
        assertEquals(listOf("Car loan", "From uncle"), b.toPay.loans.map { it.name })
        assertEquals("all parts come to the total", 0, b.toPay.total.compareTo(b.toPay.budget.sumOf { it.amount } + listOf(b.toPay.cardOwed, b.toPay.donation, b.toPay.installmentsTotal, b.toPay.loansTotal).sumOf { it!! }))
        assertEquals(1, b.paycheck.count)
    }
}
