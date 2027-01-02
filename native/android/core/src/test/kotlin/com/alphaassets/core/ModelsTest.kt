package com.alphaassets.core

import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The real answers of the practice server: nour has something everywhere, sami has nothing yet. */
class ModelsTest {
    private fun text(name: String) = checkNotNull(javaClass.getResource("/samples/$name.json")) { name }.readText()
    private inline fun <reified T> read(name: String): T = Reply(text(name), null, null).read()
    private fun egp(value: BigDecimal?) = value?.let(Money::egp)

    @Test fun `the dashboard`() {
        val d = read<Dashboard>("nour-dashboard")
        assertEquals("EGP\u00A072,988.71", egp(d.disc))
        assertEquals("EGP\u00A035,731.69", egp(d.discBreakdown.toPay.total))
        assertEquals(listOf("Main Bank", "Second Bank"), d.banks.map { it.name })
        assertTrue(d.banks[0].isPrimary && !d.banks[0].unused)
        assertEquals("EGP\u00A046,626.25", egp(d.cards[0].available))
        assertEquals("\u2212EGP\u00A0626.25", egp(d.cards[0].statementOwed))
        assertNotNull(d.cards[0].lastVerified)
        val moods = d.moods!!
        assertEquals("bad", moods.attention[0].level)
        assertEquals("EGP\u00A035,731.69", egp(moods.bills.total))
        assertTrue(moods.bills.items.map { it.kind }.containsAll(listOf("budget", "loan", "installment", "donation")))
        assertNull("a bill without a day", moods.bills.items.first { it.name == "Groceries" }.due)
        assertEquals("the budget total less the card's credit adds up", moods.bills.total!!.setScale(2), (moods.bills.items.sumOf { it.amount } - BigDecimal("626.25")).setScale(2))
    }

    @Test fun `an empty person`() {
        val d = read<Dashboard>("sami-dashboard")
        assertTrue(d.banks.all { it.unused } && d.cards.all { it.unused })
        assertNull(d.banks[0].lastVerified)
        assertEquals("EGP\u00A00.00", egp(d.disc))
        assertTrue(d.moods!!.bills.items.isEmpty())
        assertTrue(read<Spending>("sami-spending").items.isEmpty())
        assertTrue(read<BankMessages>("sami-sms").pending.isEmpty())
        assertFalse(read<Report>("sami-report").hasSpending)
        assertEquals(0, read<Unread>("sami-unread").unread)
        read<Budget>("sami-budget"); read<Accounts>("sami-accounts"); read<Loans>("sami-loans"); read<Start>("sami-start")
    }

    @Test fun `everything the five screens read`() {
        val start = read<Start>("nour-start")
        assertEquals("nour" to "owner", start.user.username to start.user.role)
        assertNotNull(start.today); assertNotNull(start.workspace); assertNull(start.look)
        assertEquals(3, read<Unread>("nour-unread").unread)
        assertEquals(10, read<Budget>("nour-budget").items.size)
        val spending = read<Spending>("nour-spending")
        assertEquals("EGP\u00A021,605.10", egp(spending.total))
        assertEquals("SAMPLE BAKERY", spending.items[0].label)
        assertEquals(16, spending.categories.size)
        val report = read<Report>("nour-report")
        assertTrue(report.open)
        assertEquals("EGP\u00A021,605.10", egp(report.spent.amount))
        assertEquals(listOf("need", "want"), report.byNeed.filter { it.name in setOf("need", "want") }.map { it.name })
        assertEquals(31, report.pace!!.length)
        assertTrue(report.pace!!.days.size <= 31 && report.pace!!.prev!!.isNotEmpty())
        assertFalse(read<Report>("nour-report-before").open)
        assertEquals("Car loan", read<Loans>("nour-loans").summary.loans[0].name)
        val welcome = read<Welcome>("welcome")
        assertEquals("AlphaAssets", welcome.app)
        assertTrue(welcome.privacy.any { b -> b.parts.any { it.bold } })
    }

