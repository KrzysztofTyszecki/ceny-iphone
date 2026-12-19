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
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import pl.cenyiphone.core.AppState
import pl.cenyiphone.core.Availability
import pl.cenyiphone.core.DEVICE_METHOD
import pl.cenyiphone.core.DealLevel
import pl.cenyiphone.core.Format
import pl.cenyiphone.core.FxRate
import pl.cenyiphone.core.HistoryEntry
import pl.cenyiphone.core.Market
import pl.cenyiphone.core.Offer
import pl.cenyiphone.core.PriceLogic
import pl.cenyiphone.core.ProductData
import pl.cenyiphone.core.ProductSpec
import pl.cenyiphone.core.Products
import pl.cenyiphone.core.Rules
import pl.cenyiphone.core.SourceState
import pl.cenyiphone.core.SourceStatus
import pl.cenyiphone.core.SyncIndicator
import pl.cenyiphone.core.Trend
import pl.cenyiphone.work.SyncScheduler

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    model: UiModel,
    onRefresh: () -> Unit,
    onSaveSettings: (String, Boolean, Boolean) -> Unit,
    onTestNotification: () -> Unit,
) {
    val state = model.state
    val now = model.now
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var selectedId by rememberSaveable { mutableStateOf(Products.PRIMARY.id) }
    val spec = Products.byId(selectedId) ?: Products.PRIMARY
    val data = state.product(spec.id)
    val refreshing = PriceLogic.indicator(state, now) == SyncIndicator.REFRESHING
    val uriHandler = LocalUriHandler.current
    val openUrl: (String) -> Unit = { url -> runCatching { uriHandler.openUri(url) } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("iPhone 18 Pro Max", style = MaterialTheme.typography.titleLarge)
                        Text(
                            state.lastAttemptAt?.let { "sprawdzono ${Format.dayMonthTime(it)}" } ?: "jeszcze nie sprawdzano",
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
                top = padding.calculateTopPadding() + 4.dp,
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { FxCard(state.fx, now) }
            item { VariantSelector(selected = spec, state = state, now = now, onSelect = { selectedId = it.id }) }
            val variantProblem = data.feedError?.takeIf { spec != Products.PRIMARY && state.lastAttemptAt != null }
            if (state.lastError != null || variantProblem != null || (!model.loading && model.feedUrl.isBlank())) {
                item { ProblemCard(model, spec, variantProblem, onConfigure = { showSettings = true }) }
            }
            items(Market.entries.toList(), key = { "${spec.id}-${it.code}" }) { market -> MarketCard(market, spec, data, state.fx, now, openUrl) }
            item(key = "history-${spec.id}") { HistoryCard(data.history) }
            item(key = "sources-${spec.id}") { SourcesCard(data.sources) }
            item { StatusCard(model, data) }
            item(key = "rules-${spec.id}") { RulesCard(spec) }
        }
    }

    if (showSettings) {
        SettingsDialog(
            current = model.feedUrl,
            currentDeviceFetch = model.deviceFetch,
            currentNotifications = model.notifications,
            onDismiss = { showSettings = false },
            onSave = { url, device, notify ->
                onSaveSettings(url, device, notify)
                showSettings = false
            },
            onTestNotification = onTestNotification,
        )
    }
}

// ------------------------------------------------------------------ karty

