package com.alphaassets.core

import java.io.File
import kotlin.math.abs
import kotlin.random.Random
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LookTest {
    private fun same(name: String, expected: String, tone: Tone) {
        val e = Tone.of(expected)
        assertTrue("$name: expected $expected, was ${tone.hex}", abs(e.red - tone.red) <= 1 && abs(e.green - tone.green) <= 1 && abs(e.blue - tone.blue) <= 1)
    }

    private fun check(p: Palette, expected: String) {
        val names = expected.trim().split(Regex("\\s+")).chunked(2).associate { it[0] to it[1] }
        for ((name, hex) in names) same(name, hex, when (name) {
            "bg" -> p.bg; "panel" -> p.panel; "up" -> p.up; "line" -> p.line; "rest" -> p.rest; "edge" -> p.edge; "quiet" -> p.quiet; "ink" -> p.ink; "sub" -> p.sub; "word" -> p.word
            "accent" -> p.accent; "on" -> p.onAccent; "mark" -> p.mark; "needs" -> p.needs; "wants" -> p.wants; "plus" -> p.plus; "short" -> p.short; else -> p.cards[name.removePrefix("card").toInt()]
        })
    }

    @Test fun `the three ready sets have the drawn colors`() {
        check(Look("blue").night, "bg #060F1F panel #0E1C30 up #1B2C44 line #26364D rest #405370 ink #F5F7FA sub #A8B5C9 word #ADCDFC accent #FFC04F on #1E1402 mark #74ACFE needs #4F94EE wants #CB8C20 " +
            "card0 #002357 card1 #012D67 card2 #073777 card3 #0F4287 card4 #174D98 card5 #306DC4")
        check(Look("blue").day, "bg #F0F4F9 panel #FFFFFF up #E1E7F0 line #D5DBE4 rest #B4BFCE edge #748195 ink #0D1929 sub #4D596B word #194B91 mark #2A67BD needs #2F6FC8 wants #C27A08 " +
            "card0 #D7E4F8 card1 #C7D9F4 card2 #B7CEF0 card3 #A7C3EC card4 #97B8E8 card5 #0F4EA3")
        check(Look("green").night, "bg #08120D panel #121F19 up #202F28 line #2B3932 rest #45574E ink #F4F8F6 sub #ABB8B1 word #A6D8BF accent #FFD166 on #1C1503 mark #6BBF99 needs #2FA67E wants #C68D1A " +
            "card0 #002F1E card1 #003B26 card2 #02462F card3 #015338 card4 #035F41 card5 #0B7552")
        check(Look("green").day, "bg #F1F4F2 up #E1E8E4 line #D6DDD9 rest #B5C1BB edge #75847C ink #0E1C15 sub #4E5C55 word #0E5B3F mark #207B58 needs #1B8263 wants #B97A0A " +
            "card0 #D2EADD card1 #BFE1D0 card2 #ADD8C2 card3 #9ACFB5 card4 #87C6A7 card5 #005C3E")
        check(Look("mono").night, "bg #0B0B0C accent #FF6B3D card5 #F4F3EF plus #42D77B short #FC4F4E")
        check(Look("mono").day, "plus #05773B short #BE1219")
        assertEquals(Look("blue").night.bg, Look().night.bg)
        assertEquals("an unknown set from a newer server", Look("blue").night.bg, Look("sunset").night.bg)
    }

    /** The website works its colors out in palette.py: both read the same file (tests/palettes.json, made by tests/test_palette.py). */
    @Test fun `the website has the same colors`() {
        val looks = Json.parseToJsonElement(File("../../../tests/palettes.json").readText()).jsonArray.map { it.jsonObject }
        assertTrue(looks.size > 10)
        for (o in looks) {
            val look = Look(o.getValue("set").jsonPrimitive.content, o["colors"]?.jsonArray.orEmpty().map { Tone.of(it.jsonPrimitive.content) })
            for ((time, p) in listOf("night" to look.night, "day" to look.day)) {
                val front = p.skin(p.cards.last())
                val own = mapOf("bg" to p.bg, "panel" to p.panel, "up" to p.up, "line" to p.line, "rest" to p.rest, "edge" to p.edge, "quiet" to p.quiet, "ink" to p.ink, "sub" to p.sub, "word" to p.word,
                    "accent" to p.accent, "on_accent" to p.onAccent, "mark" to p.mark, "needs" to p.needs, "wants" to p.wants, "plus" to p.plus, "short" to p.short,
                    "leather" to p.leather, "leather_low" to p.leatherLow, "leather_sub" to p.onLeatherSub, "leather_plus" to p.leatherPlus, "leather_short" to p.leatherShort, "front_sub" to front.sub, "front_act" to front.act) +
                    p.cards.flatMapIndexed { i, card -> listOf("card$i" to card, "card${i}_ink" to p.skin(card).ink) }
                val site = o.getValue(time).jsonObject
                assertEquals(site.keys, own.keys)
                for ((name, tone) in own) same("$look $time $name", site.getValue(name).jsonPrimitive.content, tone)
            }
        }
    }

    @Test fun `a color survives the way to lightness, strength and hue and back`() {
        for (hex in listOf("#FFC04F", "#306DC4", "#0B7552", "#FFFFFF", "#000000", "#777777", "#FF0000", "#00FF00", "#0000FF")) {
            val (l, c, h) = Tone.of(hex).lch
            same(hex, hex, Tone.lch(l, c, h))
        }
    }

    /** Every text is readable and every button can be seen, whatever someone picks. */
    @Test fun `any two or three colors make a readable app`() {
        val random = Random(20261224)
        val plain = listOf("#000000", "#FFFFFF", "#FFFF00", "#0000FF", "#808080", "#FF0000").map(Tone::of)
        val looks = Look.READY.map { Look(it) } + (1..3000).map { i -> Look(Look.OWN, List(2 + i % 2) { Tone(random.nextInt(0x1000000)) }) } +
            plain.flatMap { a -> plain.flatMap { b -> listOf(Look(Look.OWN, listOf(a, b)), Look(Look.OWN, listOf(a, b, b)), Look(Look.OWN, listOf(a, b, a))) } }
        val broken = sortedMapOf<String, MutableList<String>>()
        for (look in looks) for (p in listOf(look.night, look.day)) {
            val about = "${look.set} ${look.colors.joinToString(" ") { it.hex }} ${if (p.night) "night" else "day"}"
            fun rule(name: String, holds: Boolean, found: String) { if (!holds) broken.getOrPut(name) { mutableListOf() }.add("$about: $found") }
            fun reads(what: String, a: Tone, b: Tone, least: Double) = rule(what, a.contrast(b) >= least, "${a.hex} on ${b.hex} is %.2f".format(a.contrast(b)))
            for ((name, ground) in listOf("page" to p.bg, "panel" to p.panel, "raised" to p.up)) { reads("ink on $name", p.ink, ground, 7.0); reads("sub on $name", p.sub, ground, 4.5); reads("word on $name", p.word, ground, 4.5) }
            for ((name, ground) in listOf("page" to p.bg, "panel" to p.panel)) { reads("left over on $name", p.plus, ground, 4.5); reads("missing on $name", p.short, ground, 4.5) }
            rule("left over is green and missing is red", hueGap(p.plus.lch.hue, 152.0) < 12 && hueGap(p.short.lch.hue, 27.0) < 12 && p.plus.lch.strength > .08 && p.short.lch.strength > .10, "${p.plus.hex} and ${p.short.hex}")
            for (ground in listOf(p.leather, p.leatherLow)) { reads("words on the wallet", p.onLeather, ground, 7.0); reads("small words on the wallet", p.onLeatherSub, ground, 4.5); reads("left over on the wallet", p.leatherPlus, ground, 4.5); reads("missing on the wallet", p.leatherShort, ground, 4.5) }
            reads("words on a button", p.onAccent, p.accent, 4.5)
            reads("needs", p.needs, p.panel, 3.0); reads("wants", p.wants, p.panel, 3.0); reads("mark", p.mark, p.panel, 3.0); reads("quiet", p.quiet, p.panel, 2.9)
            for (skin in List(8) { p.back(it + 1, 8) } + List(3) { p.back(it + 1, 3) } + p.front) {
                reads("card ink", skin.ink, skin.bg, 4.5); reads("card sub", skin.sub, skin.bg, 4.5); reads("card button", skin.ink, skin.act, 4.5)
            }
            if (look.set != Look.OWN) continue
            reads("button on the page", p.accent, p.bg, 1.45); reads("button on a panel", p.accent, p.panel, 1.45)
            val open = p.front.bg.lch; val behind = p.back(1, 5).bg.lch
            rule("the open card stands out", abs(open.light - behind.light) >= .045, "${p.front.bg.hex} before ${p.back(1, 5).bg.hex}")
            rule("needs and wants differ in lightness", abs(p.needs.lch.light - p.wants.lch.light) >= .10, "${p.needs.hex} and ${p.wants.hex}")
        }
        assertEquals(broken.entries.joinToString("\n") { (rule, found) -> "$rule: ${found.size}, first ${found.first()}" }, 0, broken.size)
    }

    @Test fun `few cards use the strong shades, many share them`() {
        val p = Look().night
        assertEquals(p.cards[4], p.back(1, 2).bg)
        assertEquals(p.cards[3], p.back(2, 2).bg)
        assertEquals(p.cards[0], p.back(5, 5).bg)
        assertEquals(p.cards[4], p.back(1, 9).bg)
        assertEquals(p.cards[0], p.back(9, 9).bg)
    }

    @Test fun `the look travels to the server and back`() {
        val own = Look("own", listOf(Tone.of("#306DC4"), Tone.of("#FFC04F")))
        assertEquals(listOf("#306dc4", "#ffc04f"), SavedLook.of(own).colors)
        assertEquals(own, SavedLook.of(own).read())
        assertEquals(Look(), SavedLook("own", listOf("oops", "#ffffff")).read())
    }
}