    @Test fun `one fact about each page`() {
        val d = read<Dashboard>("nour-dashboard")
        val o = d.overview
        assertEquals("EGP\u00A0107,200.40", egp(d.moods!!.where!!.banks))
        assertEquals(0 to 10, o.budget!!.paid to o.budget!!.total)
        assertEquals("EGP\u00A04,900.00", egp(o.donation!!.target))
        assertEquals("EGP\u00A02,950.00", egp(o.installments!!.monthly))
        assertEquals("EGP\u00A02,450.00" to "EGP\u00A02,700.00", egp(o.people!!.owedToMe) to egp(o.people!!.iOwe))
        assertTrue(o.nextMonth!!.planned && o.nextMonth!!.needed.signum() == 0)
        assertEquals(0 to 3, o.bucket!!.done to o.bucket!!.total)
        assertEquals(0 to 93, o.marriage!!.bought to o.marriage!!.items)
        assertEquals(37, o.logToday)
        assertEquals("backup_min", d.life!!.stage)
        assertEquals("0.65", d.life!!.multiple.toPlainString())
        val empty = read<Dashboard>("sami-dashboard")
        assertNull("the planner is off", empty.overview.marriage)
        assertNull("the plan is off", empty.life)
        assertTrue(empty.overview.installments!!.plans.isEmpty())
    }

    @Test fun `people and what they owe`() {
        val people = read<List<Person>>("nour-persons")
        assertEquals(listOf("Karim Example", "Sample Friend", "Mona Example", "Ali Example"), people.bySize().map { it.fullName })
        assertEquals("\u2212EGP\u00A02,400.00", egp(people.first { it.uid == "KAR" }.balance))
        val mona = read<PersonHistory>("nour-person")
        assertEquals("Mona Example", mona.person.fullName)
        assertTrue(mona.transactions.single().gave)
        assertEquals(LocalDate.of(2026, 12, 16), mona.transactions.single().txnDate)
        assertTrue(read<List<Person>>("sami-persons").isEmpty())
        assertTrue(sameName("  mona   EXAMPLE ", "Mona Example") && !sameName("Mona", "Mona Example"))
        assertTrue(sameName("منى  محمد", "منى محمد"))
    }

    @Test fun `totals, initials and the pages of single people`() {
        val people = read<List<Person>>("nour-persons")
        assertEquals("2,450.00" to "2,700.00", people.between().let { Money.amount(it.first) to Money.amount(it.second) })
        assertEquals(listOf("ME", "M", "AH", "É", "م", "7S", ""), listOf("Mona Example", "mona", "Ali  (work) Hassan", "élise", "منى محمد", "7up Shop", " ").map(::initials))
        assertEquals(listOf("/api/persons/ALI/transactions", "/api/persons/KAR/transactions", "/api/persons/MON/transactions", "/api/persons/SAM/transactions"), Paths.inside(Paths.PEOPLE, Reply(text("nour-persons"), null, null)).sorted())
        assertTrue(Paths.inside(Paths.DASHBOARD, Reply(text("nour-dashboard"), null, null)).isEmpty())
        assertEquals("3,800.00", Money.amount(percentOf(BigDecimal("38000"), BigDecimal("10"))))
        assertEquals("a piaster is the smallest there is", "1,083.31", Money.amount(percentOf(BigDecimal("43332.33"), BigDecimal("2.5"))))
    }

    @Test fun `donations and a new donation month`() {
        val d = read<Donations>("nour-donations")
        assertEquals("Food bank", d.donations.single().description)
        assertEquals("EGP\u00A04,900.00", egp(d.target))
        val next = read<DonationMonth>("nour-donation-month")
        assertEquals("percent", next.mode)
        assertEquals(listOf("3800.0", "10.0", "38000.0", "4900.0"), listOf(next.baseTarget, next.percent, next.income, next.rollover).map { it.toPlainString() })
        assertTrue(read<Donations>("sami-donations").donations.isEmpty())
    }

