package com.alphaassets.core

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class AddressProblem { EMPTY, NOT_AN_ADDRESS, NEEDS_HTTPS }

/**
 * The server's address as typed: "alpha-pc", "100.64.0.5:5050", "https://money.example.com".
 * Plain http is only for private networks: at home, and Tailscale, which encrypts everything by itself. Everywhere
 * else someone on the way could read the password, so the address has to be https.
 */
object Address {
    private const val PORT = 5050

    fun read(typed: String): Result {
        val text = typed.trim().trimEnd('/')
        if (text.isEmpty()) return Result(problem = AddressProblem.EMPTY)
        val named = "://" in text
        val url = (if (named) text else "http://$text").toHttpUrlOrNull()?.takeIf { it.username.isEmpty() } ?: return Result(problem = AddressProblem.NOT_AN_ADDRESS)
        val near = private(url.host)
        if (named && !url.isHttps && !near) return Result(problem = AddressProblem.NEEDS_HTTPS)
        val ownPort = Regex("^(\\w+://)?(\\[[^]]+]|[^/:]+):\\d+").containsMatchIn(text)
        val done = HttpUrl.Builder().scheme(if (url.isHttps || !near) "https" else "http").host(url.host)
        if (ownPort) done.port(url.port) else if (!url.isHttps && near) done.port(PORT)
        return Result(done.build().toString().trimEnd('/'))
    }

    data class Result(val address: String? = null, val problem: AddressProblem? = null)

    /** Is this an address nobody outside the home or the Tailscale network can be? */
    fun private(host: String): Boolean {
        val name = host.lowercase()
        if (':' in name) return name == "::1" || Regex("^(f[cd]|fe[89ab])[0-9a-f]*:").containsMatchIn(name)
        val n = name.split('.').map { it.toIntOrNull() }
        if (n.size == 4 && n.all { it in 0..255 }) {
            val (a, b) = n.map { it!! }
            return a == 10 || a == 127 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 169 && b == 254) || (a == 100 && b in 64..127)
        }
        return '.' !in name || listOf(".local", ".lan", ".internal", ".home.arpa", ".ts.net").any(name::endsWith)
    }
}
