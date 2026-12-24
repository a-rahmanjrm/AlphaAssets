package com.alphaassets.core

import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class ClientTest {
    private val server = MockWebServer()
    private val client = Client(OkHttpClient.Builder().callTimeout(2, TimeUnit.SECONDS).build())
    private val caller get() = Caller(server.url("").toString().trimEnd('/'), "tok-1", 7)

    @Before fun start() = server.start()
    @After fun stop() = server.close()

    private fun answer(code: Int, body: String, type: String = "application/json", vararg headers: Pair<String, String>) {
        server.enqueue(MockResponse.Builder().code(code).body(body).setHeader("Content-Type", type).apply { headers.forEach { (n, v) -> setHeader(n, v) } }.build())
    }

    private inline fun <reified T : Failure> failure(crossinline call: suspend () -> Unit): T = runBlocking {
        try { call(); fail("no failure"); error("") } catch (e: Failure) { if (e is T) e else throw AssertionError("was $e") }
    }

    @Test fun `a read names the sign-in and the database, and nothing a browser would send`() = runBlocking {
        answer(200, """{"ok": true}""", headers = arrayOf("ETag" to "\"a1\"", "X-Alerts-Unread" to "4"))
        val reply = client.get(caller, "/api/dashboard", etag = "\"a0\"")
        assertEquals("\"a1\"" to 4, reply.etag to reply.unread)
        val sent = server.takeRequest().headers
        assertEquals("Bearer tok-1", sent["Authorization"]); assertEquals("7", sent["X-Workspace"]); assertEquals("\"a0\"", sent["If-None-Match"])
        for (name in listOf("Origin", "Referer", "Sec-Fetch-Site", "Cookie", "Idempotency-Key")) assertNull(name, sent[name])
    }

    @Test fun `an answer that trickles in never holds up the thread that asked`() = runBlocking {
        val screen = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        for (file in listOf(false, true)) {
            server.enqueue(MockResponse.Builder().code(200).setHeader("Content-Type", if (file) "application/zip" else "application/json").body("""{"text": "${"x".repeat(900)}"}""").throttleBody(100, 60, TimeUnit.MILLISECONDS).build())
            withContext(screen) {
                var drawn = 0
                val drawing = launch { while (true) { delay(5); drawn++ } }
                if (file) client.download(caller, "/api/account/export") else client.get(caller, "/api/dashboard")
                drawing.cancel()
                assertTrue("the screen stood still, $drawn", drawn > 20)
            }
        }
        screen.close()
    }

    @Test fun `nothing changed`() = runBlocking {
        server.enqueue(MockResponse.Builder().code(304).setHeader("ETag", "\"a1\"").build())
        assertTrue(client.get(caller, "/api/dashboard", "\"a1\"").same)
    }

    @Test fun `a change carries its key and its body`() = runBlocking {
        answer(200, """{"ok": true}""")
        client.send(caller, "POST", "/api/spending", body("amount" to 5), "key-1234567890abcdef")
        val sent = server.takeRequest()
        assertEquals("key-1234567890abcdef", sent.headers["Idempotency-Key"])
        assertEquals("""{"amount":5}""", sent.body?.utf8())
        assertTrue(sent.headers["Content-Type"]!!.startsWith("application/json"))
        answer(200, """{"ok": true}""")
        client.send(caller, "DELETE", "/api/cc/transaction/4", null, "key-1234567890abcdeg")
        assertEquals("DELETE", server.takeRequest().method)
    }

    @Test fun `every refusal keeps the server's own sentence`() {
        for ((status, code) in listOf(400 to "", 403 to "suspended", 404 to "", 409 to Failure.TERMS, 409 to Failure.TWO_STEP_SETUP, 409 to Failure.NO_WORKSPACE, 413 to "", 422 to Failure.OUTCOME_UNKNOWN)) {
            answer(status, """{"ok": false, "error": "That day hasn't come yet", "code": "$code"}""")
            val e = failure<Failure.Refused> { client.get(caller, "/api/x") }
            assertEquals(status to code, e.status to e.code); assertEquals("That day hasn't come yet", e.message); assertFalse(e.later)
        }
        for ((status, code) in listOf(500 to "", 503 to "", 503 to Failure.STILL_SAVING, 429 to "")) {
            answer(status, """{"error": "Busy", "code": "$code"}""")
            assertTrue(failure<Failure.Refused> { client.get(caller, "/api/x") }.later)
        }
        answer(422, """{"error": "Rows are still open", "blockers": ["Cash"]}""")
        assertTrue("blockers" in failure<Failure.Refused> { client.get(caller, "/api/x") }.answer)
    }

    @Test fun `a sign-in that ended is not a wrong password`() {
        answer(401, """{"error": "login_required"}""")
        failure<Failure.SignedOut> { client.get(caller, "/api/x") }
        answer(401, """{"error": "Wrong username or password", "code": ""}""")
        assertEquals("Wrong username or password", failure<Failure.Refused> { client.send(caller.copy(token = null), "POST", "/api/mobile/login", body(), null) }.message)
        answer(401, """{"error": "Enter your code", "code": "two_step"}""")
        assertEquals(Failure.TWO_STEP, failure<Failure.Refused> { client.send(caller.copy(token = null), "POST", "/api/mobile/login", body(), null) }.code)
    }

    @Test fun `what isn't from the server counts as no answer`() {
        for (status in listOf(200, 401, 403, 404, 500, 503)) { answer(status, "<html>Sign in to the hotel</html>", "text/html"); failure<Failure.Unreachable> { client.get(caller, "/api/x") } }
        answer(200, "<html>", "application/json"); failure<Failure.Unreachable> { client.get(caller, "/api/x") }
        answer(302, "", "text/html", "Location" to "https://elsewhere.example/"); failure<Failure.Unreachable> { client.get(caller, "/api/x") }
        assertEquals("a redirect is never followed", 8, server.requestCount)
        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.ShutdownConnection).build())
        failure<Failure.Unreachable> { client.get(caller, "/api/x") }
    }

    @Test fun `no token goes over plain http to a public address`() {
        for (address in listOf("http://money.example.com", "http://8.8.8.8", "not an address")) failure<Failure.Unreachable> { client.get(Caller(address, "tok-1"), "/api/x") }
    }

    @Test fun `a file comes as bytes, a refusal as a sentence`() = runBlocking {
        answer(200, "PK-zip", "application/zip")
        assertEquals("PK-zip", client.download(caller, "/api/account/export").decodeToString())
        answer(429, """{"error": "Try again in an hour"}""")
        assertEquals("Try again in an hour", failure<Failure.Refused> { client.download(caller, "/api/account/export") }.message)
    }

    // ── changes that wait ──

    private fun change(key: String, made: Long, database: Int = 1, tries: Int = 0, next: Long = 0, state: Waiting.State = Waiting.State.WAITING, method: String = "POST") =
        Waiting(key, "me", database, method, "/api/spending", "{}", key, made = made, tries = tries, next = next, state = state)
    private fun refused(status: Int, code: String = "") = Failure.Refused(status, code, "No", body())

    @Test fun `changes go out in the order they were made, one database never holds up another`() {
        val a = change("a", 10, next = 500); val b = change("b", 20); val c = change("c", 30, database = 2)
        assertEquals("c", Waiting.next(listOf(c, b, a), 100, atOnce = false)!!.key)
        assertEquals("a", Waiting.next(listOf(c, b, a), 100, atOnce = true)!!.key)
        assertEquals("a", Waiting.next(listOf(c, b, a), 500, atOnce = false)!!.key)
        val stuck = a.copy(state = Waiting.State.NEEDS_YOU)
        assertEquals("one that needs the person doesn't hold up the next", "b", Waiting.next(listOf(stuck, b), 100, atOnce = false)!!.key)
        assertNull(Waiting.next(listOf(stuck), 100, atOnce = true))
    }

    @Test fun `a change waits longer after each try and is never dropped`() {
        var change: Waiting = change("a", 0)
        val pauses = (1..7).map { change = Waiting.after(change, if (it % 2 == 0) refused(503) else Failure.Unreachable(IOException("x")), 1000)!!; change.next - 1000 }
        assertEquals(listOf(5_000L, 30_000, 120_000, 600_000, 3_600_000, 3_600_000, 3_600_000), pauses)
        assertEquals(Waiting.State.WAITING, change.state)
        assertNull("the server has it", Waiting.after(change, null, 0))
        assertSame("signing in again sends it", change, Waiting.after(change, Failure.SignedOut(""), 0))
        assertEquals(Waiting.State.WAITING, Waiting.after(change, Failure.Unreadable(IOException()), 0)!!.state)
    }

    @Test fun `a refusal needs the person, a delete that is gone already doesn't`() {
        val no = Waiting.after(change("a", 0), refused(400), 0)!!
        assertEquals(Waiting.State.NEEDS_YOU to "No", no.state to no.refusal)
        assertTrue(Waiting.after(change("a", 0), refused(422, Failure.OUTCOME_UNKNOWN), 0)!!.unsure)
        assertNull(Waiting.after(change("a", 0, tries = 1, method = "DELETE"), refused(404), 0))
        assertEquals(Waiting.State.NEEDS_YOU, Waiting.after(change("a", 0, method = "DELETE"), refused(404), 0)!!.state)
    }
}
