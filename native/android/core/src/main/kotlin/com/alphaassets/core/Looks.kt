package com.alphaassets.core

import java.text.Normalizer
import kotlinx.serialization.Serializable

/** What faces are drawn from: static/shared/faces.json, which the web page reads too. Every shape is a path on a field of 48 by 48. */
@Serializable data class FaceParts(
    val skin: List<String>, val color: List<String>, val scarf: List<String>, val clothes: List<String>, val body: String, val neck: String, val head: String, val ears: String, val eyes: String, val mouth: String, val glasses: String,
    val hair: List<Hair>, val beard: List<Beard>) {
    @Serializable data class Hair(val name: String, val back: String = "", val front: String = "", /** It is a headscarf: [back] and [front] take its color. */ val scarf: Boolean = false)
    @Serializable data class Beard(val name: String, val front: String = "", /** The mouth has to be light on it. */ val light: Boolean = false)
}

/** A drawn face, kept as "d:skin-hair-color-beard-glasses-clothes". The color is the hair's or the headscarf's. */
data class Face(val parts: List<Int>) {
    val code get() = "d:" + parts.joinToString("-")
    fun with(part: Int, to: Int) = Face(parts.mapIndexed { i, n -> if (i == part) to else n })

    /** The shapes to fill, the lowest first, each with its color. */
    fun layers(of: FaceParts): List<Pair<String, String>> {
        val hair = of.hair[parts[HAIR]]
        val beard = of.beard[parts[BEARD]]
        val skin = of.skin[parts[SKIN]]
        val color = (if (hair.scarf) of.scarf else of.color)[parts[COLOR]]
        return listOf(hair.back to color, of.body to of.clothes[parts[CLOTHES]], of.neck to skin, of.neck to "#22000000", (if (hair.scarf) "" else of.ears) to skin, of.head to skin, beard.front to if (hair.scarf) of.color[0] else color,
            of.eyes to "#1F1815", of.mouth to if (beard.light) "#FFF2EA" else "#7B2F2A", hair.front to color, (if (parts[GLASSES] == 1) of.glasses else "") to "#26303D").filter { it.first.isNotEmpty() }
    }

    companion object {
        const val SKIN = 0; const val HAIR = 1; const val COLOR = 2; const val BEARD = 3; const val GLASSES = 4; const val CLOTHES = 5
        val FIRST = Face(listOf(1, 1, 0, 0, 0, 0))
        private val CODE = Regex("d:([0-9])-([0-9])-([0-9])-([0-9])-([0-9])-([0-9])")
        /** How many there are of each part. */
        fun most(of: FaceParts) = listOf(of.skin.size, of.hair.size, minOf(of.color.size, of.scarf.size), of.beard.size, 2, of.clothes.size)
        /** Null when it is no drawn face, or one of parts a newer version has. */
        fun read(code: String?, of: FaceParts): Face? = CODE.matchEntire(code.orEmpty())?.let { m -> Face(m.groupValues.drop(1).map(String::toInt)) }?.takeIf { f -> f.parts.zip(most(of)).all { (n, most) -> n < most } }
        /** A person's own picture, as the web page keeps it. */
        fun picture(face: String?): String? = face?.takeIf { it.startsWith("data:image/") }?.substringAfter(";base64,", "")?.ifEmpty { null }
        /** The most letters a picture may have: a little under what the server takes. */
        const val MOST_LETTERS = 46_000
    }
}

/** One brand, and the [names] it goes by. Its mark is a [path] on a field of 24 by 24 in front of [color], or the app's own icon, a picture: then [store] says where that is from. */
@Serializable data class Brand(val key: String, val name: String, val names: List<String>, val color: String = "#808080", val path: String = "", val store: String = "") {
    /** The mark is dark, because white wouldn't be seen on [color]. */
    val dark: Boolean get() {
        val (r, g, b) = listOf(1, 3, 5).map { color.substring(it, it + 2).toInt(16) / 255.0 }.map { if (it <= .03928) it / 12.92 else Math.pow((it + .055) / 1.055, 2.4) }
        return 1.05 / (.2126 * r + .7152 * g + .0722 * b + .05) < 2.4
    }
}

/** The brands whose marks the app has: static/shared/brands.json. */
@Serializable class Brands(val brands: List<Brand>) {
    private val byName by lazy { brands.flatMap { b -> b.names.map { Name(" ${plain(it)} ", it.startsWith("="), b) } }.sortedByDescending { it.text.length } }

    /** [whole]: it has to be all that is written, because it is an everyday word, too. */
    private class Name(val text: String, val whole: Boolean, val brand: Brand)

    /** The mark of a bill: what the person chose ([icon]), else the brand its name says. Null: its category's. */
    fun of(name: String, icon: String? = ""): Brand? = if (icon == NONE) null else brands.find { it.key == icon } ?: named(name)

    /** The longest name of a brand that is in [text] as whole words. */
    fun named(text: String): Brand? { val t = " ${plain(text)} "; return byName.find { if (it.whole) it.text == t else it.text in t }?.brand }

    fun search(text: String): List<Brand> { val t = plain(text); return if (t.isEmpty()) brands else brands.filter { b -> t in plain(b.name) || b.names.any { t in plain(it) } } }

    companion object {
        /** The category's icon, whatever the name says. */
        const val NONE = "none"
        private val MARKS = Regex("[\\u0300-\\u036f\\u064b-\\u0652\\u0670\\u0640\\u0653-\\u0655]")
        private val OTHER = Regex("[^\\p{L}\\p{N}]+")
        /** Small letters, one form of each Arabic letter, single spaces: the same as the web page's (static/features/looks.js). */
        fun plain(text: String) = Normalizer.normalize(text.lowercase(java.util.Locale.ROOT), Normalizer.Form.NFKD).replace(MARKS, "").replace(Regex("[أإآٱ]"), "ا").replace('ى', 'ي').replace('ة', 'ه').replace(OTHER, " ").trim()
    }
}
