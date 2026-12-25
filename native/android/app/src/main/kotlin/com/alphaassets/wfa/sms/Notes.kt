package com.alphaassets.wfa.sms

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.alphaassets.core.Money
import com.alphaassets.core.News
import com.alphaassets.wfa.MainActivity
import com.alphaassets.wfa.R

/** What the phone says while the app is closed: a message was recorded, an alert came with it, or the server stopped taking messages. */
class Notes(private val context: Context) {
    private val phone = NotificationManagerCompat.from(context)

    fun tell(news: News) = when (news) {
        // Old news is no news: after a day it is only in the app.
        is News.Recorded -> show(MESSAGES, RECORDED, (System.nanoTime() / 1_000_000).toInt(), news.sentence, news.sender, 24 * 3_600_000L)
        is News.Warning -> show(ALERTS, WARNING, news.alert.id, news.alert.title, news.alert.text)
        News.Ended -> show(ALERTS, ENDED, 0, context.getString(R.string.messages_stopped), context.getString(R.string.messages_stopped_text))
    }

    /** The person is looking at the messages themselves. */
    fun seen() { for (note in context.getSystemService(NotificationManager::class.java).activeNotifications) if (note.tag == RECORDED || note.tag == ENDED) phone.cancel(note.tag, note.id) }

    @SuppressLint("MissingPermission")          // without it Android simply shows nothing, and the app has it all
    private fun show(channel: String, tag: String, id: Int, title: String, text: String, forLong: Long = 0) {
        // Making a channel again changes nothing but its name, so the person's own choices stay.
        phone.createNotificationChannelsCompat(listOf(MESSAGES to R.string.bank_messages, ALERTS to R.string.alerts).map { (id, name) ->
            NotificationChannelCompat.Builder(id, if (id == ALERTS) NotificationManagerCompat.IMPORTANCE_DEFAULT else NotificationManagerCompat.IMPORTANCE_LOW).setName(context.getString(name)).build()
        })
        // On a locked screen the phone's own setting decides whether the words are shown or only that there are some.
        val hidden = plain(channel, tag).setContentTitle(context.getString(R.string.note_hidden)).build()
        val (head, words) = listOf(title, text).map(::leftToRight)
        phone.notify(tag, id, plain(channel, tag).setContentTitle(head).setContentText(words).setStyle(NotificationCompat.BigTextStyle().bigText(words))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(hidden).setTimeoutAfter(forLong).build())
    }

    /** Android writes a line from the side of its first letter: an English one may begin with a shop's Arabic name. */
    private fun leftToRight(line: String): String = Money.inOrder(line).let { if (it == line) line else "\u200E$it" }

    private fun plain(channel: String, tag: String) = NotificationCompat.Builder(context, channel).setSmallIcon(R.drawable.note).setColor(context.getColor(R.color.launcher)).setAutoCancel(true)
        .setCategory(if (tag == WARNING) Notification.CATEGORY_REMINDER else Notification.CATEGORY_STATUS).setContentIntent(door(tag))

    private fun door(tag: String): PendingIntent = PendingIntent.getActivity(context, 0,
        Intent(context, MainActivity::class.java).setAction(if (tag == WARNING) Intent.ACTION_MAIN else MainActivity.MESSAGES).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)

    private companion object {
        const val MESSAGES = "messages"
        const val ALERTS = "alerts"
        const val RECORDED = "recorded"
        const val WARNING = "warning"
        const val ENDED = "ended"
    }
}
