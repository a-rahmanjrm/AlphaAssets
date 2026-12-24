package com.alphaassets.core

import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What was spent, what the person saves for, what they want to hear about, and what the server wrote down. */
class SpendingTest {
    private fun text(name: String) = checkNotNull(javaClass.getResource("/samples/$name.json")) { name }.readText()
    private inline fun <reified T> read(name: String): T = Reply(text(name), null, null).read()
    private fun egp(value: BigDecimal?) = value?.let(Money::egp)?.replace('\u00A0', ' ')
    private fun same(what: String, one: BigDecimal, other: BigDecimal) = assertEquals(what, one.setScale(2), other.setScale(2))
    private fun d(text: String) = BigDecimal(text)

    @Test fun `what can be set aside for a goal`() {
        val now = read<Goals>("nour-goals"); val (emergency, dahab, phone) = now.goals
        assertEquals(listOf(Goal.EMERGENCY, Goal.TREAT, Goal.NEEDED), now.goals.map { it.type })
        same("what isn't set aside yet", now.free, now.savings - now.setAside)
        same("what is set aside", now.setAside, now.goals.sumOf { it.saved })
        assertEquals("EGP 11,000.00", egp(now.room(dahab)))
        assertEquals("a month more, or all of it", "EGP 4,000.00" to "EGP 7,000.00", now.offers(dahab).let { (month, all) -> egp(month) to egp(all) })
        assertEquals("not enough for all of it", "EGP 3,142.86" to null, now.offers(phone).let { (month, all) -> egp(month) to egp(all) })
        assertEquals("no date, so no month's part", null to null, now.offers(emergency))
        assertEquals("the last month's part is all of it", null to "EGP 7,000.00", now.offers(dahab.copy(saved = d("5500"))).let { (month, all) -> egp(month) to egp(all) })
        assertEquals("one tap never takes more than there is", "EGP 8,500.00", egp(now.offers(phone.copy(monthly = d("9000"))).first))
        assertEquals(LocalDate.of(2027, 3, 4) to 3, dahab.plannedDate to dahab.monthsLeft)

        val short = read<Goals>("nour-goals-used"); val done = short.goals.single { it.done }
        assertEquals("the savings are less than what is set aside", "\u2212EGP 3,000.00" to "EGP 12,000.00", egp(short.free) to egp(short.room(short.goals.first { it.type == Goal.EMERGENCY })))
        assertEquals(null to null, short.offers(short.goals.first { it.type == Goal.NEEDED }))
        assertEquals("EGP 6,800.00" to LocalDate.of(2026, 12, 25), done.bought!!.let { egp(it.amount) to it.day })
        assertNull(done.left)
        assertEquals("three months of needs", "EGP 8,782.23" to "EGP 2,927.41", now.emergency.let { egp(it.amount) to egp(it.monthlyNeeds) })
        assertEquals("nothing to work it out from", listOf(false, "months", null), read<Goals>("sami-goals").emergency.let { listOf(it.enough, it.reason, it.amount) })
    }

    @Test fun `what was spent adds up`() {
        for (name in listOf("nour-spending", "nour-spending-used", "sami-spending")) read<Spending>(name).let {
            same("$name, by need", it.total, it.byNeed.values.sumOf { v -> v }); same("$name, by category", it.total, it.byCategory.values.sumOf { v -> v }); same("$name, entry by entry", it.total, it.items.net())
            assertEquals("what the budget saves isn't spent", 16, it.categories.size)
        }
        val s = read<Spending>("nour-spending-used"); val entries = s.items.associateBy { it.label }
        assertEquals("more came back than was spent", listOf("\u2212EGP 41.50", "\u2212EGP 41.50"), listOf(s.byNeed[Spent.UNSORTED], s.byCategory[Spent.NO_CATEGORY]).map { egp(it) })
        assertTrue(entries.getValue("Refund SAMPLE SHOP").refund && s.items.count { it.refund } == 1)
        assertEquals("the same coffee, recorded twice", "Coffee with Mona" to "cash", entries.getValue("STARBUCKS").covers.single().let { it.label to it.source })
        val market = entries.getValue("Sample Market")
        assertTrue(market.byHand && !market.charge && market.bankMoved && market.putBack && market.note == "For the party")
        assertTrue(entries.getValue("STARBUCKS").charge && entries.getValue("SAMPLE BAKERY").charge && !entries.getValue("Rent").canLearn)
        assertTrue("a goal is undone on its own page", entries.getValue("Weekend in Dahab").let { !it.byHand && !it.charge })
        val out = s.skipped.single()
        assertEquals("what was taken out has no number, only where it came from", listOf(null, "user", "manual", "EGP 310.00"), listOf(out.id, out.reason, out.refKind, egp(out.amount)))
        assertEquals("the likeliest first", "STARBUCKS" to "EGP 220.00", read<Charges>("nour-charges").charges[0].let { it.label to egp(it.amount) })
    }

