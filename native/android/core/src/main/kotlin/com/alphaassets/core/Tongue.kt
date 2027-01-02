package com.alphaassets.core

import java.util.Locale

/** The languages the app speaks. [own]: how each calls itself, for the list to pick from. Figures have the digits 0 to 9 in all of them. */
enum class Tongue(val code: String, val own: String) {
    EN("en", "English"), AR("ar", "العربية"), ES("es", "Español");

    /** It runs from right to left. */
    val rtl: Boolean get() = this == AR
    /** Whose names the days and months have. Arabic is Egypt's: يناير, not كانون الثاني. */
    internal val dates: Locale get() = when (this) { EN -> Locale.ENGLISH; AR -> Locale.forLanguageTag("ar-EG"); ES -> Locale.forLanguageTag("es") }
    val days: Days by lazy { Days(this) }
    /** What a country is called; [code] is its two letters. */
    fun land(code: String): String = Locale("", code).getDisplayCountry(dates)

    companion object {
        fun of(code: String): Tongue? = entries.find { it.code == code }
        /** The one that is spoken now. The app sets it before it writes its first word, and starts its pages anew when it changes. */
        @Volatile var now: Tongue = EN
    }
}