@Composable
private fun FxCard(fx: FxRate?, now: Long) {
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Kurs GBP/PLN", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            fx?.let { Text(it.source, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        if (fx == null) {
            Text("Kurs nie został jeszcze pobrany.", style = MaterialTheme.typography.bodyMedium)
        } else {
            Text("1 GBP = ${Format.rate(fx.gbpPln)} zł", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            Text(
                listOfNotNull(
                    if (fx.source == "NBP") fx.table?.let { "tabela $it" } else "kurs krzyżowy EUR/PLN ÷ EUR/GBP",
                    "z dnia ${Format.isoDateToPl(fx.effectiveDate)}",
                    "pobrano ${Format.dayMonthTime(fx.fetchedAt)}",
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!PriceLogic.isFxUsable(fx, now)) {
                Notice(error = true, text = "Kurs jest nieaktualny – cena UK jest ukryta do czasu pobrania nowego kursu.")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VariantSelector(selected: ProductSpec, state: AppState, now: Long, onSelect: (ProductSpec) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        Products.ALL.forEachIndexed { index, spec ->
            val data = state.product(spec.id)
            val bests = Market.entries.mapNotNull { spec.best(it, data.offers, state.fx, now) }
            val lowest = bests.minByOrNull { it.pricePln }
            SegmentedButton(
                selected = spec == selected,
                onClick = { onSelect(spec) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = Products.ALL.size),
                icon = {},
                label = {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(spec.label + if (spec.onWidget) " · widżet" else "", style = MaterialTheme.typography.labelLarge)
                        Text(
                            lowest?.let { "od ${Format.plnWhole(it.pricePln)}" } ?: "brak ceny",
                            style = MaterialTheme.typography.labelSmall,
                            color = lowest?.let { dealColor(it.level) } ?: MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
            )
        }
    }
}

@Composable
private fun ProblemCard(model: UiModel, spec: ProductSpec, variantProblem: String?, onConfigure: () -> Unit) {
    val s = model.state
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        variantProblem?.let {
            Notice(
                error = true,
                text = "Dane ${spec.label}: $it. Pokazywane są ostatnie poprawne ceny tego wariantu (maks. ${Rules.OFFER_MAX_AGE_HOURS} h).",
            )
        }
        s.lastError?.let {
            Notice(
                error = true,
                text = "Ostatnia aktualizacja nie powiodła się: $it. Pokazywane są ostatnie poprawne ceny – " +
                    "znikną, jeśli będą starsze niż ${Rules.OFFER_MAX_AGE_HOURS} h.",
            )
        }
        if (model.feedUrl.isBlank()) {
            Notice(error = true, text = "Nie ustawiono adresu feedu z cenami (prices.json z Twojego serwera).")
            Button(onClick = onConfigure) { Text("Ustaw adres feedu") }
        }
    }
}

@Composable
private fun MarketCard(market: Market, spec: ProductSpec, data: ProductData, fx: FxRate?, now: Long, openUrl: (String) -> Unit) {
    val offers = PriceLogic.validOffers(market, data.offers, fx, now)
    val best = spec.best(market, data.offers, fx, now)
    var showOthers by rememberSaveable(spec.id, market.code) { mutableStateOf(false) }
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
            Text(noOfferReason(market, offers, fx, now), style = MaterialTheme.typography.bodySmall)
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
                TrendText(market, data.history, now)
            }
            InfoRow(
                "Sklep",
                if (o.seller.isBlank() || o.seller.equals(o.shop, ignoreCase = true)) "${o.shop} ✓"
                else "${o.shop} (sprzedawca: ${o.seller}${if (o.sellerVerified) " ✓" else ""})",
            )
            InfoRow(
                "Cena",
                buildString {
                    append(Format.money(o.price, o.currency))
                    append(if (o.shipping == 0.0) " + darmowa dostawa" else " + dostawa ${Format.money(o.shipping, o.currency)}")
                    if (market == Market.UK) fx?.let { append("\n× ${Format.rate(it.gbpPln)} zł/£ = ${Format.pln2(best.pricePln)}") }
                },
            )
            InfoRow("Wariant", listOfNotNull(o.color, availabilityLabel(o)).joinToString(" · "))
            InfoRow("Sprawdzono", "${Format.dayMonthTime(o.checkedAt)} · ${sourceShort(o.source)}")
            FilledTonalButton(onClick = { openUrl(o.url) }) { Text("Otwórz ofertę w sklepie") }
        }
        val others = offers.filter { it.first !== best?.offer }
        if (others.isNotEmpty()) {
            HorizontalDivider(Modifier.padding(top = 4.dp))
            ExpandHeader(
                title = "Pozostałe oferty",
                summary = "${others.size}",
                expanded = showOthers,
                onToggle = { showOthers = !showOthers },
            )
            if (showOthers) others.forEach { (offer, pln) -> OfferRow(offer, pln, spec, onClick = { openUrl(offer.url) }) }
        }
    }
}

@Composable
private fun HistoryCard(history: List<HistoryEntry>) {
    var showAll by rememberSaveable { mutableStateOf(false) }
    SectionCard {
        Text("Historia zmian najniższej ceny", style = MaterialTheme.typography.titleMedium)
        if (history.isEmpty()) {
            Text("Historia pojawi się po pierwszych aktualizacjach.", style = MaterialTheme.typography.bodySmall)
        }
        val limit = if (showAll) 30 else 3
        var hidden = 0
        for (market in Market.entries) {
            val newestFirst = history.filter { it.market == market }.asReversed()
            if (newestFirst.isEmpty()) continue
            hidden += (newestFirst.size - limit).coerceAtLeast(0)
            Text("${market.flag} ${market.longLabel}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp))
            newestFirst.take(limit).forEachIndexed { i, e -> HistoryRow(e, newestFirst.getOrNull(i + 1)) }
        }
        if (hidden > 0 || showAll) {
            TextButton(onClick = { showAll = !showAll }) { Text(if (showAll) "Pokaż mniej" else "Pokaż starsze ($hidden)") }
        }
    }
}

@Composable
private fun SourcesCard(sources: List<SourceStatus>) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val ok = sources.count { it.state == SourceState.OK }
    val problems = sources.count { it.state == SourceState.ERROR || it.state == SourceState.NO_MATCH }
    val blocked = sources.count { it.state == SourceState.BLOCKED }
    val off = sources.count { it.state == SourceState.DISABLED }
    SectionCard {
        ExpandHeader(
            title = "Źródła cen",
            summary = if (sources.isEmpty()) "brak danych" else buildString {
                append("✓ $ok")
                if (problems > 0) append(" · ! $problems")
                if (blocked > 0) append(" · ⊘ $blocked")
                if (off > 0) append(" · – $off")
            },
            expanded = expanded,
            onToggle = { expanded = !expanded },
            titleStyle = MaterialTheme.typography.titleMedium,
        )
        if (expanded) {
            val sorted = sources.sortedWith(
                compareBy<SourceStatus>({ it.state == SourceState.DISABLED }, { it.market.ordinal }, { it.shop.lowercase() }),
            )
            sorted.forEach { src -> key(src.shopKey) { SourceRow(src) } }
        }
    }
}

@Composable
private fun SourceRow(src: SourceStatus) {
    var open by rememberSaveable { mutableStateOf(false) }
    val (mark, short) = when (src.state) {
        SourceState.OK -> "✓" to "${src.offerCount} ${offersWord(src.offerCount)} · ${sourceShort(src.method ?: "")}"
        SourceState.NO_MATCH -> "○" to "brak pasującej oferty"
        SourceState.ERROR -> "!" to "błąd"
        SourceState.DISABLED -> "–" to "wyłączone"
        SourceState.BLOCKED -> "⊘" to "sklep blokuje odczyt"
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clickable { open = !open }
            .padding(vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(mark, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(22.dp))
            Text("${src.market.code} · ${src.shop}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(
                short,
                style = MaterialTheme.typography.bodySmall,
                color = if (src.state == SourceState.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Icon(
                if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                contentDescription = if (open) "Zwiń" else "Szczegóły",
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (open) {
            Column(Modifier.padding(start = 22.dp, top = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                src.method?.let { DetailLine("Metoda", sourceLabel(it)) }
                src.checkedAt?.let { DetailLine("Sprawdzono", Format.dateTime(it)) }
                if (src.state == SourceState.OK) DetailLine("Oferty", "${src.offerCount}")
                src.message?.let { DetailLine("Szczegóły", it) }
                if (src.state == SourceState.BLOCKED) {
                    DetailLine(
                        "Co to znaczy",
                        "sklep odmawia odczytu automatom; telefon próbuje przy każdym odświeżeniu, a cena pojawi się, " +
                            "gdy sklep ją przepuści. Do tego czasu zostaje ostatnia poprawna cena (maks. ${Rules.OFFER_MAX_AGE_HOURS} h).",
                    )
                }
                if (src.state == SourceState.ERROR) {
                    DetailLine("Skutek", "zachowano ostatnią poprawną cenę tego sklepu (maks. ${Rules.OFFER_MAX_AGE_HOURS} h)")
                }
            }
        }
    }
}

@Composable
private fun StatusCard(model: UiModel, data: ProductData) {
    val s = model.state
    val now = model.now
    var showWarnings by rememberSaveable { mutableStateOf(false) }
    SectionCard {
        Text("Aktualizacje", style = MaterialTheme.typography.titleMedium)
        InfoRow("Ostatnie sprawdzenie", s.lastAttemptAt?.let { "${Format.dateTime(it)} (${Format.ago(it, now)})" } ?: "—")
        InfoRow("Ostatnia poprawna", s.lastSuccessAt?.let { "${Format.dateTime(it)} (${Format.ago(it, now)})" } ?: "—")
        data.feedGeneratedAt?.let { InfoRow("Dane serwera z", Format.dateTime(it)) }
        data.deviceLastRun?.let { InfoRow("Odczyt z telefonu", Format.dateTime(it)) }
        InfoRow("Automatycznie", "co ${SyncScheduler.INTERVAL_HOURS} h")
        val warnings = s.warnings + data.warnings
        if (warnings.isNotEmpty()) {
            ExpandHeader(
                title = "Ostrzeżenia",
                summary = "${warnings.size}",
                expanded = showWarnings,
                onToggle = { showWarnings = !showWarnings },
            )
            if (showWarnings) warnings.forEach { Notice(error = false, text = it) }
        }
    }
}

@Composable
private fun RulesCard(spec: ProductSpec) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val t = spec.thresholds(Market.PL)
    SectionCard {
        ExpandHeader(
            title = "Zasady i progi",
            summary = null,
            expanded = expanded,
            onToggle = { expanded = !expanded },
            titleStyle = MaterialTheme.typography.titleMedium,
        )
        if (expanded) {
            Text(
                "Progi ${spec.label} (UK i PL, cena w PLN z dostawą): ≤ ${Format.plnWhole(t.good)} dobra, " +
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
}

// ------------------------------------------------------------------ elementy

@Composable
private fun SectionCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
    }
}

@Composable
private fun ExpandHeader(
    title: String,
    summary: String?,
    expanded: Boolean,
    onToggle: () -> Unit,
    titleStyle: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.titleSmall,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = titleStyle, modifier = Modifier.weight(1f))
        summary?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(4.dp))
        }
        Icon(
            if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
            contentDescription = if (expanded) "Zwiń" else "Rozwiń",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.34f).padding(end = 8.dp),
        )
        Text(value, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(0.66f))
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    Text(
        "$label: $value",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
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
private fun OfferRow(o: Offer, pln: Double?, spec: ProductSpec, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(o.shop + (o.color?.let { " · $it" } ?: ""), style = MaterialTheme.typography.bodyMedium)
            Text(
                listOfNotNull(
                    Format.money(o.price + o.shipping, o.currency).takeIf { o.currency != "PLN" },
                    availabilityLabel(o),
                    "spr. ${Format.dayMonthTime(o.checkedAt)}",
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val level = pln?.let { spec.thresholds(o.market).levelFor(it) }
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
        Text(Format.dayMonthTime(e.at), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(0.28f))
        Text(e.shop, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(0.32f))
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
            modifier = Modifier.weight(0.18f),
        )
    }
}

@Composable
private fun SettingsDialog(
    current: String,
    currentDeviceFetch: Boolean,
    currentNotifications: Boolean,
    onDismiss: () -> Unit,
    onSave: (String, Boolean, Boolean) -> Unit,
    onTestNotification: () -> Unit,
) {
    var text by rememberSaveable { mutableStateOf(current) }
    var deviceFetch by rememberSaveable { mutableStateOf(currentDeviceFetch) }
    var notifications by rememberSaveable { mutableStateOf(currentNotifications) }
    val permitted = notificationsPermitted(LocalContext.current)
    val trimmed = text.trim()
    val valid = trimmed.startsWith("https://") && trimmed.length > "https://a.b/".length
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Ustawienia") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Adres pliku prices.json publikowanego przez serwer (GitHub Pages). Dane 512 GB aplikacja pobiera z prices-512.json obok.",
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text("Powiadomienia o promocjach", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Gdy najniższa cena wejdzie w próg (" +
                                Products.ALL.joinToString("; ") { p ->
                                    val t = p.thresholds(Market.PL)
                                    "${p.label}: ≤ ${Format.plnWhole(t.good)} / ${Format.plnWhole(t.veryGood)} / ${Format.plnWhole(t.excellent)}"
                                } +
                                ") albo spadnie o co najmniej ${Format.plnWhole(Rules.ALERT_MIN_DROP_PLN)}. " +
                                "Dla UK liczy się obniżka w sklepie, nie ruch kursu.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = notifications, onCheckedChange = { notifications = it })
                }
                if (notifications && !permitted) {
                    Text(
                        "Brak zgody systemu na powiadomienia – po zapisaniu pojawi się pytanie. Jeśli wcześniej odmówiono, " +
                            "włącz je w Ustawieniach Androida → Aplikacje → Ceny iPhone → Powiadomienia.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (notifications && permitted) {
                    TextButton(onClick = onTestNotification) { Text("Wyślij testowe powiadomienie") }
                }
            }
        },
        confirmButton = { TextButton(enabled = valid, onClick = { onSave(trimmed, deviceFetch, notifications) }) { Text("Zapisz i odśwież") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Anuluj") } },
    )
}

// ------------------------------------------------------------------ pomocnicze

private fun availabilityLabel(o: Offer): String =
    if (o.availability == Availability.UNKNOWN) o.availabilityText?.takeIf { it.isNotBlank() } ?: o.availability.labelPl
    else o.availability.labelPl

private fun offersWord(n: Int): String = when {
    n == 1 -> "oferta"
    n % 10 in 2..4 && n % 100 !in 12..14 -> "oferty"
    else -> "ofert"
}

private fun noOfferReason(market: Market, valid: List<Pair<Offer, Double?>>, fx: FxRate?, now: Long): String = when {
    market == Market.UK && valid.isNotEmpty() && !PriceLogic.isFxUsable(fx, now) ->
        "Brak aktualnego kursu GBP/PLN – cena UK jest ukryta, aby nie pokazywać nieprawdziwej wartości."
    valid.isNotEmpty() && valid.none { it.first.availability.purchasable } ->
        "Wszystkie zweryfikowane oferty są obecnie niedostępne."
    else ->
        "Żaden sklep nie ma teraz oferty spełniającej kryteria (nowy, SIM-free, bez umowy, wiarygodny sprzedawca) " +
            "sprawdzonej w ciągu ostatnich ${Rules.OFFER_MAX_AGE_HOURS} h."
}

/** Krótka nazwa źródła ceny do wierszy listy. */
private fun sourceShort(code: String): String = when (code) {
    DEVICE_METHOD -> "odczyt z telefonu"
    "structured-data" -> "serwer"
    "apple-store" -> "serwer (strona Apple)"
    "amazon-creators-api" -> "Amazon API"
    "keepa-api" -> "Keepa API"
    "awin-feed" -> "feed Awin"
    "merchant-feed" -> "feed sklepu"
    "" -> "—"
    else -> code
}

/** Pełny opis metody do szczegółów źródła. */
private fun sourceLabel(code: String): String = when (code) {
    "amazon-creators-api" -> "Amazon Creators API (oficjalne)"
    "keepa-api" -> "Keepa API (płatne, oficjalne API Keepa)"
    "awin-feed" -> "feed produktowy Awin (oficjalny, afiliacyjny)"
    "merchant-feed" -> "feed produktowy sklepu (XML/CSV)"
    "structured-data" -> "dane schema.org ze strony produktu, odczyt przez serwer"
    "apple-store" -> "lista wariantów ze strony Apple Store, odczyt przez serwer"
    DEVICE_METHOD -> "dane schema.org ze strony produktu, odczyt z telefonu"
    "" -> "—"
    else -> code
}
