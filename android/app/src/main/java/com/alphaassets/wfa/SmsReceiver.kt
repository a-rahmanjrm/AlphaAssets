package com.alphaassets.wfa

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony

/** Picks up each incoming SMS from the user's banks and sends it to the server (see [SmsLink]). */
class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        if (SmsLink.token(context) == null) return
        val at = System.currentTimeMillis()
        // A long SMS arrives in parts; join each sender's parts in order.
        val texts = Telephony.Sms.Intents.getMessagesFromIntent(intent)
            .orEmpty()
            .filterNotNull()
            .filter { SmsLink.isBankSender(context, it.originatingAddress) }
            .groupBy { it.originatingAddress }
            .values
            .map { parts -> parts.joinToString("") { it.messageBody.orEmpty() } }
            .filter { it.isNotBlank() }
        if (texts.isEmpty()) return
        val done = goAsync()
        Thread {
            try {
                SmsLink.enqueue(context, texts.map { it to at })
                SmsLink.flush(context)
            } finally {
                done.finish()
            }
        }.start()
    }
}
