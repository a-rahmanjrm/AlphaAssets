package com.alphaassets.core

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The phone's own list, which other people write to as well. */
internal class Phone : Inbox {
    override var open = true
    val list = CopyOnWriteArrayList<Sms>()
    override fun read(senders: Set<String>, from: Long) = list.filter { it.sender.uppercase() in senders && it.at >= from }
    override fun names(from: Long) = list.filter { it.at >= from }.map { it.sender }.distinct()
    /** [listed]: the time the phone writes next to it. */
    fun gets(text: String, at: Long, sender: String = "SAMPLEBANK", listed: Long = at): Sms { list += Sms(sender, text, listed, list.size + 1L); return Sms(sender, text, at) }
}

/** Bank messages on every bad road, in front of a server that knows a message again by the same rule as the real one. */
class BankLineTest {
    private enum class Line { GOOD, CUT_BEFORE, CUT_AFTER, BUSY, REFUSES }
    private class Got(val text: String, val at: Long, val alerts: String, val database: Int)

    private val server = MockWebServer()
    private val got = CopyOnWriteArrayList<Got>()                  // what the server recorded, once each
    private val asked = CopyOnWriteArrayList<RecordedRequest>()
    private val keys = LinkedHashMap<Int, String>()                // the one key of each database
    private val told = CopyOnWriteArrayList<News>()
    @Volatile private var line = Line.GOOD
    @Volatile private var signedOut = false
    @Volatile private var senders = """["SAMPLEBANK", "+201000000000", "x"]"""
    @Volatile private var newest = ""
    @Volatile private var there = "[]"
    @Volatile private var slow = 0L
    @Volatile private var noKeys = false
    @Volatile private var clock = 1_798_100_000_000L
    private var made = 0
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val keep = MemoryKeep()
    private val phone = Phone()
    private val http = OkHttpClient.Builder().retryOnConnectionFailure(false).callTimeout(3, TimeUnit.SECONDS).build()
    private val address get() = server.url("").toString().trimEnd('/')