    @Test fun `installments, direct ones and those on a card`() {
        val (sofa, laptop) = read<List<Installment>>("nour-installments")
        assertFalse(sofa.onCard)
        assertNull("never paid", sofa.lastPaidMonth)
        assertEquals(0, sofa.done)
        assertFalse("nothing to undo", sofa.canUndo)
        assertTrue(laptop.onCard && laptop.active)
        assertEquals(YearMonth.of(2026, 12) to YearMonth.of(2027, 8), laptop.lastPaidMonth to laptop.lastStatementPeriod)
        assertEquals(4, laptop.done)
        assertEquals("EGP\u00A016,000.00", egp(laptop.heldBalance))
        assertEquals(LocalDate.of(2027, 1, 21) to 5, laptop.nextBillingDate to laptop.nextMonthNo)
        assertTrue(laptop.canUndo)
        assertFalse("its statement was paid", laptop.copy(billingStage = "paid").canUndo)
        assertFalse("closed early", laptop.copy(status = "settled").canUndo)
        assertTrue("the last month was billed", laptop.copy(status = "settled", remainingMonths = 0).canUndo)
        val paid = sofa.copy(remainingMonths = 9, lastPaidMonth = YearMonth.of(2026, 12))
        assertTrue(paid.canUndo && paid.done == 1)
        assertEquals("the paycheck of 24 December pays for January", YearMonth.of(2027, 1), read<Budget>("nour-budget").installmentPeriod)
        assertTrue(read<List<Installment>>("sami-installments").isEmpty())
    }

    @Test fun `what a plan costs a month, like the server works it out`() {
        fun plan(total: String, fees: String, months: Int, onCard: Boolean) = perMonth(BigDecimal(total), BigDecimal(fees), months, onCard).let { Money.amount(it.first) to Money.amount(it.second) }
        assertEquals("950.00" to "950.00", plan("9000", "500", 10, false))
        assertEquals("2,000.00" to "2,000.00", plan("24000", "0", 12, true))
        assertEquals("the bank rounds down, the last month takes the rest", "333.33" to "333.34", plan("1000", "0", 3, true))
        assertEquals("from the bank it is rounded", "166.67" to "166.67", plan("500", "0", 3, false))
        assertEquals("100.00" to "100.00", plan("100", "0", 1, true))
    }

    @Test fun `web addresses lead somewhere or nowhere`() {
        assertEquals(WebLink("credit-card", mapOf("card" to "4")), WebLink.read("/credit-card?card=4"))
        assertEquals(4, WebLink.read("/credit-card?card=4")!!.number("card"))
        assertEquals(WebLink("alerts", part = "buy"), WebLink.read("/alerts#buy"))
        assertEquals(WebLink("spending", mapOf("month" to "2026-11", "q" to ""), "list"), WebLink.read("/spending?month=2026-11&q=#list"))
        assertEquals(WebLink("account/people"), WebLink.read("/account/people"))
        assertEquals(WebLink(""), WebLink.read("/"))
        for (other in listOf("", "https://example.com/budget", "//example.com", "javascript:alert(1)", "budget")) assertNull(other, WebLink.read(other))
    }

    @Test fun `numbers keep every digit and flags take both forms`() {
        val item = Answers.decodeFromString<BudgetItem>("""{"id": 1, "category": "Other", "description": null, "amount": 1234567890.12, "is_checked": 1, "something_new": [1]}""")
        assertEquals(BigDecimal("1234567890.12"), item.amount)
        assertTrue(item.isChecked)
        assertEquals("", item.description)
        assertEquals("EGP\u00A0100.00", egp(Answers.decodeFromString<Share>("""{"name": "x", "amount": 99.99999999999}""").amount))
        assertNull(Answers.decodeFromString<Share>("""{"name": "x", "amount": 1, "prev": null}""").prev)
    }

