package com.alphaassets.wfa

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.alphaassets.wfa.design.settle
import com.alphaassets.wfa.screens.Root
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class MainActivity : FragmentActivity() {
    private val app get() = application as WalletApp
    /** Someone may add or remove the phone's screen lock while the app is open. */
    private var canLock by mutableStateOf(false)

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        enableEdgeToEdge()
        window.settle()
        lifecycleScope.launch { app.wallet.settings.map { it.lock }.distinctUntilChanged().collect(::hide) }
        setContent { Root(app.wallet, app.lock, app.scope, canLock) { done -> Lock.ask(this, getString(R.string.app_name), done) } }
    }

    override fun onStart() { super.onStart(); canLock = Lock.possible(this); app.lock.back() }

    override fun onStop() { super.onStop(); if (!isChangingConfigurations) app.lock.away() }

    /** With the lock on, the list of recent apps shows no figures. */
    private fun hide(yes: Boolean) {
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(!yes)
        else if (yes) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
}
