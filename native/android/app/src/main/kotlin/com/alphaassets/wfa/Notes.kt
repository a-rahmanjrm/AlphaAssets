package com.alphaassets.wfa

import android.annotation.SuppressLint
import android.app.Activity
import android.app.KeyguardManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.alphaassets.core.Alert
import com.alphaassets.core.Days
import com.alphaassets.core.Due
import com.alphaassets.core.Failure
import com.alphaassets.core.Money
import com.alphaassets.core.News
import com.alphaassets.core.Tongue
import com.alphaassets.core.Wallet
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What the phone says while the app is closed: what became of a bank message, an alert, the bills of the day, or that something stands still until the person opens the app. */
class Notes(private val context: Context, private val locked: () -> Boolean) {
    /**
     * [page]: where a tap leads. [together]: several of them are folded into one with this title. Android would do that by itself, but across the kinds, and then one tap takes away what nobody has read.
     * [lasts]: old news is no news, and then it is only in the app.
     */
    private enum class Kind(val channel: String, val page: String, val together: Int? = null, val lasts: Long = 0) {
        RECORDED(MESSAGES, MainActivity.MESSAGES, R.string.bank_messages, 24 * 3_600_000L),
        WARNING(ALERTS, MainActivity.ALERTS, R.string.alerts),
        /** An alert of another database than the open one. */
        ELSEWHERE(ALERTS, Intent.ACTION_MAIN),
        BILL(BILLS, MainActivity.BILL, R.string.bills),
        SHUT(ALERTS, Intent.ACTION_MAIN),
        ENDED(ALERTS, MainActivity.MESSAGES);
        val tag = name.lowercase()
        val all = "$tag all"
    }

    private val phone = NotificationManagerCompat.from(context)
    /** The app's own words, in the language it speaks at this moment: these notes come from the background, too. */
    private val words: Context get() = Speech.speaking(context)
    private val days get() = Tongue.now.days

    fun tell(news: News) = when (news) {
        is News.Recorded -> { show(Kind.RECORDED, (System.nanoTime() / 1_000_000).toInt(), news.sentence, news.sender); together(Kind.RECORDED) }
        is News.Warning -> {
            val kind = if (news.here) Kind.WARNING else Kind.ELSEWHERE
            for (alert in news.alerts.asReversed()) show(kind, alert.id, alert.title, alert.text, if (alert.href == Alert.ASKED_FOR) door(kind.page, BUY) else door(kind.page))
            together(kind)
        }
        is News.Today -> today(news)
        is News.Left -> { news.alerts?.let { left(Kind.WARNING, it) }; news.bills?.let { bills -> left(Kind.BILL, bills.map { it.hashCode() }.toSet()) } }
        News.Shut -> show(Kind.SHUT, 0, words.getString(R.string.please_open), words.getString(R.string.please_open_text))
        News.Ended -> show(Kind.ENDED, 0, words.getString(R.string.messages_stopped), words.getString(R.string.messages_stopped_text))
    }

    /** The person is looking at the messages themselves. */
    fun seen() { left(Kind.RECORDED, emptySet()); left(Kind.ENDED, emptySet()) }

    /** Nobody is signed in: what is still there was said to somebody who left. */
    fun clear() = phone.cancelAll()

    /** One note for each bill, because each can be paid by itself. The first of the list is on top. */
    private fun today(news: News.Today) {
        for (bill in news.bills.asReversed()) {
            val text = words.getString(R.string.bill_note_text, Money.egp(bill.amount), days.due(bill.due!!)) + if (bill.covered) "" else "\n" + words.getString(R.string.not_covered)
            show(Kind.BILL, bill.key.hashCode(), words.getString(R.string.bill_note, bill.name), text, door(Kind.BILL.page, bill.key)) {
                // It changes the figures. So with the app's own lock on it takes the app, and with the phone's lock on the phone has to be open.
                if (bill.kind == Due.BUDGET && !locked()) addAction(NotificationCompat.Action.Builder(0, words.getString(R.string.i_paid_it), PaidIt.of(context, news.database, bill)).setAuthenticationRequired(true).build())
            }
        }
        together(Kind.BILL)
    }

    /** Takes back what is settled: only [ids] are still open. */
    private fun left(kind: Kind, ids: Set<Int>) {
        val (still, over) = context.getSystemService(NotificationManager::class.java).activeNotifications.filter { it.tag == kind.tag }.partition { it.id in ids }
        for (note in over) phone.cancel(kind.tag, note.id)
        // The one around them goes last: with it the phone would take the others too.
        if (still.isEmpty()) phone.cancel(kind.all, 0)
    }

