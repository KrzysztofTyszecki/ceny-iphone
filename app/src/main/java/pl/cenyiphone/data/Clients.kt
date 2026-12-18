package pl.cenyiphone.data

import pl.cenyiphone.core.FeedParser
import pl.cenyiphone.core.FxParser
import pl.cenyiphone.core.FxRate
import pl.cenyiphone.core.ParsedFeed
import java.io.IOException

/** Pobiera prices.json z serwera agregującego (np. GitHub Pages). */
object FeedClient {
    suspend fun fetch(url: String): ParsedFeed {
        if (!url.startsWith("https://")) throw IOException("adres feedu musi zaczynać się od https://")
        return FeedParser.parse(Http.getText(url))
    }
}

/** Kurs GBP/PLN: NBP (tabela A) → zapasowo ECB (kurs krzyżowy). */
object FxClient {
    suspend fun fetch(now: Long): FxRate {
        val nbp = attempt { FxParser.parseNbp(Http.getText(FxParser.NBP_URL), now) }
        nbp.getOrNull()?.let { return it }
        val ecb = attempt { FxParser.parseEcbCsv(Http.getText(FxParser.ECB_URL, accept = "text/csv"), now) }
        ecb.getOrNull()?.let { return it }
        throw IOException(
            "NBP: ${nbp.exceptionOrNull()?.message ?: "?"}; ECB: ${ecb.exceptionOrNull()?.message ?: "?"}"
        )
    }
}
