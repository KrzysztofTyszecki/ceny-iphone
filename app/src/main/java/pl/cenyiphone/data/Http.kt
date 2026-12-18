package pl.cenyiphone.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import pl.cenyiphone.BuildConfig
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

class HttpException(val code: Int) : IOException("HTTP $code")

object Http {
    private val USER_AGENT = "CenyiPhone/${BuildConfig.VERSION_NAME} (Android; prywatny monitor cen)"

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(40, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    /** GET → tekst (UTF-8), z limitem rozmiaru odpowiedzi. */
    suspend fun getText(
        url: String,
        accept: String = "application/json",
        maxBytes: Long = 4L * 1024 * 1024,
        headers: Map<String, String> = emptyMap(),
    ): String =
        withContext(Dispatchers.IO) {
            val builder = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", accept)
                .header("Cache-Control", "no-cache")
            headers.forEach { (k, v) -> builder.header(k, v) }
            val request = builder.build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw HttpException(response.code)
                val body = response.body ?: throw IOException("pusta odpowiedź")
                if (body.contentLength() > maxBytes) throw IOException("odpowiedź większa niż ${maxBytes / 1024} KB")
                val source = body.source()
                if (source.request(maxBytes + 1)) throw IOException("odpowiedź większa niż ${maxBytes / 1024} KB")
                body.string()
            }
        }
}

/** Jak runCatching, ale nie połyka anulowania korutyny. */
suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}
