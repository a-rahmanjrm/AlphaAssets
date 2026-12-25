package com.alphaassets.core

import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** What the phone tells while the app is closed: everything once, and nothing that is settled. */
class RemindersTest {
    private class OnServer(val id: Int, val name: String, val day: String, val kind: String = "budget", var paid: Boolean = false)
    private class There(val id: Int, val title: String, var level: String = "warning", var made: String = "2026-12-24 08:00:00", var read: Boolean = false, var back: String = "", var gone: Boolean = false, val href: String = "/budget")

    private val server = MockWebServer()
    private val bills = CopyOnWriteArrayList<OnServer>()
    private val alerts = CopyOnWriteArrayList<There>()
    private val ticked = CopyOnWriteArrayList<String>()
    private val said = CopyOnWriteArrayList<String>()
    /** The notes that are on the phone's screen now. */
    private val notes = CopyOnWriteArrayList<String>()
    @Volatile private var clock = at("2026-12-24T07:30")
    @Volatile private var cut = false
    @Volatile private var signedOut = false
    @Volatile private var newMonth = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val keep = MemoryKeep()
    private val http = OkHttpClient.Builder().retryOnConnectionFailure(false).callTimeout(3, TimeUnit.SECONDS).build()
    private val address get() = server.url("").toString().trimEnd('/')
    private val sample = Json.parseToJsonElement(javaClass.getResource("/samples/nour-dashboard.json")!!.readText()).jsonObject

    private fun at(time: String) = LocalDateTime.parse(time).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private fun json(body: String, code: Int = 200) = MockResponse.Builder().code(code).body(body).setHeader("Content-Type", "application/json").build()

    private fun dashboard(): String {
        val today = LocalDate.ofInstant(java.time.Instant.ofEpochMilli(clock), ZoneId.systemDefault()).toString()
        val items = bills.filter { !it.paid }.joinToString { """{"kind": "${it.kind}", "id": ${it.id}, "name": "${it.name}", "amount": 100.5, "due": "${it.day}", "overdue": ${it.day.isNotEmpty() && it.day < today}, "covered": true, "href": "/budget"}""" }
        return JsonObject(sample + ("moods" to Json.parseToJsonElement("""{"attention": [], "bills": {"items": [$items], "total": 1, "count": 1, "done": 0}, "where": {"banks": 1}}"""))).toString()
    }

