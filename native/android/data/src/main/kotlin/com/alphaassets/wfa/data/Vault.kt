package com.alphaassets.wfa.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.alphaassets.core.patiently
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Seals everything the app keeps. The data key is random and lies on the phone sealed by a second key that never leaves
 * the Android Keystore, so a copy of the app's files is useless anywhere else.
 */
class Vault(context: Context) {
    private val file = context.getSharedPreferences("vault", Context.MODE_PRIVATE)
    private val random = SecureRandom()

    /** True when there was a data key that can't be opened any more: what it sealed is lost and has to be deleted. */
    var lost = false
        private set

    /** Something was sealed on this phone before. */
    val used: Boolean get() = file.contains(KEY)

    private val key: SecretKey by lazy {
        file.getString(KEY, null)?.let { kept -> opened(kept)?.let { return@lazy SecretKeySpec(it, "AES") }; lost = true }
        val fresh = ByteArray(32).also(random::nextBytes)
        val sealed = patiently(Thread::sleep) { seal(newMaster(), fresh, KEY) } ?: throw IOException("No key store")
        if (!file.edit().putString(KEY, Base64.encodeToString(sealed, Base64.NO_WRAP)).commit()) throw IOException("No room for the key")
        SecretKeySpec(fresh, "AES")
    }

    /** The key store may be busy, or not up yet after the phone's update. Giving up at once would throw away what waits to be sent. */
    private fun opened(kept: String): ByteArray? = patiently(Thread::sleep, { it is AEADBadTagException || it is IllegalArgumentException }) {
        open(master() ?: throw GeneralSecurityException("No key yet"), Base64.decode(kept, Base64.NO_WRAP), KEY)
    }

    private val labels: SecretKey by lazy { SecretKeySpec(mac(key, "labels"), "HmacSHA256") }

    /** A name for a row that says nothing about what it is, and is always the same for the same thing. */
    fun label(name: String): String = Base64.encodeToString(mac(labels, name), Base64.NO_WRAP or Base64.NO_PADDING)

    private fun mac(key: SecretKey, text: String): ByteArray = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key.encoded, "HmacSHA256")); doFinal(text.encodeToByteArray()) }

    /** [about] says what this is. A row put in another one's place doesn't open. */
    fun seal(plain: ByteArray, about: String): ByteArray = seal(key, plain, about)

    /** Null when it can't be opened: it was changed, moved or sealed by a key that is gone. */
    fun open(sealed: ByteArray, about: String): ByteArray? = try { open(key, sealed, about) } catch (_: GeneralSecurityException) { null } catch (_: IllegalArgumentException) { null }

    private fun seal(key: SecretKey, plain: ByteArray, about: String): ByteArray {
        val cipher = Cipher.getInstance(AES)
        cipher.init(Cipher.ENCRYPT_MODE, key)                    // a new random start value every time
        cipher.updateAAD(about.encodeToByteArray())
        return cipher.iv + cipher.doFinal(plain)
    }

    private fun open(key: SecretKey, sealed: ByteArray, about: String): ByteArray {
        val cipher = Cipher.getInstance(AES)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 0, IV))
        cipher.updateAAD(about.encodeToByteArray())
        return cipher.doFinal(sealed, IV, sealed.size - IV)
    }

    private fun master(): SecretKey? = KeyStore.getInstance("AndroidKeyStore").run { load(null); getKey(MASTER, null) as? SecretKey }

    /** Takes the place of the one there was: only for a phone that has nothing sealed, or nothing that still opens. */
    private fun newMaster(): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
        init(KeyGenParameterSpec.Builder(MASTER, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
    }.generateKey()

    private companion object {
        const val AES = "AES/GCM/NoPadding"
        const val IV = 12
        const val KEY = "key"
        const val MASTER = "wallet"
    }
}
