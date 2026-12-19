package pl.cenyiphone.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.SizeF
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.ColorRes
import androidx.core.content.ContextCompat
import pl.cenyiphone.R
import pl.cenyiphone.core.AppState
import pl.cenyiphone.core.DealLevel
import pl.cenyiphone.core.Format
import pl.cenyiphone.core.Market
import pl.cenyiphone.core.PriceLogic
import pl.cenyiphone.core.Products
import pl.cenyiphone.core.SyncIndicator
import pl.cenyiphone.core.Trend
import pl.cenyiphone.core.WidgetSizing
import pl.cenyiphone.core.WidgetTextSizes
import pl.cenyiphone.ui.MainActivity

object WidgetRenderer {

    private data class RowIds(val row: Int, val label: Int, val price: Int, val arrow: Int)

    private val ROWS = mapOf(
        Market.UK to RowIds(R.id.row_uk, R.id.uk_label, R.id.uk_price, R.id.uk_arrow),
        Market.PL to RowIds(R.id.row_pl, R.id.pl_label, R.id.pl_price, R.id.pl_arrow),
    )

    /**
     * Android 12+: osobny układ dla każdego rozmiaru zgłoszonego przez launcher (pion/poziom, zmiana rozmiaru).
     * Android 10–11: jeden układ dobrany do rozmiaru w orientacji pionowej.
     */
    fun build(context: Context, manager: AppWidgetManager, widgetId: Int, state: AppState, now: Long): RemoteViews {
        val options = manager.getAppWidgetOptions(widgetId)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            @Suppress("DEPRECATION")
            val sizes: List<SizeF>? = options.getParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES)
            if (!sizes.isNullOrEmpty()) {
                return RemoteViews(sizes.distinct().take(16).associateWith { render(context, state, now, it.width, it.height) })
            }
        }
        val width = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0).takeIf { it > 0 } ?: 140
        val height = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0).takeIf { it > 0 } ?: 60
        return render(context, state, now, width.toFloat(), height.toFloat())
    }

    fun render(context: Context, state: AppState, now: Long, widthDp: Float, heightDp: Float): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_price)
        val sizes = WidgetSizing.compute(widthDp, heightDp)
        for ((market, ids) in ROWS) bindRow(context, views, market, ids, state, now, sizes)

        val indicator = PriceLogic.indicator(state, now)
        views.setImageViewResource(
            R.id.sync_dot,
            when (indicator) {
                SyncIndicator.OK -> R.drawable.dot_ok
                SyncIndicator.WARNING -> R.drawable.dot_warn
                SyncIndicator.REFRESHING -> R.drawable.dot_busy
                SyncIndicator.NONE -> R.drawable.dot_none
            },
        )
        val statusText = when (indicator) {
            SyncIndicator.REFRESHING -> "Odświeżanie…"
            SyncIndicator.NONE -> "Brak danych. Dotknij, aby odświeżyć."
            else -> buildString {
                append("Odśwież ceny. ")
                state.lastSuccessAt?.let { append("Ostatnia poprawna aktualizacja: ").append(Format.dateTime(it)).append(". ") }
                if (state.lastError != null) append("Ostatnia próba nieudana.")
            }
        }
        views.setContentDescription(R.id.refresh_area, statusText)

        val open = openAppIntent(context)
        views.setOnClickPendingIntent(android.R.id.background, open)
        views.setOnClickPendingIntent(R.id.widget_content, open)
        views.setOnClickPendingIntent(R.id.refresh_area, refreshIntent(context))
        return views
    }

    private fun bindRow(
        context: Context,
        views: RemoteViews,
        market: Market,
        ids: RowIds,
        state: AppState,
        now: Long,
        sizes: WidgetTextSizes,
    ) {
        val best = Products.PRIMARY.best(market, state.primary.offers, state.fx, now)

        views.setTextViewText(ids.label, "${market.flag} ${market.shortLabel}:")
        views.setTextViewTextSize(ids.label, TypedValue.COMPLEX_UNIT_DIP, sizes.labelDp)

        views.setTextViewText(ids.price, best?.let { Format.plnWhole(it.pricePln) } ?: "—")
        views.setTextViewTextSize(ids.price, TypedValue.COMPLEX_UNIT_DIP, sizes.amountDp)
        views.setTextColorRes(
            context, ids.price,
            when (best?.level) {
                null -> R.color.widget_text_secondary
                DealLevel.NONE -> R.color.deal_neutral
                DealLevel.GOOD -> R.color.deal_good
                DealLevel.VERY_GOOD -> R.color.deal_very_good
                DealLevel.EXCELLENT -> R.color.deal_excellent
            },
        )

        val trend = if (best == null) Trend.NONE else PriceLogic.trend(market, state.primary.history, now)
        when (trend) {
            Trend.NONE -> views.setViewVisibility(ids.arrow, View.GONE)
            Trend.DOWN, Trend.UP -> {
                views.setViewVisibility(ids.arrow, View.VISIBLE)
                views.setTextViewText(ids.arrow, if (trend == Trend.DOWN) "▼" else "▲")
                views.setTextViewTextSize(ids.arrow, TypedValue.COMPLEX_UNIT_DIP, sizes.arrowDp)
                views.setTextColorRes(context, ids.arrow, if (trend == Trend.DOWN) R.color.trend_down else R.color.trend_up)
            }
        }

        views.setContentDescription(
            ids.row,
            buildString {
                append(market.longLabel).append(": ")
                if (best == null) append("brak aktualnej zweryfikowanej ceny")
                else {
                    append(Format.plnWhole(best.pricePln)).append(", ").append(best.level.labelPl)
                    when (trend) {
                        Trend.DOWN -> append(", cena spadła")
                        Trend.UP -> append(", cena wzrosła")
                        Trend.NONE -> Unit
                    }
                }
            },
        )
    }

    /**
     * Kolor z zasobu. Na Androidzie 12+ kolor jest rozwiązywany przez launcher przy każdym nałożeniu widoku,
     * więc przełączenie trybu jasny/ciemny działa natychmiast, bez ponownego renderowania.
     */
    private fun RemoteViews.setTextColorRes(context: Context, viewId: Int, @ColorRes color: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            setColor(viewId, "setTextColor", color)
        } else {
            setTextColor(viewId, ContextCompat.getColor(context, color))
        }
    }

    private fun openAppIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun refreshIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        1,
        Intent(context, PriceWidgetProvider::class.java).setAction(PriceWidgetProvider.ACTION_REFRESH),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}
