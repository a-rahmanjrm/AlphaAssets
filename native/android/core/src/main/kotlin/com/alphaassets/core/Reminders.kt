package com.alphaassets.core

import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** What this phone has told, so that nothing comes twice. It is about one person's open database: another one starts anew. */
@Serializable
internal data class Remembered(
    val who: String = "", val database: Int = 0,
    /** The unread alerts it knows about. Null until the first look: what was there before isn't news. */
    val alerts: Map<Int, One>? = null,
    /** The last day whose bills were told. */
    val till: String = "",
    /** The bills it told that may still be open. */
    val bills: Set<String> = emptySet(),
    /** The server wants something from the person first, and they heard of it. */
    val shut: Boolean = false,
    /** Every bill is unpaid again for the new month, and nobody has said so yet. */
    val began: Boolean = false) {
    /** An alert as it was then. It is news again when it gets worse, comes back after it was over, or after the days the person gave it. */
    @Serializable data class One(val level: String, val made: String = "", val back: String = "")
}

/**
 * What the phone tells by itself while the app is closed: at nine in the morning the bills of the day, and about every six hours what the server noticed.
 * Nothing comes twice, and what is settled is taken back. The server decides what is worth an alert; the phone only remembers what it said.
 */
class Reminders internal constructor(private val wallet: Wallet, private val keep: Keep, private val tell: (News) -> Unit, private val io: CoroutineDispatcher, private val now: () -> Long) {
    private val one = Mutex()
    private var told: Remembered? = null

    // ── on and off ──

    /** Only bills of the mornings from now on are told. */
    suspend fun bills(on: Boolean) {
        change { it.copy(till = "") to Unit }
        wallet.set { it.copy(billNotes = on, notesAsked = true) }
        if (!on) tell(News.Left(bills = emptySet()))
    }

    /** Only what comes from now on is told. */
    suspend fun alerts(on: Boolean) {
        change { it.copy(alerts = null) to Unit }
        wallet.set { it.copy(alertNotes = on) }
        if (!on) tell(News.Left(alerts = emptySet()))
    }

    // ── telling ──

    /** Tells what is due today and isn't paid. When the phone was off for some mornings, their bills too. */
    suspend fun morning() {
        val at = wallet.session.value.at() ?: return
        if (!wallet.settings.value.billNotes || clock().toLocalTime() < NINE) return
        begin(at)
        // It may be the day on which every bill is unpaid again.
        val began = try { wallet.newMonth() } catch (_: Failure) { false }
        val page = wallet.page<Dashboard>(Paths.DASHBOARD)
        ask(page)
        val today = wallet.today()
        val all = page.shown.value.value?.moods?.bills?.let { bills(it, null, ticks(at)) }
        val due = change { t ->
            val from = maxOf(Days.read(t.till) ?: today.minusDays(1), today.minusDays(7))
            val due = all.orEmpty().filter { bill -> val day = bill.due; !bill.done && day != null && day > from && day <= today }
            t.copy(till = if (all == null) t.till else today.toString(), bills = t.bills + due.map { it.key }, began = t.began || began) to due
        }
        if (due.isNotEmpty()) tell(News.Today(due, at.database))
    }

    /** Asks the server what it noticed, and tells what is new. True when there is no use in trying again soon. */
    suspend fun look(): Boolean {
        val at = wallet.session.value.at() ?: return true
        if (!wallet.settings.value.alertNotes) return true
        begin(at)
        val page = wallet.page<Alerts>(Paths.ALERTS)
        if (!ask(page)) return page.shown.value.failure?.gate != null
        val there = page.shown.value.value ?: return true
        if (wallet.session.value.at() != at) return true
        val unread = there.alerts.filter { !it.read }
        wallet.unread(unread.size)
        val news = change { t -> t.copy(alerts = t.with(there)) to t.alerts?.let { known -> unread.filter { it.loud && it.newTo(known[it.id]) } }.orEmpty() }
        tell(News.Left(alerts = unread.map { it.id }.toSet()))
        if (news.isNotEmpty()) tell(News.Warning(news))
        // Nor does a bill need its reminder here any more that was paid on the web meanwhile.
        if (change { it to it.bills.isNotEmpty() } && ask(wallet.page<Dashboard>(Paths.DASHBOARD))) takeBack(at)
        return true
    }

    /** Alerts that came with the answer to a bank message. They are told at once, and the next look knows them. */
    internal suspend fun came(who: String, database: Int, alerts: List<Alert>) {
        if (alerts.isEmpty()) return
        val here = wallet.session.value.at() == At(who, database)
        if (here) { begin(At(who, database)); change { t -> t.copy(alerts = t.alerts?.plus(alerts.filter { it.id > 0 }.associate { it.id to Remembered.One(it.level) })) to Unit } }
        tell(News.Warning(alerts, here))
    }

    /** The person has the list in front of them: nothing on it is news any more. */
    suspend fun seen(there: Alerts) {
        change { t -> (if (t.alerts == null) t else t.copy(alerts = t.with(there))) to Unit }
        tell(News.Left(alerts = emptySet()))
    }

