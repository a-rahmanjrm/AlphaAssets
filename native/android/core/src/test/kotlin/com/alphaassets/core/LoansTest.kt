package com.alphaassets.core

import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What is owed over time, and what a wedding needs. */
class LoansTest {
    private fun text(name: String) = checkNotNull(javaClass.getResource("/samples/$name.json")) { name }.readText()
    private inline fun <reified T> read(name: String): T = Reply(text(name), null, null).read()
    private fun egp(value: BigDecimal?) = value?.let(Money::amount)
    private fun same(what: String, one: BigDecimal, other: BigDecimal) = assertEquals(what, one.setScale(2), other.setScale(2))
    private fun d(text: String) = BigDecimal(text)

    @Test fun `what is owed adds up`() {
        val all = read<Loans>("nour-loans-used"); val loans = all.summary.loans.associateBy { it.name }
        assertEquals(7 to listOf("Old help"), all.open.size to all.closed.map { it.name })
        same("left to pay", all.summary.totalOwed, all.open.sumOf { it.owed })
        assertEquals("due this month, and how much of it Free to spend counts", "14,842.94" to "13,042.94", egp(all.due) to egp(all.summary.monthlyDue))
        same("only what counts", all.summary.monthlyDue, all.open.filter { it.inDisc }.sumOf { it.due })
        assertEquals("the month's payment and its fee", "1,385.00", egp(loans.getValue("Kitchen").monthly))
        val stuck = loans.getValue("Gold Card balance")
        assertTrue(stuck.carried && stuck.neverEnds && stuck.paymentBelowInterest && !stuck.inDisc && stuck.cardId == 2)
        assertNull("no end, so nobody can say what it will cost", stuck.interestLeft); assertNull(stuck.ends)
        assertEquals("the month nobody paid", listOf(YearMonth.of(2026, 12)), loans.getValue("From uncle").missed)
        assertEquals(listOf(Twin("Installments", "Sofa set", d("950.0"), "/installments")), loans.getValue("Sofa set").duplicates)
        assertEquals("2,000.00", egp(loans.getValue("Club").unexplainedExtra))
        assertEquals("riba by its own terms, a sale only for what it charges for paying late", listOf("Car loan", "Gold Card balance", "Kitchen", "Van"), all.summary.loans.filter { it.riba }.map { it.name })
        assertEquals("their pages are in the full copy too", (1..8).map { "/api/loans/$it" }, Paths.inside(Paths.LOANS, Reply(text("nour-loans-used"), null, null)))
        assertEquals("nobody's loans", 0 to emptyList<Loan>(), read<Loans>("sami-loans").let { it.due.signum() to it.summary.loans })
    }

    @Test fun `the way out`() {
        val used = read<Loans>("nour-loans-used"); val plan = used.plan!!
        assertEquals(listOf(3, "raise"), plan.nextStep!!.let { listOf(it.loanId, it.action) })
        assertTrue(plan.same(d("1500"), Payoff.SMALLEST, false) && !plan.same(d("1500.50"), Payoff.SMALLEST, false) && !plan.same(d("1500"), Payoff.DEAREST, false))
        assertEquals("smallest debt first", listOf("Sofa set", "From uncle", "Club"), plan.order.take(3).map { it.name })
        assertEquals("from never ending to 28 months", listOf(null, null, 28, YearMonth.of(2029, 4)), listOf(plan.baseMonths, plan.monthsSaved, plan.months, plan.ends))
        assertEquals(listOf("First payment recorded", "One debt closed for good"), plan.milestones.filter { it.done }.map { it.name })
        val fresh = read<Loans>("nour-loans")
        assertEquals("the slider reaches every payment there is, and what was chosen before", listOf("15,000.00", "6,000.00", "5,000.00", "18,000.00"),
            listOf(used, fresh, read("sami-loans"), fresh.copy(plan = plan.copy(extra = d("17500")))).map { egp(it.most) })
        assertEquals(4 to "3,130.98", fresh.plan!!.let { it.monthsSaved to egp(it.interestSaved) })
    }

    @Test fun `one loan in full`() {
        val car = read<LoanDetail>("nour-loan-paid")
        assertEquals("newest first", listOf(Loan.EXTRA, Loan.DUE), car.history.map { it.kind })
        assertEquals("only this one can be undone", car.loan.lastPayment, car.history[0])
        assertEquals(listOf("2,108.82", "4,707.94", "At the branch"), car.history[1].let { listOf(egp(it.interest), egp(it.tookBank), it.note) })
        var left = car.loan.owed
        for (m in car.schedule) { same("${m.period}", left + m.interest + m.fees - m.payment, m.balance); left = m.balance }
        assertEquals(listOf(1, 3, 5) to "64.33", car.growth.map { it.years } to egp(car.perDay))
        val stuck = read<LoanDetail>("nour-loan-stuck")
        assertTrue("it grows, whatever is paid", stuck.schedule.zipWithNext().all { (a, b) -> b.balance > a.balance })
        val closed = read<LoanDetail>("nour-loan-closed")
        assertTrue(!closed.loan.open && closed.schedule.isEmpty() && closed.growth.isEmpty() && closed.loan.progress.toInt() == 100)
        assertEquals(Loan.SETTLE to "200.00", closed.history.single().let { it.kind to egp(it.saved) })
        val s = read<Settlement>("nour-settle")
        same("what closing it early saves", s.keepPaying!! - s.total, s.saved!!)
        val offer = read<Offer>("nour-loan-preview")
        same("all of it", offer.contract.total!!, d("60000") + offer.contract.interest!! + offer.contract.fees!!)
        assertEquals(24, offer.contract.months)
    }