    @Test fun `a shape the app can't read is an error, never a zero`() {
        for (text in listOf("""{"name": "x"}""", """{"name": "x", "amount": null}""", """{"name": "x", "amount": "a lot"}""", "[]", """{"name": "x", "amount": {}}"""))
            assertThrows(text, Failure.Unreadable::class.java) { Reply(text, null, null).read<Share>() }
    }

    @Test fun `a change's body carries the exact amount`() {
        val body = body("amount" to BigDecimal("1234.50"), "day" to LocalDate.of(2026, 12, 24), "take_off" to true, "account_id" to 3, "note" to null, "denominations" to mapOf("200" to 3))
        assertEquals("""{"amount":1234.50,"day":"2026-12-24","take_off":true,"account_id":3,"note":null,"denominations":{"200":3}}""", body.toString())
    }

    // ── bank messages ──

    private val sms = read<BankMessages>("nour-sms")
    private fun waiting(title: String) = sms.pending.first { it.title == title }

    @Test fun `messages of the same minute stand in the order they came in`() {
        val m = waiting("SAMPLE SHOP").copy(eventAt = "2026-12-24 19:24")
        val newestFirst = listOf(m.copy(id = 9, eventAt = "", receivedAt = "2026-12-24 19:30:05"), m.copy(id = 8), m.copy(id = 7), m.copy(id = 10, eventAt = "2026-12-24 08:00"))
        assertEquals(listOf(10, 7, 8, 9), newestFirst.oldestFirst().map { it.id })
    }

    @Test fun `an unknown card is asked for, then recorded`() {
        val m = waiting("SAMPLE SHOP")
        assertEquals(Ask.WHICH_ACCOUNT, m.ask(Given()))
        assertEquals(Ask.WHOSE_CARD, m.copy(askWhose = true).ask(Given(account = 2)))
        assertEquals(Ask.RECORD, m.ask(Given(account = 2)))
        assertEquals("""{"account_id":2,"remember":true}""", m.applyBody(Given(account = 2)).toString())
        assertEquals("""{"account_id":2,"remember":true}""", m.applyBody(Given(account = 2, holder = "")).toString())
        assertEquals("""{"account_id":2,"remember":true,"holder_uid":"ALI"}""", m.applyBody(Given(account = 2, holder = "ALI")).toString())
    }

    @Test fun `a foreign charge needs its amount in pounds`() {
        val m = waiting("SAMPLE APP")
        assertTrue(m.foreign)
        assertNull(m.inPounds)
        assertEquals(Ask.HOW_MUCH, m.ask(Given()))
        assertEquals(Ask.RECORD, m.ask(Given(amount = BigDecimal("512.30"))))
        assertEquals("""{"amount":512.30,"already":false}""", m.applyBody(Given(amount = BigDecimal("512.30"))).toString())
    }

    private val sam = Who("SAM", "Sample Friend", balance = BigDecimal("300"))
    private fun transfer(way: String = "in", suggest: Message.Suggestion = Message.Suggestion()) = waiting("SAMPLE SHOP").copy(kind = "instapay_$way", direction = way, accountId = 1, suggest = suggest,
        bankPreview = Message.BankPreview(BigDecimal("100"), BigDecimal("550")))

