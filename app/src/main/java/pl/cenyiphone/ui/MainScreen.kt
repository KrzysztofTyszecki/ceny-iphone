package pl.cenyiphone.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import pl.cenyiphone.core.AppState
import pl.cenyiphone.core.Availability
import pl.cenyiphone.core.DealLevel
import pl.cenyiphone.core.Format
import pl.cenyiphone.core.FxRate
import pl.cenyiphone.core.HistoryEntry
import pl.cenyiphone.core.Market
import pl.cenyiphone.core.Offer
import pl.cenyiphone.core.PriceLogic
import pl.cenyiphone.core.Rules
import pl.cenyiphone.core.SourceState
import pl.cenyiphone.core.SourceStatus
import pl.cenyiphone.core.SyncIndicator
import pl.cenyiphone.core.Trend
import pl.cenyiphone.work.SyncScheduler

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(model: UiModel, onRefresh: () -> Unit, onSaveSettings: (String, Boolean) -> Unit) {
    val state = model.state
    val now = model.now
    var showSettings by rememberSaveable { mutableStateOf(false) }
    val refreshing = PriceLogic.indicator(state, now) == SyncIndicator.REFRESHING
    val uriHandler = LocalUriHandler.current
    val openUrl: (String) -> Unit = { url -> runCatching { uriHandler.openUri(url) } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("iPhone 18 Pro Max 256 GB", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "nowy · SIM-free · bez umowy",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    if (refreshing) {
                        CircularProgressIndicator(modifier = Modifier.padding(12.dp).size(22.dp), strokeWidth = 2.dp)
                    } else {
                        IconButton(onClick = onRefresh) { Icon(Icons.Filled.Refresh, contentDescription = "Odśwież ceny") }
                    }
                    IconButton(onClick = { showSettings = true }) { Icon(Icons.Filled.Settings, contentDescription = "Ustawienia") }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { StatusCard(model, onConfigure = { showSettings = true }) }
            items(Market.entries.toList()) { market -> MarketCard(market, state, now, openUrl) }
            item { FxCard(state.fx, now) }
            item { HistoryCard(state.history) }
            item { SourcesCard(state) }
            item { RulesCard() }
        }
    }

    if (showSettings) {
        SettingsDialog(
            current = model.feedUrl,
            currentDeviceFetch = model.deviceFetch,
            onDismiss = { showSettings = false },
            onSave = { url, device ->
                onSaveSettings(url, device)
                showSettings = false
            },
        )
    }
}

// ------------------------------------------------------------------ karty

@Composable
private fun StatusCard(model: UiModel, onConfigure: () -> Unit) {
    val s = model.state
    val now = model.now
    SectionCard {
        Text("Status aktualizacji", style = MaterialTheme.typography.titleMedium)
        if (model.loading) {
            Text("Wczytywanie…", style = MaterialTheme.typography.bodyMedium)
        } else {
            InfoRow("Ostatnie sprawdzenie", s.lastAttemptAt?.let { "${Format.dateTime(it)} (${Format.ago(it, now)})" } ?: "jeszcze nie sprawdzano")
            InfoRow("Ostatnia poprawna aktualizacja", s.lastSuccessAt?.let { "${Format.dateTime(it)} (${Format.ago(it, now)})" } ?: "brak")
            s.feedGeneratedAt?.let { InfoRow("Dane serwera z", Format.dateTime(it)) }
            InfoRow("Sprawdzanie automatyczne", "co ${SyncScheduler.INTERVAL_HOURS} h (WorkManager)")
            s.lastError?.let {
                Notice(
                    error = true,
                    text = "Ostatnia aktualizacja nie powiodła się: $it. Pokazywane są ostatnie poprawne ceny – " +
                        "znikną, jeśli będą starsze niż ${Rules.OFFER_MAX_AGE_HOURS} h.",
                )
            }
            s.warnings.forEach { Notice(error = false, text = it) }
            if (model.feedUrl.isBlank()) {
                Notice(error = true, text = "Nie ustawiono adresu feedu z cenami (prices.json z Twojego serwera).")
                Button(onClick = onConfigure) { Text("Ustaw adres feedu") }
            }
        }
    }
}