    @Test fun `what a loan's form sends`() {
        fun sent(t: LoanTerms, adding: Boolean = true) = t.body(" Car ", "", "", adding)
        val all = read<Loans>("nour-loans-used"); val cards = listOf(CardDebt(2, "Gold Card", d("7500")), CardDebt(4, "Store Card", BigDecimal.ZERO))
        val bank = LoanTerms(principal = d("60000"), rate = d("24"), months = 24, paid = 3, start = LocalDate.of(2026, 9, 1), dueDay = 5, bank = 1)
        val first = sent(bank)
        assertEquals("Car", first.getValue("name").jsonPrimitive.content)
        assertEquals("nothing is typed there, so the server works it out", JsonNull, first["payment"])
        assertEquals(listOf("60000", "24", "24", "3", "2026-09-01", "1"), listOf("principal", "annual_rate", "months", "paid_months", "start_date", "account_id").map { first.getValue(it).jsonPrimitive.content })
        assertTrue(bank.riba && bank.counts)

        val sale = bank.of(Loan.MURABAHA, cards).copy(profit = d("9000"))
        assertEquals("a sale has a profit, not a rate", listOf<Any?>(Loan.SALE, JsonNull, "9000", false), listOf(sale.method, sent(sale)["annual_rate"], sent(sale).getValue("profit").jsonPrimitive.content, sale.riba))
        assertTrue("but it can charge interest for paying late", sale.copy(late = true).riba)
        assertEquals("a wrong tap loses nothing", bank.copy(profit = d("9000")), sale.of(Loan.BANK, cards))

        val card = LoanTerms(rate = d("48"), months = 12, bank = 1).of(Loan.CARD, cards)
        assertEquals("what the card owes", listOf<Any?>(2, d("7500"), Loan.REVOLVING, false), listOf(card.card, card.principal, card.method, card.counts))
        assertEquals("a balance has no months, and no bank row", listOf(JsonNull, JsonNull, JsonNull), listOf("months", "paid_months", "account_id").map { sent(card)[it] })
        assertEquals("a card that owes nothing takes nothing away", d("7500") to 4, card.on(cards[1]).let { it.principal to it.card })
        assertNull("no longer a card", sent(card.of(Loan.OTHER, cards))["card_id"].takeIf { it != JsonNull })

        assertEquals("it's only asked when it is added", listOf(true, false), listOf(true, false).map { "paid_this_month" in sent(bank, it) })
        for (loan in all.summary.loans) {
            val t = LoanTerms.of(loan); val again = t.body(loan.name, loan.lender, loan.note, adding = false)
            assertEquals("${loan.name}: riba by the same rule as the server's", loan.riba, t.riba)
            assertTrue("${loan.name}: ${loan.method}", loan.method in t.methods)
            same(loan.name, loan.openingBalance, again.getValue("owed_now").jsonPrimitive.content.toBigDecimal())
            assertEquals(loan.name, loan.inDisc, again.getValue("in_disc").jsonPrimitive.content.toBoolean())
        }
    }

    @Test fun `the wedding plan adds up`() {
        val m = read<Marriage>("nour-marriage-used"); val s = m.summary
        same("spent", s.spent, m.purchases.filter { it.bought }.sumOf { it.cost }); same("left to buy", s.leftToBuy, m.purchases.filterNot { it.bought }.sumOf { it.cost })
        same("planned", s.totalPlanned, m.purchases.sumOf { it.cost }); same("the budget's rest", s.budgetRemaining, s.budget - s.totalPlanned)
        assertEquals(s.unscheduledCount, m.unscheduled.size); same("without a month", s.unscheduledTotal, m.unscheduled.sumOf { it.estimate })
        assertEquals(2 to 13, s.itemsBought to s.itemsTotal)
        assertEquals("a gift costs nothing, and it is bought all the same", "0.00", egp(m.purchases.single { it.name == "Hood" }.let { assertTrue(it.bought); it.cost }))
        assertEquals("30,500.00", egp(m.purchases.single { it.category == "Kitchen" }.cost))
        assertTrue(m.purchases.single { it.overdue }.name == "Freezer" && m.contributions.single { it.overdue }.name == "Grandma" && m.contributions.single { it.isReceived }.name == "Family gift")
        assertEquals("what is late counts this month", listOf("Grandma") to listOf("Freezer"), m.months[0].let { it.contributions.map { g -> g.name } to it.purchases.map { p -> p.name } })
        assertEquals(s.shortfallMonths, m.months.filter { it.shortfall }.map { it.month })
        for ((one, next) in m.months.zipWithNext()) same("${next.month}", one.closing, next.opening)
        for (month in m.months) same("${month.month}", month.closing, month.opening + month.saved + month.contributions.sumOf { it.amount } - month.purchases.sumOf { it.estimate })
        assertEquals(listOf(YearMonth.of(2027, 1)), m.months.filter { it.savedCustom }.map { it.month })
        assertEquals(YearMonth.of(2027, 10) to YearMonth.of(2027, 10), m.settings.target to m.last)
        assertEquals(listOf("Home Appliances", "Furniture", "Kitchen") to listOf("Kitchen", "Living Room", "Bedroom"), m.categories to m.rooms)
        val empty = read<Marriage>("sami-marriage")
        assertTrue(empty.settings.target == null && empty.months.size == 12 && empty.contributions.isEmpty())
        assertFalse(read<Marriage>("nour-marriage").purchases.any { it.bought })
    }

    @Test fun `percents are short`() =
        assertEquals(listOf("24%", "26.8%", "0%", "9.6%", "60.1%", "10%"), listOf("24.0", "26.82", "0.0", "9.64", "60.1", "9.99").map { Money.percent(d(it)) })
}