    private fun page(): String {
        fun view(all: List<There>) = all.joinToString { """{"id": ${it.id}, "level": "${it.level}", "title": "${it.title}", "text": "", "href": "${it.href}", "created_at": "${it.made}", "snoozed_until": "${it.back}", "resolved_at": "", "read": ${it.read}}""" }
        val (later, now) = alerts.filter { !it.gone }.partition { it.back.isNotEmpty() && at(it.back.replace(' ', 'T')) > clock }
        return """{"alerts": [${view(now)}], "snoozed": [${view(later)}], "guard": {"spent": 0, "unsorted": 0}}"""
    }

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.url.encodedPath
                val token = request.headers["Authorization"]?.removePrefix("Bearer ")
                if (path == "/api/mobile/login") return json("""{"ok": true, "token": "tok-${(Json.parseToJsonElement(request.body!!.utf8()) as JsonObject)["username"]!!.jsonPrimitive.content}", "known": "mark"}""")
                if (cut) return MockResponse.Builder().onRequestStart(SocketEffect.CloseSocket()).onResponseStart(SocketEffect.CloseSocket()).build()
                if (signedOut) return json("""{"error": "login_required"}""", 401)
                return when {
                    path == "/api/mobile/start" -> token!!.removePrefix("tok-").let { json("""{"today": "${LocalDate.ofInstant(java.time.Instant.ofEpochMilli(clock), ZoneId.systemDefault())}", "user": {"id": ${it.length}, "username": "$it"}, "workspaces": [{"id": 1, "name": "Home"}, {"id": 2, "name": "Shop"}], "look": null}""") }
                    path == "/api/dashboard" -> json(dashboard())
                    path == "/api/alerts" -> json(page())
                    path == "/api/budget/check-auto-reset" -> json("""{"reset_performed": $newMonth}""").also { if (newMonth) { bills.forEach { it.paid = false }; newMonth = false } }
                    path.endsWith("/check") -> { val id = path.split("/")[3]; ticked += id; bills.find { it.id == id.toInt() }?.paid = true; json("""{"ok": true}""") }
                    else -> json("[]")
                }
            }
        }
        server.start()
    }
    @After fun stop() { scope.cancel(); server.close() }

    private fun tell(news: News) {
        fun note(key: String, text: String) { notes.removeAll { it.startsWith("$key ") }; notes += "$key $text"; said += text }
        when (news) {
            is News.Today -> news.bills.forEach { note(it.key, "${it.name} ${it.due}") }
            is News.Warning -> news.alerts.forEach { note("alert:${it.id}", it.title + if (news.here) "" else " elsewhere") }
            is News.Left -> notes.removeAll { note -> val key = note.substringBefore(" "); if (key.startsWith("alert:")) news.alerts?.let { key.removePrefix("alert:").toInt() !in it } == true else news.bills?.let { key !in it } == true }
            News.Shut -> said += "shut"
            else -> {}
        }
    }

    private suspend fun open(name: String = "nour"): Wallet {
        val w = Wallet(keep, Client(http), scope, Dispatchers.Default, "Test phone", tell = ::tell, now = { clock })
        w.load()
        if (w.session.value == null) { w.signIn(address, name, "secret-pass"); w.choose(w.session.value!!.databases[0]) }
        scope.launch { w.reminders.watch() }
        return w
    }
    /** What was told since the last time this was asked. */
    private fun heard() = said.toList().also { said.clear() }
    private suspend fun until(what: () -> Boolean) = withTimeout(4000) { while (!what()) delay(5) }
    private suspend fun Wallet.morning(time: String) { clock = at(time); reminders.morning() }

    @Test fun `a bill is told on the morning of its day, and once`() = runBlocking {
        bills += listOf(OnServer(1, "Rent", "2026-12-24"), OnServer(2, "Internet", "2026-12-25"), OnServer(3, "Gym", ""), OnServer(4, "School", "2026-12-24", paid = true), OnServer(5, "Car", "2026-12-24", "loan"), OnServer(6, "Water", "2026-12-20"))
        val w = open()
        w.morning("2026-12-24T09:00"); assertEquals("nobody asked for it", emptyList<String>(), heard())
        w.reminders.bills(true)
        w.morning("2026-12-24T08:59"); assertEquals("a night in another time zone", emptyList<String>(), heard())
        w.morning("2026-12-24T09:00"); assertEquals(listOf("Rent 2026-12-24", "Car 2026-12-24"), heard())
        w.morning("2026-12-24T09:30"); assertEquals(emptyList<String>(), heard())
        w.morning("2026-12-25T09:00"); assertEquals(listOf("Internet 2026-12-25"), heard())
        assertEquals(3, notes.size)
    }

    @Test fun `the mornings on which the phone was off are caught up, a week at most`() = runBlocking {
        val w = open().also { it.reminders.bills(true) }
        w.morning("2026-12-24T09:00")
        bills += listOf(OnServer(1, "Rent", "2026-12-24"), OnServer(2, "Internet", "2026-12-26"), OnServer(3, "Gym", "2026-12-27"), OnServer(4, "Later", "2026-12-28"))
        w.morning("2026-12-27T11:00"); assertEquals(listOf("Internet 2026-12-26", "Gym 2026-12-27"), heard())
        bills += OnServer(5, "Old", "2026-12-29")
        w.morning("2027-01-05T09:00"); assertEquals("a week back, not all the way", emptyList<String>(), heard())
        // Turned off for a while: what fell due meanwhile isn't told afterwards.
        w.reminders.bills(false); assertEquals(emptyList<String>(), notes.toList())
        bills += listOf(OnServer(6, "Meanwhile", "2027-01-08"), OnServer(7, "Now", "2027-01-09"))
        w.morning("2027-01-08T09:00"); w.reminders.bills(true)
        w.morning("2027-01-09T09:00"); assertEquals(listOf("Now 2027-01-09"), heard())
    }

    @Test fun `without a connection the last answer is good enough, and a restart changes nothing`() = runBlocking {
        bills += OnServer(1, "Rent", "2026-12-25")
        val w = open().also { it.reminders.bills(true) }
        w.morning("2026-12-24T09:00")
        cut = true
        val again = open()
        again.morning("2026-12-25T09:00"); assertEquals(listOf("Rent 2026-12-25"), heard())
        val third = open()
        third.morning("2026-12-25T10:00"); assertEquals(emptyList<String>(), heard())
        // Without any answer at all the day isn't used up.
        keep.forgetAnswers(); bills += OnServer(2, "Gym", "2026-12-26")
        open().morning("2026-12-26T09:00"); assertEquals(emptyList<String>(), heard())
        cut = false
        open().morning("2026-12-26T12:00"); assertEquals(listOf("Gym 2026-12-26"), heard())
    }

    @Test fun `a bill that is paid needs no reminder, wherever it was paid`() = runBlocking {
        bills += listOf(OnServer(1, "Rent", "2026-12-24"), OnServer(2, "Internet", "2026-12-24"), OnServer(3, "Gym", "2026-12-24"), OnServer(4, "Car", "2026-12-24", "loan"))
        val w = open().also { it.reminders.bills(true) }
        w.morning("2026-12-24T09:00"); assertEquals(4, notes.size)
        // In the app, without a connection.
        cut = true
        w.add(Waiting.BILL, "POST", "/api/budget/1/check", body("to" to true), "Rent")
        until { notes.size == 3 }
        // On the reminder itself, while the app is closed.
        w.reminders.paid(1, 2, "Internet", "Marked as paid")!!.join()
        assertEquals(listOf("budget:3 Gym 2026-12-24", "loan:4 Car 2026-12-24"), notes.toList())
        assertNull("a note about another database", w.reminders.paid(2, 3, "Gym", ""))
        assertEquals(listOf("Rent", "Internet"), w.waiting.value.map { it.title })
        // What was ticked before isn't told the next morning, though the server doesn't know yet.
        cut = false
        assertTrue(w.send(atOnce = true)); assertEquals(listOf("1", "2"), ticked.toList())
        // On the web page: the next answer says so.
        bills.find { it.id == 4 }!!.paid = true
        w.page<Dashboard>(Paths.DASHBOARD).refresh()
        until { notes.size == 1 }
        assertEquals(listOf("budget:3 Gym 2026-12-24"), notes.toList())
        w.reminders.paid(1, 3, "Gym", "")!!.join()
        assertEquals(emptyList<String>(), notes.toList()); assertEquals(listOf("1", "2", "3"), ticked.toList())
        // On the web page while the app is closed: the next look finds out.
        bills += OnServer(5, "Water", "2026-12-25")
        w.reminders.alerts(true); w.morning("2026-12-25T09:00"); assertEquals(1, notes.size)
        w.reminders.look(); assertEquals("still open", 1, notes.size)
        bills.last().paid = true
        w.reminders.look(); assertEquals(emptyList<String>(), notes.toList())
    }

    @Test fun `what was ticked and waits counts as paid in the morning`() = runBlocking {
        bills += listOf(OnServer(1, "Rent", "2026-12-24"), OnServer(2, "Internet", "2026-12-24"))
        val w = open().also { it.reminders.bills(true) }
        w.page<Dashboard>(Paths.DASHBOARD).refresh()
        cut = true
        w.add(Waiting.BILL, "POST", "/api/budget/1/check", body("to" to true), "Rent")
        w.add(Waiting.BILL, "POST", "/api/budget/2/check", body("to" to true), "Internet"); w.add(Waiting.BILL, "POST", "/api/budget/2/check", body("to" to false), "Internet")
        w.morning("2026-12-24T09:00"); assertEquals(listOf("Internet 2026-12-24"), heard())
    }

    @Test fun `the first morning of a new month has every bill again`() = runBlocking {
        bills += OnServer(1, "Rent", "2027-01-01", paid = true)
        val w = open().also { it.reminders.bills(true) }
        w.morning("2026-12-31T09:00"); assertEquals(emptyList<String>(), heard())
        newMonth = true
        w.morning("2027-01-01T09:00"); assertEquals(listOf("Rent 2027-01-01"), heard())
        assertTrue("said at the next opening", open().reminders.began()); assertFalse("and once", open().reminders.began())
    }

    @Test fun `an alert is told once, and what was there before isn't news`() = runBlocking {
        alerts += There(1, "Old one")
        val w = open()
        w.reminders.look(); assertEquals("nobody asked for it", emptyList<String>(), heard())
        w.reminders.alerts(true)
        assertTrue(w.reminders.look()); assertEquals(emptyList<String>(), heard())
        assertEquals(1, w.unread.value)
        alerts += listOf(There(2, "Food is over"), There(3, "Only a note", "info"), There(4, "Do you still want it?", "info", href = "/alerts#buy"))
        assertTrue(w.reminders.look()); assertEquals(listOf("Food is over", "Do you still want it?"), heard())
        assertTrue(open().reminders.look()); assertEquals("after a restart", emptyList<String>(), heard())
        // It gets worse, and a quiet one becomes serious.
        alerts[1].level = "exceeded"; alerts[2].level = "warning"
        w.reminders.look(); assertEquals(listOf("Food is over", "Only a note"), heard())
        // Better isn't news.
        alerts[1].level = "warning"
        w.reminders.look(); assertEquals(emptyList<String>(), heard())
        // Read on the web page: its note goes away.
        assertEquals(3, notes.size); alerts[1].read = true
        w.reminders.look(); assertEquals(listOf("alert:4 Do you still want it?", "alert:3 Only a note"), notes.toList())
    }

    @Test fun `an alert that comes back is news only when something happened to it`() = runBlocking {
        val w = open().also { it.reminders.alerts(true); it.reminders.look() }
        alerts += listOf(There(1, "Balance is low"), There(2, "Car payment"))
        w.reminders.look(); assertEquals(2, heard().size)
        // Over for an hour or two: the server keeps its date.
        alerts[0].gone = true; w.reminders.look(); assertEquals(listOf("alert:2 Car payment"), notes.toList())
        alerts[0].gone = false; w.reminders.look(); assertEquals(emptyList<String>(), heard())
        // Over for days: the server gives it a new one.
        alerts[0].gone = true; w.reminders.look(); alerts[0].gone = false; alerts[0].made = "2026-12-28 10:00:00"
        w.reminders.look(); assertEquals(listOf("Balance is low"), heard())
        // "Remind me tomorrow", also when nobody looked in between.
        alerts[1].back = "2026-12-25 09:00:00"; clock = at("2026-12-25T10:00")
        w.reminders.look(); assertEquals(listOf("Car payment"), heard())
        w.reminders.look(); assertEquals(emptyList<String>(), heard())
        alerts[1].back = "2026-12-26 09:00:00"; w.reminders.look(); assertEquals(listOf("alert:1 Balance is low"), notes.toList())
        clock = at("2026-12-26T10:00"); w.reminders.look(); assertEquals(listOf("Car payment"), heard())
    }

    @Test fun `what came with a bank message or was looked at in the app isn't told again`() = runBlocking {
        val w = open().also { it.reminders.alerts(true); it.reminders.look() }
        val who = w.session.value!!.who
        alerts += There(5, "Food is over")
        w.reminders.came(who, 1, listOf(Alert(5, "warning", "Food is over"), Alert(0, "warning", "2 more alerts")))
        assertEquals(listOf("Food is over", "2 more alerts"), heard())
        w.reminders.look(); assertEquals(emptyList<String>(), heard())
        alerts[0].level = "exceeded"; w.reminders.look(); assertEquals(listOf("Food is over"), heard())
        // The number belongs to another database, so it says nothing about this one's.
        w.reminders.came(who, 2, listOf(Alert(6, "warning", "Shop rent"))); assertEquals(listOf("Shop rent elsewhere"), heard())
        alerts += There(6, "Card bill")
        w.reminders.look(); assertEquals(listOf("Card bill"), heard())
        // Seen on the page before the phone told it.
        alerts += There(7, "Goal reached")
        val page = w.page<Alerts>(Paths.ALERTS).also { it.refresh() }
        w.reminders.seen(page.shown.value.value!!); assertEquals(emptyList<String>(), notes.filter { it.startsWith("alert:") })
        w.reminders.look(); assertEquals(emptyList<String>(), heard())
    }

    @Test fun `another database or another person starts anew`() = runBlocking {
        alerts += There(1, "Balance is low"); bills += OnServer(1, "Rent", "2026-12-24")
        val w = open().also { it.reminders.alerts(true); it.reminders.bills(true); it.reminders.look() }
        alerts += There(2, "Food is over")
        w.reminders.look(); w.morning("2026-12-24T09:00"); assertEquals(2, notes.size); heard()
        w.choose(w.session.value!!.databases[1])
        until { notes.isEmpty() }
        w.reminders.look(); assertEquals("the other database's alerts were there before", emptyList<String>(), heard())
        w.morning("2026-12-24T10:00"); assertEquals(listOf("Rent 2026-12-24"), heard())
        w.signOut(keepWaiting = false)
        assertFalse(w.settings.value.alertNotes || w.settings.value.billNotes || w.settings.value.notesAsked)
        assertTrue(w.reminders.look()); w.reminders.morning(); assertEquals(emptyList<String>(), heard())
        w.signIn(address, "sami", "secret-pass"); w.choose(w.session.value!!.databases[0])
        until { notes.isEmpty() }
        assertFalse(w.settings.value.alertNotes)
    }

    @Test fun `when the server wants something first, the person hears of it once`() = runBlocking {
        bills += OnServer(1, "Rent", "2026-12-24")
        val w = open().also { it.reminders.alerts(true); it.reminders.bills(true); it.reminders.look() }
        w.page<Dashboard>(Paths.DASHBOARD).refresh()
        signedOut = true
        assertTrue("trying again is no use", w.reminders.look()); assertEquals(listOf("shut"), heard())
        w.reminders.look(); assertEquals(emptyList<String>(), heard())
        w.morning("2026-12-24T09:00"); assertEquals("the bills of the day come all the same", listOf("Rent 2026-12-24"), heard())
        signedOut = false; w.reminders.look(); signedOut = true
        w.reminders.look(); assertEquals(listOf("shut"), heard())
        signedOut = false; cut = true
        assertFalse("later again", w.reminders.look()); assertEquals(emptyList<String>(), heard())
    }

    @Test fun `a phone without room tells all the same`() = runBlocking {
        bills += OnServer(1, "Rent", "2026-12-24")
        val w = open().also { it.reminders.bills(true); it.reminders.alerts(true); it.reminders.look() }
        alerts += There(1, "Balance is low")
        keep.full = true
        w.morning("2026-12-24T09:00"); w.reminders.look(); assertEquals(listOf("Rent 2026-12-24", "Balance is low"), heard())
        w.morning("2026-12-24T09:10"); w.reminders.look(); assertEquals(emptyList<String>(), heard())
    }

    @Test fun `it is always nine in the morning, also when the clocks change`() {
        val cairo = ZoneId.of("Africa/Cairo")
        fun wait(time: String) = Reminders.untilMorning(ZonedDateTime.of(LocalDateTime.parse(time), cairo))
        assertEquals(Duration.ofMinutes(90), wait("2026-12-24T07:30")); assertEquals(Duration.ofHours(24), wait("2026-12-24T09:00")); assertEquals(Duration.ofHours(23), wait("2026-12-24T10:00"))
        assertEquals("an hour is left out in the night to 24 April", Duration.ofHours(22), wait("2026-04-23T10:00"))
        assertEquals("an hour comes twice in the night to 30 October", Duration.ofHours(24), wait("2026-10-29T10:00"))
    }
}
