package com.alphaassets.wfa.sms

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Telephony
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.alphaassets.core.Inbox
import com.alphaassets.core.Sms
import com.alphaassets.wfa.during

/** The phone's own list of messages. */
class PhoneInbox(private val context: Context) : Inbox {
    override val open get() = allowed(context)

    override fun read(senders: Set<String>, from: Long): List<Sms>? {
        if (senders.isEmpty()) return emptyList()
        val columns = arrayOf(Telephony.Sms._ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE)
        val which = "${Telephony.Sms.DATE} >= ? AND UPPER(TRIM(${Telephony.Sms.ADDRESS})) IN (${senders.joinToString { "?" }})"
        // The list belongs to another app, and what that one throws must not take this one down.
        return try {
            context.contentResolver.query(Telephony.Sms.Inbox.CONTENT_URI, columns, which, arrayOf("$from", *senders.toTypedArray()), "${Telephony.Sms.DATE} ASC")?.use { rows ->
                buildList { while (rows.moveToNext()) add(Sms(rows.getString(1).orEmpty(), rows.getString(2).orEmpty(), rows.getLong(3), rows.getLong(0))) }
            }
        } catch (_: RuntimeException) { null }
    }

    override fun names(from: Long): List<String> = try {
        context.contentResolver.query(Telephony.Sms.Inbox.CONTENT_URI, arrayOf("DISTINCT ${Telephony.Sms.ADDRESS}"), "${Telephony.Sms.DATE} >= ?", arrayOf("$from"), null)?.use { rows -> buildList { while (rows.moveToNext()) rows.getString(0)?.let(::add) } }.orEmpty()
    } catch (_: RuntimeException) { emptyList() }

    companion object {
        /** Getting a message as it comes, and finding one that was missed. */
        val NEEDED = arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS)

        fun allowed(context: Context) = NEEDED.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

        /**
         * A tablet without a SIM card gets no messages. From Android 13 on there is a feature that says so exactly, but phones may leave it out
         * though they get messages (a Realme 10 with Android 14 does), so a missing one is no "no": then the phone is asked whether it can do SMS.
         */
        @Suppress("DEPRECATION") // its new name is only there from Android 15 on
        fun possible(context: Context): Boolean {
            val phone = context.packageManager
            if (!phone.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)) return false
            return Build.VERSION.SDK_INT < 33 || phone.hasSystemFeature(PackageManager.FEATURE_TELEPHONY_MESSAGING) || context.getSystemService(TelephonyManager::class.java)?.isSmsCapable == true
        }
    }
}

/** A message has come to the phone. The wallet's core decides whether it is from one of the person's banks; every other one is left alone. */
class SmsIn : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val at = System.currentTimeMillis()
        // A long message comes in parts.
        val parts = try { Telephony.Sms.Intents.getMessagesFromIntent(intent) } catch (_: RuntimeException) { return }
        val messages = parts.orEmpty().filterNotNull().groupBy { it.displayOriginatingAddress.orEmpty() }.map { (sender, all) -> Sms(sender, all.joinToString("") { it.displayMessageBody.orEmpty() }, at) }
        if (messages.isEmpty()) return
        during(context) { it.bank.received(messages) }
    }
}
