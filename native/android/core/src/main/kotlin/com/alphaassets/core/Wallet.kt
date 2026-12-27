package com.alphaassets.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/** One screen's answer: the last known one at once, then the fresh one. [at] says when it came. */
data class Shown<T>(val value: T? = null, val at: Long = 0, val loading: Boolean = false, val failure: Failure? = null)

/** What the server shows this once: it stays on the screen until the person is done with it, also when the phone is turned meanwhile. It is never written down. */
data class Once(
    /** Recovery codes, to be saved somewhere. */ val codes: List<String> = emptyList(), /** For an account that waits: opens WhatsApp at the owner, to show whose number it is. See [MyPhone.whatsapp]. */ val confirm: String = "", /** Two-step sign-in that is being set up: the key for the authenticator app, and the link that opens one. */ val key: String = "", val link: String = "",
    /** A link with which somebody else sets a new password, and whose account it is for. */ val reset: String = "", val whose: String = "")

/** An answer that says itself when it will never change again. From then on nobody asks for it. */
interface Ends { val over: Boolean }

/** What became of a change that may wait. */
sealed interface Added {
    /** The server has it, and this is what it said. */
    class Sent(val reply: Reply) : Added
    data object Waits : Added
    class NeedsYou(val change: Waiting) : Added
}

/**
 * Everything between the screens and the server: who is signed in, the last answers, the changes that wait, the full copy.
 * It holds no money rules. The server's answers are shown as they are, and what the person did is never lost on the way.
 */
