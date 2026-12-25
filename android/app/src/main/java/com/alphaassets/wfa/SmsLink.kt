package com.alphaassets.wfa

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Sends the user's bank SMS from this phone to the server's Bank SMS intake
 * (`/api/bank-sms/ingest`, token auth). Messages wait in a queue in the app's
 * own storage until the server answers, so nothing is lost while offline.
 */
object SmsLink {
    /** Senders read until the server names the user's banks (see [setSenders]). */
    private val DEFAULT_SENDERS = setOf("CIB")

    /** A sender name (2 to 11 characters with a letter) or a short number: never a person's phone number, which is longer. */
    private val SENDER_NAME = Regex("(?=.*[A-Z])[A-Z0-9 ._&+'/@!-]{2,11}|[0-9]{3,6}")
    private const val MAX_SENDERS = 20

    private const val PREFS = "sms_link"
    private const val KEY_TOKEN = "token"
    private const val KEY_SENDERS = "senders"
    private const val KEY_QUEUE = "queue"
    private const val KEY_LAST_SUMMARY = "last_summary"
    private const val KEY_TOKEN_REJECTED = "token_rejected"
    private const val CHANNEL = "bank_sms"
    private const val ALERTS_CHANNEL = "alerts"
    private const val JOB_ID = 4101
    private const val CATCH_UP_DAYS = 30L
    private const val DAY_MS = 24 * 60 * 60 * 1000L

    private val lock = Any()

    /** SMS senders whose messages are sent; everything else is never read. */
    private fun senders(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_SENDERS, null) ?: DEFAULT_SENDERS

    /** Stores the senders of the banks in the user's accounts: a JSON array from the page. */
    fun setSenders(context: Context, json: String) {
        val list = runCatching { JSONArray(json) }.getOrNull() ?: return
        val names = (0 until list.length()).map { list.optString(it).trim().uppercase(Locale.ROOT) }
            .filter { SENDER_NAME.matches(it) }.take(MAX_SENDERS).toSet()
        prefs(context).edit().putStringSet(KEY_SENDERS, names).apply()
    }

    fun isBankSender(context: Context, address: String?) =
        address != null && address.trim().uppercase(Locale.ROOT) in senders(context)

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun token(context: Context): String? = prefs(context).getString(KEY_TOKEN, null)

    fun setToken(context: Context, token: String?) {
        prefs(context).edit().apply {
            if (token.isNullOrBlank()) remove(KEY_TOKEN) else putString(KEY_TOKEN, token)
            remove(KEY_TOKEN_REJECTED)
            if (token.isNullOrBlank()) remove(KEY_QUEUE).remove(KEY_SENDERS)
        }.apply()
    }

    fun canReadSms(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

    /** State for the Bank SMS page, as JSON. */
    fun state(context: Context): String = JSONObject().apply {
        val p = prefs(context)
        put("connected", token(context) != null)
        put("permission", canReadSms(context))
        put("queued", queue(context).length())
        put("lastSummary", p.getString(KEY_LAST_SUMMARY, "") ?: "")
        put("tokenRejected", p.getBoolean(KEY_TOKEN_REJECTED, false))
    }.toString()

    // ── queue ──

    private fun queue(context: Context): JSONArray =
        runCatching { JSONArray(prefs(context).getString(KEY_QUEUE, "[]")) }.getOrDefault(JSONArray())

    private fun saveQueue(context: Context, queue: JSONArray) =
        prefs(context).edit().putString(KEY_QUEUE, queue.toString()).commit()

    /** Adds messages (text, arrival time in epoch ms) to the queue, oldest first. */
    fun enqueue(context: Context, messages: List<Pair<String, Long>>) {
        if (messages.isEmpty()) return
        synchronized(lock) {
            val q = queue(context)
            messages.forEach { (text, at) -> q.put(JSONObject().put("text", text).put("at", at)) }
            saveQueue(context, q)
        }
    }

    /**
     * Sends everything in the queue, oldest first. Stops at the first message
     * the server can't take now; a background job tries again once there is a
     * network. Returns how many were sent. Call it off the main thread.
     */
    fun flush(context: Context, notify: Boolean = true): Int = synchronized(lock) {
        val token = token(context) ?: return 0
        val server = ServerPrefs.get(context) ?: return 0
        var q = queue(context)
        var sent = 0
        while (q.length() > 0) {
            val item = q.getJSONObject(0)
            when (val r = post(server, token, item.getString("text"), item.getLong("at"), notify)) {
                is Result.Done -> {
                    sent++
                    q = JSONArray().also { rest -> for (i in 1 until q.length()) rest.put(q.get(i)) }
                    saveQueue(context, q)
                    prefs(context).edit().putString(KEY_LAST_SUMMARY, r.summary).apply()
                    if (notify && r.summary.isNotBlank()) notifyUser(context, r.summary)
                    r.alerts.forEach { (title, text) -> notifyAlert(context, title, text) }
                }
                Result.Rejected -> {
                    if (!prefs(context).getBoolean(KEY_TOKEN_REJECTED, false)) {
                        prefs(context).edit().putBoolean(KEY_TOKEN_REJECTED, true).apply()
                        notifyUser(context, context.getString(R.string.sms_token_rejected))
                    }
                    break   // keep the queue: a new link sends it
                }
                Result.Later -> {
                    scheduleRetry(context)
                    break
                }
            }
        }
        sent
    }

    fun queuedCount(context: Context) = queue(context).length()

    private sealed class Result {
        data class Done(val summary: String, val alerts: List<Pair<String, String>> = emptyList()) : Result()
        object Rejected : Result()
        object Later : Result()
    }

    /** [wantAlerts]: ask for new alerts (a limit passed, a bill due) in the answer. The server
     *  counts the ones it sends as shown, so a silent catch-up doesn't ask. */
    private fun post(server: String, token: String, text: String, at: Long, wantAlerts: Boolean): Result {
        val body = JSONObject().put("text", text).put("received_at", at).put("alerts", wantAlerts)
            .toString().toByteArray()
        return try {
            val conn = URL("$server/api/bank-sms/ingest").openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "POST"
                conn.connectTimeout = 10_000
                conn.readTimeout = 20_000
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("Authorization", "Bearer $token")
                conn.outputStream.use { it.write(body) }
                val code = conn.responseCode
                val stream = if (code < 400) conn.inputStream else conn.errorStream
                val reply = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                when {
                    code == 401 -> Result.Rejected
                    code in 200..299 -> {
                        val answer = runCatching { JSONObject(reply) }.getOrNull()
                        val alerts = answer?.optJSONArray("alerts")
                        Result.Done(
                            answer?.optString("summary").orEmpty(),
                            (0 until (alerts?.length() ?: 0)).mapNotNull { alerts?.optJSONObject(it) }
                                .map { it.optString("title") to it.optString("text") }
                                .filter { it.first.isNotBlank() },
                        )
                    }
                    code in 400..499 -> Result.Done("")   // the server won't ever take it (e.g. empty text): drop it
                    else -> Result.Later
                }
            } finally {
                conn.disconnect()
            }
        } catch (_: IOException) {
            Result.Later
        }
    }

