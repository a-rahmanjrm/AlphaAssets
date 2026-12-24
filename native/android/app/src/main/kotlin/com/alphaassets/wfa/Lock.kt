package com.alphaassets.wfa

import android.os.SystemClock
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.alphaassets.core.Wallet
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The app's own lock: fingerprint, face or the phone's PIN, on opening and after a few minutes away. */
class Lock(private val wallet: Wallet) {
    private val _closed = MutableStateFlow(true)
    private var left = 0L

    /** Closed until someone opens it. It only matters while the lock is on. */
    val closed = _closed.asStateFlow()

    fun away() { left = SystemClock.elapsedRealtime() }

    fun back() {
        if (left > 0 && SystemClock.elapsedRealtime() - left >= wallet.settings.value.lockAfter * 60_000L) _closed.value = true
        left = 0
    }

    fun open() { _closed.value = false }

    companion object {
        private const val WAYS = BIOMETRIC_WEAK or DEVICE_CREDENTIAL

        /** False on a phone without any screen lock: there is nothing to ask for. */
        fun possible(activity: FragmentActivity) = BiometricManager.from(activity).canAuthenticate(WAYS) == BiometricManager.BIOMETRIC_SUCCESS

        fun ask(activity: FragmentActivity, title: String, done: (Boolean) -> Unit) {
            BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = done(true)
                override fun onAuthenticationError(code: Int, message: CharSequence) = done(false)
            }).authenticate(BiometricPrompt.PromptInfo.Builder().setTitle(title).setAllowedAuthenticators(WAYS).setConfirmationRequired(false).build())
        }
    }
}
