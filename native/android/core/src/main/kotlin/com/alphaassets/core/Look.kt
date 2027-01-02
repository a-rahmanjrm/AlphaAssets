package com.alphaassets.core

import kotlin.math.abs

/** What a person chose, as the server keeps it: one of the ready sets, or two or three colors of their own. */
data class Look(val set: String = BLUE, val colors: List<Tone> = emptyList()) {
    val night: Palette by lazy { palette(true) }
    val day: Palette by lazy { palette(false) }

    private fun palette(night: Boolean): Palette = when {
        set == OWN && colors.size >= 2 -> own(night, colors[0], colors[1], colors.getOrNull(2))
        set == GREEN -> if (night) night(163.0, .105, GREEN_ACCENT, .018, .50, "#2FA67E", "#C68D1A") else day(163.0, .10, GREEN_ACCENT, .018, .42, "#1B8263", "#B97A0A")
        set == MONO -> if (night) MONO_NIGHT else MONO_DAY
        else -> if (night) night(258.0, .15, BLUE_ACCENT, .036, .54, "#4F94EE", "#CB8C20") else day(258.0, .15, BLUE_ACCENT, .028, .44, "#2F6FC8", "#C27A08")
    }

    companion object {
        const val BLUE = "blue"
        const val GREEN = "green"
        const val MONO = "mono"
        const val OWN = "own"
        val READY = listOf(BLUE, GREEN, MONO)
        private val BLUE_ACCENT = Tone.of("#FFC04F") to Tone.of("#1E1402")
        private val GREEN_ACCENT = Tone.of("#FFD166") to Tone.of("#1C1503")
        private val MONO_ACCENT = Tone.of("#FF6B3D") to Tone.of("#1E0A02")
        private val MONO_NIGHT = Palette(true, tones("#1B1B1D #232326 #2C2C2F #363639 #414145 #F4F3EF"), Tone.of("#121213"), Tone.of("#0B0B0C"), Tone.of("#19191B"), Tone.of("#28282B"),
            Tone.of("#303034"), Tone.of("#505056"), Tone.of("#505056"), Tone.of("#85858B"), Tone.of("#F6F6F4"), Tone.of("#B0B0B4"), Tone.of("#F6F6F4"), MONO_ACCENT.first, MONO_ACCENT.second,
            Tone.of("#F6F6F4"), Tone.of("#8F8F96"), Tone.of("#FF6B3D"))
        private val MONO_DAY = Palette(false, tones("#E9E9E6 #DFDFDC #D4D4D1 #C8C8C4 #BBBBB7 #17171A"), Tone.of("#17171A"), Tone.of("#F4F4F1"), Tone.WHITE, Tone.of("#E9E9E5"),
            Tone.of("#DEDEDA"), Tone.of("#C2C2BD"), Tone.of("#8C8C88"), Tone.of("#8C8C88"), Tone.of("#17171A"), Tone.of("#595A5C"), Tone.of("#17171A"), MONO_ACCENT.first, MONO_ACCENT.second,
            Tone.of("#17171A"), Tone.of("#77777A"), Tone.of("#D2420F"))

        private fun tones(list: String) = list.split(' ').map(Tone::of)

        /** Everything leans on one hue [h]. [c] is how strong the cards are, [nc] how much the grays lean, [front] how light the open card is. */
        private fun night(h: Double, c: Double, accent: Pair<Tone, Tone>, nc: Double, front: Double, needs: String, wants: String) = Palette(
            night = true, cards = (0..4).map { Tone.lch(.27 + .04 * it, c * (.7 + .05 * it), h) } + Tone.lch(front, c, h), darkInk = Tone.of("#101418"),
            bg = Tone.lch(.17, nc, h), panel = Tone.lch(.225, nc * 1.2, h), up = Tone.lch(.29, nc * 1.4, h), line = Tone.lch(.33, nc * 1.3, h),
            rest = Tone.lch(.44, nc * 1.5, h), edge = Tone.lch(.44, nc * 1.5, h), quiet = Tone.lch(.62, nc * 1.3, h), ink = Tone.lch(.975, .005, h), sub = Tone.lch(.77, nc * .9, h),
            word = Tone.lch(.84, minOf(.075, c * .6), h), accent = accent.first, onAccent = accent.second, mark = Tone.lch(.74, c * .95, h), needs = Tone.of(needs), wants = Tone.of(wants))

        private fun day(h: Double, c: Double, accent: Pair<Tone, Tone>, nc: Double, front: Double, needs: String, wants: String) = Palette(
            night = false, cards = (0..4).map { Tone.lch(.915 - .035 * it, .055 * (.55 + .22 * it), h) } + Tone.lch(front, c, h), darkInk = Tone.lch(.21, nc * 1.3, h),
            bg = Tone.lch(.965, nc * .28, h), panel = Tone.WHITE, up = Tone.lch(.925, nc * .5, h), line = Tone.lch(.89, nc * .5, h),
            rest = Tone.lch(.80, nc * .9, h), edge = Tone.lch(.60, nc * 1.2, h), quiet = Tone.lch(.60, nc * 1.2, h), ink = Tone.lch(.21, nc * 1.3, h), sub = Tone.lch(.46, nc * 1.2, h),
            word = Tone.lch(.42, c * .85, h), accent = accent.first, onAccent = accent.second, mark = Tone.lch(.52, c, h), needs = Tone.of(needs), wants = Tone.of(wants))

        /**
         * Two or three colors someone picked, for night or day. The pick decides hue and strength. Its lightness is kept as
         * long as the open card stays the strongest one, the button can be seen, and every text can be read.
         */
        private fun own(night: Boolean, cards: Tone, buttons: Tone, background: Tone?): Palette {
            val (light, picked, h) = cards.lch
            val c = if (picked < .012) 0.0 else picked.coerceAtMost(.19)
            val base = background?.lch
            val bh = if (base != null && base.strength >= .012) base.hue else h
            val nc = when { base != null -> base.strength.coerceAtMost(.05); c == 0.0 -> 0.0; else -> (c * .2).coerceAtMost(.036) }
            val bg = if (night) (base?.light?.takeIf { it < .5 } ?: .17).coerceIn(.12, .25) else (base?.light?.takeIf { it > .5 } ?: .965).coerceIn(.93, .985)
            val soft = if (base != null) (nc * .6).coerceAtMost(.03) else nc * .28
            fun gray(l: Double, lean: Double) = Tone.lch(l, nc * lean, bh)
            val back = (0..4).map { if (night) Tone.lch(bg + .10 + .04 * it, c * (.7 + .05 * it), h) else Tone.lch(bg - .05 - .035 * it, minOf(.055, c * .5) * (.55 + .22 * it), h) }
            val front = if (night) light.coerceIn(bg + .33, .97) else light.coerceIn(.20, .66)
            val page = if (night) gray(bg, 1.0) else Tone.lch(bg, soft, bh)
            val panel = if (night) gray(bg + .055, 1.2) else Tone.WHITE
            val up = if (night) gray(bg + .12, 1.4) else Tone.lch(bg - .04, soft * 1.6, bh)
            val seen = listOf(page, panel, up)
            val accent = buttons.lch.let { b -> clear(Tone.lch(b.light, b.strength, b.hue), listOf(page, panel), if (night) 2.0 else 1.5, night) }
            val wantsHue = accent.lch
            return Palette(
                night, back + Tone.lch(front, c, h), if (night) Tone.of("#101214") else gray(.21, 1.3), page, panel, up,
                line = if (night) gray(bg + .16, 1.3) else Tone.lch(bg - .075, soft * 1.6, bh), rest = if (night) gray(bg + .27, 1.5) else gray(.80, .9),
                edge = if (night) gray(bg + .27, 1.5) else gray(.60, 1.2), quiet = clear(gray(if (night) .62 else .60, 1.2), listOf(panel), 3.0, night),
                ink = if (night) Tone.lch(.975, .005, bh) else gray(.21, 1.3), sub = clear(gray(if (night) .77 else .46, 1.0), seen, 4.6, night),
                word = clear(if (night) Tone.lch(.84, minOf(.075, c * .6), h) else Tone.lch(.42, c * .85, h), seen, 4.6, night), accent = accent, onAccent = over(accent),
                mark = clear(if (night) Tone.lch(.74, c * .95, h) else Tone.lch(.52, c, h), listOf(page, panel), 3.2, night),
                // Told apart by lightness too, for eyes that don't see the difference between the hues.
                needs = clear(Tone.lch(if (night) .64 else .48, c, h), listOf(panel), 3.0, night),
                wants = clear(Tone.lch(if (night) .82 else .645, wantsHue.strength, wantsHue.hue), listOf(panel), 3.0, night))
        }

        /** Moves [tone] away from the grounds it lies on until it can be told apart from all of them. */
        internal fun clear(tone: Tone, grounds: List<Tone>, contrast: Double, night: Boolean): Tone {
            val (l, c, h) = tone.lch
            var light = l
            var out = tone
            while (grounds.any { out.contrast(it) < contrast } && light in .0..1.0) {
                light += if (night) .01 else -.01
                out = Tone.lch(light.coerceIn(.0, 1.0), c, h)
            }
            return out
        }

        /** The words on a filled button: a dark shade of its own color, or white, whichever can be read. */
        private fun over(fill: Tone): Tone {
            val dark = fill.lch.let { Tone.lch(.20, it.strength * .25, it.hue) }
            return listOf(dark, Tone.WHITE, Tone.BLACK).firstOrNull { it.contrast(fill) >= if (it == dark) 5.5 else 4.6 } ?: listOf(Tone.WHITE, Tone.BLACK).maxBy { it.contrast(fill) }
        }
    }
}

