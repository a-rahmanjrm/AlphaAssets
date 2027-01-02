package com.alphaassets.wfa.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Brands
import com.alphaassets.core.BudgetItem
import com.alphaassets.core.Due
import com.alphaassets.core.Face
import com.alphaassets.core.Person
import com.alphaassets.core.body
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.BrandMark
import com.alphaassets.wfa.design.Drawn
import com.alphaassets.wfa.design.DrawnFace
import com.alphaassets.wfa.design.Field
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.OneLine
import com.alphaassets.wfa.design.Portrait
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The brand of a bill, when it has one. */
fun brand(bill: Due) = if (bill.kind == Due.BUDGET) Drawn.brands?.of(bill.name, bill.icon) else null
fun brand(item: BudgetItem) = Drawn.brands?.of(item.description, item.icon)

/** What stands before a bill: its brand's mark, or the sign of what it is. Both take the same room. */
@Composable
fun BillMark(bill: Due) = Box(Modifier.size(30.dp), Alignment.Center) { brand(bill)?.let { BrandMark(it, 30, bill.done) } ?: Sign(icon(bill), 22, shades.word) }

@Composable
fun ItemMark(item: BudgetItem) = Box(Modifier.size(28.dp), Alignment.Center) { brand(item)?.let { BrandMark(it, 28, item.isChecked) } ?: Sign(Icons.category(item.category), 20, if (item.isChecked) shades.sub else shades.word) }

/** Draws someone's face, takes a picture for it, or takes it away. */
@Composable
fun FaceSheet(person: Person, onClose: () -> Unit) {
    val wallet = LocalWallet.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val parts = Drawn.faces ?: return
    var code by rememberSaveable { mutableStateOf(person.face.orEmpty().ifEmpty { Face.FIRST.code }) }
    val face = Face.read(code, parts)
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { from ->
        if (from != null) scope.launch { withContext(Dispatchers.IO) { small(context, from) }?.let { code = it } ?: voice.say(res.getString(R.string.face_bad_picture)) }
    }
    fun save(to: String) = doing.go({ wallet.change("PUT", "/api/persons/${person.uid}", body("face" to to)) }) { voice.say(res.getString(R.string.saved)); onClose() }
    Sheet(onClose, stringResource(R.string.face), person.fullName, foot = {
        Gap(10)
        Refusal(doing)
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub)
        MainButton(stringResource(R.string.save), { save(code) }, enabled = online, busy = doing.busy)
    }) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
            Portrait(person.fullName, code, 104)
            Column(Modifier.weight(1f), Arrangement.spacedBy(8.dp)) {
                QuietButton(stringResource(R.string.face_surprise), { code = Face(Face.most(parts).map { (0 until it).random() }).code }, Modifier.fillMaxWidth())
                QuietButton(stringResource(R.string.face_picture), { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, Modifier.fillMaxWidth())
                if (!person.face.isNullOrEmpty()) QuietButton(stringResource(R.string.face_none), { save("") }, Modifier.fillMaxWidth(), enabled = online)
            }
        }
        Words(stringResource(R.string.face_text), 13, 500, shades.sub, Modifier.padding(top = 8.dp), line = 18)
        // With a picture on, every choice starts from the first face again.
        val from = face ?: Face.FIRST
        val hair = listOf(R.string.none, R.string.hair_short, R.string.hair_side, R.string.hair_curly, R.string.hair_long, R.string.hair_bob, R.string.hair_bun, R.string.headscarf)
        val beard = listOf(R.string.none, R.string.mustache, R.string.beard)
        @Composable fun looks(part: Int, title: Int, names: List<Int>) = Row(part, stringResource(title)) {
            names.forEachIndexed { n, name -> Choice(stringResource(name), face?.parts?.get(part) == n, RoundedCornerShape(15.dp), shades.up, { code = from.with(part, n).code }) { DrawnFace(from.with(part, n), Modifier.fillMaxSize()) } }
        }
        @Composable fun colors(part: Int, title: Int, all: List<String>) { val name = stringResource(title); Row(part, name) {
            all.forEachIndexed { n, color -> Choice("$name ${n + 1}", face?.parts?.get(part) == n, CircleShape, Color(android.graphics.Color.parseColor(color)), { code = from.with(part, n).code }) }
        } }
        val scarf = parts.hair[from.parts[Face.HAIR]].scarf
        looks(Face.HAIR, R.string.hair, hair)
        colors(Face.COLOR, if (scarf) R.string.headscarf_color else R.string.hair_color, if (scarf) parts.scarf else parts.color)
        colors(Face.SKIN, R.string.skin, parts.skin)
        looks(Face.BEARD, R.string.beard, beard)
        looks(Face.GLASSES, R.string.glasses, listOf(R.string.none, R.string.glasses))
        colors(Face.CLOTHES, R.string.clothes, parts.clothes)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Row(part: Int, title: String, content: @Composable () -> Unit) = Column {
    Words(title, 13, 600, shades.sub, Modifier.padding(top = if (part == Face.HAIR) 16.dp else 12.dp, bottom = 6.dp), line = 18)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}

