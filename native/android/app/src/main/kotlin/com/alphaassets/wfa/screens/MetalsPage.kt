package com.alphaassets.wfa.screens

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Asset
import com.alphaassets.core.Days
import com.alphaassets.core.Metals
import com.alphaassets.core.Money
import com.alphaassets.core.Paths
import com.alphaassets.core.body
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Beside
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades
import java.time.Instant
import java.time.ZoneId

/** Gold is counted in karats, silver in parts of a thousand. */
@Composable
fun purity(metal: String, key: String): String = if (metal == Metals.GOLD) stringResource(R.string.karat, key) else key

@Composable
private fun nameOf(metal: String) = stringResource(if (metal == Metals.GOLD) R.string.gold else R.string.silver)

/** What gold and silver cost today, and what the person's own is worth. */
@Composable
fun MetalsPage(onBack: () -> Unit) {
    val wallet = LocalWallet.current
    val go = LocalGo.current
    val voice = LocalVoice.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val shown = known<Metals>(Paths.METALS)
    val add = stringResource(R.string.add_asset)
    fun tell(asset: Asset, what: Pair<String, Any?>) = doing.go({ wallet.change("PUT", "${Paths.METALS}/${asset.id}", body(what)) }) { voice.say(res.getString(R.string.saved)) }
    ListPage(stringResource(R.string.metals), shown, listOf(Paths.METALS), onBack, { Plus(add) { go(Place.AddAsset) } }) {
        val m = shown.value ?: return@ListPage
        if (!m.known) item("none") { Words(stringResource(R.string.no_price_yet), 16, 500, shades.sub, Modifier.padding(4.dp, 12.dp), line = 23) }
        m.rows.filter { it.gram != null }.groupBy { it.metal }.forEach { (metal, rows) ->
            item("$metal title") { Title(stringResource(R.string.gram_of, nameOf(metal))) }
            item(metal) { Panel(Modifier.fillMaxWidth()) { rows.forEach { Fact(purity(metal, it.purity), Money.amount(it.gram!!)) } } }
        }
        if (m.known) item("about") { About(m) }
        if (m.mine.isNotEmpty()) item("mine") { Title(stringResource(R.string.your_metals)) }
        item("refused") { Refusal(doing) }
        items(m.mine, key = { "asset ${it.id}" }) { asset ->
            val own = asset.metal ?: return@items
            Panel(Modifier.fillMaxWidth()) {
                Beside({ Words(own.now?.let(Money::amount) ?: "–", 18, 800, line = 25, lines = 1) }) {
                    Words(asset.assetName + "\n" + "${amountOf(asset)} ${asset.unit}".trim(), 15, 600, line = 21)
                }
                Words(stringResource(R.string.down_as, Money.egp(asset.estimatedValueEgp)), 13, 500, shades.sub, line = 18)
                Gap(10)
                Choices(stringResource(R.string.how_pure), Metals.PURE[own.metal].orEmpty().map { it to purity(own.metal, it) }, own.purity, fill = shades.up) { if (online && !doing.busy && it != own.purity) tell(asset, "purity" to it) }
                val now = own.now
                if (now != null && now.compareTo(asset.estimatedValueEgp) != 0) QuietButton(stringResource(R.string.use_worth), { tell(asset, "value" to now) }, Modifier.fillMaxWidth(), fill = shades.up, enabled = online && !doing.busy)
            }
        }
    }
}

/** Where the prices are from, and that a shop asks for more. */
@Composable
private fun About(m: Metals) = Panel(Modifier.fillMaxWidth().padding(top = 8.dp)) {
    val at = runCatching { Instant.parse(m.at).atZone(ZoneId.systemDefault()).toLocalDateTime().toString() }.getOrNull()
    Words(stringResource(if (m.main == "EGP") R.string.shops_differ_egypt else R.string.shops_differ), 15, 700, line = 21)
    Words(listOfNotNull(
        m.ounce.gold?.let { stringResource(R.string.gold_ounce, Money.of("USD", it.usd)) }, m.ounce.silver?.let { stringResource(R.string.silver_ounce, Money.of("USD", it.usd)) },
        m.dollar?.takeIf { m.main != "USD" }?.let { d -> stringResource(R.string.one_dollar, Money.egp(d.rate), listOfNotNull(d.sourceName.ifEmpty { null }, d.day?.let { days.short(it) }).joinToString(", ")) },
        at?.let { stamp -> Days.read(stamp)?.let { stringResource(R.string.price_of, "${days.short(it)} ${Days.clock(stamp)}", m.source.name) } }).joinToString("\n"), 13, 500, shades.sub, Modifier.padding(top = 4.dp), line = 19)
}
