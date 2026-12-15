package app.ironlog.data.off

import app.ironlog.BuildConfig
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.data.repo.TimeSource
import app.ironlog.domain.calc.FoodSearch
import app.ironlog.domain.model.FoodRegion
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

data class HttpReply(val code: Int, val body: String)

/** GET only. A fake one is used in tests, so no test touches the network. */
fun interface HttpEngine {
    @Throws(IOException::class)
    fun get(url: String, headers: Map<String, String>): HttpReply
}

/** Android's own HTTP client. No cookies, no redirects (one could leave the allowlist), 6 s timeouts. */
class UrlConnectionEngine @Inject constructor() : HttpEngine {
    override fun get(url: String, headers: Map<String, String>): HttpReply {
        val c = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            c.instanceFollowRedirects = false
            c.useCaches = false
            c.connectTimeout = TIMEOUT_MS
            c.readTimeout = TIMEOUT_MS
            headers.forEach(c::setRequestProperty)
            val code = c.responseCode
            val stream = if (code < HttpURLConnection.HTTP_BAD_REQUEST) c.inputStream else c.errorStream
            return HttpReply(code, stream?.use(::readLimited).orEmpty())
        } finally {
            c.disconnect()
        }
    }

    private fun readLimited(s: InputStream): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(BUFFER)
        while (true) {
            val n = s.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > MAX_BYTES) throw IOException("Reply too large")
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private companion object {
        const val TIMEOUT_MS = 6_000
        const val BUFFER = 16 * 1024
        const val MAX_BYTES = 4 * 1024 * 1024
    }
}

sealed interface OffResult<out T> {
    data class Ok<T>(val value: T) : OffResult<T>
    data object NotFound : OffResult<Nothing>

    /** No connection, timeout, or the service had a problem. */
    data object Failed : OffResult<Nothing>
    data object SlowDown : OffResult<Nothing>

    /** "Online food lookups" is off in Settings. */
    data object Disabled : OffResult<Nothing>
}

/** Sliding one-minute window, below OFF's own limits (N10.3). */
class RateLimiter(private val perMinute: Int, private val now: () -> Long) {
    private val times = ArrayDeque<Long>()

    @Synchronized
    fun tryAcquire(): Boolean {
        val t = now()
        while (times.isNotEmpty() && t - times.first() >= WINDOW_MS) times.removeFirst()
        if (times.size >= perMinute) return false
        times.addLast(t)
        return true
    }

    private companion object {
        const val WINDOW_MS = 60_000L
    }
}

/**
 * The meal logger's only network access (N10). Sends a barcode or the search words, the field list, the page size and
 * a User-Agent that names the app; nothing about the user. Every request goes through [get], which refuses any host
 * that isn't on [HOSTS]. Text search uses OFF's public search service: since 2026 the old cgi/search.pl needs an OFF
 * account, which the spec rules out.
 */
@Singleton
class OffClient @Inject constructor(
    private val engine: HttpEngine,
    private val settings: SettingsRepository,
    time: TimeSource,
) {
    private val products = RateLimiter(PRODUCTS_PER_MIN, time::now)
    private val searches = RateLimiter(SEARCHES_PER_MIN, time::now)

    /** Always worldwide (N14.1). [barcode] is normalised, digits only. */
    suspend fun product(barcode: String): OffResult<OffProduct> {
        require(barcode.isNotEmpty() && barcode.all { it.isDigit() }) { "Not a barcode" }
        return request(products, "https://$PRODUCT_HOST/api/v2/product/$barcode?fields=$FIELDS") {
            OffParser.product(it)?.let { p -> OffResult.Ok(p) } ?: OffResult.NotFound
        }
    }

    /** One search per tap. [region] null = worldwide. */
    suspend fun search(words: String, region: FoodRegion?): OffResult<List<OffProduct>> {
        val q = searchQuery(words, region) ?: return OffResult.Ok(emptyList())
        val url = "https://$SEARCH_HOST/search?q=${URLEncoder.encode(q, "UTF-8")}&page_size=$PAGE_SIZE&fields=$FIELDS"
        return request(searches, url) { OffResult.Ok(OffParser.hits(it)) }
    }

    private suspend fun <T> request(limit: RateLimiter, url: String, read: (String) -> OffResult<T>): OffResult<T> {
        if (!settings.current().food.onlineLookups) return OffResult.Disabled
        if (!limit.tryAcquire()) return OffResult.SlowDown
        return try {
            val r = get(url)
            when (r.code) {
                HttpURLConnection.HTTP_OK -> read(r.body)
                HttpURLConnection.HTTP_NOT_FOUND -> OffResult.NotFound
                TOO_MANY -> OffResult.SlowDown
                else -> OffResult.Failed
            }
        } catch (e: IOException) {
            OffResult.Failed
        } catch (e: IllegalArgumentException) { // not the JSON we expect (SerializationException is one of these)
            OffResult.Failed
        }
    }

    internal suspend fun get(url: String): HttpReply {
        requireAllowed(url)
        return runInterruptible(Dispatchers.IO) { engine.get(url, mapOf("User-Agent" to userAgent(), "Accept" to "application/json")) }
    }

    companion object {
        const val PRODUCT_HOST = "world.openfoodfacts.org"
        const val SEARCH_HOST = "search.openfoodfacts.org"
        val HOSTS = setOf(PRODUCT_HOST, SEARCH_HOST)
        const val PRODUCTS_PER_MIN = 10
        const val SEARCHES_PER_MIN = 5
        const val PAGE_SIZE = 20
        const val FIELDS =
            "code,product_name,brands,quantity,serving_size,serving_quantity,serving_quantity_unit,nutrition_data_per,nutriments"
        private const val TOO_MANY = 429

        fun requireAllowed(url: String) {
            val u = URI(url)
            if (u.scheme != "https" || u.host !in HOSTS || u.userInfo != null || u.port != -1) {
                throw SecurityException("Blocked: only Open Food Facts may be contacted")
            }
        }

        /** OFF asks apps to identify themselves. The contact is a build-time value (local.properties), never the user's. */
        fun userAgent(version: String = BuildConfig.VERSION_NAME, contact: String = BuildConfig.OFF_CONTACT): String =
            "IronLog/$version (${contact.ifBlank { "personal non-commercial app" }})"

        /** Plain words only: the service's query syntax is stripped from what was typed. */
        fun searchQuery(words: String, region: FoodRegion?): String? {
            val w = FoodSearch.tokens(words).joinToString(" ").replace("%", "").trim()
            if (w.isEmpty()) return null
            return if (region == null) w else "$w countries:\"${region.offTag}\""
        }
    }
}