    private fun json(body: String, code: Int = 200) = MockResponse.Builder().code(code).body(body).setHeader("Content-Type", "application/json").build()
    private fun cut(after: Boolean) = MockResponse.Builder().apply { if (!after) onRequestStart(SocketEffect.CloseSocket()) }.onResponseStart(SocketEffect.CloseSocket()).build()

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request
                val path = request.url.encodedPath
                val body = request.body?.utf8()?.takeIf { it.isNotEmpty() }?.let { Json.parseToJsonElement(it) as JsonObject }
                val token = request.headers["Authorization"]?.removePrefix("Bearer ")
                val database = request.headers["X-Workspace"]?.toInt()
                if (path == "/api/mobile/login") return json("""{"ok": true, "token": "tok-${body!!["username"]!!.jsonPrimitive.content}", "known": "mark"}""")
                if (line == Line.CUT_BEFORE) return cut(after = false)
                if (path == "/api/bank-sms/ingest") return ingest(token!!, body!!)
                if (signedOut) return json("""{"error": "login_required"}""", 401)
                return synchronized(keys) {
                    when (request.method to path) {
                        "GET" to "/api/mobile/start" -> token!!.removePrefix("tok-").let { json("""{"today": "2026-12-24", "user": {"id": ${it.length}, "username": "$it"}, "workspaces": [{"id": 1, "name": "Home"}, {"id": 2, "name": "Shop"}], "look": null}""") }
                        "GET" to "/api/bank-sms/senders" -> json("""{"senders": $senders, "phone_linked": ${database in keys}}""")
                        "GET" to "/api/bank-sms" -> json("""{"pending": [], "applied": $there, "ignored": [], "newest_event_at": "$newest"}""")
                        "POST" to "/api/account/password" -> { keys.clear(); json("""{"ok": true}""") }
                        "POST" to "/api/bank-sms/token" -> if (noKeys) json("""{"ok": false, "error": "Busy"}""", 503) else { keys[database!!] = "key-${++made}"; json("""{"ok": true, "token": "key-$made", "device": "android"}""") }
                        "DELETE" to "/api/bank-sms/token" -> { keys.remove(database!!); json("""{"ok": true}""") }
                        else -> json("""{"ok": true}""")
                    }
                }
            }
        }
        server.start()
    }

    private fun ingest(token: String, body: JsonObject): MockResponse {
        val database = synchronized(keys) { keys.entries.find { it.value == token }?.key } ?: return json("""{"ok": false, "error": "Unknown token"}""", 401)
        val text = body["text"]?.jsonPrimitive?.content ?: return json("""{"ok": false, "error": "No message text"}""", 400)
        if (slow > 0) Thread.sleep(slow)
        if (line == Line.BUSY) return json("""{"ok": false, "error": "Too many messages at once"}""", 503)
        if (line == Line.REFUSES) return json("""{"ok": false, "error": "That message is too long"}""", 413)
        val at = body["received_at"]!!.jsonPrimitive.content.toLong()
        val twice = synchronized(got) {
            got.any { it.database == database && it.text == text && ("ref " in text || abs(it.at - at) <= SAME) }.also { if (!it) got += Got(text, at, body["alerts"].toString(), database) }
        }
        if (line == Line.CUT_AFTER) return cut(after = true)
        val alerts = if (body["alerts"].toString() == "true") """, "alerts": [{"id": 7, "level": "warning", "title": "Groceries is over its limit", "text": "EGP 40.00 over"}]""" else ""
        return json(if (twice) """{"ok": true, "status": "duplicate", "summary": "Already in WFA"}""" else """{"ok": true, "status": "applied", "summary": "WFA: $text recorded"$alerts}""")
    }

    @After fun stop() { scope.cancel(); server.close() }

    private suspend fun wallet() = Wallet(keep, Client(http), scope, Dispatchers.Default, "Test phone", phone, { told += it }, now = { clock }).also { it.load() }
    private suspend fun signedIn() = wallet().also { it.signIn(address, "nour", "secret-pass"); it.choose(it.session.value!!.databases[0]) }
    private suspend fun linked() = signedIn().also { it.bank.connect(); it.idle() }
    /** What was started and goes on by itself has come to its end, except the tries that are planned for later. */
    private suspend fun Wallet.idle() { bank.send(atOnce = true) }
    private suspend fun Wallet.comes(text: String, sender: String = "SAMPLEBANK", listed: Long = clock) = bank.received(listOf(phone.gets(text, clock, sender, listed)))
    private fun texts() = got.map { it.text }
    private fun said() = told.flatMap { when (it) { is News.Recorded -> listOf(it.sentence); is News.Warning -> it.alerts.map { one -> one.title }; News.Ended -> listOf("ended"); else -> emptyList() } }

    @Test fun `a bank message is recorded and told, everything else stays on the phone`() = runBlocking {
        val w = linked()
        assertEquals(listOf("SAMPLEBANK"), w.bank.link.value!!.senders)
        w.comes("Coffee EGP 85.00")
        w.comes("See you at eight", sender = "+201000000000"); w.comes("Your code", sender = "OTHERBANK"); w.comes("Your OTP is 482913")
        w.comes("Tea EGP 20.00", sender = "SampleBank ")
        assertEquals(listOf("Coffee EGP 85.00", "Tea EGP 20.00"), texts())
        assertEquals(listOf("Coffee EGP 85.00 recorded", "Groceries is over its limit", "Tea EGP 20.00 recorded", "Groceries is over its limit"), said())
        assertEquals("Tea EGP 20.00 recorded", w.bank.link.value!!.last)
        assertTrue("nothing of it is kept", w.bank.texts.value.isEmpty() && keep.waiting().isEmpty() && "482913" !in keep.read("bank messages")!! && "85.00" !in Json.encodeToString(w.bank.link.value!!.marks))
        val sent = asked.last { it.url.encodedPath == "/api/bank-sms/ingest" }
        assertEquals("the key and nothing about the person", listOf("Bearer key-1", null, null), listOf("Authorization", "X-Workspace", "Idempotency-Key").map { sent.headers[it] })
        assertNull("an answer with a key in it isn't kept by the server", asked.single { it.method == "POST" && it.url.encodedPath == "/api/bank-sms/token" }.headers["Idempotency-Key"])
    }

    @Test fun `without a connection it waits, also when the app is killed`() = runBlocking {
        val first = linked()
        line = Line.CUT_BEFORE
        first.comes("One EGP 1.00"); clock += 60_000; first.comes("Two EGP 2.00")
        assertEquals(listOf("One EGP 1.00", "Two EGP 2.00"), first.bank.texts.value.map { it.detail })
        assertTrue("they aren't the person's changes", first.waiting.value.isEmpty())
        val second = wallet()
        assertEquals(2, second.bank.texts.value.size)
        line = Line.GOOD; clock += 3_600_000
        assertTrue(listOf(scope.async { first.bank.send(atOnce = true) }, scope.async { second.bank.send(atOnce = true) }).awaitAll().all { it })
        assertEquals(listOf("One EGP 1.00", "Two EGP 2.00"), texts().sorted())
        assertEquals("the time it came, not the time it was sent", clock - 3_660_000, got.minOf { it.at })
        assertTrue(keep.waiting().isEmpty())
        assertEquals("a second look finds nothing new", 0, second.bank.search())
    }

    @Test fun `a lost answer or a busy server never counts one twice`() = runBlocking {
        val w = linked()
        for (trouble in listOf(Line.CUT_AFTER, Line.BUSY)) {
            line = trouble; w.comes("$trouble EGP 5.00"); assertEquals(1, w.bank.texts.value.size)
            line = Line.GOOD; assertTrue(w.bank.send(atOnce = true))
        }
        assertEquals(listOf("CUT_AFTER EGP 5.00", "BUSY EGP 5.00"), texts())
    }

    @Test fun `what the phone missed is found, once and without a word`() = runBlocking {
        val w = linked()
        w.comes("Came by itself EGP 1.00")
        told.clear()
        phone.gets("Missed EGP 2.00", clock + 1000)
        phone.gets("Missed EGP 2.00", clock + 3_600_000)                        // the same words an hour later are another payment
        phone.gets("From a friend", clock + 1000, sender = "+201000000000")
        clock += 2 * 3_600_000
        w.bank.wake(); w.bank.wake(); w.bank.search(); w.idle()
        assertEquals(listOf("Came by itself EGP 1.00", "Missed EGP 2.00", "Missed EGP 2.00"), texts())
        assertEquals(listOf("true", "false", "false"), got.map { it.alerts })
        assertTrue("nobody is told about old news", told.isEmpty())
        assertEquals("the page says that they come late", 2, w.bank.link.value!!.late)
        w.bank.lateRead()
        assertEquals(0, wallet().bank.link.value!!.late)
    }

    @Test fun `one that is just coming in is left to come by itself`() = runBlocking {
        val w = linked()
        val sms = phone.gets("Coffee EGP 85.00", clock)
        w.bank.wake()
        assertTrue(got.isEmpty())
        w.bank.received(listOf(sms)); w.bank.received(listOf(sms))
        assertEquals("true", got.single().alerts)
        phone.gets("Tea EGP 20.00", clock)
        assertEquals("the person asked, so it is taken now", 1, w.bank.search())
        w.idle()
        w.comes("Tea EGP 20.00")
        assertEquals(2, got.size)
        assertEquals(0, w.bank.link.value!!.late)
    }

    @Test fun `one that the network brings twice is one`() = runBlocking {
        val w = linked()
        w.comes("Coffee EGP 85.00"); clock += 40_000; w.comes("Coffee EGP 85.00")
        clock += 600_000
        w.bank.wake(); w.idle()
        assertEquals("and nothing came late", 1 to 0, got.size to w.bank.link.value!!.late)
        assertEquals(1, asked.count { it.url.encodedPath == "/api/bank-sms/ingest" })
        phone.gets("Tea EGP 20.00", clock); phone.gets("Tea EGP 20.00", clock + 5000); clock += 600_000
        assertEquals("not even when both were missed", 1, w.bank.search())
        w.idle()
        assertEquals(2, got.size)
        phone.gets("Coffee EGP 85.00", clock); clock += 600_000
        assertEquals("much later it is another one", 1, w.bank.search())
    }

    @Test fun `a phone that lists the time a message was sent`() = runBlocking {
        val w = linked()
        clock += 86_400_000
        w.comes("Night EGP 9.00", listed = clock - 8 * 3_600_000)                // the phone was off until now
        w.comes("Day EGP 8.00", listed = clock - 20_000)
        clock += 3_600_000
        assertEquals(0, w.bank.search())
        assertEquals(listOf("Night EGP 9.00", "Day EGP 8.00"), texts())
    }

    @Test fun `it begins after the newest message on the server`() = runBlocking {
        val day = 86_400_000L
        fun text(at: Long) = java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime().toString().replace('T', ' ')
        newest = text(clock - 2 * day).take(16)
        there = """[{"id": 1, "kind": "account_debit", "status": "applied", "raw_text": "Pasted by hand EGP 3.00", "received_at": "${text(clock - day / 2).take(19)}"}]"""
        phone.gets("Old EGP 1.00", clock - 3 * day); phone.gets("The newest one EGP 2.00", clock - 2 * day); phone.gets("Pasted by hand EGP 3.00", clock - day); phone.gets("New EGP 4.00", clock - 1000)
        val w = signedIn()
        assertEquals(1, w.bank.connect())
        w.idle()
        assertEquals(listOf("New EGP 4.00"), texts())
        assertEquals("the first look isn't a sign of trouble", 0, w.bank.link.value!!.late)
        newest = ""; keys.clear(); got.clear()
        w.choose(w.session.value!!.databases[1])
        phone.gets("Very old EGP 5.00", clock - 31 * day)
        assertEquals("an empty database gets the last 30 days", 3, w.bank.connect())
        w.idle()
        assertEquals(listOf("Old EGP 1.00", "The newest one EGP 2.00", "New EGP 4.00"), texts())
    }

    @Test fun `another phone took over`() = runBlocking {
        val w = linked()
        line = Line.CUT_BEFORE; w.comes("Before EGP 1.00"); line = Line.GOOD
        synchronized(keys) { keys[1] = "the other phone's" }
        clock += 60_000
        w.comes("After EGP 2.00")
        assertTrue(w.bank.link.value!!.ended)
        assertEquals("they wait, and the phone stops trying", 2 to true, w.bank.texts.value.size to w.bank.send(atOnce = true))
        w.comes("Later EGP 3.00"); w.bank.wake()
        assertEquals("said once", listOf("ended"), said())
        assertNull("the person's own sign-in is fine", w.gate.value)
        assertTrue(got.isEmpty() && wallet().bank.link.value!!.ended)
        clock += 600_000
        assertEquals("only the one that wasn't written down yet", 1, w.bank.connect())
        w.idle()
        assertEquals(listOf("Before EGP 1.00", "After EGP 2.00", "Later EGP 3.00"), texts())
        assertFalse(w.bank.link.value!!.ended)
    }

    @Test fun `turned off on the web page`() = runBlocking {
        val w = linked()
        synchronized(keys) { keys.clear() }
        w.bank.wake()
        assertEquals(listOf("ended"), said())
        w.bank.wake()
        assertEquals(1, told.size)
    }

    @Test fun `a new bank is read from the next opening on`() = runBlocking {
        val w = linked()
        senders = """["SAMPLEBANK", "NEW BANK"]"""
        w.bank.wake()
        w.comes("Hello EGP 4.00", sender = "New Bank")
        assertEquals(listOf("Hello EGP 4.00"), texts())
    }

    @Test fun `the person's sign-in has ended, the bank's messages still go out`() = runBlocking {
        val w = linked()
        signedOut = true
        runCatching { w.start() }
        assertEquals(Gate.SIGN_IN_AGAIN, w.gate.value)
        w.comes("Coffee EGP 85.00"); w.bank.wake()
        assertEquals(listOf("Coffee EGP 85.00"), texts())
        assertFalse(w.bank.link.value!!.ended)
        signedOut = false
        w.signIn(address, "nour", "secret-pass")
        w.comes("Tea EGP 20.00")
        assertEquals(2, got.size)
    }

    @Test fun `signing out ends it, and so does another person`() = runBlocking {
        val w = linked()
        line = Line.CUT_BEFORE; w.comes("Not sent EGP 1.00"); line = Line.GOOD
        w.signOut(keepWaiting = true)
        assertTrue("the key is gone on both sides", keys.isEmpty() && w.bank.link.value == null && keep.read("bank messages") == null)
        assertTrue("the message stays in the phone's own list only", keep.waiting().isEmpty() && w.bank.texts.value.isEmpty())
        w.comes("Nobody's EGP 2.00")
        w.signIn(address, "nour", "secret-pass"); w.choose(w.session.value!!.databases[0]); w.bank.connect(); w.idle()
        assertEquals(1, keys.size)
        w.signIn(address, "sami-example", "secret-pass")
        assertTrue(keys.isEmpty() && w.bank.link.value == null)
        told.clear(); got.clear()
        w.comes("Not theirs EGP 3.00"); w.bank.wake()
        assertTrue(got.isEmpty() && told.isEmpty())
    }

    @Test fun `a new password chosen on this phone keeps its messages coming`() = runBlocking {
        val w = linked()
        w.changePassword("secret-pass", "another-pass")
        w.idle()
        assertEquals("the server took the old key back", mapOf(1 to "key-2"), keys)
        w.comes("After it EGP 1.00")
        assertTrue(texts() == listOf("After it EGP 1.00") && told.none { it is News.Ended } && !w.bank.link.value!!.ended)
        noKeys = true
        w.changePassword("another-pass", "a-third-pass")
        w.comes("Waits EGP 2.00")
        assertTrue("no new key: the person hears of it, and the message waits", told.any { it is News.Ended } && w.bank.link.value!!.ended && w.bank.texts.value.isEmpty() && "Waits EGP 2.00" !in texts())
        noKeys = false
        w.bank.connect(); w.idle()
        assertEquals(listOf("After it EGP 1.00", "Waits EGP 2.00"), texts())
    }

    @Test fun `turning it off here never ends another phone's`() = runBlocking {
        val w = linked()
        synchronized(keys) { keys[1] = "the other phone's" }
        w.bank.disconnect()
        assertEquals(mapOf(1 to "the other phone's"), keys)
        assertNull(w.bank.link.value)
    }

    @Test fun `turned off while one is on its way`() = runBlocking {
        val w = linked()
        slow = 600
        val coming = scope.async { w.comes("Slow EGP 1.00") }
        withTimeout(3000) { while (w.bank.texts.value.isEmpty()) kotlinx.coroutines.delay(5) }
        line = Line.BUSY
        w.bank.disconnect()
        coming.await()
        assertTrue("it doesn't come back", keep.waiting().isEmpty() && w.bank.texts.value.isEmpty() && told.isEmpty())
    }

    @Test fun `it moves to another database`() = runBlocking {
        val w = linked()
        w.choose(w.session.value!!.databases[1])
        w.comes("Still home EGP 1.00")
        line = Line.CUT_BEFORE; clock += 600_000; w.comes("Waits EGP 2.00"); line = Line.GOOD
        w.bank.connect(); w.idle()
        assertEquals(mapOf(2 to "key-2"), keys)
        assertEquals("the new one is empty, so it gets the last 30 days", listOf(1 to "Still home EGP 1.00", 2 to "Still home EGP 1.00", 2 to "Waits EGP 2.00"), got.map { it.database to it.text })
        assertEquals("Shop", w.bank.link.value!!.name)
    }

    @Test fun `a slow server never holds up what the person does`() = runBlocking {
        val w = linked()
        slow = 1500
        val coming = scope.async { w.comes("Slow EGP 1.00") }
        val began = System.nanoTime()
        assertTrue(w.add(Waiting.SPENDING, "POST", "/api/spending", body("amount" to 5), "Groceries") is Added.Sent)
        assertTrue("it went at once", System.nanoTime() - began < 1_000_000_000)
        coming.await()
        assertEquals(1, got.size)
    }

    @Test fun `a full phone loses nothing`() = runBlocking {
        val w = linked()
        keep.full = true
        w.comes("While full EGP 1.00")
        assertTrue(got.isEmpty())
        keep.full = false; clock += 600_000
        w.bank.wake()
        assertEquals(listOf("While full EGP 1.00"), texts())
        keep.full = true
        synchronized(keys) { keys.clear() }
        w.bank.wake(); w.bank.wake()
        assertEquals("it stops all the same", listOf("ended"), said())
    }

    @Test fun `one the server refuses waits for the person`() = runBlocking {
        val w = linked()
        line = Line.REFUSES; w.comes("Odd EGP 1.00"); line = Line.GOOD
        val odd = w.bank.texts.value.single()
        assertEquals(Waiting.State.NEEDS_YOU to "That message is too long", odd.state to odd.refusal)
        w.comes("Next EGP 2.00")
        w.bank.retry(odd)
        assertEquals(listOf("Next EGP 2.00", "Odd EGP 1.00"), texts())
        line = Line.CUT_BEFORE; w.comes("Old EGP 3.00"); line = Line.GOOD
        clock += 51 * 86_400_000L
        w.bank.send(atOnce = true)
        val old = w.bank.texts.value.single()
        assertEquals("the server wouldn't believe its time any more", Waiting.State.TOO_OLD, old.state)
        w.bank.remove(old)
        assertTrue(keep.waiting().isEmpty())
    }

    @Test fun `no permission, no look`() = runBlocking {
        val w = linked()
        phone.gets("Unseen EGP 1.00", clock); clock += 600_000
        phone.open = false
        w.bank.wake()
        assertTrue(got.isEmpty())
        phone.open = true
        w.bank.wake()
        assertEquals(1, got.size)
        assertEquals("that wasn't the phone's doing", 0, w.bank.link.value!!.late)
        phone.gets("Late EGP 2.00", clock); clock += 600_000
        w.bank.wake()
        assertEquals(1, w.bank.link.value!!.late)
    }

    @Test fun `a phone that the bank doesn't text is noticed before it takes over`() = runBlocking {
        val w = signedIn()
        val banks = listOf("SampleBank", "+201000000000")
        assertEquals(false, w.bank.texted(banks))
        phone.gets("Old EGP 1.00", clock - 31 * 86_400_000L)
        phone.gets("A friend's EGP 2.00", clock, sender = "+201000000000")
        assertEquals("what is older than a month says nothing about today, and a friend is no bank", false, w.bank.texted(banks))
        phone.gets("New EGP 3.00", clock - 86_400_000L)
        assertEquals(true, w.bank.texted(banks))
        assertNull("no bank is known yet", w.bank.texted(emptyList()))
        phone.open = false
        assertNull("the list can't be read", w.bank.texted(banks))
        assertTrue("looking changes nothing", got.isEmpty() && keys.isEmpty())
    }

    @Test fun `signed out while the first messages are fetched`() = runBlocking {
        val w = signedIn()
        signedOut = true
        assertTrue(runCatching { w.bank.connect() }.exceptionOrNull() is Failure.SignedOut)
        assertEquals(Gate.SIGN_IN_AGAIN, w.gate.value)
        assertNull(w.bank.link.value)
        scope.coroutineContext.job.children.forEach { it.join() }
    }

    @Test fun `one-time codes, by the server's own verdicts`() {
        val samples = Json.parseToJsonElement(checkNotNull(javaClass.getResource("/samples/codes.json")).readText()) as JsonArray
        assertTrue(samples.size > 15)
        for (sample in samples.map { it as JsonObject }) {
            val text = sample["text"]!!.jsonPrimitive.content
            assertEquals(text, sample["clear"].toString(), showsCode(text).toString())
            assertTrue("$text: the app is never stricter than the server", !showsCode(text) || sample["code"].toString() == "true")
        }
    }

    @Test fun `a fingerprint knows a text again and nothing else`() {
        assertEquals(Mark.print("EGP 1.50 at\nA SHOP"), Mark.print("\u200fEGP 1.50 at A  SHOP"))
        assertNotEquals(Mark.print("EGP 1.50 at A SHOP"), Mark.print("EGP 150 at A SHOP"))
        assertEquals(16, Mark.print("x").length)
    }

    @Test fun `the closest mark is taken`() {
        val hour = 3_600_000L
        val rows = listOf(Sms("B", "Fee EGP 5.00", 10 * hour, 1), Sms("B", "Fee EGP 5.00", 34 * hour, 2))
        val (missed, marks) = compare(rows, listOf(Mark(Mark.print("Fee EGP 5.00"), 34 * hour + 2000)))
        assertEquals("yesterday's was missed, not today's", listOf(1L), missed.map { it.id })
        assertEquals(listOf(Mark(Mark.print("Fee EGP 5.00"), 34 * hour, 2)), marks)
        val (none, same) = compare(rows, marks + Mark(Mark.print("Fee EGP 5.00"), 10 * hour, 1))
        assertTrue(none.isEmpty() && same.size == 2)
        assertEquals("a number that is used again is another message", 1, compare(listOf(Sms("B", "New EGP 7.00", 50 * hour, 2)), marks).first.size)
    }

    @Test fun `the server's clock`() {
        assertEquals(moment("2026-12-24 10:42"), moment("2026-12-24 10:42:31"))
        assertEquals(10 * 3_600_000L + 42 * 60_000L, moment("2026-12-24 10:42")!! - moment("2026-12-24")!!)
        assertNull(moment("")); assertNull(moment("soon"))
    }
}