@Composable
private fun MarketCard(market: Market, s: AppState, now: Long, openUrl: (String) -> Unit) {
    val offers = PriceLogic.validOffers(market, s.offers, s.fx, now)
    val best = PriceLogic.best(market, s.offers, s.fx, now)
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${market.flag}  ${market.longLabel}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (best != null) DealBadge(best.level)
        }
        if (best == null) {
            Text(
                "Brak aktualnej, zweryfikowanej oferty",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(noOfferReason(market, offers, s.fx, now), style = MaterialTheme.typography.bodySmall)
        } else {
            val o = best.offer
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    Format.pln2(best.pricePln),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = dealColor(best.level),
                )
                Spacer(Modifier.width(10.dp))
                TrendText(market, s.history, now)
            }
            InfoRow("Sklep", o.shop)
            InfoRow(
                "Sprzedawca",
                if (o.sellerVerified) "${o.seller.ifBlank { o.shop }} ✓ zweryfikowany" else o.seller.ifBlank { "nieznany" },
            )
            InfoRow("Cena w sklepie", Format.money(o.price, o.currency))
            InfoRow(
                "Dostawa standardowa",
                if (o.shipping == 0.0) "darmowa" else Format.money(o.shipping, o.currency),
            )
            if (market == Market.UK) {
                s.fx?.let { fx ->
                    InfoRow("Po przeliczeniu", "${Format.pln2(best.pricePln)}\n(kurs ${Format.rate(fx.gbpPln)} zł/£, ${fx.source})")
                }
            }
            InfoRow("Kolor", o.color ?: "—")
            InfoRow("Dostępność", o.availabilityText?.takeIf { it.isNotBlank() } ?: o.availability.labelPl)
            InfoRow("Sprawdzono", "${Format.dateTime(o.checkedAt)} (${Format.ago(o.checkedAt, now)})")
            InfoRow("Źródło ceny", sourceLabel(o.source))
            FilledTonalButton(onClick = { openUrl(o.url) }) { Text("Otwórz ofertę w sklepie") }
        }
        val others = offers.filter { it.first !== best?.offer }
        if (others.isNotEmpty()) {
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            Text("Pozostałe zweryfikowane oferty", style = MaterialTheme.typography.titleSmall)
            others.forEach { (offer, pln) -> OfferRow(offer, pln, onClick = { openUrl(offer.url) }) }
        }
    }
}

@Composable
private fun FxCard(fx: FxRate?, now: Long) {
    SectionCard {
        Text("Kurs GBP/PLN", style = MaterialTheme.typography.titleMedium)
        if (fx == null) {
            Text("Kurs nie został jeszcze pobrany.", style = MaterialTheme.typography.bodyMedium)
        } else {
            Text("1 GBP = ${Format.rate(fx.gbpPln)} zł", style = MaterialTheme.typography.titleLarge)
            InfoRow(
                "Źródło",
                if (fx.source == "NBP") listOfNotNull("NBP, kurs średni, tabela A", fx.table).joinToString(" ")
                else "EBC – kurs krzyżowy (EUR/PLN ÷ EUR/GBP)",
            )
            InfoRow("Kurs z dnia", Format.isoDateToPl(fx.effectiveDate))
            InfoRow("Pobrano", Format.dateTime(fx.fetchedAt))
            if (!PriceLogic.isFxUsable(fx, now)) {
                Notice(error = true, text = "Kurs jest nieaktualny – cena UK jest ukryta do czasu pobrania nowego kursu.")
            }
        }
    }
}

