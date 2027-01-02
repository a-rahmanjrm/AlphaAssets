package com.alphaassets.core

import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Currencies, savings accounts, certificates, the banks together and the full report, from the server's own answers. */
class WealthTest {
    private inline fun <reified T> sample(name: String): T = Answers.decodeFromString(checkNotNull(javaClass.getResource("/samples/$name.json")) { name }.readText())
    private fun d(text: String) = BigDecimal(text)
    private fun BigDecimal.eq(text: String) = assertEquals(text, 0, compareTo(d(text)))

    @After fun pounds() { Money.main = "EGP" }

    @Test fun `cash is offered in the notes there are`() {
        val notes = sample<Currencies>("nour-currency").notes
        assertEquals(mapOf("200" to 7, "50" to 1), cashWays(d("1450"), notes)[0])
        assertEquals(mapOf("100" to 14, "50" to 1), cashWays(d("1450.00"), notes)[1])
        assertEquals(mapOf("50" to 29), cashWays(d("1450"), notes)[2])
        assertEquals(3, cashWays(d("1450"), notes).size)
        assertTrue(cashWays(d("1450"), notes).all { cashOf(it).compareTo(d("1450")) == 0 })
        assertEquals(listOf(mapOf("0.5" to 1, "0.25" to 1), mapOf("0.25" to 3)), cashWays(d("0.75"), notes))
        assertEquals(emptyList<Map<String, Int>>(), cashWays(d("0.10"), notes))          // no note makes ten piasters
        assertEquals(emptyList<Map<String, Int>>(), cashWays(BigDecimal.ZERO, notes))
        assertTrue(cashWays(d("100000"), notes).isEmpty())                               // nobody counts five hundred notes this way
    }

    @Test fun `what the savings are worth, with what stands apart`() {
        val w = Answers.decodeFromString<Worth>("""{"total": 223840, "parts": [{"key": "cash", "amount": 50840, "savings": 30840, "backup": 20000}, {"key": "gold", "amount": 128000, "count": 1, "typed": 1, "grams": 20},
            {"key": "accounts", "amount": 45000, "count": 1}], "apart": {"certificates": {"amount": 230000, "count": 2, "ends": "2027-01-22"}, "goals": {"amount": 17500, "count": 2}}, "without_rate": [], "note": ""}""")
        w.total.eq("223840"); w.cash.amount.eq("50840"); w.gold.grams!!.eq("20"); w.accounts.amount.eq("45000")
        assertEquals("nothing of it is nothing, not an error", 0, w.silver.count)
        w.silver.amount.eq("0")
        assertEquals(LocalDate.of(2027, 1, 22), w.apart.certificates.ends)
        assertNull(w.apart.goals.ends)
    }

    @Test fun `an exchange rate is typed with four places, money with two`() {
        val rate = "49.8755".fold(Sum(accepts = Accepts(places = 4))) { sum, key -> sum.press(key)!! }
        rate.ready()!!.eq("49.8755")
        assertNull(rate.press('1'))
        assertEquals("49.8755", Sum.of(d("49.87550"), Accepts(places = 4)).typed)
        assertEquals("49.88", Sum.of(d("49.8755")).typed)
        assertEquals("49.8755", rate.press('+')!!.press('=')!!.typed)
    }

    @Test fun `an account's form sends its currency and where it counts`() {
        val all = sample<Accounts>("nour-accounts-more")
        val dollars = all.banks.single { it.foreign }
        val form = AccountForm.of(dollars)
        assertEquals("USD", form.currency)
        val sent = form.body(dollars.name, "", emptyList(), "100200", "19666")
        assertEquals(listOf("USD", "100200", "19666", "false"), listOf("currency", "account_number", "hotline", "is_savings").map { sent[it]!!.jsonPrimitive.content })
        val apart = AccountForm.of(all.banks.single { it.isSavings })
        assertTrue(apart.savings); assertFalse(apart.counts)
        val plain = AccountForm.of(all.banks.first { !it.foreign && !it.isSavings }).body("x", "", emptyList())
        assertEquals("EGP", plain["currency"]!!.jsonPrimitive.content)
        assertEquals("false", plain["counts_in_disc"]!!.jsonPrimitive.content)          // only a savings account has that choice
        assertFalse("currency" in AccountForm.of(all.cards.first()).body("x", "", emptyList()))
    }

    @Test fun `a certificate goes back to its form and out again as it was`() {
        val all = sample<Certificates>("nour-certificates")
        for (c in all.certificates) {
            val terms = CertificateTerms.of(c)
            val kept = Answers.decodeFromString<CertificateTerms>(Answers.encodeToString(terms))
            assertEquals(terms, kept)
            assertTrue(kept.complete)
            val out = kept.body(" ${c.bank} ", c.name, c.number, c.note)
            assertEquals(c.bank, out["bank"]!!.jsonPrimitive.content)
            assertEquals(c.rates.map { it.toPlainString() }, out["rates"]!!.jsonArray.map { it.jsonPrimitive.content })
            assertEquals(c.startedOn.toString(), out["started_on"]!!.jsonPrimitive.content)
            assertEquals("${c.autoAdd} ${c.donate}", "${out["auto_add"]} ${out["donate"]}")
        }
        val new = CertificateTerms(d("1000"), months = 30, falling = true)
        assertEquals(3, new.years)
        assertFalse(new.rate(0, d("27")).rate(1, d("22")).complete)
        assertTrue(new.rate(0, d("27")).rate(1, d("22")).rate(2, d("17")).complete)
        assertEquals(1, new.copy(falling = false).years)
    }

