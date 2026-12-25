package com.alphaassets.core

import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reports as the practice server gives them to someone who has used it for four months, and who can open which database. */
class ReportTest {
    private inline fun <reified T> read(name: String): T = Reply(checkNotNull(javaClass.getResource("/samples/$name.json")) { name }.readText(), null, null).read()
    private fun BigDecimal?.text() = this?.let(Money::amount)

    @Test fun `a month that is over`() {
        val r = read<Report>("nour-report-closed")
        assertTrue(!r.open && !r.cycle && r.fullPeriod && r.kinds == listOf("month", "cycle"))
        assertEquals("October 2026" to 3, r.compared.prev to r.compared.averageOf)
        assertEquals(listOf("21,864.52", "17,605.54", "18,456.54"), listOf(r.spent.amount, r.spent.avg, r.spent.prev).map { it.text() })
        assertEquals("916.09", r.byCategory.first { it.name == "Groceries" }.avg.text())
        val plan = r.budget!!
        assertEquals("21,364.00" to "13,034.00", plan.planned.text() to plan.paid.text())
        assertEquals("what the lines add up to", 0, plan.rows.sumOf { it.planned }.compareTo(plan.planned))
        assertEquals("5,096.00", plan.rows.first { it.name == "Groceries" }.left.text())
        assertEquals(7 to 6, r.money.billsDue to r.money.billsOnTime)
        assertEquals("the late one", listOf("Spotify"), r.bills.filter { it.paid != null && !it.onTime }.map { it.name })
        assertEquals("paid down is what the loans lost", 0, r.money.paidDown!!.compareTo(r.money.loanPrincipalPaid!!))
        assertEquals("Carrefour" to 3, r.merchants.rows[0].let { it.name to it.count })
        assertEquals(1, r.merchants.more)
        assertEquals("230.40", r.subscriptions.rows.first { it.name == "Netflix" }.was.text())
        val pace = r.pace!!
        assertEquals(30, pace.days.size); assertNull(pace.leftDays); assertFalse(pace.early(r.open))
        assertEquals("the last day is the whole of it", 0, pace.days.last().compareTo(r.spent.amount))
        assertEquals("Your loans went down by EGP 2,758.20.", r.good!!.text)
        assertEquals(listOf(YearMonth.of(2026, 11)), r.months)
        assertTrue(LocalDate.of(2026, 11, 30) in r && LocalDate.of(2026, 12, 1) !in r && null !in r)
    }

    @Test fun `the score and its parts`() {
        val s = read<Report>("nour-report-closed").score!!
        assertEquals(listOf(87, 63, 74), listOf(s.score, s.before, s.best))
        assertEquals("October 2026", s.beforeLabel)
        assertEquals(100, s.parts.sumOf { it.weight })
        assertTrue(s.parts.all { it.counted && it.value != null && it.why.isNotEmpty() && it.how.isNotEmpty() })
        assertEquals(listOf(72, 74, 63, 87), s.history.map { it.score })
        assertNull("nothing is over yet", read<Report>("sami-report").score?.score)
    }

    @Test fun `a cycle that goes on until the next pay day`() {
        val r = read<Report>("nour-report-advice")
        assertTrue(r.open && r.cycle && r.endIsGuess)
        assertTrue(r.pace!!.early(r.open))
        assertEquals("only up to today", listOf(YearMonth.from(r.today)), r.months)
        assertTrue(r.end!! > r.today!! && r.today!! in r)
        assertEquals(r.pace!!.length, r.pace!!.gone + r.pace!!.leftDays!!)
        val coach = r.coach!!
        assertEquals(1, coach.hidden.size)
        assertEquals(listOf(true, false, false), coach.items.map { it.taken })
        assertEquals("" to "2026-10", coach.items[0].worked to coach.items[1].worked)
        assertEquals("Above it", coach.items[1].figures[2].label)
        assertEquals(setOf("better", "worse"), coach.past.map { it.outcome }.toSet())
    }

    @Test fun `what isn't known stays unknown`() {
        val r = read<Report>("sami-report")
        assertNull(r.money.income); assertNull(r.money.paidDown); assertNull(r.budget); assertNull(r.good); assertNull(r.money.savingsRate)
        assertTrue(r.bills.isEmpty() && r.merchants.rows.isEmpty() && r.subscriptions.rows.isEmpty())
        val before = read<Report>("nour-report-closed").history
        assertEquals(listOf(null, "0.1029", "-0.0411", "0.1974"), before.map { it.savingsRate?.toPlainString() })
        assertTrue(before.all { it.income != null && it.out != null })
    }

    @Test fun `the lines of a chart`() {
        fun lines(vararg values: String) = marks(values.map(::BigDecimal))
        assertEquals(listOf(0L, 10_000, 20_000), lines("0", "21605.10", "19773.96").dropLast(1))
        assertEquals("up to the highest and no further", listOf(0L, 5, 10, 15), lines("4", "15"))
        assertEquals("below zero too, and zero has a line", listOf(-5L, 0, 5, 10, 15), lines("-4.1", "10.3"))
        assertEquals("never a step under one", listOf(0L, 1), lines("0.4", "0.2"))
        assertEquals("nothing at all", listOf(0L), lines().take(1))
        assertEquals(listOf(-1_000L, 0), lines("-1000", "-3").let { listOf(it.first(), it.last()) })
        for (most in listOf("1", "7", "99", "101", "1234.5", "87654.32", "1000000")) lines(most).let { assertTrue("$most: $it", it.last() >= most.toBigDecimal().toDouble() * .999 && it.size in 2..5) }
    }

    @Test fun `people and what they share`() {
        val (home, shop) = read<List<SharedDatabase>>("nour-workspaces-shared")
        assertTrue(home.isOwner && home.members.single().owner && home.invites.isEmpty())
        assertEquals(listOf("sami"), shop.members.filterNot { it.owner }.map { it.username })
        assertEquals("lina", shop.invites.single().inviteeName)
        assertNotNull(shop.made)
        val shared = read<List<SharedDatabase>>("sami-workspaces-shared").single { it.name == "Shop" }
        assertTrue(!shared.isOwner && shared.ownerName == "nour" && shared.invites.isEmpty())
        assertEquals("nour" to "Shop", read<List<Invite>>("sami-invites-new").single().let { it.fromName to it.workspaceName })

        val users = read<List<ServerUser>>("nour-users-busy").associateBy { it.username }
        assertTrue(users.getValue("omar").waits && users.getValue("sami").paused && users.getValue("lina").admin)
        assertTrue(users.getValue("lina").twoStep && !users.getValue("sami").twoStep)
        assertEquals("as many as they like", listOf(null, 5), listOf(users.getValue("lina").limit, users.getValue("sami").limit))
        assertFalse("nobody pauses the owner", users.getValue("nour").canManage)
        assertEquals("nour" to "suspended", read<List<UserAction>>("nour-user-log").first().let { it.actor to it.action })
        val devices = read<List<Device>>("nour-devices")
        assertEquals(1, devices.count { it.current }); assertTrue(devices.all { it.lastSeen > 0 && it.device.isNotEmpty() })
    }

    @Test fun `the first steps of a new database`() {
        val new = read<FirstSteps>("sami-setup")
        assertTrue(new.show && !new.finished)
        assertEquals(listOf("bank", "cash", "payday", "bills"), new.steps.map { it.key })
        assertFalse(read<FirstSteps>("nour-setup").show)
    }
}
