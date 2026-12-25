package com.alphaassets.wfa.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.Page
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades

/** What each ayah says in short, and where to read it. Its own words are never shown here: a font that lacks one of the marks would drop letters. */
private val AYAT = listOf(
    Triple("2:275", R.string.ayah_2_275, "https://quran.com/2/275"), Triple("2:276", R.string.ayah_2_276, "https://quran.com/2/276"), Triple("2:278", R.string.ayah_2_278, "https://quran.com/2/278"),
    Triple("2:279", R.string.ayah_2_279, "https://quran.com/2/279"), Triple("2:280", R.string.ayah_2_280, "https://quran.com/2/280"), Triple("3:130", R.string.ayah_3_130, "https://quran.com/3/130"))
private val RULINGS = listOf(
    Triple(R.string.ruling_academy, R.string.ruling_academy_text, "https://iifa-aifi.org/en/32234.html"),
    Triple(R.string.ruling_azhar, R.string.ruling_azhar_text, "https://www.en.mugtama.com/index.php/islam-and-life/fatwas-and-rulings/item/45347-why-bank-interests-are-worse-than-pre-islamic-usury-2"))
private const val OTHER_VIEW = "https://www.dar-alifta.org/ar/fatwa/details/15661/"

/** What the web app says about interest, word for word. Its sentences come from the team's checked notes: none is ever reworded here. */
@Composable
fun AboutInterest(onBack: () -> Unit) {
    val open = rememberBrowser()
    var sources by rememberSaveable { mutableStateOf(false) }
    Page(stringResource(R.string.about_interest), onBack) {
        Panel(Modifier.fillMaxWidth()) {
            Words(stringResource(R.string.riba_is_haram), 17, 800, line = 25)
            Gap(8)
            Words(stringResource(R.string.riba_quran), 16, 500, line = 24)
            Gap(10)
            Words(stringResource(R.string.riba_way_back), 16, 500, line = 24)
        }
        Points(R.string.riba_harm, R.string.riba_harm_1, R.string.riba_harm_2, R.string.riba_harm_3)
        Points(R.string.riba_out, R.string.riba_out_1, R.string.riba_out_2, R.string.riba_out_3, R.string.riba_out_4, R.string.riba_out_5, R.string.riba_out_6)
        Gap(14)
        Fold(sources, { sources = !sources }, start = null, title = stringResource(R.string.riba_sources), sub = "", figure = "") {
            Column {
                AYAT.forEach { (where, says, link) -> Source(stringResource(says), stringResource(R.string.read_quran, where)) { open(link) } }
                RULINGS.forEach { (whose, says, link) -> Source(stringResource(says), stringResource(whose)) { open(link) } }
                Words(stringResource(R.string.riba_arabic), 16, 500, modifier = Modifier.fillMaxWidth().padding(14.dp, 8.dp), line = 27)
            }
        }
        Words(stringResource(R.string.riba_differs), 15, 500, shades.sub, Modifier.padding(4.dp, 14.dp, 4.dp, 8.dp), line = 22)
        QuietButton(stringResource(R.string.read_it), { open(OTHER_VIEW) }, Modifier.fillMaxWidth(), Icons.page)
        Words(stringResource(R.string.riba_no_fatwas), 15, 500, shades.sub, Modifier.padding(4.dp, 10.dp), line = 22)
        Gap(16)
    }
}

/** A few sentences that belong together, each on its own. */
@Composable
private fun Points(title: Int, vararg points: Int) {
    Title(stringResource(title)); Gap(4)
    Panel(Modifier.fillMaxWidth()) {
        points.forEachIndexed { i, one ->
            Row(Modifier.fillMaxWidth().padding(top = if (i == 0) 0.dp else 10.dp), Arrangement.spacedBy(10.dp)) {
                Box(Modifier.padding(top = 9.dp).size(6.dp).clip(RoundedCornerShape(2.dp)).background(shades.word))
                Words(stringResource(one), 16, 500, modifier = Modifier.weight(1f), line = 24)
            }
        }
    }
}

/** What it says in short, and under it where it can be read in full. */
@Composable
private fun Source(says: String, where: String, onOpen: () -> Unit) = Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onOpen).heightIn(52.dp).padding(14.dp, 8.dp), Arrangement.Center) {
    Words(says, 15, 500, line = 22)
    Words(where, 14, 700, shades.word, line = 20)
}
