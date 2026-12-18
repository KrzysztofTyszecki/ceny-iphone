package pl.cenyiphone.core

/** Rozmiary tekstu widżetu w dp (celowo dp, nie sp – patrz README: „Rozmiar tekstu"). */
data class WidgetTextSizes(val amountDp: Float, val labelDp: Float, val arrowDp: Float)

object WidgetSizing {
    const val PADDING_START_DP = 12f
    const val PADDING_VERTICAL_DP = 4f
    const val REFRESH_COLUMN_DP = 24f
    const val MIN_AMOUNT_DP = 10f
    const val MAX_AMOUNT_DP = 26f

    /**
     * Dobiera wielkość kwoty tak, aby linia „🇬🇧 UK: 6 650 zł ▼" zmieściła się w rzeczywistej
     * szerokości widżetu, a dwie linie – w jego wysokości.
     *
     * Szacunek szerokości linii (w em wielkości kwoty, Roboto):
     *   etykieta „🇬🇧 UK: " ≈ 3,2 em × 0,66  ≈ 2,11
     *   kwota „6 650 zł" (bold) ≈ 3,55 em (dla 5 cyfr ≈ 4,1 → zapas w dzielniku)
     *   strzałka ≈ 0,9 em × 0,6 ≈ 0,54   + ~5 dp odstępów
     *   razem ≈ 6,2–6,8 em → przyjęto 6,6.
     * Wysokość linii ≈ 1,2 em → dwie linie + odstęp ≈ 2,5 em.
     */
    fun compute(widthDp: Float, heightDp: Float): WidgetTextSizes {
        val contentWidth = widthDp - PADDING_START_DP - REFRESH_COLUMN_DP
        val byWidth = (contentWidth - 5f) / 6.6f
        val byHeight = (heightDp - 2 * PADDING_VERTICAL_DP - 2f) * 0.40f
        val amount = minOf(byWidth, byHeight).coerceIn(MIN_AMOUNT_DP, MAX_AMOUNT_DP)
        return WidgetTextSizes(
            amountDp = amount,
            labelDp = amount * 0.66f,
            arrowDp = amount * 0.60f,
        )
    }
}
