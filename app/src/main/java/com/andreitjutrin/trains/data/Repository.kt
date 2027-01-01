package com.andreitjutrin.trains.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.andreitjutrin.trains.BuildConfig
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.ZonedDateTime

/**
 * The single place for train data, shared by the tile and the app (same process).
 * - 60 s memory cache per direction; otherwise fetch.
 * - The last good list per direction is saved to disk, for instant start-up and offline display.
 * - Trains that have left are always dropped, even from a cached list.
 */
object Repository {
    private const val TAG = "Trains"
    const val CACHE_MS = 60_000L
    private const val MIN_FORCED_MS = 10_000L

    private lateinit var prefs: SharedPreferences
    private val mutex = Mutex()

    /** Live board if a key is configured, otherwise sample data. */
    lateinit var source: DepartureSource
        private set

    private data class Entry(val trains: List<Departure>, val fetchedAt: Long, val full: Boolean)

    // Read by the app on the main thread and written by fetches on other threads.
    private val memory = java.util.concurrent.ConcurrentHashMap<Direction, Entry>()

    /** When the last fetch failed; automatic (not tapped) fetches wait [RETRY_MS] after a failure. */
    @Volatile private var lastFailureAt = 0L
    const val RETRY_MS = 60_000L

    @Synchronized
    fun init(context: Context) {
        if (::prefs.isInitialized) return
        source = if (BuildConfig.RAIL_API_KEY.isNotBlank() && BuildConfig.RAIL_API_URL.isNotBlank())
            runCatching<DepartureSource> { LdbHttpSource(BuildConfig.RAIL_API_URL, BuildConfig.RAIL_API_KEY) }
                .getOrElse { MisconfiguredSource(it.message ?: "bad API settings") }
        else SampleSource()
        prefs = context.applicationContext.getSharedPreferences("trains", Context.MODE_PRIVATE)
    }

    /** True if an automatic fetch should wait because the last one failed less than a minute ago. */
    fun inBackoff(nowMs: Long = System.currentTimeMillis()) = nowMs - lastFailureAt < RETRY_MS

    // ---- direction ------------------------------------------------------------------------------------------

    private fun override(): DirectionPolicy.Override? {
        val d = prefs.getString("override_dir", null) ?: return null
        val dir = runCatching { Direction.valueOf(d) }.getOrNull() ?: return null
        return DirectionPolicy.Override(dir, prefs.getLong("override_until", 0))
    }

    fun direction(now: ZonedDateTime = ZonedDateTime.now(LONDON)): Direction =
        DirectionPolicy.current(now, override())

    fun swap(now: ZonedDateTime = ZonedDateTime.now(LONDON)): Direction {
        val o = DirectionPolicy.swap(now, override())
        prefs.edit().apply {
            if (o == null) remove("override_dir").remove("override_until")
            else putString("override_dir", o.direction.name).putLong("override_until", o.untilMs)
        }.apply()
        return direction(now)
    }

    // ---- data -----------------------------------------------------------------------------------------------

    /** What we have without any network: memory, else disk. */
    fun cached(d: Direction, nowMs: Long = System.currentTimeMillis()): Board {
        val e = memory[d] ?: loadDisk(d)?.also { memory[d] = it }
        return Board(d, e?.trains.orEmpty().filterNot { it.hasLeft(nowMs) }, e?.fetchedAt, sample = source.isSample)
    }

    fun isFresh(d: Direction, nowMs: Long = System.currentTimeMillis()): Boolean =
        memory[d]?.let { nowMs - it.fetchedAt < CACHE_MS } ?: false

    /** The tile: one call. Served from cache when it is younger than 60 s. */
    suspend fun tileBoard(d: Direction): Board = fetch(d, FetchPlan.tile(d), full = false, force = false)

    /** The app: all calls at once. [force] for the Refresh button. */
    suspend fun appBoard(d: Direction, force: Boolean = false): Board = fetch(d, FetchPlan.app(d), full = true, force = force)