@Composable
private fun Choice(says: String, on: Boolean, shape: Shape, fill: Color, onClick: () -> Unit, content: @Composable () -> Unit = {}) = Box(
    Modifier.size(46.dp).then(if (on) Modifier.border(3.dp, shades.accent, shape) else Modifier).clip(shape).selectable(on, role = Role.RadioButton, onClick = onClick).semantics { contentDescription = says }.padding(if (on) 5.dp else 2.dp)
        .clip(shape).background(fill).border(1.dp, Color.Gray.copy(alpha = .25f), shape), Alignment.Center) { content() }

/** The picture at [from] as a square of 160 dots, as the web page makes it. Null when it is none. */
private fun small(context: Context, from: Uri): String? = runCatching {
    val whole = if (Build.VERSION.SDK_INT >= 28) ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, from)) { it, info, _ ->
        it.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        it.setTargetSampleSize((minOf(info.size.width, info.size.height) / 320).coerceAtLeast(1))
    } else {
        fun read(how: BitmapFactory.Options) = context.contentResolver.openInputStream(from)!!.use { BitmapFactory.decodeStream(it, null, how) }
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also(::read)
        read(BitmapFactory.Options().apply { inSampleSize = (minOf(size.outWidth, size.outHeight) / 320).coerceAtLeast(1) })!!
    }
    val side = minOf(whole.width, whole.height)
    val (x, y) = (whole.width - side) / 2 to (whole.height - side) / 2
    listOf(160 to 85, 160 to 60, 96 to 60).firstNotNullOfOrNull { (dots, quality) ->
        val made = Bitmap.createBitmap(dots, dots, Bitmap.Config.ARGB_8888)
        Canvas(made).drawBitmap(whole, Rect(x, y, x + side, y + side), Rect(0, 0, dots, dots), Paint(Paint.FILTER_BITMAP_FLAG))
        val out = ByteArrayOutputStream()
        @Suppress("DEPRECATION") made.compress(if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP, quality, out)
        ("data:image/webp;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)).takeIf { it.length <= Face.MOST_LETTERS }
    }
}.getOrNull()

/** Another icon for a bill: by its [name], its [category]'s, or any brand's. */
@Composable
fun IconSheet(name: String, category: String, now: String, onClose: () -> Unit, onPick: (String) -> Unit) {
    val brands = Drawn.brands ?: return
    val own = remember(name) { brands.named(name) }
    val text = rememberTextFieldState()
    val typed = text.text.toString()
    Sheet(onClose, stringResource(R.string.bill_icon)) {
        Field(text, stringResource(R.string.search_brand), keyboard = KeyboardOptions(imeAction = ImeAction.Search), limit = 40)
        Gap(12)
        val all: List<Triple<String, String, @Composable () -> Unit>> = buildList {
            if (typed.isBlank()) {
                if (own != null) add(Triple("", stringResource(R.string.icon_by_name)) { BrandMark(own, 44) })
                add(Triple(if (own == null) "" else Brands.NONE, stringResource(R.string.icon_category)) { CategoryMark(category) })
            }
            brands.search(typed).forEach { add(Triple(it.key, it.name) { BrandMark(it, 44) }) }
        }
        if (all.isEmpty()) Words(stringResource(R.string.no_brand), 15, 500, shades.sub, Modifier.padding(4.dp), line = 21)
        all.chunked(4).forEach { row ->
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp)) {
                row.forEach { (key, title, mark) ->
                    val on = key == now
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).background(if (on) shades.panel else Color.Transparent).then(if (on) Modifier.border(2.dp, shades.accent, RoundedCornerShape(16.dp)) else Modifier)
                        .selectable(on, role = Role.RadioButton) { onPick(key) }.heightIn(84.dp).padding(4.dp, 8.dp), Arrangement.spacedBy(5.dp), Alignment.CenterHorizontally) {
                        Box(Modifier.size(44.dp), Alignment.Center) { mark() }
                        // One long word gets smaller, it isn't torn in two.
                        if (title.length > 8 && ' ' !in title) OneLine(title, 12, 8, 600, if (on) shades.ink else shades.sub, align = TextAlign.Center)
                        else Words(title, 12, 600, if (on) shades.ink else shades.sub, line = 16, lines = 2, align = TextAlign.Center)
                    }
                }
                repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}
