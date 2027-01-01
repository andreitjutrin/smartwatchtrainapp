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

    override suspend fun board(q: BoardQuery): List<Departure> = withContext(Dispatchers.IO) {
        val url = URL(
            baseUrl.trimEnd('/') + "/GetDepBoardWithDetails/${q.direction.from.crs}" +
                "?numRows=${q.rows}&filterCrs=${q.direction.to.crs}&filterType=to" +
                "&timeOffset=${q.offset}&timeWindow=${q.window}"
        )
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            setRequestProperty("x-apikey", apiKey)
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = conn.responseCode
            when {
                code == 401 || code == 403 -> throw ApiException(ErrorKind.KEY, "HTTP $code")
                code !in 200..299 -> throw ApiException(ErrorKind.UNAVAILABLE, "HTTP $code")
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            LdbParser.parse(body, q.direction, ZonedDateTime.now(LONDON))
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        const val TIMEOUT_MS = 5_000
    }
}
