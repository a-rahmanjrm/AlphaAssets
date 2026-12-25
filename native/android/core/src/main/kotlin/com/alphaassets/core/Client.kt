package com.alphaassets.core

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Why a call has no good answer. [message] is the server's own sentence, or empty. */
sealed class Failure(message: String) : IOException(message) {
    /** What has to happen before anything else can. It is for the whole app, which opens the page for it, and not for the screen that met it. */
    val gate: Gate? get() = when (this) {
        is SignedOut -> Gate.SIGN_IN_AGAIN
        is Refused -> when (code) { TERMS -> Gate.TERMS; TWO_STEP_SETUP -> Gate.TWO_STEP_SETUP; NO_WORKSPACE -> Gate.CHOOSE_DATABASE; else -> null }
        else -> null
    }

    /** No answer, or one that isn't the server's: a hotel's Wi-Fi, a proxy. Nothing is known about what happened. */
    class Unreachable(cause: Throwable? = null) : Failure("") { init { cause?.let(::initCause) } }

    /** The sign-in ended. */
    class SignedOut(message: String) : Failure(message)

    /** The server answered no. [code] is its short word for the reason, [answer] all it said. */
    class Refused(val status: Int, val code: String, message: String, val answer: JsonObject) : Failure(message) {
        /** The server couldn't, but may be able to later: the change keeps waiting. */
        val later get() = status >= 500 || status == 429 || code == STILL_SAVING
    }

    /** The answer has a shape this app can't read: it needs an update. */
    class Unreadable(cause: Throwable) : Failure("") { init { initCause(cause) } }

    /** This phone couldn't write it down, most likely because its storage is full. Nothing was sent. */
    class NoRoom(cause: Throwable? = null) : Failure("") { init { cause?.let(::initCause) } }

    companion object {
        const val TWO_STEP = "two_step"
        const val TWO_STEP_SETUP = "two_step_setup"
        const val TERMS = "terms"
        const val NO_WORKSPACE = "no_workspace"
        const val STILL_SAVING = "still_saving"
        const val OUTCOME_UNKNOWN = "outcome_unknown"
        const val PENDING = "pending"
    }
}

/** One good answer. [same] means that nothing changed since [etag] was handed out, and [text] is empty. */
class Reply(val text: String, val etag: String?, val unread: Int?, val same: Boolean = false) {
    val json: JsonObject by lazy { Json.parseToJsonElement(text) as JsonObject }

    inline fun <reified T> read(): T = decode { Answers.decodeFromString<T>(text) }

    companion object {
        inline fun <T> decode(read: () -> T): T = try { read() } catch (e: SerializationException) { throw Failure.Unreadable(e) } catch (e: IllegalArgumentException) { throw Failure.Unreadable(e) }
    }
}

/** Who is calling: the server, the sign-in, and the database the call is about. */
data class Caller(val server: String, val token: String? = null, val database: Int? = null)

/** The only way this app talks to the server. It writes nothing to any log and keeps no cookies or cache. */
class Client(http: OkHttpClient = OkHttpClient()) {
    private val http = http.newBuilder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).cache(null).build()
    private val patient = this.http.newBuilder().readTimeout(60, TimeUnit.SECONDS).build()

    suspend fun get(caller: Caller, path: String, etag: String? = null): Reply = call(caller, "GET", path, null, null, etag)

    /** [key] names this one change. Sent again with the same key, the server does it once. */
    suspend fun send(caller: Caller, method: String, path: String, body: JsonObject?, key: String?, slow: Boolean = false): Reply = call(caller, method, path, body, key, null, slow)

    /** A file, as bytes. */
    suspend fun download(caller: Caller, path: String): ByteArray = patient.newCall(request(caller, "GET", path, null, null, null)).answer { answer ->
        val type = answer.header("Content-Type").orEmpty()
        if (answer.isSuccessful && !type.startsWith("application/json") && !type.startsWith("text/html")) bytes(answer) else { read(answer); throw Failure.Unreachable() }
    }

    private suspend fun call(caller: Caller, method: String, path: String, body: JsonObject?, key: String?, etag: String?, slow: Boolean = false): Reply =
        (if (slow) patient else http).newCall(request(caller, method, path, body, key, etag)).answer(::read)

    private fun request(caller: Caller, method: String, path: String, body: JsonObject?, key: String?, etag: String?): Request {
        val url = (caller.server + path).toHttpUrlOrNull()?.takeIf { it.isHttps || Address.private(it.host) } ?: throw Failure.Unreachable()
        val content = if (method == "GET") null else (body ?: JsonObject(emptyMap())).toString().toRequestBody(JSON)
        return Request.Builder().url(url).method(method, content).header("Accept", "application/json").apply {
            if (Tongue.now != Tongue.EN) header("X-Language", Tongue.now.code)
            caller.token?.let { header("Authorization", "Bearer $it") }
            caller.database?.let { header("X-Workspace", it.toString()) }
            key?.let { header("Idempotency-Key", it) }
            etag?.let { header("If-None-Match", it) }
        }.build()
    }

    private fun read(answer: Response): Reply {
        val unread = answer.header("X-Alerts-Unread")?.toIntOrNull()
        if (answer.code == 304) return Reply("", answer.header("ETag"), unread, same = true)
        val text = if (answer.header("Content-Type").orEmpty().startsWith("application/json")) bytes(answer).decodeToString() else throw Failure.Unreachable()
        val json = try { Json.parseToJsonElement(text) } catch (e: SerializationException) { throw Failure.Unreachable(e) }
        if (json is JsonPrimitive) throw Failure.Unreachable()          // the reader takes a bare word for a value, the server never sends one
        if (answer.isSuccessful) return Reply(text, answer.header("ETag"), unread)
        val said = json as? JsonObject ?: throw Failure.Unreachable()
        fun word(name: String) = (said[name] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val (code, sentence) = word("code") to word("error")
        // The sign-in call answers 401 too, for a wrong password: there was no sign-in to lose.
        if (answer.code == 401 && answer.request.header("Authorization") != null) throw Failure.SignedOut(sentence)
        throw Failure.Refused(answer.code, code, sentence, said)
    }

    private fun bytes(answer: Response): ByteArray = try { answer.body.bytes() } catch (e: IOException) { throw Failure.Unreachable(e) }

    /** The body still comes over the network while it is read, so that never happens on the thread that asked: that one draws the screen. */
    private suspend fun <T> Call.answer(read: (Response) -> T): T = withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { waiting ->
            waiting.invokeOnCancellation { cancel() }
            enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) { if (waiting.isActive) waiting.resumeWithException(Failure.Unreachable(e)) }
                override fun onResponse(call: Call, response: Response) = waiting.resume(response) { _, late, _ -> late.close() }
            })
        }.use(read)
    }

    private companion object { val JSON = "application/json; charset=utf-8".toMediaType() }
}
