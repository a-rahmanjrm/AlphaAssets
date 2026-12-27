package com.alphaassets.core

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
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

/** What the phone keeps, in memory. The same one given to a second wallet is "the app was killed and opened again". */
class MemoryKeep : Keep {
    private val answers = ConcurrentHashMap<String, Kept>()
    private val changes = ConcurrentHashMap<String, Waiting>()
    private val names = ConcurrentHashMap<String, String>()
    private var file: ByteArray? = null
    /** The phone's storage is full. */
    @Volatile var full = false
    /** So full that nothing can even be read. */
    @Volatile var shut = false
    private fun room() { if (full || shut) throw Failure.NoRoom() }
    override var emptied = false
    override fun answer(who: String, database: Int, path: String) = answers["$who $database $path"]
    override fun save(who: String, database: Int, path: String, answer: Kept) { if (!full) answers["$who $database $path"] = answer }
    override fun forgetAnswers() { room(); answers.clear() }
    override fun waiting(): List<Waiting> { if (shut) room(); return changes.values.toList() }
    override fun save(change: Waiting, instead: String) { room(); changes.remove(instead); changes[change.key] = change }
    override fun remove(key: String) { room(); changes.remove(key) }
    override fun read(name: String): String? { if (shut) room(); return names[name] }
    override fun write(name: String, value: String?) { room(); if (value == null) names.remove(name) else names[name] = value }
    /** Everything that is written down here. */
    val written get() = names.values + answers.values.map { it.toString() } + changes.values.map { it.toString() }
    override fun copy() = file
    override fun saveCopy(file: ByteArray?) { room(); this.file = file }
}

/** A connection that breaks in every way a phone's can, in front of a server that counts a repeated key once. */
class WalletTest {
    private enum class Line { GOOD, CUT_BEFORE, CUT_AFTER, HOTEL, BUSY, SIGNED_OUT, REFUSES, SAME_THERE, FILLS_UP }
    private class Sent(val method: String, val path: String, val database: String?, val key: String?, val body: String, val token: String?)

    private val server = MockWebServer()
    private val sent = CopyOnWriteArrayList<Sent>()          // everything that reached the server's code
    private val recorded = CopyOnWriteArrayList<Sent>()      // what it wrote down
    private val answered = ConcurrentHashMap<String, String>()
    @Volatile private var line = Line.GOOD
    @Volatile private var clock = 1_798_100_000_000L
    /** While it is there, the answer to "who am I" is held back until it opens. */
    @Volatile private var held: CountDownLatch? = null
    private val holding = Semaphore(0)
    private var logins = 0
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val keep = MemoryKeep()
    private val http = OkHttpClient.Builder().retryOnConnectionFailure(false).callTimeout(3, TimeUnit.SECONDS).build()
    private val address get() = server.url("").toString().trimEnd('/')

