package com.andreitjutrin.trains.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.ZonedDateTime

class ApiException(val kind: ErrorKind, message: String) : Exception(message)

/** Where trains come from: the live National Rail board, or sample data until we have an API key. */
interface DepartureSource {
    val isSample: Boolean

    /** Throws [IOException] when offline, [ApiException] for HTTP errors. */
    suspend fun board(q: BoardQuery): List<Departure>
}

/** National Rail Live Departure Board through the Rail Data Marketplace. */
class LdbHttpSource(private val baseUrl: String, private val apiKey: String) : DepartureSource {
    override val isSample = false

    init {
        // The key travels in a header: never send it over plain HTTP.
        require(baseUrl.startsWith("https://", ignoreCase = true)) { "RAIL_API_URL must start with https://" }
    }

    override suspend fun board(q: BoardQuery): List<Departure> = withContext(Dispatchers.IO) {
        val url = URL(
            baseUrl.trimEnd('/') + "/GetDepBoardWithDetails/${q.direction.from.crs}" +
                "?numRows=${q.rows}&filterCrs=${q.direction.to.crs}&filterType=to" +
                "&timeOffset=${q.offset}&timeWindow=${q.window}"
        )
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            instanceFollowRedirects = false // a redirect would resend the key header to another host
            useCaches = false
            setRequestProperty("x-apikey", apiKey)
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = conn.responseCode
            when {
                code == 401 || code == 403 -> throw ApiException(ErrorKind.KEY, "HTTP $code")
                code !in 200..299 -> throw ApiException(ErrorKind.UNAVAILABLE, "HTTP $code")
            }
            val body = readCapped(conn)
            LdbParser.parse(body, q.direction, ZonedDateTime.now(LONDON))
        } finally {
            conn.disconnect()
        }
    }

    /** Reads the body, refusing anything over [MAX_BODY_BYTES] (a normal board is ~10-30 KB). */
    private fun readCapped(conn: HttpURLConnection): String {
        val out = java.io.ByteArrayOutputStream()
        conn.inputStream.use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > MAX_BODY_BYTES) throw ApiException(ErrorKind.UNAVAILABLE, "response too large")
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    companion object {
        const val TIMEOUT_MS = 5_000
        const val MAX_BODY_BYTES = 1_000_000
    }
}

/** Used when the API settings are invalid (e.g. a non-HTTPS URL): every call fails as a key problem, no crash. */
class MisconfiguredSource(private val reason: String) : DepartureSource {
    override val isSample = false
    override suspend fun board(q: BoardQuery): List<Departure> = throw ApiException(ErrorKind.KEY, reason)
}
