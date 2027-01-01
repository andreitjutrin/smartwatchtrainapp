package com.andreitjutrin.trains.tile

import android.util.Log
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.DimensionBuilders.sp
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.LayoutElementBuilders.Box
import androidx.wear.protolayout.LayoutElementBuilders.Column
import androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
import androidx.wear.protolayout.LayoutElementBuilders.Row
import androidx.wear.protolayout.LayoutElementBuilders.Spacer
import androidx.wear.protolayout.LayoutElementBuilders.Text
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.andreitjutrin.trains.app.TrainActivity
import com.andreitjutrin.trains.data.Board
import com.andreitjutrin.trains.data.Departure
import com.andreitjutrin.trains.data.ErrorKind
import com.andreitjutrin.trains.data.Repository
import com.andreitjutrin.trains.data.Status
import com.andreitjutrin.trains.ui.Fmt
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.guava.future

/**
 * The 6-row tile (DESIGN.md, Tile). No automatic refresh: this watch doesn't tell a tile when it is on screen,
 * and a freshness timer fires every ~60-80 s all day, screen off included. So it fetches only when tapped,
 * when the app fetches, or the first time it is added. After [STALE_MS] the rows dim and say "tap to refresh".
 * Timeline entries drop trains as they leave, and switch to the stale look, without any fetch.
 */
