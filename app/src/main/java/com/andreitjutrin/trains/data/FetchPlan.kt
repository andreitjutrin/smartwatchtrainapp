package com.andreitjutrin.trains.data

/** One board call: trains leaving between now+[offset] and now+[offset]+[window] minutes, at most [rows]. */
data class BoardQuery(val direction: Direction, val offset: Int, val window: Int, val rows: Int = MAX_ROWS) {
    companion object {
        /** Documented limit for GetDepBoardWithDetails: numRows "between 0 and 10 exclusive". */
        const val MAX_ROWS = 9
    }
}

object FetchPlan {
    /** The tile needs 6 trains: one call. */
    fun tile(d: Direction) = listOf(BoardQuery(d, offset = 0, window = 119))

    /**
     * The app: all calls at once (DESIGN.md, Fetch plan). Four 30-minute windows so none hits the 9-train cap,
     * then the next 9 trains after 2 hours (offset can't exceed 119).
     */
    fun app(d: Direction) = listOf(
        BoardQuery(d, 0, 30),
        BoardQuery(d, 30, 30),
        BoardQuery(d, 60, 30),
        BoardQuery(d, 90, 29),
        BoardQuery(d, 119, 119),
    )

    /**
     * Merges the calls' results: one entry per train (a later result replaces an earlier one with the same id),
     * trains that have left dropped, sorted by expected departure.
     */
    fun merge(results: List<List<Departure>>, nowMs: Long): List<Departure> {
        val byId = LinkedHashMap<String, Departure>()
        results.flatten().forEach { byId[it.id] = it }
        return byId.values
            .filterNot { it.hasLeft(nowMs) }
            .sortedWith(compareBy<Departure> { it.effectiveDep }.thenBy { it.scheduledDep })
    }

    /** True if a 30-minute call came back full, meaning a train may be missing (DESIGN.md section 4). */
    fun hitCap(queries: List<BoardQuery>, results: List<List<Departure>>): Boolean =
        queries.zip(results).any { (q, r) -> q.window <= 30 && r.size >= q.rows }
}