    @Test fun `a transfer is never recorded before the person said what it is about`() {
        for (way in listOf("in", "out")) assertEquals(Ask.WHAT_FOR, transfer(way).ask(Given(), listOf(sam)))
        val m = transfer()
        assertEquals(Ask.RECORD, m.ask(Given(about = "none"), listOf(sam)))
        assertEquals(Ask.WITH_WHOM, m.ask(Given(about = "debt"), listOf(sam)))
        assertEquals("450 came in and 300 is owed", Ask.THE_REST, m.ask(Given(about = "debt", uid = "SAM"), listOf(sam)))
        assertEquals(Ask.RECORD, m.ask(Given(about = "debt", uid = "SAM", rest = "none"), listOf(sam)))
        assertEquals("""{"about":"debt","uid":"SAM","extra":"debt","already":false}""", m.applyBody(Given(about = "debt", uid = "SAM", rest = "debt")).toString())
        assertEquals("""{"about":"none","already":true}""", m.applyBody(Given(about = "none", uid = "SAM", already = true)).toString())
        assertEquals(Given(about = "debt", uid = "SAM"), transfer(suggest = Message.Suggestion("debt", "SAM")).start())
        assertEquals(Given(about = "none"), transfer(suggest = Message.Suggestion("none", "SAM", "settled")).start())
        assertEquals(Given(), m.start())
        val bill = transfer(suggest = Message.Suggestion(why = "bill", bills = listOf(Message.OpenBill(7, "Power", BigDecimal(450))), bill = 7))
        assertEquals(Given(about = "bill", bill = 7), bill.start())
        assertEquals(Ask.WHICH_BILL, bill.ask(Given(about = "bill")))
        assertEquals("""{"about":"bill","bill_id":7,"already":false}""", bill.applyBody(bill.start()).toString())
        assertEquals("""{"about":"none","words":"A gift","already":false}""", m.applyBody(Given(about = "none", words = "A gift")).toString())
    }

    @Test fun `what a transfer does to a debt`() {
        fun how(balance: String, way: String = "in", typed: List<String> = emptyList()) = transfer(way, Message.Suggestion(typed = typed)).settles(sam.copy(balance = BigDecimal(balance))).let { it.how to it.amount.setScale(2).toPlainString() }
        assertEquals(Settles.How.MORE to "150.00", how("300"))
        assertEquals(Settles.How.ALL to "0.00", how("450"))
        assertEquals(Settles.How.PART to "50.00", how("500"))
        assertEquals(Settles.How.NEW to "450.00", how("-20"))
        assertEquals(Settles.How.PART to "50.00", how("-500", "out"))
        assertEquals(Settles.How.NEW to "450.00", how("500", "out"))
        assertEquals(Settles.How.TYPED to "0.00", how("300", typed = listOf("SAM")))
    }

    @Test fun `a card payment has two sides`() {
        val payment = transfer().copy(kind = "card_payment", cardPreview = Message.CardPreview(true))
        assertEquals("""{"already":true,"bank_already":false}""", payment.applyBody(Given()).toString())
        assertEquals("""{"already":false,"bank_already":true}""", payment.applyBody(Given(already = false, bankAlready = true)).toString())
    }

    @Test fun `what recording does is said without the balance`() {
        val m = transfer("out")
        assertEquals(listOf(Moves.HAD_IT, Moves.DOWN), listOf(true, false).map(m::moves))
        assertEquals(Moves.UP, transfer().moves(false))
        assertEquals(Moves.SET_TO_BANK, m.copy(bankBalance = BigDecimal("700"), bankPreview = m.bankPreview!!.copy(figure = true)).moves(false))
        val done = m.copy(result = Answers.decodeFromString("""{"before": 500, "after": 49.5, "fee": 0.5, "about": "debt", "debt_paid": 300, "debt_new": 150, "person": {"name": "Sample Friend", "owed": 0}}"""))
        assertEquals(listOf(Say.MOVED, Say.FEE, Say.YOU_PAID, Say.OWES_YOU), done.effects(sms.accounts).map { it.say })
        assertEquals(listOf(Say.HIDDEN, Say.FEE, Say.YOU_PAID, Say.OWES_YOU), done.effects(sms.accounts, hide = true).map { it.say })
        val there = m.copy(result = Answers.decodeFromString("""{"about": "debt", "debt_existing": 37, "person": {"name": "Sample Friend"}}"""))
        assertEquals("the server sends the entry's number", listOf(Say.DEBT_WAS_THERE), there.effects(sms.accounts).map { it.say })
        assertEquals(listOf(true, false), listOf(Held(Held.Place.BANK, 1, "Main Bank", BigDecimal.ONE), Held(Held.Place.CASH, null, "Cash", BigDecimal.ONE)).hideBanks().map { it.hidden })
    }

