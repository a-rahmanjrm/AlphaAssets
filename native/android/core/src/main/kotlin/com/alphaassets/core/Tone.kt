package com.alphaassets.core

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/** One color, as the screen shows it. Lightness, strength and hue are OKLCH: equal steps look equal. */
@JvmInline
value class Tone(val rgb: Int) {
    val red get() = rgb shr 16 and 255
    val green get() = rgb shr 8 and 255
    val blue get() = rgb and 255
    val hex: String get() = "#%06X".format(rgb)

    /** How bright it is for the contrast rule (WCAG relative luminance). */
    val luminance: Double get() = .2126 * linear(red) + .7152 * linear(green) + .0722 * linear(blue)

    fun contrast(other: Tone): Double {
        val a = luminance; val b = other.luminance
        return (maxOf(a, b) + .05) / (minOf(a, b) + .05)
    }

    /** [part] of this color, the rest of [other]. */
    fun mix(other: Tone, part: Double): Tone = of(red * part + other.red * (1 - part), green * part + other.green * (1 - part), blue * part + other.blue * (1 - part))

    /** Lightness 0 to 1, strength from 0 (gray), hue 0 to 360. */
    val lch: Lch
        get() {
            val r = linear(red); val g = linear(green); val b = linear(blue)
            val l = cbrt(.4122214708 * r + .5363325363 * g + .0514459929 * b)
            val m = cbrt(.2119034982 * r + .6806995451 * g + .1073969566 * b)
            val s = cbrt(.0883024619 * r + .2817188376 * g + .6299787005 * b)
            val a = 1.9779984951 * l - 2.4285922050 * m + .4505937099 * s
            val bb = .0259040371 * l + .7827717662 * m - .8086757660 * s
            return Lch(.2104542553 * l + .7936177850 * m - .0040720468 * s, hypot(a, bb), (atan2(bb, a) * 180 / PI + 360) % 360)
        }

    data class Lch(val light: Double, val strength: Double, val hue: Double)

    companion object {
        val WHITE = Tone(0xFFFFFF)
        val BLACK = Tone(0x000000)

        fun of(hex: String): Tone = Tone(hex.removePrefix("#").toInt(16))

        private fun of(r: Double, g: Double, b: Double): Tone {
            fun part(v: Double) = v.roundToInt().coerceIn(0, 255)
            return Tone(part(r) shl 16 or (part(g) shl 8) or part(b))
        }

        private fun linear(part: Int): Double { val v = part / 255.0; return if (v <= .04045) v / 12.92 else ((v + .055) / 1.055).pow(2.4) }

        /** Strength gives way when a screen can't show the color. */
        fun lch(light: Double, strength: Double, hue: Double): Tone {
            var c = strength
            val turn = hue * PI / 180
            while (true) {
                val a = c * cos(turn); val b = c * sin(turn)
                val l = (light + .3963377774 * a + .2158037573 * b).pow(3)
                val m = (light - .1055613458 * a - .0638541728 * b).pow(3)
                val s = (light - .0894841775 * a - 1.2914855480 * b).pow(3)
                val out = doubleArrayOf(4.0767416621 * l - 3.3077115913 * m + .2309699292 * s, -1.2684380046 * l + 2.6097574011 * m - .3413193965 * s,
                    -.0041960863 * l - .7034186147 * m + 1.7076147010 * s)
                if (out.all { it in -.0005..1.0005 } || c < .002) {
                    fun part(v: Double) = 255 * if (v <= .0031308) 12.92 * v else 1.055 * v.pow(1 / 2.4) - .055
                    return of(part(out[0]), part(out[1]), part(out[2]))
                }
                c *= .97
            }
        }
    }
}
