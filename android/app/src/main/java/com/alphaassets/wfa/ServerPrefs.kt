package com.alphaassets.wfa

import android.content.Context
import android.net.Uri
import androidx.core.content.edit

/** Stores the base URL of the AlphaAssets Flask server, e.g. "http://alpha-pc:5050". */
object ServerPrefs {
    private const val FILE = "server"
    private const val KEY_URL = "url"
    private const val DEFAULT_PORT = 5050

    fun get(context: Context): String? =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY_URL, null)

    fun set(context: Context, url: String) =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit { putString(KEY_URL, url) }

    /**
     * Turns user input such as "alpha-pc", "100.64.0.5:5050" or "https://alpha-pc.tail1234.ts.net"
     * into "scheme://host[:port]". A public name such as "app.example.com" gets HTTPS.
     * Plain HTTP without a port gets the Flask default 5050.
     * Returns null when the input has no usable host.
     */
    fun normalize(input: String): String? {
        var text = input.trim()
        if (text.isEmpty()) return null
        if (!text.contains("://")) {
            val public = Regex("""[\w-]+(\.[\w-]+)*\.[A-Za-z]{2,}(/.*)?""").matches(text) && !text.endsWith(".local")
            text = (if (public) "https://" else "http://") + text
        }
        val uri = Uri.parse(text)
        val scheme = uri.scheme?.lowercase()
        val host = uri.host
        if (scheme !in setOf("http", "https") || host.isNullOrBlank()) return null
        val port = when {
            uri.port != -1 -> ":${uri.port}"
            scheme == "http" -> ":$DEFAULT_PORT"
            else -> ""
        }
        return "$scheme://$host$port"
    }
}
