package com.alphaassets.core

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Faces and brand icons, from the files the web page reads too. */
class LooksTest {
    private fun shared(name: String) = File("../../../static/shared/$name.json").readText()
    private val brands = OnPhone.decodeFromString<Brands>(shared("brands"))
    private val parts = OnPhone.decodeFromString<FaceParts>(shared("faces"))

    @Test fun `a bill finds its brand by its name`() {
        assertEquals("spotify", brands.named("Spotify Family")?.key)
        assertEquals("uber", brands.named("UBER rides")?.key)
        assertEquals("ubereats", brands.named("Uber Eats")?.key)                 // the longer name wins
        assertEquals("netflix", brands.named("نتفليكس")?.key)
        assertEquals("netflix", brands.named("اشتراك نِتفليكس")?.key)
        assertEquals("youtube", brands.named("YouTube Premium")?.key)
        for ((name, key) in listOf("ChatGPT Plus" to "chatgpt", "iCloud+" to "icloud", "Disney+" to "disneyplus", "OSN+" to "osn", "My e&" to "myetisalat", "WE" to "mywe", "Rabbit" to "rabbit", "Ana Vodafone" to "anavodafone", "Vodafone" to "vodafone",
            "WhatsApp Business" to "whatsappbusiness", "Google One" to "googleone", "Google Play" to "googleplay", "App Store" to "appstore", "Flambé" to "flambe", "Chess.com" to "chesscom", "GTA: San Andreas" to "gtasanandreas", "EA SPORTS FC Mobile" to "fcmobile",
            "X" to "x", "طلبات" to "talabat", "شاهد" to "shahid", "فوري" to "fawry")) assertEquals(name, key, brands.named(name)?.key)
        for (none in listOf("", "Rent", "Electricity", "Uberlingen trip", "Groceries", "إيجار", "What we eat", "Rabbit food", "Afternoon", "طلبات البيت", "كريم للوجه")) assertNull(none, brands.named(none))
    }

    @Test fun `what was chosen wins over the name`() {
        assertEquals("netflix", brands.of("Spotify", "netflix")?.key)
        assertNull(brands.of("Spotify", Brands.NONE))
        assertEquals("spotify", brands.of("Spotify", "")?.key)
        assertEquals("spotify", brands.of("Spotify", null)?.key)                 // an older server says nothing
        assertEquals("spotify", brands.of("Spotify", "a brand of later")?.key)
    }

    @Test fun `every name leads to its own brand`() {
        for (b in brands.brands) for (n in b.names) assertEquals(n, b.key, brands.named(n)?.key)
        assertTrue(brands.search("spot").any { it.key == "spotify" })
        assertEquals(brands.brands.size, brands.search(" ").size)
    }

    @Test fun `faces are read and written the same way`() {
        assertEquals("d:1-7-2-0-1-3", Face.read("d:1-7-2-0-1-3", parts)?.code)
        for (none in listOf(null, "", "d:9-0-0-0-0-0", "d:0-0-0-0-2-0", "d:1-1", "data:image/png;base64,AAAA")) assertNull(Face.read(none, parts))
        assertEquals("AAAA", Face.picture("data:image/png;base64,AAAA"))
        assertNull(Face.picture("d:1-1-1-1-1-1"))
        for (i in 0 until 6) for (n in 0 until Face.most(parts)[i]) assertNotNull(Face.read(Face.FIRST.with(i, n).code, parts)?.layers(parts))
        assertTrue(Face.FIRST.with(Face.HAIR, 7).layers(parts).none { it.first == parts.ears })       // a headscarf covers them
    }

    @Test fun `a bill keeps the icon that was chosen`() {
        val budget = Answers.decodeFromString<Budget>(javaClass.getResource("/samples/nour-budget.json")!!.readText())
        val item = budget.items.first().copy(icon = "spotify", isChecked = true)
        assertEquals("spotify", bills(Bills(), budget.copy(items = listOf(item))).single().icon)
    }
}