    @Test fun `a recorded message says what it did`() {
        val bakery = sms.applied.first { it.title == "SAMPLE BAKERY" }
        assertEquals(listOf(Line(Say.SET_TO_BANK, listOf("Main Bank", "EGP\u00A092,285.40", "EGP\u00A099,000.40"))), bakery.effects(sms.accounts))
        val cafe = sms.applied.first { it.title == "SAMPLE CAFE" }
        assertEquals(Say.LIMIT_HAD_IT_SINCE, cafe.effects(sms.accounts).single().say)
        fun effects(result: String, more: Message.() -> Message = { this }) = bakery.copy(result = Answers.decodeFromString(result)).more().effects(sms.accounts)
        assertEquals(listOf(Say.STAYED), effects("""{"before": 5, "after": 5, "included": true}""").map { it.say })
        assertEquals(listOf(Say.MOVED, Say.BILL_PAID, Say.BILL_DIFFERS), effects("""{"before": 5, "after": 1, "sub_checked": true, "sub_name": "Netflix",
            "sub_update": {"amount_old": 240, "amount_new": 260, "day_old": 3, "day_new": 5, "done": false}}""").map { it.say })
        assertEquals(Fix.UPDATE_BILL, effects("""{"sub_name": "Netflix", "sub_update": {"amount_old": 240, "amount_new": 240, "day_old": 3, "day_new": 5}}""").single().fix)
        assertEquals(listOf(Line(Say.BILL_PAID, listOf("Uber One"), Fix.NOT_THIS_BILL)), effects("""{"sub_item_id": 4, "sub_checked": true, "sub_name": "Uber One"}"""))
        assertEquals(listOf(Say.BILL_PAID to null, Say.BILL_DOUBT to Fix.NOT_THIS_BILL), effects("""{"sub_item_id": 4, "sub_checked": true, "sub_name": "Uber One"}""") { copy(subDoubt = true) }.map { it.say to it.fix })
        assertEquals(listOf(Line(Say.BILL_MAYBE, listOf("Uber One"), Fix.PAID_THIS_BILL, Fix.NOT_THIS_BILL)), effects("""{"sub_maybe": {"id": 4, "name": "Uber One"}}"""))
        assertEquals(listOf(false, true, true), listOf(Say.BILL_PAID, Say.BILL_DOUBT, Say.BILL_MAYBE).map { Line(it, fix = Fix.NOT_THIS_BILL).asks })
        assertEquals(Say.PAID_BACK, effects("""{"person": {"name": "Sample Friend", "owed": 500, "auto": true}}""").single().say)
        assertEquals(listOf("Main Bank", "EGP\u00A09.00", "EGP\u00A04.00"), effects("""{"bank_moved": true, "bank_id": 1, "bank_before": 9, "bank_after": 4}""") { copy(kind = "card_payment") }.single().words)
        val check = cafe.copy(result = Message.Result(), check = Message.Check(BigDecimal("46000"), BigDecimal("46406.25")))
        assertEquals(Line(Say.BANK_DIFFERS, listOf("EGP\u00A046,000.00", "EGP\u00A046,406.25"), Fix.USE_BANK_FIGURE), check.effects(sms.accounts).single())
        assertEquals(Say.BANK_DIFFERS_WAITING, check.copy(check = check.check!!.copy(waiting = 1)).effects(sms.accounts).single().say)
        val set = check.copy(check = check.check!!.copy(matched = true, auto = true))
        assertEquals(Say.SET_WITH_FEE, set.effects(sms.accounts).single().say)
        assertEquals(set.check!!.bankSays, set.left)
        assertEquals(check.result.availableAfter, check.left)
    }

    @Test fun `the samples hold only invented things`() {
        assertTrue(Reply(text("nour-sms"), null, null).json.jsonObject is JsonObject)
        assertTrue(sms.accounts.all { it.name in setOf("Main Bank", "Second Bank", "Gold Card", "Store Card") })
    }
}
