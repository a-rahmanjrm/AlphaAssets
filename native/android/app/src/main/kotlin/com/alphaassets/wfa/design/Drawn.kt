package com.alphaassets.wfa.design

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.core.graphics.PathParser
import com.alphaassets.core.BankEntry
import com.alphaassets.core.BankList
import com.alphaassets.core.Brand
import com.alphaassets.core.Brands
import com.alphaassets.core.Face
import com.alphaassets.core.FaceParts
import com.alphaassets.core.OnPhone
import com.alphaassets.core.initials

/** The drawings the web page has, too: parts of faces, and brands' marks. They are read once, when the app opens; until then letters and categories stand in for them. */
object Drawn {
    var faces by mutableStateOf<FaceParts?>(null); private set
    var brands by mutableStateOf<Brands?>(null); private set
    private val paths = HashMap<String, Path>()
    private val pictures = LruCache<String, ImageBitmap>(40)

    var banks by mutableStateOf<BankList?>(null); private set
    private var icons: ((String) -> ImageBitmap)? = null
    private val apps = HashMap<String, ImageBitmap>()
    /** The banks whose picture is here. */
    private var pictured = emptySet<String>()
    private const val APPS = "apps"
    private const val BANKS = "banks"

    /** An app's own icon. Asked for on the main thread only; it is about 5 KB. */
    fun app(brand: Brand): ImageBitmap? = icon("$APPS/${brand.key}")
    /** The same for a bank; nothing where its picture is missing, and then its letters stand there. */
    fun bank(bank: BankEntry): ImageBitmap? = if (bank.picture in pictured) icon("$BANKS/${bank.picture}") else null
    private fun icon(name: String): ImageBitmap? = icons?.let { read -> apps.getOrPut(name) { read(name) } }

    fun load(context: Context) {
        if (brands != null) return
        fun text(name: String) = context.assets.open("$name.json").bufferedReader().use { it.readText() }
        faces = OnPhone.decodeFromString(FaceParts.serializer(), text("faces"))
        // Without its picture an app's bills show their category: the pictures aren't in the repo (data/fetch_app_icons.py).
        val here = context.assets.list(APPS).orEmpty().toSet()
        val all = OnPhone.decodeFromString(Brands.serializer(), text("brands")).brands.filter { it.store.isEmpty() || "${it.key}.webp" in here }
        pictured = context.assets.list(BANKS).orEmpty().map { it.removeSuffix(".webp") }.toSet()
        icons = { name -> context.assets.open("$name.webp").use { BitmapFactory.decodeStream(it) }.asImageBitmap() }
        banks = OnPhone.decodeFromString(BankList.serializer(), text("banks"))
        brands = Brands(all)
    }

    /** Only asked for while drawing, which is always on the same thread. Not Compose's own reader: after a closed shape it goes on from the wrong place on older phones. */
    fun path(d: String) = paths.getOrPut(d) { PathParser.createPathFromPathData(d).asComposePath() }

    fun picture(face: String?): ImageBitmap? = Face.picture(face)?.let { letters ->
        pictures[letters] ?: runCatching { Base64.decode(letters, Base64.DEFAULT).let { BitmapFactory.decodeByteArray(it, 0, it.size) }?.asImageBitmap() }.getOrNull()?.also { pictures.put(letters, it) }
    }
}

private fun color(hex: String) = Color(android.graphics.Color.parseColor(hex))

@Composable
fun DrawnFace(face: Face, modifier: Modifier) {
    val parts = Drawn.faces ?: return
    val layers = remember(face, parts) { face.layers(parts).map { (path, fill) -> path to color(fill) } }
    Canvas(modifier) { scale(size.width / 48f, Offset.Zero) { for ((path, fill) in layers) drawPath(Drawn.path(path), fill) } }
}

/** The face of someone as wide as it may be, or [letters] when there is none. */
@Composable
fun FaceOr(face: String?, modifier: Modifier, letters: @Composable () -> Unit) {
    val parts = Drawn.faces
    val drawn = remember(face, parts) { parts?.let { Face.read(face, it) } }
    val picture = remember(face) { Drawn.picture(face) }
    when {
        drawn != null -> DrawnFace(drawn, modifier)
        picture != null -> Image(picture, null, modifier, contentScale = ContentScale.Crop)
        else -> letters()
    }
}

/** The square next to a name: the face, or the letters the name starts with. */
@Composable
fun Portrait(name: String, face: String?, size: Int = 40) = Box(Modifier.size(size.dp).clip(RoundedCornerShape((size * .34f).dp)).background(shades.up).clearAndSetSemantics { }, Alignment.Center) {
    FaceOr(face, Modifier.size(size.dp)) { Words(initials(name), size * 7 / 20, 800, shades.word) }
}

/** A brand's mark in its own color. */
@Composable
fun BrandMark(brand: Brand, size: Int, faint: Boolean = false) {
    val shape = RoundedCornerShape((size * .3f).dp)
    val alpha = if (faint) .5f else 1f
    if (brand.store.isNotEmpty()) return Drawn.app(brand)?.let { Image(it, null, Modifier.size(size.dp).clip(shape).border(1.dp, Color.Gray.copy(alpha = .35f), shape), alpha = alpha) } ?: Unit
    val fill = remember(brand) { color(brand.color) }
    Box(Modifier.size(size.dp).clip(shape).background(fill.copy(alpha = alpha)).border(1.dp, Color.Gray.copy(alpha = .35f), shape).clearAndSetSemantics { }, Alignment.Center) {
        Canvas(Modifier.size((size * .56f).dp)) { scale(this.size.width / 24f, Offset.Zero) { drawPath(Drawn.path(brand.path), (if (brand.dark) Color(0xFF111111) else Color.White).copy(alpha = alpha)) } }
    }
}
