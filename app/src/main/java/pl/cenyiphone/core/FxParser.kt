package pl.cenyiphone.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

class FxFormatException(message: String) : Exception(message)

/**
 * Kurs GBP/PLN:
 *  1. NBP – tabela A, kurs średni: https://api.nbp.pl/api/exchangerates/rates/a/gbp/?format=json
 *  2. ECB (zapasowo) – kurs krzyżowy z EUR/PLN i EUR/GBP:
 *     https://data-api.ecb.europa.eu/service/data/EXR/D.GBP+PLN.EUR.SP00.A?lastNObservations=1&format=csvdata
 */
object FxParser {

    const val NBP_URL = "https://api.nbp.pl/api/exchangerates/rates/a/gbp/?format=json"
    const val ECB_URL = "https://data-api.ecb.europa.eu/service/data/EXR/D.GBP+PLN.EUR.SP00.A?lastNObservations=1&format=csvdata"

    fun parseNbp(text: String, fetchedAt: Long): FxRate {
        val root = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject
            ?: throw FxFormatException("NBP: odpowiedź nie jest JSON-em")
        if (root.str("code")?.uppercase() != "GBP") throw FxFormatException("NBP: odpowiedź nie dotyczy GBP")
        val rate = (root["rates"] as? JsonArray)?.lastOrNull() as? JsonObject
            ?: throw FxFormatException("NBP: brak kursów")
        val mid = rate.dbl("mid") ?: throw FxFormatException("NBP: brak kursu średniego")
        val date = rate.str("effectiveDate") ?: throw FxFormatException("NBP: brak daty")
        return FxRate(mid, "NBP", rate.str("no"), date, fetchedAt)
    }

    fun parseEcbCsv(text: String, fetchedAt: Long): FxRate {
        val lines = text.lineSequence().filter { it.isNotBlank() }.toList()
        if (lines.size < 3) throw FxFormatException("ECB: za mało danych")
        val header = parseCsvLine(lines.first())
        val iCur = header.indexOf("CURRENCY")
        val iDate = header.indexOf("TIME_PERIOD")
        val iVal = header.indexOf("OBS_VALUE")
        if (iCur < 0 || iDate < 0 || iVal < 0) throw FxFormatException("ECB: nieznany format CSV")
        val byCurrency = HashMap<String, Pair<String, Double>>()
        for (line in lines.drop(1)) {
            val cols = parseCsvLine(line)
            if (cols.size <= maxOf(iCur, iDate, iVal)) continue
            val value = cols[iVal].toDoubleOrNull() ?: continue
            val prev = byCurrency[cols[iCur]]
            if (prev == null || cols[iDate] > prev.first) byCurrency[cols[iCur]] = cols[iDate] to value
        }
        val pln = byCurrency["PLN"] ?: throw FxFormatException("ECB: brak EUR/PLN")
        val gbp = byCurrency["GBP"] ?: throw FxFormatException("ECB: brak EUR/GBP")
        if (gbp.second <= 0.0) throw FxFormatException("ECB: błędny kurs EUR/GBP")
        val cross = PriceLogic.round2(pln.second / gbp.second * 100.0) / 100.0 // 4 miejsca po przecinku
        val date = minOf(pln.first, gbp.first)
        return FxRate(cross, "ECB", null, date, fetchedAt)
    }

    /** Minimalny parser linii CSV (RFC 4180: cudzysłowy, podwójne cudzysłowy). */
    fun parseCsvLine(line: String): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                inQuotes && c == '"' && i + 1 < line.length && line[i + 1] == '"' -> { sb.append('"'); i++ }
                c == '"' -> inQuotes = !inQuotes
                c == ',' && !inQuotes -> { out += sb.toString(); sb.setLength(0) }
                else -> sb.append(c)
            }
            i++
        }
        out += sb.toString()
        return out.map { it.trim().trimEnd('\r') }
    }
}
