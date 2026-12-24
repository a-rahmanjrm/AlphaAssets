package com.alphaassets.core

/** A web address inside the server's answers, "/credit-card?card=4" or "/alerts#buy": the page, what it asks for, and the part of the page. */
data class WebLink(val page: String, val asks: Map<String, String> = emptyMap(), val part: String = "") {
    fun number(name: String): Int? = asks[name]?.toIntOrNull()

    companion object {
        /** Null for anything that doesn't lead to one of the server's own pages. */
        fun read(href: String): WebLink? {
            if (!href.startsWith("/") || href.startsWith("//")) return null
            val (address, part) = href.substringBefore('#') to href.substringAfter('#', "")
            val asks = address.substringAfter('?', "").split('&').filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
            return WebLink(address.substringBefore('?').trim('/'), asks, part)
        }
    }
}