    /** True once after a new month began while nobody was looking. */
    suspend fun began(): Boolean = change { it.copy(began = false) to it.began }

    /** "I paid it" on the reminder itself. Like every tick it is written down first and may wait for a connection. The job ends when it was sent or has to wait. */
    suspend fun paid(database: Int, bill: Int, name: String, detail: String): Job? {
        if (wallet.session.value.at()?.database != database) return null
        val sending = wallet.leave(Waiting.BILL, "POST", "/api/budget/$bill/check", body("to" to true), name, detail)
        settled { it - "${Due.BUDGET}:$bill" }
        return sending
    }

    // ── taking back ──

    /** Runs as long as the app does. A bill that is paid needs no reminder any more, wherever it was paid; and what was told to one person is gone before the next one comes. */
    suspend fun watch(): Unit = wallet.session.map { it.at() }.distinctUntilChanged().collectLatest { at ->
        begin(at)
        if (at != null) combine(wallet.page<Dashboard>(Paths.DASHBOARD).shown, wallet.waiting) { _, _ -> }.collect { takeBack(at) }
    }

    private suspend fun takeBack(at: At) {
        val all = wallet.page<Dashboard>(Paths.DASHBOARD).shown.value.value?.moods?.bills ?: return
        val open = bills(all, null, ticks(at)).filter { !it.done }.map { it.key }.toSet()
        if (wallet.session.value.at() == at) settled { it intersect open }
    }

    private suspend fun settled(left: (Set<String>) -> Set<String>) {
        change { t -> val bills = left(t.bills); t.copy(bills = bills) to bills.takeIf { it != t.bills } }?.let { tell(News.Left(bills = it)) }
    }

    /** Null: nobody is signed in any more. */
    private suspend fun begin(at: At?) {
        val anew = Remembered(at?.who.orEmpty(), at?.database ?: 0)
        if (change { t -> if (t.who == anew.who && t.database == anew.database) t to false else anew to t.who.isNotEmpty() }) tell(News.Left(emptySet(), emptySet()))
    }

    // ── the small parts ──

    /** Whose figures they are: one person's open database. */
    private data class At(val who: String, val database: Int)
    private fun Session?.at(): At? = this?.database?.takeIf { user != null }?.let { At(who, it.id) }

    private fun clock(): ZonedDateTime = Instant.ofEpochMilli(now()).atZone(ZoneId.systemDefault())
    private fun ticks(at: At) = ticks(wallet.waiting.value.filter { it.database == at.database })

    /** When the server wants something from the person before it answers, they hear of it once. Without that it would be quiet, and nobody would know why. */
    private suspend fun ask(page: Wallet.Page<*>): Boolean {
        val got = page.refresh()
        val shut = !got && page.shown.value.failure?.gate != null
        if ((got || shut) && change { it.copy(shut = shut) to (shut && !it.shut) }) tell(News.Shut)
        return got
    }

    private val Alert.loud get() = level != Alert.NOTE || href == Alert.ASKED_FOR
    private fun Alert.newTo(known: Remembered.One?) = known == null || ORDER.indexOf(level) > ORDER.indexOf(known.level) || known.made.isNotEmpty() && (createdAt != known.made || back != known.back)
    private val Alert.back get() = snoozedUntil?.toString().orEmpty()

    /** One that is only gone for some hours stays known. One that was read or put off is news when it comes back, because then something happened to it. */
    private fun Remembered.with(there: Alerts): Map<Int, Remembered.One> {
        val (read, unread) = there.alerts.partition { it.read }
        val known = this.alerts.orEmpty() - (read + there.snoozed).map { it.id }.toSet() + unread.associate { it.id to Remembered.One(it.level, it.createdAt, it.back) }
        return known.keys.sortedDescending().take(200).associateWith { known.getValue(it) }
    }

    /** One at a time. What can't be written down is known until the app is closed: a reminder that comes twice is better than none. */
    private suspend fun <T> change(step: (Remembered) -> Pair<Remembered, T>): T = one.withLock {
        val before = told ?: withContext(io) { try { keep.read(NAME) } catch (_: Failure.NoRoom) { null } }?.let { runCatching { OnPhone.decodeFromString<Remembered>(it) }.getOrNull() } ?: Remembered()
        val (next, result) = step(before)
        told = next
        if (next != before) try { withContext(io) { keep.write(NAME, Json.encodeToString(next)) } } catch (_: Failure.NoRoom) { /* the next change tries again */ }
        result
    }

    companion object {
        private const val NAME = "told"
        private val ORDER = listOf(Alert.NOTE, Alert.WARNING, Alert.EXCEEDED)
        private val NINE: LocalTime = LocalTime.of(9, 0)

        /** How long it is until the next nine o'clock, also in a night in which the clocks change. */
        fun untilMorning(now: ZonedDateTime = ZonedDateTime.now()): Duration {
            val today = now.toLocalDate()
            return Duration.between(now, (if (now.toLocalTime() < NINE) today else today.plusDays(1)).atTime(NINE).atZone(now.zone))
        }
    }
}
