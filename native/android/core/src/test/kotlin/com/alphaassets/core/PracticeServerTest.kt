package com.alphaassets.core

import java.io.IOException
import java.math.BigDecimal
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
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

    private suspend fun nour(): Wallet {
        val w = Wallet(MemoryKeep(), Client(http), CoroutineScope(SupervisorJob() + Dispatchers.Default), Dispatchers.Default, "Test phone")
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