    @Test fun `a price in dollars is worked out at the rate it costs`() {
        val all = sample<Currencies>("nour-currency")
        assertEquals("EGP", all.main)
        assertTrue(all.locked)
        all.cost("USD", d("20"))!!.eq("1002.00")
        assertNull(all.cost("EGP", d("20")))
        val claude = sample<Budget>("nour-budget-more").items.single { it.foreign }
        assertEquals("Claude" to "USD", claude.name to claude.currency)
        claude.foreignAmount!!.eq("20"); claude.amount.eq("1002")
        assertFalse(sample<Budget>("nour-budget").items.any { it.foreign })
    }

    @Test fun `savings accounts sit with the savings, and other currencies say what they are worth`() {
        val board = sample<Dashboard>("nour-dashboard-more")
        Money.main = board.mainCurrency
        val held = board.held("Cash", "Savings")
        val apart = held.single { it.place == Held.Place.SAVINGS && it.id != null }
        assertEquals("Savings account", apart.name)
        assertFalse(apart.counts)
        assertTrue(held.indexOf(apart) <= 1)
        val dollars = held.single { it.currency == "USD" }
        assertEquals(Held.Place.BANK, dollars.place)
        dollars.amount.eq("1200"); dollars.inMain!!.eq("59880")
        assertTrue(held.filter { it.place == Held.Place.BANK && it.id != dollars.id }.all { it.currency.isEmpty() && it.counts })
        assertEquals("Main Bank", held.last().name)
        val store = board.cards.single { it.over }
        assertTrue(store.available.signum() < 0)
        assertEquals(1, sample<Life>("nour-life-more").savingsAccounts.size)
        // a database that counts in dollars: the same account isn't foreign there
        Money.main = "USD"
        assertEquals("", board.banks.single { it.currency == "USD" }.held().currency)
    }

    @Test fun `certificates tell what is due, what came and how they end`() {
        val all = sample<Certificates>("nour-certificates")
        assertEquals(3, all.running.size)
        assertTrue(all.about!!.links.isNotEmpty())
        val falling = all.certificates.single { it.rates.size > 1 }
        falling.interestReceived.eq("3300")
        assertTrue(falling.payments[0].paid && falling.payments[0].payoutId != null)
        assertEquals(falling.payments.first { !it.paid }.dueOn, falling.nextPayment!!.dueOn)
        assertTrue(falling.overdue > 0)
        assertEquals(setOf("monthly", "quarterly"), all.certificates.map { it.payout }.toSet())
        assertTrue(all.endings.any { it.key == Certificate.RENEW_ALL } && all.endings.any { it.key == Certificate.BACK })
        assertTrue(all.payouts.size >= 4)
        val plan = sample<CertificatePreview>("nour-certificate-preview").preview
        assertEquals(12, plan.payments.size)
        plan.totalInterest.eq("10000")
        assertEquals(LocalDate.of(2027, 1, 15), plan.maturity)
    }

    @Test fun `each certificate and all together say what this month and this year bring`() {
        val all = sample<Certificates>("nour-certificates")
        for ((sum, one) in listOf<Pair<Brings, (Certificate) -> Brings>>(all.totals.thisMonth to { it.thisMonth }, all.totals.thisYear to { it.thisYear })) {
            assertEquals(0, sum.total.compareTo(all.certificates.sumOf { one(it).total }))
            assertEquals(0, sum.total.compareTo(sum.received + sum.toCome))
        }
        val ending = all.certificates.single { it.endsSoon }
        assertTrue(ending.donate && ending.addsItself)
        ending.thisMonth.received.eq("1400"); ending.thisMonth.toCome.eq("0")
        assertTrue(ending.thisMonth.days.isEmpty())
        assertTrue(ending.payments.last().byItself && !ending.payments.first().auto)
        assertFalse(all.certificates.single { it.rates.size > 1 }.addsItself)       // no account was chosen
        all.donationPercent.eq("10")
        assertTrue(all.endings.any { it.key == Certificate.INVEST })
    }

