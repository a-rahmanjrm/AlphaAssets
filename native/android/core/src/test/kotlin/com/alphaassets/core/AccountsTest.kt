package com.alphaassets.core

import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bank accounts, credit cards, and the form that adds and changes them. */
class AccountsTest {
    private fun text(name: String) = checkNotNull(javaClass.getResource("/samples/$name.json")) { name }.readText()
    private inline fun <reified T> read(name: String): T = Reply(text(name), null, null).read()
    private fun egp(value: BigDecimal?) = value?.let(Money::egp)?.replace('\u00A0', ' ')
    private val banks = read<Banks>("nour-banks")

    @Test fun `accounts and cards`() {
        val all = read<Accounts>("nour-accounts")
        assertEquals(listOf("Main Bank" to "EGP 99,000.40", "Second Bank" to "EGP 8,200.00"), all.banks.map { it.name to egp(it.balance) })
        val (main, second) = all.banks
        assertEquals("Commercial International Bank (CIB)" to "Current account", main.bank!!.nameEn to main.productLabel)
        assertEquals(listOf("4444", "5555"), main.numbers)
        assertEquals(1 to "EGP 125.00", main.unclaimed.getValue("5555").let { it.count to egp(it.total) })
        assertTrue(main.isPrimary && !main.askBank && second.askBank && second.bank == null)
        assertNull(main.belowMin); assertNull(main.savingsNote)

        val gold = all.cards[0]
        assertEquals("EGP 46,626.25", egp(gold.available)); assertEquals("0.2229", gold.used.toPlainString())
        assertEquals("EGP 10,000.00" to "EGP 8,000.00", egp(gold.statementEstimate) to egp(gold.statementDue.total))
        assertEquals(4, gold.statementDue.installments.size)
        assertEquals(YearMonth.of(2026, 9), gold.statementDue.installments[0].period)
        assertEquals("the lines add up to the estimate", gold.statementEstimate.setScale(2), (gold.statementDue.installments + gold.statementInstallments).sumOf { it.amount }.add(gold.statementDue.spending).setScale(2))
        assertEquals(YearMonth.of(2027, 1) to LocalDate.of(2027, 1, 21), gold.statementPeriod to gold.nextCutoff)
        assertEquals("outstanding and held are what is used", gold.rawOutstanding.setScale(2), (gold.outstanding + gold.amountOnHold).setScale(2))
        assertEquals(listOf(0, 28, 8), listOf(gold.cutoffDay, gold.daysToCutoff, gold.holdMonthsCount))
        assertEquals(listOf("ALI", "KAR", "MON", "SAM"), all.persons.map { it.uid }.sorted())
        assertSame(gold, all.find(gold.id)); assertNull(all.find(99)); assertNull(all.find(null))

        val new = read<Accounts>("sami-accounts")
        assertTrue(new.banks.all { it.unused } && new.cards.all { it.unused } && new.persons.isEmpty())
        assertEquals(BigDecimal.ZERO, new.cards[0].used)
    }

    @Test fun `an account whose bank's figures are known`() {
        val all = read<Accounts>("nour-accounts-known")
        val saver = all.banks.first { it.name == "Small Savings" }
        assertEquals("EGP 3,920.00 below the EGP 5,000.00 minimum. The bank may take EGP 75.00 a month until it is back above it.", saver.belowMin!!.text)
        assertEquals(2, saver.savingsNote!!.links.size)
        assertEquals("EGP 120.00 a quarter", banks.text(saver.figures.getValue("account_fee")).replace('\u00A0', ' '))
        val travel = all.cards.first { it.name == "Travel Card" }
        assertEquals(Holder("8888", "MON", "Mona's card", "Mona Example"), travel.holders.single())
        assertEquals("Platinum" to 2, travel.tier to travel.annualFeeMonth)
        assertFalse("typed by the person", travel.figures.getValue("grace_days").published)
        assertEquals(listOf("4.39% a month", "5%", "50 days", "3%"), listOf("monthly_interest", "minimum_payment", "grace_days", "foreign_transaction_fee").map { banks.text(travel.figures.getValue(it)) })
        assertEquals("2026-06", travel.figures.getValue("monthly_interest").asOf)
    }