class TrainTileService : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        Repository.init(this)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> =
        scope.future {
            val clicked = requestParams.currentState.lastClickableId
            if (clicked == ID_SWAP) Repository.swap()
            val d = Repository.direction()
            val cached = Repository.cached(d)
            val tapped = clicked == ID_REFRESH || clicked == ID_SWAP
            // Automatic fetch only when there's no list at all, and not again within a minute of a failure.
            val fetch = tapped || (cached.fetchedAt == null && !Repository.inBackoff())
            val board = if (fetch) Repository.tileBoard(d) else cached
            Log.i("Trains", "tile request: clicked='$clicked' ${d.name} fetch=$fetch trains=${board.trains.size} error=${board.error}")
            tile(board, requestParams.deviceConfiguration)
        }

    override fun onTileResourcesRequest(
        requestParams: RequestBuilders.ResourcesRequest,
    ): ListenableFuture<ResourceBuilders.Resources> =
        Futures.immediateFuture(ResourceBuilders.Resources.Builder().setVersion(RESOURCES_VERSION).build())

    // ---- layout -----------------------------------------------------------------------------------------------

    private fun tile(board: Board, device: DeviceParametersBuilders.DeviceParameters): TileBuilders.Tile {
        val s = Scale(device.screenWidthDp.toFloat())
        val timeline = TimelineBuilders.Timeline.Builder()
        // Entries change at each upcoming departure (the train drops off) and when the list goes stale.
        val staleAt = board.fetchedAt?.let { it + STALE_MS }
        val bounds = (board.trains.map { it.leavesAt } + listOfNotNull(staleAt))
            .filter { it > System.currentTimeMillis() }.distinct().sorted().take(MAX_ENTRIES - 1)
        for (i in 0..bounds.size) {
            val start = if (i == 0) null else bounds[i - 1]
            val end = bounds.getOrNull(i)
            val at = start ?: System.currentTimeMillis()
            val shown = board.copy(trains = board.trains.filterNot { it.hasLeft(at) })
            val stale = staleAt != null && at >= staleAt
            val entry = TimelineBuilders.TimelineEntry.Builder().setLayout(
                LayoutElementBuilders.Layout.Builder().setRoot(root(shown, stale, s)).build()
            )
            if (start != null || end != null) {
                val v = TimelineBuilders.TimeInterval.Builder()
                if (start != null) v.setStartMillis(start)
                if (end != null) v.setEndMillis(end)
                entry.setValidity(v.build())
            }
            timeline.addTimelineEntry(entry.build())
        }
        return TileBuilders.Tile.Builder()
            .setResourcesVersion(RESOURCES_VERSION)
            .setFreshnessIntervalMillis(0) // never refresh on a timer (see class comment)
            .setTileTimeline(timeline.build())
            .build()
    }

    /** Sizes from DESIGN.md are on a 480 px canvas; scale them to the screen. */
    private class Scale(screenDp: Float) {
        val f = screenDp / 480f
        fun dp(px: Float) = androidx.wear.protolayout.DimensionBuilders.dp(px * f)
        fun sp(px: Float) = androidx.wear.protolayout.DimensionBuilders.sp(px * f)
    }

    private fun root(board: Board, stale: Boolean, s: Scale): LayoutElement {
        val col = Column.Builder()
            .setWidth(expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(Spacer.Builder().setHeight(s.dp(42f)).build())
            .addContent(header(board, stale, s))
            .addContent(Spacer.Builder().setHeight(s.dp(15f)).build())
            .addContent(body(board, stale, s))
        return Box.Builder().setWidth(expand()).setHeight(expand())
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_TOP)
            .addContent(col.build()).build()
    }

    /** Direction and "Updated 07:26". Tap to swap direction. */
    private fun header(board: Board, stale: Boolean, s: Scale): LayoutElement {
        val at = board.fetchedAt?.let { Fmt.time(it) }
        val offline = board.error == ErrorKind.OFFLINE && board.trains.isNotEmpty()
        val sub = when {
            at == null -> ""
            offline -> "Offline · from $at"
            board.error != null && board.trains.isEmpty() -> ""
            stale -> "From $at · tap to refresh"
            board.sample -> "Sample data · $at"
            else -> "Updated $at"
        }
        return Column.Builder()
            .setWidth(s.dp(340f))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setModifiers(clickable(ID_SWAP, ActionBuilders.LoadAction.Builder().build(), "Swap direction"))
            .addContent(text(board.direction.title, s.sp(28f), AMBER, s.dp(34f), bold = true))
            .addContent(text(sub, s.sp(22f), if (offline || stale) AMBER else GREY_SUB, s.dp(26f)))
            .build()
    }

    private fun body(board: Board, stale: Boolean, s: Scale): LayoutElement {
        val openApp = ActionBuilders.LaunchAction.Builder().setAndroidActivity(
            ActionBuilders.AndroidActivity.Builder()
                .setPackageName(packageName)
                .setClassName(TrainActivity::class.java.name)
                .build()
        ).build()
        val refresh = ActionBuilders.LoadAction.Builder().build()
        val col = Column.Builder().setWidth(s.dp(360f))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)

        when {
            board.trains.isNotEmpty() -> {
                val offline = board.error != null
                val rows = if (offline) ROWS - 1 else ROWS
                board.trains.take(rows).forEach { col.addContent(row(it, s, dim = offline || stale)) }
                if (offline) col.addContent(text("Tap to retry", s.sp(18f), GREY_SUB, s.dp(50f)))
                col.setModifiers(
                    if (offline || stale) clickable(ID_REFRESH, refresh, "Refresh trains")
                    else clickable(ID_OPEN, openApp, "Open the train list")
                )
            }
            board.error != null -> {
                val reason = when (board.error) {
                    ErrorKind.OFFLINE -> "No connection"
                    ErrorKind.KEY -> "API key problem"
                    ErrorKind.UNAVAILABLE -> "National Rail unavailable"
                }
                col.addContent(Spacer.Builder().setHeight(s.dp(70f)).build())
                col.addContent(text("Can't load trains", s.sp(28f), RED, s.dp(38f)))
                col.addContent(text(reason, s.sp(22f), GREY_SUB, s.dp(30f)))
                col.addContent(Spacer.Builder().setHeight(s.dp(100f)).build())
                col.addContent(text("Tap to retry", s.sp(18f), GREY_SUB, s.dp(30f)))
                col.setModifiers(clickable(ID_REFRESH, refresh, "Retry"))
            }
            stale || board.fetchedAt == null -> {
                // Every cached train has left (or nothing fetched yet): don't claim there are no trains.
                col.addContent(Spacer.Builder().setHeight(s.dp(100f)).build())
                col.addContent(text("Tap to refresh", s.sp(28f), GREY_1, s.dp(38f)))
                col.setModifiers(clickable(ID_REFRESH, refresh, "Refresh trains"))
            }
            else -> {
                col.addContent(Spacer.Builder().setHeight(s.dp(70f)).build())
                col.addContent(text("No direct trains", s.sp(28f), GREY_1, s.dp(38f)))
                col.addContent(text("in the next 2 hours", s.sp(22f), GREY_SUB, s.dp(30f)))
                col.setModifiers(clickable(ID_OPEN, openApp, "Open the train list"))
            }
        }
        return col.build()
    }

    /**
     * `07:29  +43  P13  34m`. Columns on the 480 canvas: time 69-175, delay to 245, platform to 331, duration to
     * 411. The platform column is wider than in design/tile.svg so Euston's two-digit platforms fit.
     */
    private fun row(t: Departure, s: Scale, dim: Boolean): LayoutElement {
        val timeColor = when (t.status) {
            Status.ON_TIME -> WHITE
            Status.LATE, Status.LATE_NO_ESTIMATE -> AMBER
            Status.CANCELLED -> RED
        }
        val delay = when (t.status) {
            Status.LATE -> "+${t.delayMin}"
            Status.LATE_NO_ESTIMATE -> "late"
            Status.CANCELLED -> "Canc"
            Status.ON_TIME -> ""
        }
        val cancelled = t.status == Status.CANCELLED
        val platform = if (cancelled) "" else t.platform?.let { "P$it" } ?: "–"
        val duration = if (cancelled) "" else t.durationMin?.let { "${it}m" } ?: "–"
        fun c(color: Int) = if (dim) (color and 0x00FFFFFF) or (0x99 shl 24) else color
        val size = s.sp(36f)
        val h = s.dp(50f)
        val r = Row.Builder()
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(cell(Fmt.dep(t), size, c(timeColor), s.dp(106f), h, start = true))
        if (cancelled) {
            // "Canc" is wider than the delay column; the platform column is empty for a cancelled train.
            r.addContent(Spacer.Builder().setWidth(s.dp(12f)).build())
            r.addContent(cell(delay, size, c(timeColor), s.dp(224f), h, start = true))
        } else {
            r.addContent(cell(delay, size, c(timeColor), s.dp(70f), h, start = false))
            r.addContent(cell(platform, size, c(GREY_PLATFORM), s.dp(86f), h, start = false))
            r.addContent(cell(duration, size, c(WHITE), s.dp(80f), h, start = false))
        }
        return r.build()
    }

    private fun cell(value: String, size: androidx.wear.protolayout.DimensionBuilders.SpProp, color: Int,
                     width: androidx.wear.protolayout.DimensionBuilders.DpProp,
                     height: androidx.wear.protolayout.DimensionBuilders.DpProp, start: Boolean): LayoutElement =
        Box.Builder().setWidth(width).setHeight(height)
            .setHorizontalAlignment(if (start) LayoutElementBuilders.HORIZONTAL_ALIGN_START else LayoutElementBuilders.HORIZONTAL_ALIGN_END)
            .addContent(
                Text.Builder().setText(value).setMaxLines(1)
                    .setFontStyle(LayoutElementBuilders.FontStyle.Builder().setSize(size).setColor(argb(color)).build())
                    .build()
            ).build()

    private fun text(value: String, size: androidx.wear.protolayout.DimensionBuilders.SpProp, color: Int,
                     height: androidx.wear.protolayout.DimensionBuilders.DpProp, bold: Boolean = false): LayoutElement =
        Box.Builder().setWidth(expand()).setHeight(height)
            .addContent(
                Text.Builder().setText(value).setMaxLines(1)
                    .setFontStyle(
                        LayoutElementBuilders.FontStyle.Builder().setSize(size).setColor(argb(color))
                            .setWeight(if (bold) LayoutElementBuilders.FONT_WEIGHT_MEDIUM else LayoutElementBuilders.FONT_WEIGHT_NORMAL)
                            .build()
                    ).build()
            ).build()

    private fun clickable(id: String, action: ActionBuilders.Action, description: String) =
        ModifiersBuilders.Modifiers.Builder()
            .setClickable(ModifiersBuilders.Clickable.Builder().setId(id).setOnClick(action).build())
            .setSemantics(ModifiersBuilders.Semantics.Builder().setContentDescription(description).build())
            .build()

    companion object {
        private const val RESOURCES_VERSION = "1"
        private const val ROWS = 6
        const val ID_SWAP = "swap"
        const val ID_REFRESH = "refresh"

        /** After this the tile's list dims and asks for a tap to refresh. */
        const val STALE_MS = 5 * 60_000L

        /** Timeline entries per tile (one per departure); plenty for a few hours of trains. */
        private const val MAX_ENTRIES = 30
        const val ID_OPEN = "open"

        private const val WHITE = 0xFFFFFFFF.toInt()
        private const val AMBER = 0xFFFFB000.toInt()
        private const val RED = 0xFFE53935.toInt()
        private const val GREY_1 = 0xFFD1D1D1.toInt()
        private const val GREY_SUB = 0xFFB3B3B3.toInt()
        private const val GREY_PLATFORM = 0xFF999999.toInt()

    }
}
