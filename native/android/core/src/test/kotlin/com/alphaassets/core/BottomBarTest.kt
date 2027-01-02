package com.alphaassets.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BottomBarTest {
    private val every = listOf("BILLS", "MESSAGES", "REPORTS", "SAVINGS", "DEBTS", "LOANS")

    @Test fun `the plus stays in the middle whatever is chosen`() {
        for (n in 0..6) for (recent in every + "" + "GONE") {
            val own = BottomBar.own(every.take(n), every)
            val (before, after) = BottomBar.sides(own, recent, every)
            assertEquals("$n chosen, $recent opened last", before.size, after.size)
            assertEquals((before + after).size, (before + after).distinct().size)
            assertEquals(true, before.size + after.size + 3 <= 5)
        }
    }

    @Test fun `the page opened last fills the empty place`() {
        val own = listOf("BILLS")
        assertEquals(listOf("BILLS") to listOf("DEBTS"), BottomBar.sides(own, "DEBTS", every))
        assertEquals("one that is there already can't", "MESSAGES", BottomBar.filler(own, "BILLS", every))
        assertNull(BottomBar.filler(listOf("BILLS", "MESSAGES"), "DEBTS", every))
        assertEquals(emptyList<String>() to emptyList<String>(), BottomBar.sides(emptyList(), "DEBTS", every))
    }

    @Test fun `what a newer app stored is left out`() {
        assertEquals(listOf("LOANS", "BILLS"), BottomBar.own(listOf("LOANS", "SUNSETS", "BILLS", "LOANS"), every))
        assertEquals("four chosen until 2.11: the first two stay", listOf("BILLS", "MESSAGES"), BottomBar.own(every.take(4), every))
    }
}
