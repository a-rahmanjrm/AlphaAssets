package com.alphaassets.core

import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The monthly budget, next month, a paycheck with everything it asks first, and where it goes. */
class PaydayTest {
    private fun text(name: String) = checkNotNull(javaClass.getResource("/samples/$name.json")) { name }.readText()
    private inline fun <reified T> read(name: String): T = Reply(text(name), null, null).read()
    private fun egp(value: BigDecimal?) = value?.let(Money::egp)?.replace('\u00A0', ' ')
    private fun same(what: String, one: BigDecimal, other: BigDecimal) = assertEquals(what, one.setScale(2), other.setScale(2))
    private val categories = read<List<Category>>("nour-categories")

    @Test fun `free to spend, part by part`() {
        val b = read<Budget>("nour-budget"); val d = b.disc
        same("every part once", d.discretionary, d.banks + d.cash + d.owedToMe - d.iOwe - d.toPay)
        same("what is still to pay", d.toPay, d.cardStatements + d.budgetUnpaid + d.installments + d.loans + d.donation)
        assertEquals("EGP 72,988.71", egp(d.discretionary))
        val gold = b.cards.single()
        assertEquals(LocalDate.of(2027, 1, 21) to LocalDate.of(2027, 1, 1), gold.nextCutoff to gold.heldUntil)
        assertEquals(listOf(YearMonth.of(2026, 9), YearMonth.of(2026, 10)), gold.billed.take(2).map { it.period })
        same("the card's lines", gold.owed, gold.billed.sumOf { it.amount } + gold.upcoming.sumOf { it.amount } + gold.purchases - gold.credit)
        assertEquals("EGP 4,900.00" to false, egp(b.donation.amount) to b.donation.paid)
        assertEquals("one is paid from the bank, one comes on the card", listOf("Sofa set" to false, "Laptop" to true), b.installments.map { it.product to it.onCard })
    }

    @Test fun `budget items by category and by need`() {
        val items = read<Budget>("nour-budget").items
        val groups = items.byCategory(categories) { it.category }
        assertEquals(items.size, groups.sumOf { it.second.size })
        assertEquals("the server's order", listOf("Housing & Rent", "Utility Bills", "Phone & Internet"), groups.take(3).map { it.first.name })
        val odd = items + items[0].copy(id = 99, category = "From before")
        assertEquals("From before" to "need", odd.byCategory(categories) { it.category }.last().first.let { it.name to it.need })
        val shares = items.byNeed(categories)
        assertEquals(listOf("need", "want", "save"), shares.map { it.name })
        same("they add up", items.sumOf { it.amount }, shares.sumOf { it.amount })
        assertEquals("Savings", categories.first { it.need == "save" }.name)
        assertTrue(categories.first { it.name == "Housing & Rent" }.let { it.ownId == null && it.presets.any { p -> p.name == "Rent" && !p.subscription } })

        val rent = items.first { it.description == "Rent" }
        assertEquals(listOf("9000.00", "0", "8000.00", "0"),
            listOf(rent, rent.copy(isChecked = true), rent.copy(paidAmount = BigDecimal("1000")), rent.copy(paidAmount = BigDecimal("9500"))).map { if (it.left.signum() == 0) "0" else it.left.setScale(2).toPlainString() })
        assertEquals("Groceries", rent.copy(description = "", category = "Groceries").name)

        val (full, part) = rent.copy(isChecked = true, paidAmount = BigDecimal("9000")) to rent.copy(isChecked = true, paidAmount = BigDecimal("400"))
        fun BudgetItem.turned(to: Boolean) = listOf(this).with(mapOf(id to to)).single()
        assertEquals("paid in parts until it was full, then taken back", null to BigDecimal("400"), full.turned(false).paidAmount to part.turned(false).paidAmount)
        assertEquals(listOf(rent, part, full), listOf(rent.turned(false), part.turned(true), full.turned(true)))
        assertEquals(items, items.with(emptyMap()))
        assertEquals(listOf("1st", "2nd", "3rd", "4th", "11th", "12th", "13th", "21st", "22nd", "23rd", "31st"), listOf(1, 2, 3, 4, 11, 12, 13, 21, 22, 23, 31).map(::nth))
    }

    @Test fun `next month, covered and short`() {
        val covered = read<NextMonth>("nour-next-month")
        assertEquals(YearMonth.of(2027, 2) to 0, covered.period to covered.needed.signum())
        assertNull(covered.split)
        same("what isn't left over is needed", covered.expensesNeeded, covered.planned - covered.disc)
        val short = read<NextMonth>("nour-next-month-short"); val split = short.split!!
        assertEquals("EGP 59,519.76" to "\u2212EGP 15,494.23", egp(short.needed) to egp(short.newDisc))
        same("the paycheck is shared out whole", split.paycheck, split.donation + split.life + split.expenses)
        assertTrue("what is left of it covers the month", (split.expenses - short.expensesNeeded).abs() < BigDecimal("0.02"))
        assertEquals("nobody pays it yet", null, split.cycle)
        val item = short.items[0]
        assertTrue(item.counts && !item.copy(isIncluded = false).counts && !item.copy(replacedByAuto = true).counts && !item.copy(replacedBySplit = true).counts)
        same("the list's total", short.itemsTotal, short.items.filter { it.counts }.sumOf { it.amount })
        assertEquals(listOf(false, true), short.installments.map { it.onCard })
    }