    @Test fun `what a card can cost, its entries, and bank fees`() {
        val open = read<Costs>("nour-costs")
        assertEquals(listOf("Monthly interest", "Minimum payment", "Minimum payment is at least"), open.missing)
        assertNull(open.minimumOnly); assertNull("not known is not zero", open.lateFee)
        val known = read<Costs>("nour-costs-known")
        assertEquals(listOf("EGP 500.00", "EGP 417.05", "EGP 46,390.57"), known.minimumOnly!!.let { listOf(egp(it.firstPayment), egp(it.firstInterest), egp(it.totalInterest)) })
        assertEquals("26.7", years(known.minimumOnly!!.months!!)); assertNull(years(23)); assertEquals("2", years(24)); assertEquals("2.3", years(27))

        val entries = read<List<CardEntry>>("nour-entries")
        assertEquals(7, entries.size); assertEquals("STARBUCKS", entries[0].description); assertTrue(entries[0].spent)
        assertTrue(read<BankFees>("nour-bank-fees").expected.isEmpty())
        val fees = read<BankFees>("nour-bank-fees-known")
        assertEquals(listOf("Below-minimum fee", "Yearly card fee"), fees.expected.map { it.label }.filter { it != "Account fee" })
        assertTrue(fees.expected.first { it.feeKey == "below_minimum_fee" }.let { it.inBudget && it.canRecord })
        assertFalse(fees.expected.first { it.feeKey == "credit_card_annual_fee" }.canRecord)
        assertEquals("Account fee" to "EGP 120.00", fees.recorded.single().let { it.label to egp(it.amount) })

        assertEquals(listOf("USD", "EUR", "SAR"), read<Rates>("nour-rates").currencies)
        val dollars = read<Converted>("nour-converted")
        assertEquals(listOf("EGP 5,010.00", "EGP 150.30", "EGP 5,160.30"), listOf(egp(dollars.egp), egp(dollars.fee), egp(dollars.total)))
        assertTrue(dollars.feeKnown)
    }

    @Test fun `the pages of single cards`() {
        assertEquals(listOf("/api/accounts/2/costs", "/api/cc/transactions?card_id=2", "/api/accounts/4/costs", "/api/cc/transactions?card_id=4"), Paths.inside(Paths.ACCOUNTS, Reply(text("nour-accounts"), null, null)))
        assertTrue("a card nobody uses has none", Paths.inside(Paths.ACCOUNTS, Reply(text("sami-accounts"), null, null)).isEmpty())
    }

    @Test fun `a bank is found in both alphabets`() {
        val wallet = Bank("pocket", "Pocket Cash", "محفظة", "PC", "wallet")
        val all = banks.copy(banks = banks.banks + wallet + Bank("sample", "Crédit Exemple", "بنك الأمانة الإسلامي", "CE", "islamic", true))
        fun find(typed: String, card: Boolean = false) = all.search(typed, card).map { it.code }
        assertEquals(listOf("nbe"), find("اهلي")); assertEquals(listOf("nbe"), find("الأهلى"))
        assertEquals(listOf("sample"), find("credit")); assertEquals(listOf("sample"), find("  امانه   اسلامي "))
        assertEquals(listOf("cib"), find("cib")); assertEquals(listOf("cib"), find("international COMMERCIAL"))
        assertEquals(listOf("pocket"), find("pocket")); assertTrue(find("pocket", card = true).isEmpty())
        assertEquals(all.banks.size, find("").size); assertTrue(find("nowhere").isEmpty())
        assertEquals("CIB card" to "CIB savings account", all.suggest("cib", true, "credit_card") to all.suggest("cib", false, "savings"))
        assertEquals("", all.suggest(AccountForm.OTHER, true, "credit_card"))
    }

