package com.alphaassets.core

import java.io.IOException
import java.math.BigDecimal
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The same promises against the real server code. Runs only with the practice server's address:
 * SANDBOX=http://127.0.0.1:5099 ./gradlew :core:test --tests '*PracticeServerTest*'
 */
class PracticeServerTest {
    private val address = System.getenv("SANDBOX").orEmpty()
    private enum class Cut { NONE, BEFORE, AFTER }
    @Volatile private var cut = Cut.NONE
    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        if (cut == Cut.BEFORE) throw IOException("cut before it was sent")
        val answer = chain.proceed(chain.request())
        if (cut == Cut.AFTER) { answer.close(); throw IOException("the answer was lost") }
        answer
    }.build()

    private suspend fun nour(phone: Inbox = Inbox.None, tell: (News) -> Unit = {}): Wallet {
        val w = Wallet(MemoryKeep(), Client(http), CoroutineScope(SupervisorJob() + Dispatchers.Default), Dispatchers.Default, "Test phone", phone, tell)
        w.load(); w.signIn(address, "nour", "sandbox-pass-9")
        if (w.session.value!!.database == null) w.choose(w.session.value!!.databases[0])
        return w
    }

    private suspend inline fun <reified T> Wallet.now(path: String): T { val page = page<T>(path); assertTrue("${page.shown.value.failure}", page.refresh()); return page.shown.value.value!! }

    @Test fun `every way of losing the connection leaves exactly one entry`() = runBlocking {
        assumeTrue(address.isNotEmpty())
        val w = nour()
        for (way in Cut.entries) {
            val shop = "Kiosk ${UUID.randomUUID().toString().take(8)}"
            cut = way
            w.add(Waiting.SPENDING, "POST", "/api/spending", body("source" to "cash", "amount" to BigDecimal("12.50"), "day" to w.today(), "category" to "Groceries", "merchant" to shop), shop)
            cut = Cut.NONE
            w.send(atOnce = true); w.send(atOnce = true)
            val found = w.now<Spending>("/api/spending").items.filter { it.label == shop }
            assertEquals("$way", listOf("12.50"), found.map { Money.amount(it.amount) })
        }
        assertTrue(w.waiting.value.isEmpty())
    }

    @Test fun `a card purchase takes its amount off once and has its category`() = runBlocking {
        assumeTrue(address.isNotEmpty())
        val w = nour()
        val before = w.now<Dashboard>("/api/dashboard").cards.first { it.name == "Gold Card" }
        val shop = "Diner ${UUID.randomUUID().toString().take(8)}"
        val amount = BigDecimal((13_000..90_000).random()).movePointLeft(2)          // not one the server already knows from a bank message
        cut = Cut.AFTER
        w.add(Waiting.SPENDING, "POST", "/api/cc/transaction", body("card_id" to before.id, "amount" to amount, "type" to "Debit", "description" to shop, "date" to w.today()), shop, category = "Eating Out & Fun")
        cut = Cut.NONE
        w.send(atOnce = true)
        val after = w.now<Dashboard>("/api/dashboard").cards.first { it.id == before.id }
        assertEquals(0, (before.available - after.available).compareTo(amount))
        assertEquals("Eating Out & Fun", w.now<Spending>("/api/spending").items.single { it.label == shop }.category)
    }

    @Test fun `a ticked bill stays ticked, however often it is sent`() = runBlocking {
        assumeTrue(address.isNotEmpty())
        val w = nour()
        val bill = w.now<Budget>("/api/budget").items.first { it.description == "Netflix" }
        suspend fun tick(to: Boolean) = w.add(Waiting.BILL, "POST", "/api/budget/${bill.id}/check", body("to" to to), "Netflix")
        cut = Cut.AFTER; tick(true); cut = Cut.NONE; tick(true)
        w.send(atOnce = true)
        assertTrue(w.now<Budget>("/api/budget").items.first { it.id == bill.id }.isChecked)
        tick(false)
        assertTrue(!w.now<Budget>("/api/budget").items.first { it.id == bill.id }.isChecked)
    }

    @Test fun `the server asks when it may already have it`() = runBlocking {
        assumeTrue(address.isNotEmpty())
        val w = nour()
        val spending = w.now<Spending>("/api/spending")
        val known = spending.items.first { item -> item.source == "sms" && spending.banks.any { it.id == item.accountId } }
        val fields = arrayOf("source" to "bank", "account_id" to known.accountId, "amount" to known.amount, "day" to known.day, "category" to "Other")
        val asked = w.add(Waiting.SPENDING, "POST", "/api/spending", body(*fields), "Other") as Added.NeedsYou
        assertNotNull(asked.change.same)
        assertTrue(asked.change.same!!.label.isNotEmpty())
        w.remove(asked.change)
    }

    @Test fun `every way of losing the connection leaves each bank message there once`() = runBlocking {
        assumeTrue(address.isNotEmpty())
        val told = CopyOnWriteArrayList<News>()
        val phone = Phone()
        val w = nour(phone) { told += it }
        w.bank.connect()
        val bank = w.bank.link.value!!.senders.first()
        val shop = "KIOSK ${UUID.randomUUID().toString().take(8).uppercase()}"
        val day = LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd/MM/yy 'at' HH:mm"))
        // Close to what the card has: the server keeps a message waiting whose limit is far from it.
        val limit = w.now<Dashboard>("/api/dashboard").cards.first { it.name == "Gold Card" }.available.toInt() - 10
        suspend fun comes(text: String) = w.bank.received(listOf(phone.gets(text, System.currentTimeMillis(), bank)))
        for (way in Cut.entries) {
            cut = way
            comes("Your credit card ending with#1111 was charged for EGP ${way.ordinal + 1}.25 at $shop on $day. Card available limit is EGP $limit.00.")
            assertEquals("$way", if (way == Cut.NONE) 0 else 1, w.bank.texts.value.size)
            cut = Cut.NONE
            assertTrue(w.bank.send(atOnce = true))
        }
        comes("Your OTP is 482913 for EGP 99.00 at $shop")
        assertEquals("nothing was missed", 0, w.bank.search())
        val there = w.now<BankMessages>("/api/bank-sms").let { it.applied + it.pending + it.ignored }.filter { shop in it.rawText }
        assertEquals(listOf("1.25", "2.25", "3.25"), there.map { Money.amount(it.amount!!) }.sorted())
        assertEquals(listOf("1.25", "2.25", "3.25"), w.now<Spending>("/api/spending").items.filter { shop in it.label.uppercase() }.map { Money.amount(it.amount) }.sorted())
        assertTrue("the server's own sentence", told.filterIsInstance<News.Recorded>().first().sentence.let { "1.25" in it && !it.startsWith("WFA") })

        val other = nour(Phone())
        other.bank.connect()
        comes("Your credit card ending with#1111 was charged for EGP 4.25 at $shop on $day. Card available limit is EGP $limit.00.")
        assertTrue("another phone took over, and the message waits", w.bank.link.value!!.ended && told.last() is News.Ended && w.bank.texts.value.size == 1)
        w.bank.disconnect()
        assertTrue(w.now<Senders>("/api/bank-sms/senders").phoneLinked)
        other.signOut(keepWaiting = false)
        assertFalse(w.now<Senders>("/api/bank-sms/senders").phoneLinked)
    }

    @Test fun `colors, the copy and a wrong password`() = runBlocking {
        assumeTrue(address.isNotEmpty())
        val w = nour()
        w.choose(Look("own", listOf(Tone.of("#7A3E9D"), Tone.of("#FFC04F"), Tone.of("#101018"))))
        assertEquals("own", nour().settings.value.look!!.set)
        w.choose(Look("blue"))
        assertEquals("blue", nour().settings.value.look!!.set)
        assertTrue(w.copyAll(listOf("/api/dashboard", "/api/reports?kind=month")))
        assertEquals("PK", w.copy()!!.decodeToString(0, 2))
        val wrong = runCatching { w.signIn(address, "nour", "not-the-password") }.exceptionOrNull() as Failure.Refused
        assertEquals(401 to "Wrong username or password", wrong.status to wrong.message)
        val code = runCatching { w.signIn(address, "lina", "sandbox-pass-9") }.exceptionOrNull() as Failure.Refused
        assertEquals(Failure.TWO_STEP, code.code)
        assertEquals("a failed try signs nobody out", "nour", w.session.value!!.user!!.username)
        assertEquals("AlphaAssets", w.welcome(address).app)
    }
}