    private fun scheduleRetry(context: Context) {
        val job = JobInfo.Builder(JOB_ID, ComponentName(context, SmsSendJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setBackoffCriteria(60_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
            .setPersisted(true)
            .build()
        context.getSystemService(JobScheduler::class.java).schedule(job)
    }

    // ── catch-up from the inbox ──

    /**
     * Queues the bank messages in the inbox that came after [since] (the server's
     * newest SMS, "YYYY-MM-DD HH:MM", local time; blank = the last 30 days),
     * then sends them. Returns JSON {found, sent, queued} or {error}.
     */
    fun catchUp(context: Context, since: String): String {
        if (token(context) == null) return JSONObject().put("error", "Tap Start first").toString()
        if (!canReadSms(context)) return JSONObject().put("error", "Allow SMS access first").toString()
        val floor = System.currentTimeMillis() - CATCH_UP_DAYS * DAY_MS
        val after = runCatching {
            // The newest stored SMS is from that minute; start at the next one.
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).parse(since.take(16))!!.time + 60_000
        }.getOrNull()
        val start = maxOf(after ?: floor, floor)
        val found = mutableListOf<Pair<String, Long>>()
        context.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
            "${Telephony.Sms.DATE} >= ?",
            arrayOf(start.toString()),
            "${Telephony.Sms.DATE} ASC",
        )?.use { c ->
            while (c.moveToNext()) {
                val body = c.getString(1)
                if (isBankSender(context, c.getString(0)) && !body.isNullOrBlank()) found += body to c.getLong(2)
            }
        }
        enqueue(context, found)
        val sent = flush(context, notify = false)
        return JSONObject().put("found", found.size).put("sent", sent).put("queued", queuedCount(context)).toString()
    }

    // ── notifications ──

    private fun notifyUser(context: Context, text: String) = show(
        context, CHANNEL, R.string.sms_channel, NotificationManager.IMPORTANCE_LOW,
        context.getString(R.string.sms_channel), text, "bank-sms",
    )

    private fun notifyAlert(context: Context, title: String, text: String) = show(
        context, ALERTS_CHANNEL, R.string.alerts_channel, NotificationManager.IMPORTANCE_DEFAULT,
        title, text, "alerts",
    )

    /** [page] is the page a tap opens (see MainActivity.pageFromNote). */
    private fun show(
        context: Context, channel: String, channelName: Int, importance: Int,
        title: String, text: String, page: String,
    ) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val manager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && manager.getNotificationChannel(channel) == null) {
            manager.createNotificationChannel(
                NotificationChannel(channel, context.getString(channelName), importance)
            )
        }
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).setData(Uri.parse("alphaassets://$page"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val note = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_stat_sms)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify((title + text).hashCode(), note) }
    }
}