class Wallet(
    private val keep: Keep, private val client: Client, private val scope: CoroutineScope, private val io: CoroutineDispatcher,
    private val device: String, inbox: Inbox = Inbox.None, tell: (News) -> Unit = {}, private val now: () -> Long = System::currentTimeMillis,
) {
    /** The bank's messages on their way from this phone to the server. */
    val bank = BankLine(this, keep, client, inbox, tell, scope, io, now)
    /** What the phone tells by itself: the bills of the day, and what the server noticed. */
    val reminders = Reminders(this, keep, tell, io, now)

    private val _ready = MutableStateFlow(false)
    private val _stuck = MutableStateFlow(false)
    private val _session = MutableStateFlow<Session?>(null)
    private val _settings = MutableStateFlow(Settings())
    private val _gate = MutableStateFlow<Gate?>(null)
    private val _waiting = MutableStateFlow(emptyList<Waiting>())
    private val _unread = MutableStateFlow<Int?>(null)
    private val _offerColors = MutableStateFlow(false)
    private val _changes = MutableStateFlow(0)
    private val _online = MutableStateFlow(true)
    private val _visitors = MutableStateFlow(Visitors())
    private val _once = MutableStateFlow(Once())

    /** False until what the phone keeps has been read. */
    val ready = _ready.asStateFlow()
    /** What the phone keeps can't be read, most likely because its storage is full. Nothing is lost, and [load] tries again. */
    val stuck = _stuck.asStateFlow()
    val session = _session.asStateFlow()
    val settings = _settings.asStateFlow()
    val gate = _gate.asStateFlow()
    /** This person's changes that the server hasn't confirmed, oldest first. */
    val waiting = _waiting.asStateFlow()
    val unread = _unread.asStateFlow()
    /** This person never chose their colors, on any device. The app offers it once. */
    val offerColors = _offerColors.asStateFlow()
    /** Goes up when the figures may have changed: what is on screen loads again. */
    val changes = _changes.asStateFlow()
    val online = _online.asStateFlow()
    /** Who wants something from this person. Looked up on every opening. */
    val visitors = _visitors.asStateFlow()
    val once = _once.asStateFlow()

    private val pages = HashMap<String, Page<*>>()
    private val keys = HashMap<String, Pair<String, Long>>()
    /** What the server said to the changes that [add] is waiting for. */
    private val said = ConcurrentHashMap<String, Reply>()
    private val sending = Mutex()
    private val entering = Mutex()
    private val setting = Mutex()
    private val listing = Mutex()
    private val painting = Mutex()
    private var nextTry: Job? = null
    /** The database and the day [newMonth] asked for last. */
    private var visited = ""
    /** Nothing goes out by itself before this moment: the phone had no room to write down what became of a change. */
    private var rest = 0L

    suspend fun load() {
        // Twice, because Android throws a damaged database away at the first try.
        for (turn in 1..2) try {
            withContext(io) {
                _settings.value = read(SETTINGS) ?: Settings()
                _session.value = read(SESSION)
            }
            listWaiting()
            bank.load()
            if (withContext(io) { keep.emptied }) set { it.copy(emptied = true) }
            if (_session.value?.let { it.user != null && it.database == null } == true) _gate.value = Gate.CHOOSE_DATABASE
            _stuck.value = false; _ready.value = true
            return
        } catch (_: Failure.NoRoom) { /* once more, or it stays shut for now */ }
        _stuck.value = true
    }

    private inline fun <reified T> read(name: String): T? = keep.read(name)?.let { runCatching { OnPhone.decodeFromString<T>(it) }.getOrNull() }

    // Written down first and shown then: what the screen says is what the next start will find.
    private suspend fun save(session: Session?) = entering.withLock { put(session) }
    private suspend fun put(session: Session?) { withContext(io) { keep.write(SESSION, session?.let { Json.encodeToString(it) }) }; _session.value = session }

    /** Changes the sign-in that [s] was read from. Null when it is over: a late answer must not bring it back, nor undo what the person chose meanwhile. */
    private suspend fun renew(s: Session, next: (Session) -> Session): Session? = entering.withLock { _session.value?.takeIf { it.token == s.token }?.let(next)?.also { put(it) } }

    private fun closePages() = synchronized(pages) { pages.clear() }

    suspend fun set(change: (Settings) -> Settings) = setting.withLock {
        val next = change(_settings.value)
        withContext(io) { keep.write(SETTINGS, Json.encodeToString(next)) }
        _settings.value = next
    }

    // ── signing in ──

    /** Is there an AlphaAssets server at this address? */
    suspend fun welcome(server: String): Welcome {
        val welcome: Welcome = client.get(Caller(server), "/api/mobile/welcome").read()
        if (welcome.app != "AlphaAssets") throw Failure.Unreachable()
        return welcome
    }

    /** The password goes to the server and is kept nowhere. A refusal with the code `two_step` asks for the second step. */
    suspend fun signIn(server: String, username: String, password: String, code: String? = null) {
        val name = "$KNOWN$server#${username.trim().lowercase()}"
        val known = withContext(io) { keep.read(name) }
        val answer: SignedIn = try {
            client.send(Caller(server), "POST", "/api/mobile/login", body("username" to username.trim(), "password" to password, "device_name" to device, "known" to known.orEmpty(), "code" to code.orEmpty()), null).read()
        } catch (e: Failure.Refused) { if (e.code == Failure.PENDING) _once.value = Once(confirm = e.answer["whatsapp"].word()); throw e }
        _once.value = Once()
        withContext(io) { keep.write(name, answer.known) }
        val before = _session.value
        val same = before?.server == server && before.user?.username.equals(username.trim(), ignoreCase = true)
        if (before != null && !same) forget()
        set { it.copy(server = server, username = username.trim(), emptied = false) }
        save(if (same) before.copy(token = answer.token) else Session(server, answer.token))
        _gate.value = null
        start()
    }

    /** Who this is, their databases, colors and day. Called on every opening and after a gate. */
    suspend fun start(): Boolean {
        val s = _session.value ?: return false
        val start: Start = try { client.get(Caller(s.server, s.token), "/api/mobile/start").read() } catch (e: Failure) { notice(e, s.token); throw e }
        val today = start.today ?: phoneDay()
        val offer = start.look == null && !_settings.value.lookUnsent
        val here = renew(s) { was ->
            val database = start.workspaces.find { it.id == was.database?.id } ?: start.workspaces.singleOrNull()
            if (was.database != null && database?.id != was.database.id) closePages()
            _offerColors.value = offer
            was.copy(user = start.user, database = database, databases = start.workspaces, twoStep = start.twoStep, codesLeft = start.recoveryCodesLeft, riba = start.ribaView, ribaAsked = start.ribaAsked, phone = start.phone, dayShift = today.toEpochDay() - phoneDay().toEpochDay())
        } ?: return false
        if (_settings.value.lookUnsent) sendLook() else if (_settings.value.look != start.look) set { it.copy(look = start.look) }
        _gate.value = if (here.database == null) Gate.CHOOSE_DATABASE else null
        listWaiting()
        if (_waiting.value.isNotEmpty()) scope.launch { send(atOnce = true) }
        _changes.update { it + 1 }
        scope.launch { lookForVisitors() }
        return true
    }

    suspend fun lookForVisitors() {
        val s = _session.value ?: return
        val here = Caller(s.server, s.token)
        try {
            val invites: List<Invite> = client.get(here, Paths.INVITES).read()
            val people = if (s.user?.runs == true) client.get(here, Paths.USERS).read<List<ServerUser>>().count { it.waits } else 0
            if (_session.value?.token == s.token) _visitors.value = Visitors(invites, people)
        } catch (_: Failure) { /* the next opening asks again */ }
    }

    suspend fun choose(database: Database) {
        val s = _session.value ?: return
        renew(s) { if (it.database?.id != database.id) closePages(); it.copy(database = database) } ?: return
        _gate.value = null
        _changes.update { it + 1 }
    }

    suspend fun newDatabase(name: String) {
        val id = call("POST", "/api/workspaces", body("name" to name.trim()), plain = true).json["id"].word()
        start()
        _session.value?.databases?.find { it.id.toString() == id }?.let { choose(it) }
    }

    /** One of this person's databases gets another name, is left or is deleted, or an invitation to one is answered. Which there are now, and which is open, comes fresh after it. */
    suspend fun changeDatabases(method: String, path: String, body: JsonObject = body()) {
        call(method, path, body, plain = true)
        try { start() } catch (_: Failure) { _changes.update { it + 1 } }          // it is done, and the next opening brings the list
    }

    /** Yes: the database that somebody shares is one of this person's own list from now on. */
    suspend fun answer(invite: Invite, yes: Boolean) {
        changeDatabases("POST", "${Paths.INVITES}/${invite.id}/${if (yes) "accept" else "decline"}")
        _visitors.update { it.copy(invites = it.invites - invite) }
    }

    /** Ends the sign-in on the server when it can be reached, and clears this phone. [keepWaiting]: changes not sent stay for this person. */
    suspend fun signOut(keepWaiting: Boolean) {
        val s = _session.value ?: return
        bank.disconnect()
        try { client.send(Caller(s.server, s.token), "POST", "/api/mobile/logout", body(), null) } catch (_: Failure) { /* the phone forgets the token either way */ }
        // Whoever leaves changes here comes back for them, so their name stays in the form; otherwise nobody's does.
        if (!keepWaiting) dropWaiting()
        forget()
    }

    private suspend fun dropWaiting() { withContext(io) { _waiting.value.forEach { keep.remove(it.key) } }; set { it.copy(username = "") } }

    /** The other devices go first: when the connection breaks off on the way, this phone is still signed in and can go on with it. */
    suspend fun signOutEverywhere(keepWaiting: Boolean) {
        val devices: List<Device> = client.get(Caller(_session.value?.server ?: return, _session.value?.token), Paths.DEVICES).read()
        for (device in devices) if (!device.current) call("DELETE", "${Paths.DEVICES}/${device.id}", body(), plain = true)
        signOut(keepWaiting)
    }

    /** The account and the databases it owns are gone on the server, so nothing of them stays here either. */
    suspend fun deleteAccount(password: String) {
        call("POST", "/api/account/delete", body("password" to password), plain = true)
        dropWaiting()
        forget()
    }

    /** Whether this person sees bank interest as riba: only the wording, and which debt goes first, follow it. */
    suspend fun ribaView(on: Boolean) {
        val s = _session.value ?: return
        call("POST", "/api/account/riba-view", body("enabled" to on), plain = true)
        renew(s) { it.copy(riba = on, ribaAsked = true) }
        _changes.update { it + 1 }
    }

    /** The number this person is found by. [show]: the owner's switch, whether new people see theirs. */
    suspend fun savePhone(number: String, show: Boolean? = null) {
        val s = _session.value ?: return
        val fields = listOfNotNull("phone" to number.trim(), show?.let { "show" to it })
        val phone: MyPhone = call("PUT", "/api/account/phone", body(*fields.toTypedArray()), plain = true).read()
        renew(s) { it.copy(phone = phone) }
        _changes.update { it + 1 }
    }

    /** Whether others can find this person, by their number or their username. */
    suspend fun findable(on: Boolean) {
        val s = _session.value ?: return
        call("PUT", "/api/account/findable", body("on" to on), plain = true)
        renew(s) { it.copy(phone = it.phone?.copy(findable = on)) }
    }

    /** Is somebody here with exactly this username or number? Their username, or null: they aren't, or don't want to be found. */
    suspend fun find(who: String): String? = ((question("/api/people/find", body("who" to who.trim())).json["found"] as? JsonObject)?.get("username")).word().ifEmpty { null }

    /** The app speaks another language from now on. The server's sentences on the pages are still in the old one: they are asked for again. */
    fun speaksAnew() = _changes.update { it + 1 }

    /** Signs out every other device. The server also takes back the keys that send bank messages; this phone gets a new one by itself. */
    suspend fun changePassword(current: String, new: String) = bank.keptThrough { call("POST", "/api/account/password", body("current" to current, "new" to new), plain = true) }

    /** They take the place of the old ones. */
    suspend fun newCodes(password: String) = newCodes(call("POST", "/api/account/recovery-codes", body("password" to password), plain = true)) { it }

    /** They are on the screen before anything else can go wrong. */
    private suspend fun newCodes(reply: Reply, next: (Session) -> Session) {
        val codes = words(reply, "codes")
        _once.value = Once(codes)
        _session.value?.let { s -> renew(s) { next(it).copy(codesLeft = codes.size) } }
    }

    /** The person has the recovery codes somewhere safe. */
    suspend fun codesSaved() {
        _once.value = Once(confirm = _once.value.confirm)
        if (_session.value != null) try { start() } catch (_: Failure) { /* the next opening asks again */ }
    }

    private suspend fun forget() {
        bank.disconnect()
        nextTry?.cancel()
        closePages()
        withContext(io) { keep.forgetAnswers(); keep.saveCopy(null) }
        save(null as Session?)
        set { it.copy(look = null, lookUnsent = false, copiedAt = 0, lastPaidFrom = "", smsAsked = false, billNotes = false, alertNotes = false, notesAsked = false) }
        _waiting.value = emptyList(); _unread.value = null; _offerColors.value = false; _gate.value = null; _visitors.value = Visitors(); _once.value = Once()
    }

    /** The new account's recovery codes are in [once] then. */
    suspend fun signUp(server: String, username: String, password: String, terms: String, phone: String) {
        val reply = client.send(Caller(server), "POST", "/api/mobile/signup", body("username" to username.trim(), "password" to password, "terms" to terms, "phone" to phone.trim()), null)
        _once.value = Once(words(reply, "codes"), reply.json["whatsapp"].word())
    }

    suspend fun forgot(server: String, username: String, code: String, password: String) {
        client.send(Caller(server), "POST", "/api/mobile/forgot", body("username" to username.trim(), "code" to code.trim(), "password" to password), null)
    }

    /** Without a password it only says whose account the link is for. */
    suspend fun reset(server: String, link: String, password: String? = null): String {
        val fields = listOfNotNull("link" to link.trim(), password?.let { "password" to it })
        return client.send(Caller(server), "POST", "/api/mobile/reset", body(*fields.toTypedArray()), null).json["username"].word()
    }

    suspend fun agree(version: String) { call("POST", "/api/mobile/agree", body("terms" to version), plain = true); start() }

    /** The key is in [once] then: it has to last while the person is over in their authenticator app. */
    suspend fun twoStepStart(password: String) { _once.value = call("POST", "/api/account/two-step/start", body("password" to password), plain = true).json.let { Once(key = it["secret"].word(), link = it["link"].word()) } }

    /** Turns it on, with new recovery codes. */
    suspend fun twoStepConfirm(code: String) {
        val reply = call("POST", "/api/account/two-step/confirm", body("code" to code.trim()), plain = true)
        if (_gate.value == Gate.TWO_STEP_SETUP) _gate.value = null
        newCodes(reply) { it.copy(twoStep = it.twoStep.copy(on = true)) }
    }

    /** For somebody who forgot their password. The link is in [once] then, until the person has sent it. */
    suspend fun resetLink(who: ServerUser, password: String) { _once.value = Once(reset = call("POST", "${Paths.USERS}/${who.id}/reset-link", body("password" to password), plain = true).json["url"].word(), whose = who.username) }

    /** The page it was shown on is closed. An open key or link would let anybody go on who holds the phone, so whoever leaves in the middle starts again with their password. Recovery codes stay until they are saved. */
    fun shownOnce() = _once.update { if (it.codes.isEmpty()) Once() else it }

    suspend fun twoStepOff(password: String, code: String) { call("POST", "/api/account/two-step/off", body("password" to password, "code" to code.trim()), plain = true); start() }

    private fun words(reply: Reply, name: String) = (reply.json[name] as? JsonArray).orEmpty().map { it.word() }
    private fun JsonElement?.word() = (this as? JsonPrimitive)?.contentOrNull.orEmpty()

    // ── reading ──

    /** The server's "today" when it was asked last, moved along with the phone's clock. */
    fun today(): LocalDate = phoneDay().plusDays(_session.value?.dayShift ?: 0)
    private fun phoneDay(): LocalDate = Instant.ofEpochMilli(now()).atZone(ZoneId.systemDefault()).toLocalDate()

    inline fun <reified T> page(path: String): Page<T> = page(path) { it.read() }

    @Suppress("UNCHECKED_CAST")
    fun <T> page(path: String, read: (Reply) -> T): Page<T> = synchronized(pages) { pages.getOrPut(path) { Page(path, read) } as Page<T> }

    /** The page was pulled down: what waits goes out first, then these answers are asked for again. */
    suspend fun refresh(paths: List<String>) { send(atOnce = true); paths.forEach { path -> synchronized(pages) { pages[path] }?.refresh() } }

    /** An answer for this moment only, such as what a bank publishes about one kind of account. The phone doesn't keep it. */
    suspend fun ask(path: String): Reply {
        val s = _session.value ?: throw Failure.SignedOut("")
        try { return client.get(Caller(s.server, s.token, s.database?.id), path) } catch (e: Failure) { notice(e, s.token); throw e }
    }

    /** A file from the server, for sharing: a report or a list of the open database. */
    suspend fun file(path: String): ByteArray {
        val s = _session.value ?: throw Failure.SignedOut("")
        try { return client.download(Caller(s.server, s.token, s.database?.id), path) } catch (e: Failure) { notice(e, s.token); throw e }
    }

    /** The same for a question with more to it, such as "can I buy this?". The server records nothing, so no screen has to load again. */
    suspend fun question(path: String, body: JsonObject): Reply = call("POST", path, body)

    inner class Page<T>(val path: String, private val read: (Reply) -> T) {
        private val session = checkNotNull(_session.value)
        private val database = session.database?.id
        /** Where the phone keeps this answer. Null when it is about people or devices: those are asked for each time. */
        private val place = database?.takeIf { PRIVATE.none(path::startsWith) }
        private val state = MutableStateFlow(Shown<T>(loading = true))
        private val one = Mutex()
        private var etag: String? = null
        val shown: StateFlow<Shown<T>> = state.asStateFlow()

        /** Shows what the phone has, then asks the server. */
        suspend fun refresh(): Boolean = one.withLock {
            if (state.value.value == null) known()
            if ((state.value.value as? Ends)?.over == true) { state.update { it.copy(loading = false) }; return@withLock true }
            state.update { it.copy(loading = true) }
            val token = _session.value?.token
            try {
                val reply = client.get(Caller(session.server, token, database), path, etag)
                val value = if (reply.same) state.value.value else withContext(io) { read(reply) }
                if (place != null) withContext(io) {
                    if (_session.value?.who != session.who) return@withContext          // someone else signed in meanwhile
                    keep.save(session.who, place, path, if (reply.same) Kept(keep.answer(session.who, place, path)?.text ?: return@withContext, etag, now()) else Kept(reply.text, reply.etag, now()))
                }
                if (!reply.same) etag = reply.etag
                show(Shown(value, now()))
                true
            } catch (e: Failure) {
                notice(e, token)
                state.update { it.copy(loading = false, failure = e) }
                false
            }
        }

        private suspend fun known() {
            val kept = withContext(io) { keep.answer(session.who, place ?: return@withContext null, path) } ?: return
            val value = try { withContext(io) { read(Reply(kept.text, kept.etag, null)) } } catch (_: Failure.Unreadable) { return }      // kept by an older version of the app
            etag = kept.etag
            show(Shown(value, kept.at, loading = true))
        }

        /** The dashboard says which currency everything is counted in. It has to be known before the first figure is written. */
        private fun show(next: Shown<T>) { (next.value as? Dashboard)?.let { Money.main = it.mainCurrency }; state.value = next }
    }

    /** [token]: whose call it was, since a late answer may be about a sign-in that is over. */
    internal fun notice(e: Failure, token: String?) {
        val gate = e.gate ?: return
        if (token != null && _session.value?.token == token) _gate.value = gate
    }

    // ── changing ──

    /** A change that needs the server now. Tapped again after a lost answer, it goes out with the same key and counts once. */
    suspend fun change(method: String, path: String, body: JsonObject = body(), slow: Boolean = false): Reply = call(method, path, body, slow = slow).also { changed(it) }

    private suspend fun call(method: String, path: String, body: JsonObject, plain: Boolean = false, slow: Boolean = false): Reply {
        val s = _session.value ?: throw Failure.SignedOut("")
        val same = "$method ${s.database?.id} $path $body"
        val key = if (NOT_KEPT.any(path::startsWith)) null else synchronized(keys) { keys.values.removeAll { now() - it.second > 600_000 }; keys.getOrPut(same) { newKey() to now() }.first }
        try {
            return client.send(Caller(s.server, s.token, if (plain) null else s.database?.id), method, path, body, key, slow).also { synchronized(keys) { keys.remove(same) } }
        } catch (e: Failure) {
            if (e is Failure.Refused && !e.later) synchronized(keys) { keys.remove(same) }
            notice(e, s.token)
            throw e
        }
    }

    private fun changed(reply: Reply) {
        reply.unread?.let { _unread.value = it }
        _changes.update { it + 1 }
    }

    fun unread(count: Int) { _unread.value = count }

    /**
     * The person can have every budget item unpaid again on a day of the month. The server does that when somebody comes by, so the app asks once a day.
     * What was ticked on this phone has to be there first: it belongs to the month before. True when the new month just began.
     */
    suspend fun newMonth(): Boolean {
        val database = _session.value?.database?.id ?: return false
        val visit = "$database ${today()}"
        if (visit == visited || !send(atOnce = true)) return false
        val reply = call("POST", "/api/budget/check-auto-reset", body())
        visited = visit
        val began = (reply.json["reset_performed"] as? JsonPrimitive)?.booleanOrNull == true
        if (began) changed(reply)
        return began
    }

    /** The server recorded something that no screen asked for. */
    internal fun moved() = _changes.update { it + 1 }

    /** A simple addition. It is saved on the phone before the first try, so nothing that happens on the way can lose it. */
    suspend fun add(kind: String, method: String, path: String, body: JsonObject, title: String, detail: String = "", category: String = ""): Added {
        val change = made(kind, method, path, body, title, detail, category)
        said[change.key] = NOTHING
        try { write(change, change.key) } catch (e: Failure.NoRoom) { said.remove(change.key); throw e }
        // A server that is slow to answer must not hold up the person: after a moment the change simply waits.
        val sender = scope.launch { send(atOnce = true) }
        withTimeoutOrNull(5000) { sender.join() }
        val reply = said.remove(change.key)!!
        if (reply !== NOTHING) return Added.Sent(reply)
        return _waiting.value.find { it.key == change.key }?.takeIf { it.state != Waiting.State.WAITING }?.let { Added.NeedsYou(it) } ?: Added.Waits
    }

    /** The same from outside the app, such as a tap on a notification: once this returns it is written down, and it goes out by itself. */
    suspend fun leave(kind: String, method: String, path: String, body: JsonObject, title: String, detail: String = ""): Job {
        val change = made(kind, method, path, body, title, detail)
        write(change, change.key)
        return scope.launch { send(atOnce = true) }
    }

    private fun made(kind: String, method: String, path: String, body: JsonObject, title: String, detail: String, category: String = ""): Waiting {
        val s = checkNotNull(_session.value)
        return Waiting(newKey(), s.who, checkNotNull(s.database).id, method, path, body.toString(), title, detail, kind, made = maxOf(now(), (_waiting.value.maxOfOrNull { it.made } ?: 0) + 1), category = category)
    }

    /** Sends what waits, oldest first. True when nothing is left that could go out by itself. */
    suspend fun send(atOnce: Boolean = false): Boolean = sending.withLock {
        var sent = false
        try {
            while (true) {
                val s = _session.value?.takeIf { it.user != null } ?: break
                val change = Waiting.next(_waiting.value.filter { it.who == s.who }, now(), atOnce) ?: break
                if (change.old(now())) { replace(change, change.copy(state = Waiting.State.TOO_OLD)); continue }
                var after: Waiting?
                val failure = try {
                    val reply = client.send(Caller(s.server, s.token, change.database), change.method, change.path, Json.parseToJsonElement(change.body) as JsonObject, change.key, change.kind == Waiting.MESSAGE)
                    after = notRecorded(change, reply)
                    if (after == null) { said.replace(change.key, reply); reply.unread?.let { _unread.value = it }; sent = true; if (change.category.isNotEmpty()) sort(s, change) }
                    null
                } catch (e: Failure) { after = Waiting.after(change, e, now()); e }
                if (failure != null) notice(failure, s.token)
                if (_waiting.value.any { it.key == change.key }) replace(change, after)     // or the person removed it meanwhile
                if (failure != null && after?.state == Waiting.State.WAITING) break       // no answer, busy, or signed out: the rest waits too
            }
        } catch (_: Failure.NoRoom) { rest = now() + 60_000 }      // it stays in the list and goes out again under its key, which counts once
        if (sent) _changes.update { it + 1 }
        plan()
        _waiting.value.none { it.state == Waiting.State.WAITING }
    }

    /** "It may already be there": the server saved nothing and wants to know. */
    private fun notRecorded(change: Waiting, reply: Reply): Waiting? {
        if ((reply.json["recorded"] as? JsonPrimitive)?.booleanOrNull != false) return null
        val same = runCatching { Answers.decodeFromJsonElement(Same.serializer(), reply.json.getValue("same")) }.getOrNull() ?: Same()
        return change.copy(state = Waiting.State.NEEDS_YOU, same = same)
    }

    /** Gives a card purchase the category the person picked. Only a label: when it fails, the server's own guess stays. */
    private suspend fun sort(s: Session, change: Waiting) {
        try {
            val body = Json.parseToJsonElement(change.body) as JsonObject
            val day = body["date"].word()
            val caller = Caller(s.server, s.token, change.database)
            val row = client.get(caller, "/api/spending?month=${day.take(7)}").read<Spending>().items.filter {
                it.refKind == "card_txn" && it.day.toString() == day && it.amount.compareTo(body["amount"].word().toBigDecimal()) == 0 && it.accountId.toString() == body["card_id"].word()
            }.maxByOrNull { it.id ?: 0 } ?: return
            if (row.category != change.category) client.send(caller, "PUT", "/api/spending/${row.id}", body("category" to change.category), "${change.key}-c")
        } catch (_: Failure) { /* the purchase itself is recorded */ }
    }

    /** While the app is open it tries again by itself; the phone's own scheduler does it when the app is closed. */
    private fun plan() {
        nextTry?.cancel()
        val next = _waiting.value.filter { it.state == Waiting.State.WAITING }.minOfOrNull { it.next } ?: return
        if (_gate.value == null) nextTry = scope.launch { delay((maxOf(next, rest) - now()).coerceAtLeast(1000)); send() }
    }

    fun online(yes: Boolean) {
        if (yes == _online.value) return
        _online.value = yes
        if (!yes) return
        scope.launch { if (_waiting.value.isNotEmpty()) send(atOnce = true); _changes.update { it + 1 } }
        scope.launch { if (bank.texts.value.isNotEmpty()) bank.send(atOnce = true) }
    }

    private suspend fun listWaiting() = listing.withLock { _waiting.value = withContext(io) { keep.waiting() }.filter { it.who == _session.value?.who && it.kind != Waiting.SMS }.sortedBy { it.made } }

    /** On the phone first, then in the list everyone sees. */
    private suspend fun write(change: Waiting?, instead: String) = listing.withLock {
        withContext(io) { if (change == null) keep.remove(instead) else keep.save(change, instead) }
        _waiting.value = (_waiting.value.filter { it.key != instead } + listOfNotNull(change)).sortedBy { it.made }
    }

    private suspend fun replace(before: Waiting, after: Waiting?) = write(after, before.key)

    suspend fun remove(change: Waiting) = replace(change, null)

    /** The person says: send it (again). [anyway]: it isn't the one the server found. */
    suspend fun retry(change: Waiting, anyway: Boolean = false) {
        val body = if (anyway) JsonObject((Json.parseToJsonElement(change.body) as JsonObject) + ("anyway" to JsonPrimitive(true))).toString() else change.body
        // An old one may have arrived long ago under its own key; every other one is a new try.
        val key = if (change.state == Waiting.State.TOO_OLD || change.state == Waiting.State.WAITING) change.key else newKey()
        replace(change, change.copy(key = key, body = body, state = Waiting.State.WAITING, made = now(), next = 0, tries = 0, refusal = "", code = "", same = null))
        send(atOnce = true)
    }

    // ── colors and the full copy ──

    /** The app wears it at once. The server hears of it as soon as it can, and nobody has to wait for that. */
    suspend fun choose(look: Look): Job { set { it.copy(look = SavedLook.of(look), lookUnsent = true) }; return scope.launch { sendLook() } }

    /** The offer was read. Who changed nothing keeps the first set, and no other device of theirs asks again. */
    suspend fun colorsDone(): Job? { _offerColors.value = false; return if (_settings.value.look == null) choose(Look()) else null }

    /** One at a time, so that the last choice is also the last one the server hears. */
    private suspend fun sendLook(): Unit = painting.withLock {
        val look = _settings.value.takeIf { it.lookUnsent }?.look ?: return
        val fields = listOfNotNull("set" to look.set, look.colors.takeIf { it.isNotEmpty() }?.let { "colors" to it })
        try { call("PUT", "/api/mobile/look", body(*fields.toTypedArray()), plain = true) } catch (e: Failure) { if (e !is Failure.Refused || e.later) return }
        try { set { if (it.look == look) it.copy(lookUnsent = false) else it } } catch (_: Failure.NoRoom) { /* it is sent once more another time */ }
    }

    /** Brings everything this person has to the phone: the answers the screens need and the server's own file. */
    suspend fun copyNow(paths: List<String>) {
        val s = _session.value ?: return
        val database = s.database?.id ?: return
        try {
            val left = ArrayDeque(paths)
            while (left.isNotEmpty()) {
                val path = left.removeFirst()
                val kept = withContext(io) { keep.answer(s.who, database, path) }
                val reply = try { client.get(Caller(s.server, s.token, database), path, kept?.etag) } catch (e: Failure.Refused) { if (e.later || path in paths && e.status != 404) throw e else continue }      // it was deleted meanwhile, or the server is older than the app
                if (_session.value?.who != s.who) return                       // someone else signed in meanwhile
                val answer = if (reply.same) Kept(kept!!.text, kept.etag, now()) else Kept(reply.text, reply.etag, now())
                withContext(io) { keep.save(s.who, database, path, answer); left += Paths.inside(path, Reply(answer.text, null, null)) }
            }
            val file = client.download(Caller(s.server, s.token), "/api/account/export")
            if (_session.value?.who != s.who) return
            withContext(io) { keep.saveCopy(file) }
            set { it.copy(copiedAt = now()) }
        } catch (e: Failure) { notice(e, s.token); throw e }
    }

    /** The same by itself, once a day. False: it has to be tried again. */
    suspend fun copyAll(paths: List<String>): Boolean = try { copyNow(paths); true } catch (_: Failure) { false }

    suspend fun copy(): ByteArray? = withContext(io) { keep.copy() }

    companion object {
        private const val SESSION = "session"
        private const val SETTINGS = "settings"
        private const val KNOWN = "known "
        /** Passwords and codes go through these calls. The server keeps nothing about them, so there is nothing a key could bring back. */
        private val NOT_KEPT = listOf("/api/account/", "/api/users", "/api/invites", "/api/mobile/", "/api/bank-sms/token")
        private val PRIVATE = NOT_KEPT + "/api/workspaces"
        /** The server hasn't said anything about this change yet. */
        private val NOTHING = Reply("{}", null, null)
        fun newKey(): String = UUID.randomUUID().toString()
    }
}