    @Test fun `interest that is coming is in the plans, less what is given of it`() {
        for (coming in listOf(sample<Budget>("nour-budget-more").coming, sample<Dashboard>("nour-dashboard-more").coming)) {
            assertEquals(LocalDate.of(2027, 1, 30), coming.by)
            assertEquals(0, coming.total.compareTo(coming.rows.sumOf { it.kept }))
            coming.rows.single { it.donation.signum() > 0 }.kept.eq("1260")
            coming.ends.single().let { it.amount.eq("80000"); assertEquals(Certificate.ASK, it.plan) }
        }
        val board = sample<Dashboard>("nour-dashboard-more")
        assertEquals(0, board.coming.freeThen.compareTo(board.disc + board.coming.thisCycle))
        val next = sample<NextMonth>("nour-next-month-more")
        assertEquals(0, next.expensesNeeded.compareTo(next.planned - next.disc - next.coming.total))
        assertFalse(sample<Dashboard>("nour-dashboard").coming.any)                   // an older server says nothing of it
        assertNull(Coming().by)
    }

    @Test fun `a bank message that brought interest says so`() {
        val message = Answers.decodeFromString<Message>("""{"id": 1, "kind": "account_credit", "status": "applied", "amount": 1500, "account_name": "Main Bank", "result": {"before": 100, "after": 1600, "certificate": {"id": 3, "name": "Three years", "due_on": "2026-12-30", "payout_id": 7}}}""")
        assertEquals(listOf(Line(Say.INTEREST, listOf("Three years"))), message.effects(emptyList()).filter { it.say == Say.INTEREST })
    }

    @Test fun `each bank with everything there is with it`() {
        val all = sample<BankOverview>("nour-overview-banks")
        val cib = all.banks.single { it.name == "CIB" }
        assertEquals("Commercial International Bank (CIB)", cib.fullName)
        assertEquals(listOf(1, 1, 1), listOf(cib.accounts.size, cib.cards.size, cib.loans.size))
        assertEquals(listOf("4444", "5555"), cib.accounts[0].debitCards)
        assertTrue(all.banks.any { b -> b.accounts.any { it.isSavings && !it.countsInFree } })
        assertEquals(1, all.banks.sumOf { b -> b.cards.count { it.overLimit } })
        all.totals.have.compareTo(all.banks.sumOf { it.have }).let { assertEquals(0, it) }
    }

    @Test fun `the full report adds up`() {
        val r = sample<FullReport>("nour-full-report")
        assertEquals(0, r.net.compareTo(r.have - r.owe))
        assertEquals(0, r.bankDebts.total.compareTo(r.bankDebts.loans.sumOf { it.owed } + r.bankDebts.cards.sumOf { it.owed } + r.bankDebts.overdrawn.sumOf { it.owed }))
        assertEquals(0, r.people.iOweTotal.compareTo(r.people.iOwe.sumOf { it.balance }))
        assertEquals(0, r.people.oweMeTotal.compareTo(r.people.oweMe.sumOf { it.balance }))
        assertEquals(r.bills.count, r.bills.rows.size)
        assertEquals(0, r.donation.left.compareTo(r.donation.target - r.donation.given))
        for (plan in r.installments.rows) assertEquals(plan.name, 0, plan.original.compareTo(plan.paid + plan.left))
        assertEquals(3, r.certificates.rows.size)
        assertTrue(r.people.iOwe.any { it.uid == null })              // an interest-free loan is owed to a person, not to a bank
    }

    @Test fun `any bank's name or short number can be added, and nobody's phone number`() {
        val said = sample<Senders>("nour-senders")
        assertEquals(listOf("MY BANK"), said.own)
        assertTrue("MY BANK" in said.senders)
        assertEquals("MY BANK", senderName("  My   Bank "))
        assertTrue(listOf("CIB", "QNB ALAHLI", "19700", "B.M+", "BM-EGYPT").all(::isSender))
        assertFalse(listOf("01012345678", "+201000000000", "", "A", "A NAME THAT IS TOO LONG", "12").any(::isSender))
    }

    @Test fun `what an older server leaves out has a harmless answer`() {
        val start = sample<Start>("sami-start")
        assertTrue(start.ribaView)
        val old = sample<Dashboard>("sami-dashboard")
        assertEquals("EGP", old.mainCurrency)
        val message = Answers.decodeFromString<Message>("""{"id": 1, "kind": "card_charge", "status": "pending", "currency": "USD", "amount": 5}""")
        assertTrue(message.foreign)
        assertEquals("EGP\u00A05.00", message.money(d("5")))
        val same = Answers.decodeFromString<Message>("""{"id": 1, "kind": "card_charge", "status": "pending", "currency": "USD", "amount": 5, "foreign": false, "unit": "USD"}""")
        assertFalse(same.foreign)
        assertEquals("USD\u00A05.00", same.money(d("5")))
    }

    @Test fun `a cash count follows the newest answer, but never what was typed`() {
        val kept = recount(mapOf("200" to 0, "50" to 0), emptyMap(), mapOf("200" to 1, "50" to 4))
        assertEquals("what the phone kept comes first", mapOf("200" to 1, "50" to 4), kept)
        assertEquals("then what the server has now", mapOf("200" to 13, "50" to 0), recount(kept, kept, mapOf("200" to 13)))
        assertEquals("a note the person counted stays", mapOf("200" to 7, "50" to 9), recount(kept + ("200" to 7), kept, mapOf("200" to 13, "50" to 9)))
    }
}