    @Test fun `the months before this one`() {
        val now = YearMonth.of(2026, 12); val s = read<Spending>("nour-spending")
        assertEquals((8..11).map { YearMonth.of(2026, it) }, s.earlier())
        assertEquals("the phone keeps them under the address the page asks for", s.earlier().map { Paths.spending(it, now) }, Paths.inside(Paths.SPENDING, Reply(text("nour-spending"), null, null)))
        assertEquals(listOf("/api/spending", "/api/spending", "/api/spending?month=2026-11"), listOf(null, now, now.minusMonths(1)).map { Paths.spending(it, now) })
        assertEquals(emptyList<YearMonth>(), read<Spending>("sami-spending").earlier())
        assertEquals("spent for the first time this month", emptyList<YearMonth>(), s.copy(firstDay = LocalDate.of(2026, 12, 1)).earlier())
        assertEquals("a year typed wrong doesn't ask for hundreds of months", 60, Paths.inside(Paths.SPENDING, Reply(text("nour-spending").replace("2026-08-31", "1998-08-31"), null, null)).size)
    }

    @Test fun `alerts and limits`() {
        val a = read<Alerts>("nour-alerts-used")
        assertTrue(a.alerts.none { it.resolvedAt != null } && a.history.all { it.resolvedAt != null } && a.alerts.map { it.read } == listOf(false, false, false, true))
        assertEquals(LocalDate.of(2026, 12, 28), a.snoozed.single().snoozedUntil)
        assertEquals("this week's limit", listOf("week", "EGP 7,355.00", "EGP 1,500.00", "\u2212EGP 5,855.00", "EGP 12,232.29"), a.guard.let { listOf(it.period, egp(it.spent), egp(it.limit), egp(it.left), egp(it.pace!!.spent)) })
        for (l in a.limits) if (l.line != null && l.warnAt < 100) same("${l.label}, ${l.warnAt} %", l.line, warnsFrom(l.way, l.amount, l.warnAt)!!)
        val limits = a.limits.associateBy { it.kind + it.period }
        assertTrue("its account isn't there any more", a.limits.single { it.gone }.let { it.value == null && it.line == null })
        assertTrue("one purchase has no total", limits.getValue("single_purchase").let { it.way == Limit.PURCHASE && it.value == null })
        assertTrue(limits.getValue("card_used_above").let { !it.on && it.unit == "%" && it.value!! < it.amount })
        assertNull(warnsFrom(Limit.CEILING, d("4000"), 100)); assertNull(warnsFrom(Limit.CEILING, d("0"), 80)); assertNull(warnsFrom(Limit.PURCHASE, d("1500"), 80))
        assertEquals(listOf(1, 2, 16, 0), listOf("bank_below", "card_used_above", "category_spend", "cash_below").map { key -> a.targets(a.kinds.first { it.key == key }).size })
        assertEquals("Groceries", a.targets(a.kinds.first { it.target == "category" })[3].id)
        assertTrue(a.on("bills") && !a.on("nothing like this") && a.dueDays == 3)
        assertEquals("Clothing" to "2026-12-26 00:34:47", a.waits.single().let { it.what to it.remindAt })
        assertEquals(1 to "EGP 2,600.00", a.letGo.let { it.count to egp(it.amount) })
        val starts = read<Alerts>("sami-alerts")
        assertTrue(starts.guard.let { it.limit == null && it.left == null && it.pace == null } && starts.limits.isEmpty() && starts.cards.isEmpty())
    }