    private fun json(body: String, code: Int = 200, etag: String? = null) =
        MockResponse.Builder().code(code).body(body).setHeader("Content-Type", "application/json").apply { etag?.let { setHeader("ETag", it) } }.build()

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.url.encodedPath + (request.url.encodedQuery?.let { "?$it" } ?: "")
                val change = Sent(request.method, path, request.headers["X-Workspace"], request.headers["Idempotency-Key"], request.body?.utf8().orEmpty(), request.headers["Authorization"])
                if (path == "/api/mobile/login" && "waits" in change.body) return json("""{"ok": false, "error": "This account isn't active yet", "code": "pending", "whatsapp": "https://wa.me/20?text=2"}""", 403)
                if (path == "/api/mobile/login") return json("""{"ok": true, "token": "tok-${Json.parseToJsonElement(change.body).let { (it as JsonObject)["username"]!!.jsonPrimitive.content }}~${++logins}", "known": "mark"}""")
                val now = line
                if (path == "/api/mobile/start") held?.let { holding.release(); it.await(3, TimeUnit.SECONDS) }
                when (now) {
                    Line.CUT_BEFORE -> return MockResponse.Builder().onRequestStart(SocketEffect.CloseSocket()).onResponseStart(SocketEffect.CloseSocket()).build()
                    Line.HOTEL -> return MockResponse.Builder().code(200).setHeader("Content-Type", "text/html").body("<html>").build()
                    Line.BUSY -> return json("""{"ok": false, "error": "Busy", "code": "still_saving"}""", 503)
                    Line.SIGNED_OUT -> return json("""{"error": "login_required"}""", 401)
                    else -> {}
                }
                if (path == "/api/mobile/start" && first.isNotEmpty()) return json("""{"ok": false, "code": "$first", "error": "Please open the app again"}""", 409)
                if (path == "/api/mobile/start") {
                    val name = change.token!!.removePrefix("Bearer tok-").substringBefore("~")
                    return json("""{"today": "2026-12-24", "user": {"id": ${name.length}, "username": "$name", "role": "user"}, "workspaces": [{"id": 1, "name": "Home"}, {"id": 2, "name": "Shop"}], "look": null}""")
                }
                if (path == "/api/account/two-step/start") return json("""{"ok": true, "secret": "ABCD EFGH", "link": "otpauth://totp/x"}""")
                if (path == "/api/account/two-step/confirm") first = ""
                if (path == "/api/mobile/signup") return json("""{"ok": true, "codes": ["aaaa-1111", "bbbb-2222"], "whatsapp": "https://wa.me/20?text=${"010 0000 0001\"" in change.body}"}""")
                if (path == "/api/account/phone") return json("""{"ok": true, "phone": "+20 10 0000 0001", "confirmed": false, "findable": true, "whatsapp": "https://wa.me/20?text=1", "shown": null}""")
                if (path == "/api/account/findable") return json("""{"ok": true}""")
                if (path in listOf("/api/account/two-step/confirm", "/api/account/recovery-codes")) return json("""{"ok": true, "codes": ["aaaa-1111", "bbbb-2222"]}""")
                if (path.endsWith("/reset-link")) return json("""{"ok": true, "url": "https://money.example.com/reset/abc"}""")
                if (path == "/api/account/export") return MockResponse.Builder().body("PK-everything").setHeader("Content-Type", "application/zip").build()
                sent += change
                if (request.method == "GET") when (path) {
                    Paths.DEVICES -> return json("""[{"id": 3, "device": "This phone", "current": true, "last_seen": 9}, {"id": 4, "device": "Tablet", "current": false, "last_seen": 8}, {"id": 5, "device": "Chrome", "current": false, "last_seen": 7}]""")
                    Paths.INVITES -> return json(if (recorded.any { it.path.startsWith("${Paths.INVITES}/1/") }) "[]" else """[{"id": 1, "from_name": "mona", "workspace_name": "Trip"}]""")
                    Paths.SETUP -> return json(steps)
                    Paths.DATABASES -> return json("""[{"id": 1, "name": "Home", "is_owner": true, "members": [{"id": 4, "username": "nour", "role": "owner"}]}]""")
                }
                if (path == "/api/persons/OLD/transactions") return json("""{"ok": false, "error": "not found"}""", 404)
                if (path == Paths.PEOPLE) return json("""[{"uid": "MON", "full_name": "Mona Example", "balance": 650}, {"uid": "OLD", "full_name": "Old Example", "balance": 0}]""")
                if (request.method == "GET") return if (request.headers["If-None-Match"] == "\"v1\"") MockResponse.Builder().code(304).setHeader("ETag", "\"v1\"").build()
                    else if (path.startsWith("/api/spending")) json(spending, etag = null) else json("""{"alerts": [], "unread": 2}""", etag = "\"v1\"")
                if (line == Line.REFUSES) return json("""{"ok": false, "error": "That day hasn't come yet"}""", 400)
                if (line == Line.SAME_THERE && "\"anyway\":true" !in change.body) return json("""{"ok": true, "recorded": false, "same": {"id": 5, "label": "SAMPLE CAFE", "amount": 120.0, "day": "2026-12-23"}}""")
                val answer = answered.getOrPut(change.key ?: Wallet.newKey()) { recorded += change; """{"ok": true, "recorded": true}""" }
                if (line == Line.FILLS_UP) keep.full = true
                if (path == "/api/budget/check-auto-reset") return json("""{"reset_performed": $begins}""")
                return if (line == Line.CUT_AFTER) MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build() else json(answer)
            }
        }
        server.start()
    }

    private var spending = """{"month": "2026-12", "total": 0, "items": []}"""
    /** What the server wants settled before it answers anything else. */
    @Volatile private var first = ""
    /** Every budget item is unpaid again today. */
    @Volatile private var begins = false
    @Volatile private var steps = ""

    @After fun stop() { scope.cancel(); server.close() }

    private suspend fun wallet(keep: Keep = this.keep) = Wallet(keep, Client(http), scope, Dispatchers.Default, "Test phone", now = { clock }).also { it.load() }
    private suspend fun signedIn() = wallet().also { it.signIn(address, "nour", "secret-pass"); it.choose(it.session.value!!.databases[0]) }
    private suspend fun Wallet.spend(amount: Int) = add(Waiting.SPENDING, "POST", "/api/spending", body("source" to "cash", "amount" to amount), "Groceries, EGP $amount.00", "Cash")
    private fun amounts() = recorded.map { (Json.parseToJsonElement(it.body) as JsonObject)["amount"]!!.jsonPrimitive.content }

    @Test fun `without a connection it waits, with one it is sent once and in order`() = runBlocking {
        val w = signedIn()
        line = Line.CUT_BEFORE
        assertEquals(Added.Waits, w.spend(1)); assertEquals(Added.Waits, w.spend(2)); assertEquals(Added.Waits, w.spend(3))
        assertEquals(listOf("Groceries, EGP 1.00", "Groceries, EGP 2.00", "Groceries, EGP 3.00"), w.waiting.value.map { it.title })
        line = Line.GOOD
        assertTrue(w.send(atOnce = true))
        assertEquals(listOf("1", "2", "3"), amounts())
        assertTrue(w.waiting.value.isEmpty() && keep.waiting().isEmpty())
    }

    @Test fun `an answer lost on the way back doesn't count twice`() = runBlocking {
        val w = signedIn()
        line = Line.CUT_AFTER
        assertEquals(Added.Waits, w.spend(7))
        assertEquals("the server has it, the phone can't know", 1, recorded.size)
        line = Line.GOOD
        w.send(atOnce = true)
        assertEquals(listOf("7"), amounts())
        assertTrue(w.waiting.value.isEmpty())
    }

    @Test fun `the app is killed in between`() = runBlocking {
        val first = signedIn()
        line = Line.CUT_AFTER
        first.spend(9)
        line = Line.GOOD
        val second = wallet()
        assertEquals("nour", second.session.value!!.user!!.username)
        assertEquals(1, second.waiting.value.size)
        listOf(scope.async { second.send(atOnce = true) }, scope.async { first.send(atOnce = true) }, scope.async { second.send(atOnce = true) }).awaitAll()
        assertEquals(listOf("9"), amounts())
        assertTrue(keep.waiting().isEmpty())
    }

    @Test fun `a hotel's sign-in page and a busy server keep it waiting`() = runBlocking {
        val w = signedIn()
        for (trouble in listOf(Line.HOTEL, Line.BUSY)) { line = trouble; assertEquals(Added.Waits, w.spend(1)); assertNull(w.gate.value) }
        assertEquals(2, w.waiting.value.size)
        line = Line.GOOD; clock += 1
        w.send(atOnce = true)
        assertEquals(2, recorded.size)
    }

    @Test fun `a refusal needs the person and doesn't stop the next one`() = runBlocking {
        val w = signedIn()
        line = Line.REFUSES
        val no = (w.spend(5) as Added.NeedsYou).change
        assertEquals("That day hasn't come yet", no.refusal)
        line = Line.GOOD
        assertEquals("the screen gets the server's answer", "true", (w.spend(6) as Added.Sent).reply.json["recorded"].toString())
        assertEquals(listOf("6"), amounts())
        w.retry(w.waiting.value.single())
        assertEquals(listOf("6", "5"), amounts())
        assertNotEquals("a new try has a new key", no.key, recorded.last().key)
        assertTrue(w.waiting.value.isEmpty())
    }

    @Test fun `it may already be there`() = runBlocking {
        val w = signedIn()
        line = Line.SAME_THERE
        val change = (w.spend(120) as Added.NeedsYou).change
        assertEquals("SAMPLE CAFE", change.same!!.label)
        assertTrue(recorded.isEmpty())
        w.retry(change, anyway = true)
        assertEquals(1, recorded.size)
        assertTrue("\"anyway\":true" in recorded[0].body && recorded[0].key != change.key)
        w.remove(change)
        assertTrue(w.waiting.value.isEmpty())
    }

    @Test fun `each change goes to the database it was made in`() = runBlocking {
        val w = signedIn()
        line = Line.CUT_BEFORE
        w.spend(1)
        w.choose(w.session.value!!.databases[1])
        w.spend(2)
        line = Line.GOOD
        w.send(atOnce = true)
        assertEquals(listOf("1" to "1", "2" to "2"), amounts().zip(recorded.map { it.database!! }))
    }

    @Test fun `a sign-in that ended waits for the same person, never for another one`() = runBlocking {
        val w = signedIn()
        line = Line.SIGNED_OUT
        assertEquals(Added.Waits, w.spend(4))
        assertEquals(Gate.SIGN_IN_AGAIN, w.gate.value)
        line = Line.GOOD
        w.signIn(address, "Nour ", "secret-pass")
        w.send(atOnce = true)
        assertNull(w.gate.value)
        assertEquals("the database stays the same", 1, w.session.value!!.database!!.id)
        assertEquals(listOf("4"), amounts())

        scope.coroutineContext.job.children.forEach { it.join() }          // the sign-in started a sending of its own
        line = Line.CUT_BEFORE; w.spend(8); line = Line.GOOD
        w.signIn(address, "sami-example", "secret-pass")
        w.choose(w.session.value!!.databases[0])
        w.send(atOnce = true)
        assertEquals("someone else's change isn't shown", emptyList<Waiting>(), w.waiting.value)
        assertEquals("or sent", listOf("4"), amounts())
        w.signIn(address, "nour", "secret-pass")
        w.choose(w.session.value!!.databases[0])
        w.send(atOnce = true)
        assertEquals("it was kept for its own person", listOf("4", "8"), amounts())
        assertEquals("and goes out with that person's sign-in only", setOf("Bearer tok-Nour", "Bearer tok-nour"), recorded.map { it.token!!.substringBefore("~") }.toSet())
    }

    @Test fun `a late answer undoes nothing that the person did meanwhile`() = runBlocking {
        val w = signedIn()
        /** Asks who this is, and lets the person do [what] before the answer comes. */
        suspend fun during(answer: Line = Line.GOOD, what: suspend () -> Unit) {
            val door = CountDownLatch(1)
            held = door; line = answer
            val late = scope.async { runCatching { w.start() } }
            assertTrue(holding.tryAcquire(3, TimeUnit.SECONDS))
            held = null; line = Line.GOOD
            what()
            door.countDown()
            late.await()
        }
        during { w.choose(w.session.value!!.databases[1]) }
        assertEquals("Shop", w.session.value!!.database!!.name)
        during(Line.SIGNED_OUT) { w.signIn(address, "nour", "secret-pass") }
        assertNull("that was about the old sign-in", w.gate.value)
        during { w.signOut(keepWaiting = false) }
        assertNull("nobody is signed in again", w.session.value)
        assertNull(keep.read("session"))
    }

    @Test fun `signing out clears the phone, changes stay only when asked`() = runBlocking {
        val w = signedIn()
        val page = w.page<Unread>("/api/alerts/unread")
        assertTrue(page.refresh())
        line = Line.CUT_BEFORE; w.spend(1)
        w.signOut(keepWaiting = true)
        assertNull(w.session.value)
        assertNull(keep.answer("$address#4", 1, "/api/alerts/unread"))
        assertEquals(1, keep.waiting().size)
        assertEquals("nour", w.settings.value.username)          // whose changes these are
        line = Line.GOOD
        w.signIn(address, "nour", "secret-pass"); w.choose(w.session.value!!.databases[0])
        line = Line.CUT_BEFORE; w.spend(2)
        w.signOut(keepWaiting = false)
        assertEquals("", w.settings.value.username)
        assertTrue(keep.waiting().size <= 1)          // the first one may have gone out at sign-in
    }

    @Test fun `signing out everywhere ends the other devices first`() = runBlocking {
        val w = signedIn()
        line = Line.CUT_BEFORE
        w.spend(1)
        assertTrue(runCatching { w.signOutEverywhere(keepWaiting = false) }.exceptionOrNull() is Failure.Unreachable)
        assertEquals("still signed in, and nothing is lost", 1, w.waiting.value.size)
        assertEquals("nour", w.session.value!!.user!!.username)
        line = Line.GOOD
        w.signOutEverywhere(keepWaiting = true)
        assertNull(w.session.value)
        assertEquals(listOf("/api/account/sessions/4", "/api/account/sessions/5", "/api/mobile/logout"), recorded.map { it.path }.filter { "sessions" in it || "logout" in it })
    }

    @Test fun `an account that is deleted leaves nothing on the phone`() = runBlocking {
        val w = signedIn()
        w.page<Unread>(Paths.UNREAD).refresh()
        line = Line.CUT_BEFORE; w.spend(1)
        line = Line.REFUSES
        assertTrue(runCatching { w.deleteAccount("wrong") }.exceptionOrNull() is Failure.Refused)
        assertTrue("a wrong password changes nothing", w.session.value != null && keep.answer("$address#4", 1, Paths.UNREAD) != null && keep.waiting().size == 1)
        line = Line.GOOD
        w.deleteAccount("secret-pass")
        assertTrue(w.session.value == null && keep.answer("$address#4", 1, Paths.UNREAD) == null && keep.waiting().isEmpty())
        assertEquals("" to null, w.settings.value.username to w.settings.value.look)
    }

    @Test fun `what is about people and devices is shown and never kept`() = runBlocking {
        val w = signedIn()
        assertTrue(w.page<List<SharedDatabase>>(Paths.DATABASES).refresh() && w.page<List<Device>>(Paths.DEVICES).refresh())
        assertEquals("nour", w.page<List<SharedDatabase>>(Paths.DATABASES).shown.value.value!!.single().members.single().username)
        for (path in listOf(Paths.DATABASES, Paths.DEVICES, Paths.INVITES)) assertNull(path, keep.answer("$address#4", 1, path))
        w.lookForVisitors()
        assertEquals(listOf("mona" to "Trip"), w.visitors.value.invites.map { it.fromName to it.workspaceName })
        w.signOut(keepWaiting = false)
        assertEquals(Visitors(), w.visitors.value)
    }

    @Test fun `what is shown once stays until the person is done with it, and is never written down`() = runBlocking {
        val w = wallet()
        w.signUp(address, "nour", "secret-pass", "1", " 010 0000 0001 ")
        assertEquals(listOf("aaaa-1111", "bbbb-2222"), w.once.value.codes)
        w.codesSaved(); assertEquals("the number is still to be confirmed", Once(confirm = "https://wa.me/20?text=true"), w.once.value)
        assertTrue(runCatching { w.signIn(address, "waits", "secret-pass") }.exceptionOrNull() is Failure.Refused)
        assertEquals("also whenever they look whether they were approved", Once(confirm = "https://wa.me/20?text=2"), w.once.value)

        first = Failure.TWO_STEP_SETUP
        assertTrue(runCatching { w.signIn(address, "nour", "secret-pass") }.exceptionOrNull() is Failure.Refused)
        assertEquals("before the server says who this is", null to Gate.TWO_STEP_SETUP, w.session.value!!.user to w.gate.value)
        w.twoStepStart("secret-pass")
        assertEquals("ABCD EFGH" to "otpauth://totp/x", w.once.value.key to w.once.value.link)
        w.shownOnce(); assertEquals("whoever leaves in the middle starts again", Once(), w.once.value)
        w.twoStepStart("secret-pass"); w.twoStepConfirm("123456")
        assertEquals(2, w.once.value.codes.size); assertNull(w.gate.value)
        w.shownOnce(); assertEquals("the codes stay", 2, w.once.value.codes.size)
        w.codesSaved()
        assertEquals("nour", w.session.value!!.user!!.username)

        w.newCodes("secret-pass")
        assertEquals(2, w.session.value!!.codesLeft)
        w.codesSaved()
        w.resetLink(ServerUser(7, "omar"), "secret-pass")
        assertEquals("omar" to "https://money.example.com/reset/abc", w.once.value.whose to w.once.value.reset)
        assertTrue(keep.written.none { "aaaa-1111" in it || "ABCD" in it || "/reset/" in it })
        w.signOut(keepWaiting = false); assertEquals(Once(), w.once.value)
    }

    @Test fun `the person's number is saved with the sign-in`() = runBlocking {
        val w = signedIn()
        assertNull("this server is older than numbers", w.session.value!!.phone)
        w.savePhone(" 010 0000 0001 ")
        assertEquals("+20 10 0000 0001" to true, w.session.value!!.phone!!.let { it.phone to it.findable })
        w.findable(false)
        assertEquals("+20 10 0000 0001" to false, w.session.value!!.phone!!.let { it.phone to it.findable })
    }

    @Test fun `an invitation that was answered is gone at once`() = runBlocking {
        val w = signedIn()
        w.lookForVisitors()
        w.answer(w.visitors.value.invites.single(), yes = true)
        assertEquals("/api/invites/1/accept", recorded.last().path)
        assertEquals(emptyList<Invite>(), w.visitors.value.invites)
    }

    @Test fun `the first steps are asked for until they are over, and never again`() = runBlocking {
        val w = signedIn()
        val page = w.page<FirstSteps>(Paths.SETUP)
        steps = """{"show": true, "finished": false, "steps": [{"key": "cash", "title": "Count your cash", "done": false}]}"""
        assertTrue(page.refresh() && page.shown.value.value!!.show)
        steps = """{"show": false, "finished": true, "steps": [{"key": "cash", "title": "Count your cash", "done": true}]}"""
        assertTrue(page.refresh() && page.shown.value.value!!.finished)
        steps = """{"show": false, "steps": []}"""
        repeat(3) { assertTrue(page.refresh()) }
        assertTrue(page.shown.value.value!!.over && !page.shown.value.loading)
        val again = wallet().page<FirstSteps>(Paths.SETUP)
        assertTrue("the next start knows it too", again.refresh() && again.shown.value.value!!.over)
        assertEquals(3, sent.count { it.path == Paths.SETUP })
    }

    @Test fun `after an update the person is still signed in, whatever the older version wrote down`() = runBlocking<Unit> {
        signedIn()
        for (name in listOf("session", "settings")) keep.write(name, "{\"gone\": {\"a\": 1}, " + keep.read(name)!!.drop(1))
        val again = wallet()
        assertEquals("nour" to "Home", again.session.value!!.user!!.username to again.session.value!!.database!!.name)
        assertEquals(address, again.settings.value.server)
    }

    @Test fun `a database that is left closes when another one can be open`() = runBlocking {
        val w = signedIn()
        w.changeDatabases("DELETE", "/api/workspaces/2/members/4")
        assertEquals("Home", w.session.value!!.database!!.name)
        assertTrue("no database in the call: it may be the one that goes", sent.last { "/api/workspaces/2" in it.path }.database == null)
    }

    @Test fun `a screen shows what the phone has, then what the server says`() = runBlocking {
        val w = signedIn()
        w.page<Unread>("/api/alerts/unread").refresh()
        val at = clock
        clock += 600_000
        val again = wallet()
        line = Line.CUT_BEFORE
        val page = again.page<Unread>("/api/alerts/unread")
        assertFalse(page.refresh())
        page.shown.value.let { assertEquals(2, it.value!!.unread); assertEquals("as of then", at, it.at); assertTrue(it.failure is Failure.Unreachable) }
        line = Line.GOOD
        assertTrue(page.refresh())
        page.shown.value.let { assertEquals(2, it.value!!.unread); assertEquals("nothing changed is fresh too", clock, it.at); assertNull(it.failure) }
        assertEquals("the second time only the mark was compared", 2, sent.count { it.path == "/api/alerts/unread" })
    }

    @Test fun `a tap repeated after a lost answer counts once, a new one counts again`() = runBlocking {
        val w = signedIn()
        val pay = suspend { w.change("POST", "/api/installments/2/pay-month") }
        line = Line.CUT_AFTER
        assertTrue(runCatching { pay() }.exceptionOrNull() is Failure.Unreachable)
        line = Line.GOOD
        pay()
        assertEquals(1, recorded.size)
        pay()
        assertEquals(2, recorded.size)
    }

    @Test fun `a card purchase gets the category that was picked`() = runBlocking {
        val w = signedIn()
        fun row(id: Int, amount: String, account: Int) = """{"id": $id, "amount": $amount, "day": "2026-12-24", "account_id": $account, "ref_kind": "card_txn", "category": "Uncategorised"}"""
        spending = """{"month": "2026-12", "total": 0, "items": [${row(4, "120.0", 2)}, ${row(9, "120.0", 2)}, ${row(10, "120.0", 4)}, ${row(11, "12.0", 2)}]}"""
        w.add(Waiting.SPENDING, "POST", "/api/cc/transaction", body("card_id" to 2, "amount" to 120, "type" to "Debit", "description" to "Lunch", "date" to "2026-12-24"), "Lunch, EGP 120.00", "Gold Card", category = "Eating Out & Fun")
        val label = recorded.last()
        assertEquals("PUT /api/spending/9", "${label.method} ${label.path}")
        assertEquals("""{"category":"Eating Out & Fun"}""", label.body)
    }

    @Test fun `an old change asks before it goes`() = runBlocking {
        val w = signedIn()
        line = Line.CUT_BEFORE; w.spend(3); line = Line.GOOD
        clock += Waiting.OLD + 1
        w.send(atOnce = true)
        val old = w.waiting.value.single()
        assertEquals(Waiting.State.TOO_OLD, old.state)
        assertTrue(recorded.isEmpty())
        w.retry(old)
        assertEquals(old.key, recorded.single().key)
    }

    @Test fun `colors chosen without a connection reach the server later`() = runBlocking {
        val w = signedIn()
        line = Line.CUT_BEFORE
        w.choose(Look("own", listOf(Tone.of("#306DC4"), Tone.of("#FFC04F")))).join()
        assertTrue(w.settings.value.lookUnsent)
        line = Line.GOOD
        w.start()
        assertFalse(w.settings.value.lookUnsent)
        assertEquals("""{"set":"own","colors":["#306dc4","#ffc04f"]}""", recorded.single { it.path == "/api/mobile/look" }.body)
        assertEquals("own", w.settings.value.look!!.set)
        w.twoStepOff("secret-pass", "123456")
        assertTrue("the server keeps nothing about such calls, so they carry no key", recorded.filter { it.path.startsWith("/api/mobile/") || it.path.startsWith("/api/account/") }.let { all -> all.size == 2 && all.all { it.key == null } })
    }

    @Test fun `colors are offered to someone who never chose any, once`() = runBlocking {
        val w = signedIn()
        assertTrue(w.offerColors.value)
        w.colorsDone()?.join()
        assertFalse(w.offerColors.value)
        assertEquals("""{"set":"blue"}""", recorded.single { it.path == "/api/mobile/look" }.body)
        w.choose(Look("green")).join()
        w.colorsDone()?.join()
        assertEquals("a choice stays", "green", w.settings.value.look!!.set)
        w.signOut(keepWaiting = false)
        assertFalse(w.offerColors.value)
    }

    @Test fun `the full copy stays on the phone until someone signs out`() = runBlocking {
        val w = signedIn()
        assertTrue(w.copyAll(listOf("/api/alerts/unread")))
        assertEquals("PK-everything", w.copy()!!.decodeToString())
        assertEquals(clock, w.settings.value.copiedAt)
        line = Line.CUT_BEFORE
        assertTrue("without a connection the screen shows the copy", !w.page<Unread>("/api/alerts/unread").refresh() && w.page<Unread>("/api/alerts/unread").shown.value.value!!.unread == 2)
        assertFalse(w.copyAll(emptyList()))
        assertEquals("a try that failed leaves the last copy", "PK-everything", w.copy()!!.decodeToString())
        w.signOut(keepWaiting = false)
        assertNull(w.copy())
    }

    @Test fun `the copy has the pages of single people too`() = runBlocking {
        val w = signedIn()
        assertTrue("someone deleted in between doesn't stop it", w.copyAll(listOf(Paths.PEOPLE)))
        val who = w.session.value!!.who
        assertEquals(listOf(true, true, false), listOf(Paths.PEOPLE, Paths.person("MON"), Paths.person("OLD")).map { keep.answer(who, 1, it) != null })
        line = Line.REFUSES
        assertTrue("again", w.copyAll(listOf(Paths.PEOPLE)))
    }

    @Test fun `pulled down, a page sends what waits and asks again`() = runBlocking {
        val w = signedIn()
        line = Line.CUT_BEFORE
        w.spend(4)
        val page = w.page<Unread>("/api/alerts/unread")
        assertFalse(page.refresh())
        line = Line.GOOD; sent.clear()
        w.refresh(listOf("/api/alerts/unread", "/api/never-opened"))
        assertEquals(listOf("POST /api/spending", "GET /api/alerts/unread"), sent.map { "${it.method} ${it.path}" })
        assertEquals(2, page.shown.value.value!!.unread)
    }

    @Test fun `a full phone says so and pretends nothing`() = runBlocking {
        val w = signedIn()
        w.copyNow(emptyList())
        keep.full = true
        assertTrue(noRoom { w.spend(5) })
        assertTrue("nothing went out that the phone couldn't write down", recorded.isEmpty() && w.waiting.value.isEmpty())
        assertTrue("the figures come all the same", w.page<Unread>("/api/alerts/unread").refresh())
        assertTrue(noRoom { w.copyNow(emptyList()) }); assertFalse(w.copyAll(emptyList()))
        assertTrue(noRoom { w.set { it.copy(lock = true) } }); assertFalse("a lock that wouldn't be there tomorrow isn't shown as on", w.settings.value.lock)
        assertTrue(noRoom { w.choose(Look("green")) })
        assertTrue(noRoom { w.signOut(keepWaiting = false) }); assertEquals("nour", w.session.value!!.user!!.username)
        keep.full = false
        assertEquals("PK-everything", w.copy()!!.decodeToString())
        assertTrue(w.spend(5) is Added.Sent)
        w.signOut(keepWaiting = false)
        assertNull(w.session.value)
    }

    @Test fun `a phone that fills up on the way counts it once`() = runBlocking {
        val w = signedIn()
        line = Line.FILLS_UP
        assertTrue("the server has it", w.spend(8) is Added.Sent)
        assertEquals("the phone couldn't cross it off", 1, w.waiting.value.size)
        assertFalse(w.send(atOnce = true))
        line = Line.GOOD; keep.full = false
        assertTrue(w.send(atOnce = true))
        assertEquals(listOf("8"), amounts())
        assertTrue(w.waiting.value.isEmpty() && keep.waiting().isEmpty())
    }

    @Test fun `a full phone can't lose a change that is tried again`() = runBlocking {
        val w = signedIn()
        line = Line.REFUSES
        val change = (w.spend(4) as Added.NeedsYou).change
        line = Line.GOOD; keep.full = true
        assertTrue(noRoom { w.retry(change) }); assertTrue(noRoom { w.remove(change) })
        assertEquals(listOf(change.key), keep.waiting().map { it.key })
        assertEquals(listOf(change), w.waiting.value)
        keep.full = false
        w.retry(change)
        assertEquals(listOf("4"), amounts())
        assertTrue(keep.waiting().isEmpty())
    }

    @Test fun `a phone that can't open what it keeps isn't taken for an empty one`() = runBlocking {
        signedIn()
        keep.shut = true
        val w = wallet()
        assertTrue("it doesn't look signed out", w.stuck.value && !w.ready.value)
        keep.shut = false
        w.load()
        assertTrue(w.ready.value && !w.stuck.value)
        assertEquals("nour", w.session.value!!.user!!.username)
    }

    @Test fun `when the phone lost what it kept, the person hears it until they sign in`() = runBlocking {
        keep.emptied = true
        assertTrue(wallet().settings.value.emptied)
        keep.emptied = false
        val w = wallet()
        assertTrue("also after the app was closed", w.settings.value.emptied)
        w.signIn(address, "nour", "secret-pass")
        assertFalse(w.settings.value.emptied)
        assertFalse(wallet().settings.value.emptied)
    }

    @Test fun `a key store that stumbles gets time, a wrong key doesn't`() {
        val pauses = mutableListOf<Long>()
        var asked = 0
        assertEquals("key", patiently(pauses::add) { if (++asked < 4) throw IllegalStateException("busy") else "key" })
        assertEquals(listOf(150L, 300L, 600L), pauses)
        asked = 0; pauses.clear()
        assertNull(patiently<String>(pauses::add) { asked++; throw IllegalStateException("busy") })
        assertTrue("$pauses", asked == 6 && pauses.sum() < 5000)
        asked = 0; pauses.clear()
        assertNull(patiently<String>(pauses::add, { it is IllegalArgumentException }) { asked++; throw IllegalArgumentException("another key") })
        assertTrue(asked == 1 && pauses.isEmpty())
    }

    private inline fun noRoom(what: () -> Unit): Boolean = try { what(); false } catch (_: Failure.NoRoom) { true }

    @Test fun `the server hears the last color of a quick hand`() = runBlocking {
        val w = signedIn()
        w.colorsDone()
        listOf("green", "mono", "blue", "green").map { w.choose(Look(it)) }.joinAll()
        assertEquals("""{"set":"green"}""", recorded.last { it.path == "/api/mobile/look" }.body)
        assertEquals("green", w.settings.value.look!!.set)
        assertFalse(w.settings.value.lookUnsent)
    }

    @Test fun `a new month is asked for once a day, after what waits`() = runBlocking {
        val w = signedIn()
        suspend fun tick() = w.add(Waiting.BILL, "POST", "/api/budget/3/check", body("to" to true), "Netflix")
        fun asked() = recorded.count { it.path == "/api/budget/check-auto-reset" }
        line = Line.CUT_BEFORE
        assertEquals(Added.Waits, tick())
        assertFalse(w.newMonth())
        assertEquals("without a connection nothing is asked", 0, asked())
        line = Line.GOOD; begins = true
        val before = w.changes.value
        assertTrue(w.newMonth())
        assertEquals("the bill belongs to the month before", listOf("/api/budget/3/check", "/api/budget/check-auto-reset"), recorded.map { it.path })
        assertTrue("the pages ask again", w.changes.value > before)
        assertFalse(w.newMonth()); assertEquals(1, asked())
        begins = false
        w.choose(w.session.value!!.databases[1])
        assertFalse("each database for itself", w.newMonth()); assertEquals(2, asked()); assertEquals("2", recorded.last().database)
        clock += 86_400_000L
        assertFalse(w.newMonth()); assertEquals("and once more tomorrow", 3, asked())
    }

    @Test fun `today is the server's day`() = runBlocking {
        val w = signedIn()
        assertEquals("2026-12-24", w.today().toString())
        clock += 86_400_000L
        assertEquals("2026-12-25", w.today().toString())
    }
}
