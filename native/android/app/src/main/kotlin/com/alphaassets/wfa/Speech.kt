package com.alphaassets.wfa

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import com.alphaassets.core.Tongue
import java.util.Locale

/** Which language the app speaks: the one picked on this phone, or the phone's own when the app knows it. It has to be known before the first page, so it isn't among the wallet's settings. */
object Speech {
    private const val PICKED = "language"
    private fun kept(context: Context) = context.getSharedPreferences("speech", Context.MODE_PRIVATE)

    /** Null: like the phone. */
    fun picked(context: Context): Tongue? = Tongue.of(kept(context).getString(PICKED, "").orEmpty())
    private fun now(context: Context): Tongue = picked(context) ?: Tongue.of(Resources.getSystem().configuration.locales[0].language) ?: Tongue.EN

    fun pick(context: Context, tongue: Tongue?) {
        kept(context).edit().putString(PICKED, tongue?.code.orEmpty()).apply()
        Tongue.now = now(context)
    }

    /** [context] in that language, for what is written outside of a page. */
    fun speaking(context: Context): Context = context.createConfigurationContext(of(context))

    /** What a context has to be told to speak it, with its direction and plurals. The digits stay 0 to 9. */
    fun of(context: Context): Configuration {
        val tongue = now(context)
        Tongue.now = tongue
        val country = Resources.getSystem().configuration.locales[0].country
        return Configuration().apply { fontScale = 0f; setLocale(Locale.Builder().setLanguage(tongue.code).setRegion(country).setUnicodeLocaleKeyword("nu", "latn").build()) }
    }
}