    @Test fun `the form follows the bank but keeps what the person typed`() {
        val terms = read<Terms>("nour-terms-card")
        val fields = banks.fieldsOf(card = true, "credit_card")
        assertEquals(listOf("credit_card_annual_fee", "monthly_interest", "minimum_payment", "minimum_payment_floor", "late_payment_fee", "foreign_transaction_fee", "grace_days"), fields)
        assertFalse("no interest on an Islamic card", "monthly_interest" in banks.fieldsOf(card = true, "islamic_card"))
        assertEquals(listOf("minimum_balance", "below_minimum_fee", "account_fee"), banks.fieldsOf(card = false, "current"))

        var form = AccountForm(card = true).with("fabmisr").copy(product = "credit_card").told(terms, follow = true)
        assertEquals("4.39", form.figures.getValue("monthly_interest").value.toPlainString())
        form = form.set("grace_days", BigDecimal("50"), "days").set("late_payment_fee", null, "EGP")
        assertEquals("user", form.figures.getValue("grace_days").origin); assertNull(form.figures["late_payment_fee"])
        assertSame("the same number again changes nothing", form, form.set("grace_days", BigDecimal("50.00"), "days"))
        assertTrue("typed back, it is the bank's figure again", form.set("grace_days", BigDecimal("55"), "days").figures.getValue("grace_days").published)

        val other = form.with(AccountForm.OTHER).told(null, follow = true)
        assertEquals("only the person's own figure stays", setOf("grace_days"), other.figures.keys)
        assertEquals("a level that belongs to another bank goes", "", form.copy(tier = "Platinum").with("cib").tier)
        assertNull("skipped", form.with("").product)
        assertEquals("opened to change something, the saved figures stay as they are", form.figures, form.told(Terms(), follow = false).figures)
        assertEquals("the form survives the app being closed", form, Answers.decodeFromString<AccountForm>(Answers.encodeToString(form)))
    }

    @Test fun `what the form sends`() {
        val fields = banks.fieldsOf(card = true, "credit_card")
        val form = AccountForm(card = true, limit = BigDecimal("30000"), cutoff = 5).with("cib").copy(product = "credit_card")
            .set("minimum_payment", BigDecimal("5"), "percent").use("1234", User("MON", " Mona’s card ", true)).use("5678", User()).use("9999", User("ALI")).without("9999")
        val sent = form.body(" Gold ", " CIB ", fields)
        assertEquals("Gold", sent.getValue("name").jsonPrimitive.content); assertEquals("1234,5678", sent.getValue("sms_digits").jsonPrimitive.content)
        assertEquals("CIB", sent.getValue("sms_sender").jsonPrimitive.content); assertEquals("cib", sent.getValue("bank_code").jsonPrimitive.content)
        assertEquals("30000", sent.getValue("credit_limit").toString()); assertEquals("5", sent.getValue("cutoff_day").toString())
        assertEquals("""[{"digits":"1234","uid":"MON","label":"Mona’s card","backfill":true}]""", (sent.getValue("holders") as JsonArray).toString())
        val terms = sent.getValue("terms").jsonObject
        assertEquals(fields.toSet(), terms.keys); assertEquals("""{"value":5,"unit":"percent"}""", terms.getValue("minimum_payment").toString()); assertEquals(JsonNull, terms.getValue("grace_days"))

        val bank = AccountForm(card = false).body("Cash box", "", banks.fieldsOf(card = false, null))
        assertFalse("nobody was asked for the bank", "bank_code" in bank); assertFalse("credit_limit" in bank)
        assertTrue(bank.getValue("holders").jsonArray.isEmpty()); assertEquals(JsonNull, bank.getValue("product_type"))
    }

    @Test fun `the form starts from the account`() {
        val travel = read<Accounts>("nour-accounts-known").cards.first { it.name == "Travel Card" }
        val form = AccountForm.of(travel)
        assertEquals(listOf("fabmisr", "credit_card", "Platinum", 2, 20, listOf("8888")), listOf(form.bank, form.product, form.tier, form.feeMonth, form.cutoff, form.numbers))
        assertEquals(User("MON", "Mona's card"), form.users.getValue("8888")); assertEquals("30000.0", form.limit.toString())
        assertNull("not asked yet", AccountForm.of(read<Accounts>("nour-accounts").banks[1]).bank)
        assertEquals("Mona", firstName("  Mona Example"))
    }

    @Test fun `days that are only half known`() {
        val days = Days()
        assertEquals(listOf("19 Oct 2026", "Oct 2026", "2026", "", "soon"), listOf("2026-10-19", "2026-10", "2026", "", "soon").map(days::known))
    }
}
