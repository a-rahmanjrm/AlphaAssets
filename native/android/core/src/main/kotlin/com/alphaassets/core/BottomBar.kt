package com.alphaassets.core

/**
 * What stands in the bar at the bottom. The wallet, the + and the menu always do, with the + in the exact middle: the wallet right before
 * it, the menu right after it. Up to [MOST] pages of one's own stand around them, as many before as after.
 */
object BottomBar {
    /** With the wallet, the + and the menu: five buttons. */
    const val MOST = 2

    /** The person's own pages, in their order, without what can't be there. [every]: what a place can hold. */
    fun own(chosen: List<String>, every: List<String>): List<String> = chosen.filter { it in every }.distinct().take(MOST)

    /** What fills the place that an odd number of own pages leaves empty: the page opened last, or the first one that isn't there yet. Null when none is empty. */
    fun filler(own: List<String>, recent: String, every: List<String>): String? =
        if (own.size % 2 == 0) null else recent.takeIf { it in every && it !in own } ?: every.firstOrNull { it !in own }

    /** What stands before the wallet, and what after the menu. */
    fun sides(own: List<String>, recent: String, every: List<String>): Pair<List<String>, List<String>> =
        (own + listOfNotNull(filler(own, recent, every))).let { it.take(it.size / 2) to it.drop(it.size / 2) }
}