    private suspend fun fetch(d: Direction, plan: List<BoardQuery>, full: Boolean, force: Boolean): Board =
        mutex.withLock {
            val now = System.currentTimeMillis()
            val have = memory[d]
            val age = have?.let { now - it.fetchedAt }
            if (age != null && (have.full || !full)) {
                // Served from cache: always within 60 s, and even a forced Refresh at most every 10 s.
                if (age < (if (force) MIN_FORCED_MS else CACHE_MS)) return@withLock cached(d, now)
            }
            val results = coroutineScope {
                plan.map { q ->
                    async {
                        try { Result.success(source.board(q)) }
                        catch (c: kotlinx.coroutines.CancellationException) { throw c } // don't save a half-finished fetch
                        catch (e: Exception) { Result.failure(e) }
                    }
                }.map { it.await() }
            }
            val ok = results.mapNotNull { it.getOrNull() }
            if (ok.isEmpty()) {
                val kind = when (val e = results.first().exceptionOrNull()) {
                    is ApiException -> e.kind
                    is IOException -> ErrorKind.OFFLINE
                    else -> ErrorKind.UNAVAILABLE
                }
                lastFailureAt = System.currentTimeMillis()
                Log.w(TAG, "fetch failed: $kind (${results.first().exceptionOrNull()?.javaClass?.simpleName})")
                return@withLock cached(d, now).copy(error = kind)
            }
            if (ok.size < results.size) Log.w(TAG, "${results.size - ok.size} of ${results.size} calls failed")
            if (FetchPlan.hitCap(plan, results.map { it.getOrNull().orEmpty() })) {
                Log.w(TAG, "a 30-minute window returned the 9-train cap: a train may be missing")
            }
            lastFailureAt = 0
            val merged = FetchPlan.merge(ok, System.currentTimeMillis())
            val entry = Entry(merged, System.currentTimeMillis(), full)
            memory[d] = entry
            saveDisk(d, entry)
            Log.i(TAG, "${d.name}: ${merged.size} trains from ${plan.size} calls" +
                (merged.lastOrNull()?.let { ", last at ${java.time.Instant.ofEpochMilli(it.effectiveDep).atZone(LONDON).toLocalTime()}" } ?: ""))
            Board(d, merged, entry.fetchedAt, sample = source.isSample)
        }

    /**
     * `Show later trains`: the next 4 hours after [afterMs]. Needs the second data source (DESIGN.md section 4),
     * which isn't chosen yet, so only sample data answers for now. Returns null when it's not available.
     */
    suspend fun laterTrains(d: Direction, afterMs: Long): List<Departure>? {
        val src = source as? SampleSource ?: return null
        kotlinx.coroutines.delay(700)
        val offset = ((afterMs - System.currentTimeMillis()) / 60_000 + 1).toInt().coerceAtLeast(0)
        return src.trains(BoardQuery(d, offset, window = 240, rows = 40)).filter { it.scheduledDep > afterMs }
    }

    // ---- disk -----------------------------------------------------------------------------------------------

    private fun saveDisk(d: Direction, e: Entry) {
        val arr = JSONArray()
        e.trains.forEach { arr.put(toJson(it)) }
        val o = JSONObject().put("fetchedAt", e.fetchedAt).put("full", e.full).put("trains", arr)
        prefs.edit().putString("board_${d.name}", o.toString()).apply()
    }

    private fun loadDisk(d: Direction): Entry? = runCatching {
        val o = JSONObject(prefs.getString("board_${d.name}", null) ?: return null)
        val arr = o.getJSONArray("trains")
        Entry((0 until arr.length()).map { fromJson(arr.getJSONObject(it)) }, o.getLong("fetchedAt"), o.optBoolean("full"))
    }.getOrNull()

    fun toJson(t: Departure): JSONObject = JSONObject()
        .put("id", t.id).put("sd", t.scheduledDep).put("ed", t.expectedDep ?: JSONObject.NULL)
        .put("st", t.status.name).put("p", t.platform ?: JSONObject.NULL).put("op", t.operator)
        .put("sa", t.scheduledArr ?: JSONObject.NULL).put("ea", t.expectedArr ?: JSONObject.NULL)
        .put("n", t.stops ?: JSONObject.NULL)

    fun fromJson(o: JSONObject): Departure = Departure(
        id = o.getString("id"),
        scheduledDep = o.getLong("sd"),
        expectedDep = if (o.isNull("ed")) null else o.getLong("ed"),
        status = Status.valueOf(o.getString("st")),
        platform = if (o.isNull("p")) null else o.getString("p"),
        operator = o.getString("op"),
        scheduledArr = if (o.isNull("sa")) null else o.getLong("sa"),
        expectedArr = if (o.isNull("ea")) null else o.getLong("ea"),
        stops = if (o.isNull("n")) null else o.getInt("n"),
    )
}