    @Test fun `what has to be right before a paycheck`() {
        val due = read<Readiness>("nour-readiness-due"); val rows = due.rows.associateBy { it.key }
        assertTrue(due.cycle.first && !due.recordedToday)
        assertEquals(listOf("bank:3", "card:2", "card:4", "cash", "debts", "budget", "donation", "installments", "loans"), due.rows.map { it.key })
        assertEquals(listOf("Outings", "Groceries"), rows.getValue("budget").items.take(2).map { it.name })
        val nothing = Checked()
        assertEquals("the four old ones and the two that need a yes", 6, nothing.open(due.rows))
        assertTrue(nothing.done(rows.getValue("card:4")) && nothing.done(rows.getValue("loans")))

        val bank = rows.getValue("bank:3")
        val typed = nothing.type(bank, BigDecimal("8150.50"))
        assertEquals("8150.50" to true, typed.typed(bank)!!.toPlainString() to typed.done(bank))
        assertEquals("the amount it has is a yes", setOf("bank:3"), nothing.type(bank, BigDecimal("8200")).ticks)
        assertTrue("a yes takes the other amount back", typed.tick(bank, true).let { it.typed(bank) == null && it.done(bank) })
        assertFalse(typed.tick(bank, true).tick(bank, false).done(bank))
        val fresh = due.rows.map { if (it.key == "bank:3") it.copy(amount = BigDecimal("8150.5")) else it }
        assertNull("the server has it by now", typed.typed(fresh[0]))

        val all = due.rows.filter { !typed.done(it) }.fold(typed) { so, row -> so.tick(row, true) }
        assertEquals(0, all.open(due.rows))
        assertEquals("""{"banks":{"3":8150.50},"cards":{},"confirmed":["card:2","cash","debts","budget","donation"]}""", all.body(due.rows).toString())
        assertTrue("later paychecks ask nothing", read<Readiness>("nour-readiness").let { it.rows.isEmpty() && it.recordedToday && !it.cycle.first })
    }

    @Test fun `where a paycheck goes`() {
        val first = Reply(text("nour-paid"), null, null).json["split"]!!.let { Answers.decodeFromJsonElement(Split.serializer(), it) }
        assertEquals(listOf("EGP 3,800.00", "EGP 34,200.00", "EGP 6,840.00", "EGP 27,360.00"), listOf(first.donation, first.rest, first.life, first.expenses).map { egp(it) })
        assertFalse(first.later)
        assertEquals("0.47" to "0.65", first.before.multiple.toPlainString() to first.after.multiple.toPlainString())
        same("what goes aside", first.after.backup, first.before.backup + first.toBackup)
        val second = read<Split>("nour-split")
        assertTrue(second.later); assertEquals(1 to "EGP 76,000.00", second.cycle!!.count to egp(second.income))
    }

    @Test fun `paychecks, the backup fund and what is kept`() {
        val done = read<Life>("nour-life"); val run = done.runs.single()
        assertEquals(run.id, done.undoRunId)
        assertTrue(run.applied && run.split.hadLife)
        assertEquals(YearMonth.of(2027, 1) to false, run.split.cycle!!.let { it.period to it.additional })
        same("what it left", run.discAfter!!, run.after.have!!.total - run.after.toPay!!.total)
        assertEquals("EGP 24,800.00", egp(run.after.toPay!!.budgetTotal))
        assertEquals(Standing.FIRST, done.position.stage)
        assertEquals("EGP 24,840.00", egp(done.backupHistory[0].amount))
        assertEquals("Gold" to "EGP 128,000.00", done.assets.single().assetName to egp(done.totalAssets))
        assertEquals("1.0", done.settings.payDay.toPlainString())

        val waiting = read<Life>("nour-life-pending")
        assertEquals(listOf(Run.PENDING, Run.UNDONE), waiting.runs.map { it.status })
        assertNull(waiting.undoRunId); assertNull(waiting.runs[0].discAfter); assertNull(waiting.runs[0].after.have); assertNull(waiting.runs[0].split.donation)
        assertNull(read<Life>("nour-life-undone").undoRunId)
        assertEquals("before the first paycheck there is no multiple of it", 0, read<Life>("nour-life-undone").position.paycheck.signum())
    }

    @Test fun `someone who starts`() {
        assertTrue(read<Budget>("sami-budget").let { it.items.isEmpty() && it.cards.isEmpty() && it.donation.target.signum() == 0 })
        assertTrue(read<NextMonth>("sami-next-month").let { it.items.isEmpty() && it.split == null && it.expected.signum() == 0 && !it.lifePlan })
        assertTrue(read<Life>("sami-life").let { !it.lifePlan && it.runs.isEmpty() && it.backupHistory.isEmpty() && it.settings.paycheckLifePercent.toInt() == 20 })
        assertEquals(17, read<List<Category>>("sami-categories").size)
        assertEquals(0 to LocalDate.of(2026, 12, 24), read<BudgetSettings>("nour-budget-settings").let { it.autoResetDay to it.lastResetDate })
        read<BudgetSettings>("sami-budget-settings"); assertNull(read<Dashboard>("sami-dashboard").life)
        assertEquals(1, read<Dashboard>("nour-dashboard").paycheckAccountId)
    }
}