/** Every color of the app under a few names. The cards run from the back of the wallet to the open one. */
class Palette(
    val night: Boolean, val cards: List<Tone>, private val darkInk: Tone, val bg: Tone, val panel: Tone, val up: Tone, val line: Tone, val rest: Tone, val edge: Tone, val quiet: Tone,
    val ink: Tone, val sub: Tone, val word: Tone, val accent: Tone, val onAccent: Tone, val mark: Tone, val needs: Tone, val wants: Tone,
) {
    /** The open card: always the strongest one. */
    val front: Skin = skin(cards.last())

    /** What is free to spend, and what is missing: a green and a red in every set, picked or ready. They only underline what the words next to them say. */
    val plus: Tone = Look.clear(if (night) Tone.lch(.78, .18, 152.0) else Tone.lch(.50, .13, 152.0), listOf(bg, panel), 4.6, night)
    val short: Tone = Look.clear(if (night) Tone.lch(.67, .21, 25.0) else Tone.lch(.51, .20, 27.0), listOf(bg, panel), 4.6, night)

    /** The wallet that holds the cards: the color of the open card, as dark as leather, and a darker one for its lower edge. */
    val leather: Tone = cards.last().lch.let { (_, strength, hue) -> Tone.lch(if (night) .285 else .34, strength.coerceAtMost(.10), hue) }
    val leatherLow: Tone = Tone.BLACK.mix(leather, .28)
    /** What is written on it. It is dark by day too, so the figure has its night colors there. */
    val onLeather: Tone = Tone.WHITE
    val onLeatherSub: Tone = Tone.WHITE.mix(leather, .80)
    val leatherPlus: Tone = Look.clear(Tone.lch(.84, .15, 152.0), listOf(leather, leatherLow), 4.6, true)
    val leatherShort: Tone = Look.clear(Tone.lch(.78, .13, 25.0), listOf(leather, leatherLow), 4.6, true)

    /** The card [fromFront] places behind the open one, of [count] behind it. More than five spread evenly over the shades. */
    fun back(fromFront: Int, count: Int): Skin {
        val place = if (count <= 5) 5.0 - fromFront else 4.0 * (count - fromFront) / (count - 1)
        val low = place.toInt().coerceIn(0, 4)
        val more = place - low
        return skin(if (more < .001) cards[low] else cards[(low + 1).coerceAtMost(4)].mix(cards[low], more))
    }

    /** Words, quieter words and buttons on a card, worked out from the card's own color so that they can always be read. */
    fun skin(card: Tone): Skin {
        val ink = when {
            Tone.WHITE.contrast(card) >= 4.6 -> Tone.WHITE
            darkInk.contrast(card) >= 4.6 -> darkInk
            else -> Tone.BLACK
        }
        var part = .78
        while (part < 1 && ink.mix(card, part).contrast(card) < 4.9) part += .02
        val soft = ink.mix(card, .13)
        val act = when {
            ink == Tone.WHITE && card.luminance > .012 -> Tone.BLACK.mix(card, .32)
            ink.contrast(soft) >= 4.6 -> soft
            else -> Tone.WHITE.mix(card, .25)
        }
        return Skin(card, ink, ink.mix(card, part.coerceAtMost(1.0)), act)
    }
}

data class Skin(val bg: Tone, val ink: Tone, val sub: Tone, val act: Tone)

/** Hues are a circle: 350 and 10 are 20 apart. */
fun hueGap(a: Double, b: Double): Double = abs(a - b).let { if (it > 180) 360 - it else it }
