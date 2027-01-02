package com.alphaassets.wfa

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.alphaassets.wfa.design.Drawn
import kotlinx.coroutines.Dispatchers
import com.alphaassets.wfa.design.settle
import com.alphaassets.wfa.screens.Door
import com.alphaassets.wfa.screens.Place
import com.alphaassets.wfa.screens.Root
import com.alphaassets.wfa.screens.Tab
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class MainActivity : FragmentActivity() {
    private val app get() = application as WalletApp
    /** Someone may add or remove the phone's screen lock while the app is open. */
    private var canLock by mutableStateOf(false)
    private val door = Door()
    private val pace = Pace()
    /** When the phone was asked who is holding it, 0 once it answered. */
    private var asked = 0L

    override fun attachBaseContext(base: Context) { super.attachBaseContext(base); applyOverrideConfiguration(Speech.of(base)) }

    override fun onCreate(saved: Bundle?) {
        // An update may have other pages than the ones that were open before it. Then the app starts at the wallet.
        super.onCreate(saved?.takeIf { it.getInt(VERSION) == BuildConfig.VERSION_CODE })
        enableEdgeToEdge()
        window.settle()
        if (saved == null) enter(intent)
        lifecycleScope.launch { app.wallet.settings.map { it.lock }.distinctUntilChanged().collect(::hide) }
        lifecycleScope.launch { app.wallet.settings.map { it.moves != false }.distinctUntilChanged().collect { pace.anyway = it } }
        lifecycleScope.launch(Dispatchers.IO) { Drawn.load(applicationContext) }
        pace.ask(this)
        setContent(window.decorView.createLifecycleAwareWindowRecomposer(pace, lifecycle)) { CompositionLocalProvider(LocalPace provides pace) { Root(app.wallet, app.lock, app.scope, canLock, door, ::unlock) } }
    }

    private fun unlock(done: (Boolean) -> Unit) {
        val now = SystemClock.elapsedRealtime()
        if (asked == 0L) { asked = now; Lock.ask(this, getString(R.string.app_name)) { asked = 0; done(it) } }
        // Nobody can tap here while the phone asks. So it dropped its question without a word, which happens when its own screen breaks off, and only a new start gets another one.
        else if (now - asked > 2000) { finish(); startActivity(Intent(this, javaClass)) }
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putInt(VERSION, BuildConfig.VERSION_CODE) }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); enter(intent) }

    /** A notification leads to the page it is about, once the app is unlocked. */
    private fun enter(intent: Intent) {
        // From the list of recent apps it comes once more with what it was opened with the first time.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val about = intent.data?.schemeSpecificPart.orEmpty()
        when (intent.action) {
            MESSAGES -> { door.newest = true; door.tab = Tab.MESSAGES }
            ALERTS -> door.page = Place.Alerts(about)
            BILL -> { door.bill = about; door.tab = Tab.BILLS }
        }
    }

    override fun onStart() { super.onStart(); pace.ask(this); canLock = Lock.possible(this); app.lock.back() }

    override fun onStop() { super.onStop(); if (!isChangingConfigurations) app.lock.away() }

    /** With the lock on, the list of recent apps shows no figures. */
    private fun hide(yes: Boolean) {
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(!yes)
        else if (yes) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    companion object {
        const val MESSAGES = "com.alphaassets.wfa.MESSAGES"
        const val ALERTS = "com.alphaassets.wfa.ALERTS"
        const val BILL = "com.alphaassets.wfa.BILL"
        private const val VERSION = "version"
    }
}
