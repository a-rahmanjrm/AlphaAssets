package com.alphaassets.core

import kotlin.math.abs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** This phone sends its bank messages to one database. The [key] opens nothing else. */
@Serializable
data class Link(
    val server: String, val who: String, val database: Int, val name: String, val key: String, val senders: List<String>, val made: Long,
    /** Nothing older is looked at: the server has it, or it was never meant to. */
    val from: Long, val marks: List<Mark> = emptyList(),
    /** The server doesn't take the key any more: another phone took over, or it was turned off on the web page. */
    val ended: Boolean = false,
    /** What the server said to the last one, and when. */
    val last: String = "", val lastAt: Long = 0,
    /** Messages that were only found when the app was opened: the phone kept it from getting them by itself. */
    val late: Int = 0,
    /** The permission was gone at the last look, so what the next one finds doesn't count as late. */
    val shut: Boolean = false)

/** Something worth a notification. */
sealed interface News {
    /** [sentence] is the server's own. [waits]: the person has to look at it. */
    class Recorded(val sentence: String, val sender: String, val waits: Boolean) : News
    /** What the server noticed. [here]: it is about the open database. */
    class Warning(val alerts: List<Alert>, val here: Boolean = true) : News
    /** These bills are due and not paid. */
    class Today(val bills: List<Due>, val database: Int) : News
    /** Of the alerts and bills that were told, only these are still open. Null: nothing is known about that kind. */
    class Left(val alerts: Set<Int>? = null, val bills: Set<String>? = null) : News
    /** The server wants something from the person first, such as signing in again. Until then the phone hears nothing new. */
    data object Shut : News
    /** The server stopped taking this phone's messages. */
    data object Ended : News
}

/** Whose messages the server wants to read, and whether an Android phone sends them. */
@Serializable data class Senders(val senders: List<String> = emptyList(), /** The ones the person added. */ val own: List<String> = emptyList(), val phoneLinked: Boolean = false)
@Serializable internal data class NewKey(val token: String)
@Serializable internal data class Heard(val status: String = "", val summary: String = "", val alerts: List<Alert> = emptyList())

/**
 * The bank's messages on their way from this phone to the server. Each one is written down before anything is sent and stays until the server has it.
 * The server recognises a message that comes twice, so a lost answer or a second look at the phone's list never counts one double.
 * They have a key and a queue of their own: they go out when the person's sign-in has ended, and never hold up what the person does.
 */