    private fun show(kind: Kind, id: Int, title: String, text: String, door: PendingIntent = door(kind.page), more: NotificationCompat.Builder.() -> Unit = {}) = post(kind.tag, id, kind, title, text, door) {
        if (kind.together != null) setGroup(kind.tag).setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_SUMMARY)
        more()
    }

    /** The one around all of its kind. It makes the sound, once for however many there are, and isn't seen while there is only one. */
    private fun together(kind: Kind) { if (kind.together != null) post(kind.all, 0, kind, words.getString(kind.together), "", door(kind.page)) { setGroup(kind.tag).setGroupSummary(true).setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_SUMMARY) } }

    @SuppressLint("MissingPermission")          // without it Android simply shows nothing, and the app has it all
    private fun post(tag: String, id: Int, kind: Kind, title: String, text: String, door: PendingIntent, more: NotificationCompat.Builder.() -> Unit) {
        // Making a channel again changes nothing but its name, so the person's own choices stay.
        phone.createNotificationChannelsCompat(listOf(MESSAGES to R.string.bank_messages, ALERTS to R.string.alerts, BILLS to R.string.bills).map { (channel, name) ->
            NotificationChannelCompat.Builder(channel, if (channel == MESSAGES) NotificationManagerCompat.IMPORTANCE_LOW else NotificationManagerCompat.IMPORTANCE_DEFAULT).setName(words.getString(name)).build()
        })
        fun plain() = NotificationCompat.Builder(context, kind.channel).setSmallIcon(R.drawable.note).setColor(context.getColor(R.color.launcher)).setAutoCancel(true).setContentIntent(door)
            .setCategory(if (kind == Kind.RECORDED || kind == Kind.ENDED) NotificationCompat.CATEGORY_STATUS else NotificationCompat.CATEGORY_REMINDER)
        // On a locked screen the phone's own setting decides whether the words are shown or only that there are some.
        val hidden = plain().setContentTitle(words.getString(R.string.note_hidden)).build()
        val (head, body) = listOf(title, text).map(::leftToRight)
        phone.notify(tag, id, plain().setContentTitle(head).setContentText(body).setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(hidden).setTimeoutAfter(kind.lasts).apply(more).build())
    }

    /** Android writes a line from the side of its first letter: an English one may begin with a shop's Arabic name. */
    private fun leftToRight(line: String): String = Money.inOrder(line).let { if (it == line) line else (if (Tongue.now.rtl) "\u200F" else "\u200E") + it }

    /** Opens the app at [page], and there at [about]. Two that differ only in extras would be one to Android. */
    private fun door(page: String, about: String = ""): PendingIntent = PendingIntent.getActivity(context, 0,
        Intent(context, MainActivity::class.java).setAction(page).setData(about.ifEmpty { null }?.let { Uri.fromParts(ABOUT, it, null) }).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
}

private const val MESSAGES = "messages"
private const val ALERTS = "alerts"
private const val BILLS = "bills"
/** "Can I buy it?" is a part of the page with the alerts. */
private const val BUY = "buy"
private const val ABOUT = "about"

/** "I paid it", tapped on the reminder itself. */
class PaidIt : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val name = intent.getStringExtra(NAME) ?: return
        during(context) { wallet ->
            if (ASKS && !opened(context)) return@during
            // When it can't be written down, the reminder stays where it is.
            try { wallet.reminders.paid(intent.getIntExtra(DATABASE, 0), intent.getIntExtra(ID, 0), name, Speech.speaking(context).getString(R.string.marked_paid))?.join() } catch (_: Failure.NoRoom) { }
        }
    }

    /** The phone was asked to open just before this, and may take a moment. */
    private suspend fun opened(context: Context): Boolean {
        val lock = context.getSystemService(KeyguardManager::class.java)
        return withTimeoutOrNull(3000) { while (lock.isDeviceLocked) delay(50); true } == true
    }

    companion object {
        /** Before Android 12 a button does its work on a locked phone too, whatever it says of itself. Only what opens a page has the phone unlocked first. */
        private val ASKS = Build.VERSION.SDK_INT < Build.VERSION_CODES.S
        private const val NAME = "name"
        private const val DATABASE = "database"
        private const val ID = "id"

        fun of(context: Context, database: Int, bill: Due): PendingIntent {
            val says = Intent(context, if (ASKS) Unlocks::class.java else PaidIt::class.java).setData(Uri.fromParts(ABOUT, "$database ${bill.key}", null)).putExtra(NAME, bill.name).putExtra(DATABASE, database).putExtra(ID, bill.id)
            val once = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            return if (ASKS) PendingIntent.getActivity(context, 0, says.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), once) else PendingIntent.getBroadcast(context, 0, says, once)
        }
    }
}

/** A page that nobody sees. It is there so that an older phone asks for its code before "I paid it", and passes the word on. */
class Unlocks : Activity() {
    override fun onCreate(before: Bundle?) {
        super.onCreate(before)
        sendBroadcast(Intent(intent).setClass(this, PaidIt::class.java).setFlags(0))
        finish()
    }
}

/** Android gives a receiver ten seconds. What isn't sent by then is written down and goes out with the next piece of background work. */
fun BroadcastReceiver.during(context: Context, what: suspend (Wallet) -> Unit) {
    val app = context.applicationContext as WalletApp
    val done = goAsync()
    val work = app.scope.launch { app.wallet.ready.first { it }; what(app.wallet) }
    app.scope.launch { try { withTimeoutOrNull(9000) { work.join() } } finally { done.finish() } }
}