@Composable
private fun HistoryCard(history: List<HistoryEntry>) {
    SectionCard {
        Text("Historia zmian najniższej ceny", style = MaterialTheme.typography.titleMedium)
        if (history.isEmpty()) {
            Text("Historia pojawi się po pierwszych aktualizacjach.", style = MaterialTheme.typography.bodySmall)
        }
        for (market in Market.entries) {
            val newestFirst = history.filter { it.market == market }.asReversed()
            if (newestFirst.isEmpty()) continue
            Text("${market.flag} ${market.longLabel}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 6.dp))
            newestFirst.take(20).forEachIndexed { i, e -> HistoryRow(e, newestFirst.getOrNull(i + 1)) }
        }
    }
}

@Composable
private fun SourcesCard(s: AppState) {
    SectionCard {
        Text("Źródła cen (ostatni przebieg serwera)", style = MaterialTheme.typography.titleMedium)
        if (s.sources.isEmpty()) {
            Text("Brak informacji – feed nie został jeszcze pobrany.", style = MaterialTheme.typography.bodySmall)
        }
        s.sources.sortedWith(compareBy<SourceStatus>({ it.market.ordinal }, { it.shop.lowercase() })).forEach { src ->
            val (mark, desc) = when (src.state) {
                SourceState.OK -> "✓" to "OK · ofert: ${src.offerCount} · ${sourceLabel(src.method ?: "")}"
                SourceState.NO_MATCH -> "○" to "brak oferty spełniającej kryteria" + (src.message?.let { " ($it)" } ?: "")
                SourceState.ERROR -> "!" to "błąd: ${src.message ?: "nieznany"} – zachowano ostatnią poprawną cenę (max ${Rules.OFFER_MAX_AGE_HOURS} h)"
                SourceState.DISABLED -> "–" to "wyłączone" + (src.message?.let { ": $it" } ?: "")
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                Text(mark, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(22.dp))
                Column(Modifier.weight(1f)) {
                    Text("${src.market.code} · ${src.shop}", style = MaterialTheme.typography.bodyMedium)
                    Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun RulesCard() {
    val t = Rules.THRESHOLDS.getValue(Market.PL)
    SectionCard {
        Text("Zasady", style = MaterialTheme.typography.titleMedium)
        Text(
            "Progi (obie linie, cena w PLN z dostawą): ≤ ${Format.plnWhole(t.good)} dobra, " +
                "≤ ${Format.plnWhole(t.veryGood)} bardzo dobra, ≤ ${Format.plnWhole(t.excellent)} doskonała oferta.",
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            "Uwzględniane są tylko nowe, fabrycznie zapakowane egzemplarze SIM-free, bez umowy, od samego sklepu " +
                "(nie od sprzedawców marketplace). Cena UK = (cena + standardowa dostawa) × kurs NBP; bez cła i opłat importowych. " +
                "Ceny starsze niż ${Rules.OFFER_MAX_AGE_HOURS} h nie są pokazywane.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

// ------------------------------------------------------------------ elementy

@Composable
private fun SectionCard(content: @Composable ColumnScope.() -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.42f).padding(end = 8.dp),
        )
        Text(value, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(0.58f))
    }
}

@Composable
private fun Notice(error: Boolean, text: String) {
    Surface(
        color = if (error) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
        contentColor = if (error) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(10.dp))
    }
}

@Composable
private fun DealBadge(level: DealLevel) {
    val color = dealColor(level)
    Surface(
        color = color.copy(alpha = 0.14f),
        contentColor = color,
        shape = RoundedCornerShape(50),
    ) {
        Text(level.labelPl, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
    }
}

@Composable
private fun TrendText(market: Market, history: List<HistoryEntry>, now: Long) {
    val trend = PriceLogic.trend(market, history, now)
    if (trend == Trend.NONE) return
    val entries = history.filter { it.market == market }
    val delta = entries[entries.size - 1].pricePln - entries[entries.size - 2].pricePln
    Text(
        (if (trend == Trend.DOWN) "▼ " else "▲ ") + Format.signedPln(delta),
        style = MaterialTheme.typography.labelLarge,
        color = if (trend == Trend.DOWN) trendDownColor() else trendUpColor(),
        modifier = Modifier.padding(bottom = 6.dp),
    )
}

@Composable
private fun OfferRow(o: Offer, pln: Double?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(o.shop + (o.color?.let { " · $it" } ?: ""), style = MaterialTheme.typography.bodyMedium)
            Text(
                listOfNotNull(
                    Format.money(o.price + o.shipping, o.currency).takeIf { o.currency != "PLN" },
                    o.availabilityText?.takeIf { it.isNotBlank() } ?: o.availability.labelPl,
                    "spr. ${Format.dayMonthTime(o.checkedAt)}",
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val level = pln?.let { Rules.THRESHOLDS.getValue(o.market).levelFor(it) }
        Text(
            pln?.let { Format.plnWhole(it) } ?: "brak kursu",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = if (o.availability == Availability.OUT_OF_STOCK || level == null) MaterialTheme.colorScheme.onSurfaceVariant else dealColor(level),
        )
    }
}

@Composable
private fun HistoryRow(e: HistoryEntry, older: HistoryEntry?) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(Format.dateTime(e.at), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(0.36f))
        Text(e.shop, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(0.26f))
        Text(Format.plnWhole(e.pricePln), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(0.22f))
        val delta = older?.let { e.pricePln - it.pricePln }
        Text(
            delta?.let { Format.signedPln(it) } ?: "start",
            style = MaterialTheme.typography.bodySmall,
            color = when {
                delta == null -> MaterialTheme.colorScheme.onSurfaceVariant
                delta < 0 -> trendDownColor()
                delta > 0 -> trendUpColor()
                else -> Color.Unspecified
            },
            modifier = Modifier.weight(0.16f),
        )
    }
}

@Composable
private fun SettingsDialog(current: String, currentDeviceFetch: Boolean, onDismiss: () -> Unit, onSave: (String, Boolean) -> Unit) {
    var text by rememberSaveable { mutableStateOf(current) }
    var deviceFetch by rememberSaveable { mutableStateOf(currentDeviceFetch) }
    val trimmed = text.trim()
    val valid = trimmed.startsWith("https://") && trimmed.length > "https://a.b/".length
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Źródło danych") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Adres pliku prices.json publikowanego przez serwer agregujący (np. GitHub Pages – patrz README).",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    label = { Text("URL feedu (https://…)") },
                    isError = text.isNotBlank() && !valid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text("Odczyt cen z telefonu", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Gdy sklep blokuje serwer, telefon sam odczyta stronę produktu (ok. 2× dziennie, kilkaset KB na stronę).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = deviceFetch, onCheckedChange = { deviceFetch = it })
                }
            }
        },
        confirmButton = { TextButton(enabled = valid, onClick = { onSave(trimmed, deviceFetch) }) { Text("Zapisz i odśwież") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Anuluj") } },
    )
}

// ------------------------------------------------------------------ pomocnicze

private fun noOfferReason(market: Market, valid: List<Pair<Offer, Double?>>, fx: FxRate?, now: Long): String = when {
    market == Market.UK && valid.isNotEmpty() && !PriceLogic.isFxUsable(fx, now) ->
        "Brak aktualnego kursu GBP/PLN – cena UK jest ukryta, aby nie pokazywać nieprawdziwej wartości."
    valid.isNotEmpty() && valid.none { it.first.availability.purchasable } ->
        "Wszystkie zweryfikowane oferty są obecnie niedostępne."
    else ->
        "Żaden sklep nie ma teraz oferty spełniającej kryteria (nowy, SIM-free, bez umowy, wiarygodny sprzedawca) " +
            "sprawdzonej w ciągu ostatnich ${Rules.OFFER_MAX_AGE_HOURS} h."
}

private fun sourceLabel(code: String): String = when (code) {
    "amazon-creators-api" -> "Amazon Creators API (oficjalne)"
    "keepa-api" -> "Keepa API (płatne, oficjalne API Keepa)"
    "awin-feed" -> "feed produktowy Awin (oficjalny, afiliacyjny)"
    "merchant-feed" -> "feed produktowy sklepu (XML/CSV)"
    "structured-data" -> "dane schema.org ze strony produktu (serwer)"
    "device-structured-data" -> "strona produktu – odczyt z telefonu"
    "" -> "—"
    else -> code
}
