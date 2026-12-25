package com.alphaassets.wfa

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import com.alphaassets.core.Client
import com.alphaassets.core.Waiting
import com.alphaassets.core.Wallet
import com.alphaassets.wfa.data.CopyWork
import com.alphaassets.wfa.data.HasWallet
import com.alphaassets.wfa.data.LookWork
import com.alphaassets.wfa.data.MorningWork
import com.alphaassets.wfa.data.PhoneKeep
import com.alphaassets.wfa.data.SendWork
import com.alphaassets.wfa.sms.PhoneInbox
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.Locale

/** The app speaks English only so far. So on a phone in another language its digits, plurals and direction stay English too, instead of half of each. This goes once there is a translation. */
fun english(phone: Context) = Configuration().apply { fontScale = 0f; setLocale(Locale.Builder().setLanguage("en").setRegion(phone.resources.configuration.locales[0].country).build()) }

/** Holds the one wallet every screen and every piece of background work shares. */
class WalletApp : Application(), HasWallet {
    /** Outlives the screens, so that closing one never breaks off a change on its way. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    override val wallet: Wallet by lazy { Wallet(PhoneKeep(this), Client(), scope, Dispatchers.IO, device(), PhoneInbox(this), notes::tell) }
    val notes: Notes by lazy { Notes(this) { wallet.settings.value.lock } }
    val lock by lazy { Lock(wallet) }
    val outbox by lazy { Outbox(this, scope) }

    override fun attachBaseContext(base: Context) = super.attachBaseContext(base.createConfigurationContext(english(base)))

    override fun onCreate() {
        super.onCreate()
        scope.launch {
            wallet.load()
            launch { combine(wallet.waiting, wallet.bank.texts, wallet.bank.link) { changes, texts, link -> (if (link?.ended == false) changes + texts else changes).any { it.state == Waiting.State.WAITING } }.distinctUntilChanged().collect { if (it) SendWork.plan(this@WalletApp) } }
            launch { wallet.session.map { it?.database != null }.distinctUntilChanged().collect { if (it) CopyWork.plan(this@WalletApp) else CopyWork.stop(this@WalletApp) } }
            launch { combine(wallet.session, wallet.settings) { session, set -> (session?.database != null && set.billNotes) to (session?.database != null && set.alertNotes) }.distinctUntilChanged().collect { (bills, alerts) ->
                if (bills) MorningWork.plan(this@WalletApp) else MorningWork.stop(this@WalletApp)
                if (alerts) LookWork.plan(this@WalletApp) else LookWork.stop(this@WalletApp)
            } }
            launch { wallet.reminders.watch() }
            launch(Dispatchers.IO) { wallet.session.map { it?.user == null }.distinctUntilChanged().collect { if (it) notes.clear(); outbox.tidy(all = it) } }
        }
        val network = getSystemService(ConnectivityManager::class.java)
        wallet.online(network.activeNetwork != null)
        network.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { scope.launch { wallet.ready.first { it }; wallet.online(true) } }
            override fun onLost(network: Network) = wallet.online(false)
        })
    }

    /** How this phone is called in the list of signed-in devices. */
    private fun device(): String = if (Build.MODEL.startsWith(Build.MANUFACTURER, ignoreCase = true)) Build.MODEL else "${Build.MANUFACTURER.replaceFirstChar(Char::uppercase)} ${Build.MODEL}"
}