class BankLine internal constructor(
    private val wallet: Wallet, private val keep: Keep, private val client: Client, private val inbox: Inbox, private val tell: (News) -> Unit,
    private val scope: CoroutineScope, private val io: CoroutineDispatcher, private val now: () -> Long) {
    private val _link = MutableStateFlow<Link?>(null)
    private val _texts = MutableStateFlow(emptyList<Waiting>())

    /** Null while this phone sends no messages. */
    val link = _link.asStateFlow()
    /** The messages that the server doesn't have yet, oldest first. */
    val texts = _texts.asStateFlow()

    private val taking = Mutex()
    private val sending = Mutex()
    private val writing = Mutex()
    private var nextTry: Job? = null
    private var again: Job? = null
    private var rest = 0L

    internal suspend fun load() {
        _link.value = withContext(io) { keep.read(NAME) }?.let { runCatching { OnPhone.decodeFromString<Link>(it) }.getOrNull() }
        _texts.value = withContext(io) { keep.waiting() }.filter { it.kind == Waiting.SMS }.sortedBy { it.made }
        if (_link.value == null) try { drop() } catch (_: Failure.NoRoom) { /* what a broken-off sign-out left behind goes the next time */ }
    }

    // ── on and off ──

    /**
     * Whether one of these [senders] wrote to this phone in the last month. Null when that can't be told.
     * Somebody with two phones may be holding the one their bank doesn't text, and turning it on there would end the one that works.
     */
    suspend fun texted(senders: List<String>): Boolean? {
        val banks = bankNames(senders).toSet()
        return if (banks.isEmpty() || !inbox.open) null else withContext(io) { inbox.read(banks, now() - MONTH) }?.isNotEmpty()
    }

    /** Who else wrote to this phone lately, by name or short number, for whoever looks for their bank among them. The names stay on the phone. */
    suspend fun others(senders: List<String>): List<String> {
        if (!inbox.open) return emptyList()
        val known = bankNames(senders).toSet()
        return withContext(io) { inbox.names(now() - 6 * MONTH) }.map(::senderName).filter { isSender(it) && it !in known }.distinct().sorted()
    }

    /** From now on this phone sends its bank messages to the open database, beginning after the newest one that is there. Returns how many it found, or null when the phone's list can't be read. */
    suspend fun connect(): Int? {
        val s = wallet.session.value ?: throw Failure.SignedOut("")
        val database = checkNotNull(s.database)
        val here = Caller(s.server, s.token, database.id)
        val before = _link.value
        try {
            val senders = client.get(here, "/api/bank-sms/senders").read<Senders>().senders
            val there: BankMessages = client.get(here, "/api/bank-sms").read()
            val key: NewKey = client.send(here, "POST", TOKEN, DEVICE, null).read()
            taking.withLock {
                val old = _link.value?.takeIf { it.who == s.who && it.database == database.id }
                if (old == null) drop()                 // it waited for another database; the phone's own list still has it
                val pasted = (there.pending + there.applied + there.ignored).mapNotNull { m -> moment(m.receivedAt)?.let { Mark(Mark.print(m.rawText), it) } }
                val first = maxOf(moment(there.newestEventAt)?.plus(60_000) ?: 0, now() - MONTH)
                write(Link(s.server, s.who, database.id, database.name, key.token, bankNames(senders), now(), old?.from ?: first, old?.marks.orEmpty() + pasted, last = old?.last.orEmpty(), lastAt = old?.lastAt ?: 0))
            }
        } catch (e: Failure) { wallet.notice(e, s.token); throw e }
        if (before != null && before.database != database.id) end(before)
        return search()
    }

    /** This phone stops. What it didn't send stays where it came from, in the phone's own messages. */
    suspend fun disconnect() {
        val link = _link.value ?: return
        taking.withLock { drop(); write(null) }
        end(link)
    }

    /**
     * [newPassword] takes back every key that this person's phones have. This is the phone it is chosen on, so it gets a new one for the same database.
     * Nothing goes out meanwhile: a message mustn't meet a key that is just gone.
     */
    internal suspend fun keptThrough(newPassword: suspend () -> Unit): Unit = sending.withLock {
        val link = working()
        newPassword()
        val s = wallet.session.value
        if (link == null || s == null || link.who != s.who) return
        try {
            val key: NewKey = client.send(Caller(s.server, s.token, link.database), "POST", TOKEN, DEVICE, null).read()
            change(link) { it.copy(key = key.token, ended = false) }
        } catch (_: Failure) { ended(link) }                 // the person hears of it and can connect it again
    }

    /** Ends the key on the server, when it is still this phone's: a person has one per database, and another phone may have taken over. */
    private suspend fun end(link: Link) {
        val s = wallet.session.value ?: return
        if (link.ended || link.who != s.who) return
        try {
            try { client.send(Caller(link.server, link.key), "POST", INGEST, body(), null) } catch (e: Failure.Refused) { if (e.status != 400) return }    // "No message text": the key is good
            client.send(Caller(s.server, s.token, link.database), "DELETE", TOKEN, DEVICE, null)
        } catch (_: Failure) { /* the phone forgot the key, and nobody else has it */ }
    }

    // ── coming in ──

    /** Messages that just came to the phone. */
    suspend fun received(all: List<Sms>) {
        try {
            taking.withLock {
                val link = working() ?: return
                for (sms in all) if (link.wants(sms)) {
                    val text = Mark.print(sms.text)
                    if (_link.value?.marks.orEmpty().any { it.text == text && abs(it.at - sms.at) <= SAME }) continue
                    write(waiting(sms, link, aloud = true), "")
                    change(link) { it.copy(marks = it.marks + Mark(text, sms.at)) }
                }
            }
        } catch (_: Failure.NoRoom) { /* it is still in the phone's own list, and the next look finds it there */ }
        send(atOnce = true)
    }

    /** On every opening of the app and once a day: the person's banks may have changed, and messages may have been missed. */
    suspend fun wake() {
        val link = working() ?: return
        val s = wallet.session.value
        if (s?.who == link.who) try {
            val said: Senders = client.get(Caller(s.server, s.token, link.database), "/api/bank-sms/senders").read()
            if (!said.phoneLinked) ended(link) else if (bankNames(said.senders) != link.senders) change(link) { it.copy(senders = bankNames(said.senders)) }
        } catch (e: Failure) { if (e is Failure.Refused && e.code == Failure.NO_WORKSPACE) ended(link) }
        try { look(asked = false) } catch (_: Failure.NoRoom) { /* the next time */ }
        send(atOnce = true)
    }

    /** The person asks for messages that were missed. Returns how many there were; they are on their way. Null when the phone's list can't be read. */
    suspend fun search(): Int? { val found = look(asked = true); scope.launch { send(atOnce = true) }; return found }

    /** Goes through the phone's own list and takes what never came in by itself. */
    private suspend fun look(asked: Boolean): Int? = taking.withLock {
        val link = working() ?: return null
        if (!inbox.open) { if (!link.shut) change(link) { it.copy(shut = true) }; return null }
        val rows = (withContext(io) { inbox.read(link.senders.toSet(), maxOf(link.from, now() - MONTH)) } ?: return null).filter { link.wants(it) }
        val (missed, marks) = compare(rows, link.marks)
        // One from a moment ago is still on its way in by itself, and then the person hears of it.
        val (young, old) = missed.partition { !asked && now() - it.at < YOUNG }
        for (sms in old.sortedBy { it.at }) write(waiting(sms, link, aloud = false), "")
        val all = (marks + old.map { Mark(Mark.print(it.text), it.at, it.id) }).filter { it.at > now() - MONTH - 3 * DAY }
        val late = if (asked || link.shut) 0 else old.count { it.at > link.made }
        if (late > 0 || link.shut || all != link.marks) change(link) { it.copy(marks = all, late = it.late + late, shut = false) }
        if (young.isNotEmpty()) { again?.cancel(); again = scope.launch { delay(YOUNG); try { look(asked = false) } catch (_: Failure.NoRoom) { return@launch }; send() } }
        old.size
    }

    /** The person read that messages come late. */
    suspend fun lateRead() = _link.value?.let { link -> change(link) { it.copy(late = 0) } }

    private fun working(): Link? = _link.value?.takeIf { !it.ended }
    private fun Link.wants(sms: Sms) = sms.text.isNotBlank() && bankNames(listOf(sms.sender)).any { it in senders } && !showsCode(sms.text)

    /** [aloud]: the person hears what became of it. */
    private fun waiting(sms: Sms, link: Link, aloud: Boolean) = Waiting(Wallet.newKey(), link.who, link.database, "POST", INGEST,
        body("text" to sms.text.take(4000), "sender" to sms.sender.trim(), "received_at" to sms.at, "alerts" to aloud).toString(), sms.sender.trim(), sms.text, Waiting.SMS, made = sms.at)

    // ── going out ──

    /** Sends what waits, oldest first. True when nothing is left that could go out by itself. */
    suspend fun send(atOnce: Boolean = false): Boolean = sending.withLock {
        var sent = false
        try {
            while (true) {
                val link = working() ?: break
                val text = Waiting.next(_texts.value, now(), atOnce) ?: break
                if (text.old(now())) { replace(text, text.copy(state = Waiting.State.TOO_OLD)); continue }
                val fields = Json.parseToJsonElement(text.body) as JsonObject
                try {
                    val reply = client.send(Caller(link.server, link.key), text.method, text.path, fields, null, slow = true)
                    sent = true
                    replace(text, null)
                    heard(link, text, reply, aloud = (fields["alerts"] as? JsonPrimitive)?.booleanOrNull == true)
                } catch (e: Failure.SignedOut) {
                    ended(link)
                } catch (e: Failure) {
                    if (e is Failure.NoRoom) throw e
                    val after = Waiting.after(text, e, now())
                    replace(text, after)
                    if (after?.state == Waiting.State.WAITING) break
                }
            }
        } catch (_: Failure.NoRoom) { rest = now() + 60_000 }          // it goes out again, and the server knows it
        if (sent) wallet.moved()
        plan()
        working() == null || _texts.value.none { it.state == Waiting.State.WAITING }
    }

    private suspend fun heard(link: Link, text: Waiting, reply: Reply, aloud: Boolean) {
        val answer = try { reply.read<Heard>() } catch (_: Failure.Unreadable) { return }
        if (answer.status != "applied" && answer.status != "pending" || _link.value?.key != link.key) return
        val sentence = answer.summary.removePrefix("WFA: ").replaceFirstChar(Char::uppercase)
        change(link) { it.copy(last = sentence, lastAt = now()) }
        if (!aloud) return
        if (sentence.isNotEmpty()) tell(News.Recorded(sentence, text.title, answer.status == "pending"))
        wallet.reminders.came(link.who, link.database, answer.alerts)
    }

    /** The key doesn't work any more. What waits stays: a new key for the same database sends it. */
    private suspend fun ended(link: Link) {
        if (_link.value?.let { it.key == link.key && !it.ended } != true) return
        // Even when this can't be written down, this run has to stop. The next start finds out again.
        try { change(link) { it.copy(ended = true) } } catch (_: Failure.NoRoom) { _link.update { it?.copy(ended = true) } }
        tell(News.Ended)
    }

    /** While the app is open it tries again by itself; the phone's own scheduler does it when the app is closed. */
    private fun plan() {
        nextTry?.cancel()
        if (working() == null) return
        val next = _texts.value.filter { it.state == Waiting.State.WAITING }.minOfOrNull { it.next } ?: return
        nextTry = scope.launch { delay((maxOf(next, rest) - now()).coerceAtLeast(1000)); send() }
    }

    suspend fun remove(text: Waiting) = replace(text, null)

    suspend fun retry(text: Waiting) {
        replace(text, text.copy(state = Waiting.State.WAITING, made = now(), next = 0, tries = 0, refusal = "", code = ""))
        send(atOnce = true)
    }

    // ── on the phone first, then for everyone to see ──

    private suspend fun write(link: Link?) = writing.withLock {
        withContext(io) { keep.write(NAME, link?.let { Json.encodeToString(it) }) }
        _link.value = link
    }

    /** Nothing happens when [about] isn't the link any more. */
    private suspend fun change(about: Link, next: (Link) -> Link): Unit = writing.withLock {
        val link = next(_link.value?.takeIf { it.key == about.key } ?: return)
        withContext(io) { keep.write(NAME, Json.encodeToString(link)) }
        _link.value = link
    }

    private suspend fun write(text: Waiting?, instead: String) = writing.withLock {
        withContext(io) { if (text == null) keep.remove(instead) else keep.save(text, instead.ifEmpty { text.key }) }
        _texts.value = (_texts.value.filter { it.key != instead } + listOfNotNull(text)).sortedBy { it.made }
    }

    /** Or it was turned off meanwhile, and then the message must not come back. */
    private suspend fun replace(before: Waiting, after: Waiting?) { if (_texts.value.any { it.key == before.key }) write(after, before.key) }

    private suspend fun drop() { nextTry?.cancel(); again?.cancel(); for (text in _texts.value) write(null as Waiting?, text.key) }

    private companion object {
        const val NAME = "bank messages"
        const val INGEST = "/api/bank-sms/ingest"
        const val TOKEN = "/api/bank-sms/token"
        val DEVICE = body("device" to "android")
        const val DAY = 86_400_000L
        const val MONTH = 30 * DAY
        const val YOUNG = 15_000L
    }
}