    @Test fun `can I buy this`() {
        val c = read<CanBuy>("nour-can-buy")
        assertEquals("no" to true, c.verdict to c.want)
        same("what it leaves", c.freeAfter, c.freeBefore - c.amount)
        assertEquals("EGP 47,416.58" to 0, egp(c.safe) to c.fitsUpTo.signum())
        same("the bills that are taken off already, and the donation", c.billsSetAside, c.bills.sumOf { it.amount } + d("4900"))
        assertEquals(LocalDate.of(2027, 1, 1) to null, c.bills.first().due to c.bills.last().due)
        assertEquals(Alert.EXCEEDED, c.checks.single().level)
        assertEquals("Weekend in Dahab" to LocalDate.of(2027, 3, 4), c.treat!!.let { it.name to it.plannedDate })
    }

    @Test fun `what the server wrote down`() {
        val logs = LogKind.entries.associateWith { read<Log>("nour-log-${it.key}") }
        for ((kind, log) in logs) assertTrue("$kind", log.rows.isNotEmpty() && log.rows.all { it.day != null } && log.monthly.all { it.month != null })
        fun row(kind: LogKind) = logs.getValue(kind).newest(kind)[0]
        fun month(kind: LogKind) = logs.getValue(kind).monthly.last()
        assertEquals(listOf("Main Bank", "19:46", "EGP 6,715.00", "EGP 72,988.71"), row(LogKind.FREE).let { listOf(it.entity, it.clock, egp(it.change), egp(it.balanceAfter)) })
        assertEquals(37 to "EGP 72,988.71", month(LogKind.FREE).let { it.eventCount to egp(it.finalBalance) })
        assertEquals("a day without a clock", listOf("STARBUCKS", "Gold Card", "Debit", ""), row(LogKind.CARDS).let { listOf(it.description, it.cardName, it.txnType, it.clock) })
        assertEquals("EGP 3,783.25" to 0, month(LogKind.CARDS).let { egp(it.totalDebit) to it.totalCredit!!.signum() })
        assertEquals("Help for Parents" to "unchecked", row(LogKind.BUDGET).let { it.itemDescription to it.action })
        assertEquals("EGP 11,590.00" to "EGP 11,590.00", month(LogKind.BUDGET).let { egp(it.totalChecked) to egp(it.totalUnchecked) })
        assertEquals("Ali Example" to GOT, row(LogKind.DEBTS).let { it.fullName to it.txnType })
        assertEquals("EGP 2,450.00" to "EGP 300.00", month(LogKind.DEBTS).let { egp(it.totalGave) to egp(it.totalGot) })
        assertEquals("Food bank" to "EGP 400.00", row(LogKind.DONATIONS).description to egp(month(LogKind.DONATIONS).total))
        assertEquals("EGP 26,000.00" to 0, row(LogKind.SAVINGS).let { egp(it.amount) to it.delta!!.signum() })
        assertEquals("BankSMS" to 100, row(LogKind.ALL).entityType to month(LogKind.ALL).eventCount)
        val two = Log(listOf(LogRow(1, recordDate = "2026-11-02"), LogRow(2, recordDate = "2026-12-24")))
        assertEquals("the savings come oldest first", listOf(2, 1) to listOf(1, 2), two.newest(LogKind.SAVINGS).map { it.id } to two.newest(LogKind.DEBTS).map { it.id })
    }

    @Test fun `finding a line again`() {
        val texts = listOf("Main Bank", "\u2212EGP 125.00 SAMPLE BAKERY, bank’s balance EGP\u00A099,000.40 (SMS)", "+6,715.00", "مبلغ ١٢٠٠")
        for (query in listOf("", "  ", "bakery", " BAKERY  main ", "99000.40", "99,000", "6715", "٦٧١٥", "-egp", "egp 125", "1,200", "مبلغ")) assertTrue(query, finds(query, texts))
        for (query in listOf("bakery visa", "99001", "125.01")) assertFalse(query, finds(query, texts))
    }
}
