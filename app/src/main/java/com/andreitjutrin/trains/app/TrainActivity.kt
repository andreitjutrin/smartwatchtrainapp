package com.andreitjutrin.trains.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.height
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.tiles.TileService
import com.andreitjutrin.trains.data.Board
import com.andreitjutrin.trains.data.Departure
import com.andreitjutrin.trains.data.ErrorKind
import com.andreitjutrin.trains.data.Repository
import com.andreitjutrin.trains.data.Status
import com.andreitjutrin.trains.tile.TrainTileService
import com.andreitjutrin.trains.ui.Fmt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val WHITE = Color(0xFFFFFFFF)
private val AMBER = Color(0xFFFFB000)
private val RED = Color(0xFFE53935)
private val GREY_SUB = Color(0xFFB3B3B3)
private val CARD = Color(0xFF1C1C1C)
private val BUTTON_DARK = Color(0xFF2C2C2C)

/**
 * The scrolling list (DESIGN.md, App). Opens with the tile's trains, fetches the whole range at once in the
 * background, then never waits for the network while scrolling.
 */
class TrainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Repository.init(this)
        setContent { MaterialTheme { TrainScreen() } }
    }
}

/** Sizes in DESIGN.md are on a 480 px canvas; this converts them for the screen. */
private class Sizes(screenDp: Int) {
    private val f = screenDp / 480f
    fun dp(px: Float): Dp = (px * f).dp
    fun sp(px: Float): TextUnit = (px * f).sp
}

@Composable
private fun TrainScreen() {
    val context = LocalContext.current
    val s = Sizes(LocalConfiguration.current.screenWidthDp)
    val scope = rememberCoroutineScope()
    val listState = rememberScalingLazyListState(initialCenterItemIndex = 0)

    var direction by remember { mutableStateOf(Repository.direction()) }
    var board by remember { mutableStateOf(Repository.cached(direction)) }
    var loading by remember { mutableStateOf(true) }
    var refreshCount by remember { mutableIntStateOf(0) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var later by remember { mutableStateOf<List<Departure>>(emptyList()) }
    var laterState by remember { mutableStateOf(LaterState.IDLE) }

    // Fetch everything at once; the cached list shows meanwhile.
    LaunchedEffect(direction, refreshCount) {
        loading = true
        board = Repository.appBoard(direction, force = refreshCount > 0)
        loading = false
        TileService.getUpdater(context).requestUpdate(TrainTileService::class.java)
    }
    // Drop trains as they leave.
    LaunchedEffect(Unit) {
        while (true) { delay(30_000); now = System.currentTimeMillis() }
    }

    val trains = (board.trains + later.filter { l -> board.trains.none { it.id == l.id } })
        .filterNot { it.hasLeft(now) }

    Scaffold(positionIndicator = { PositionIndicator(scalingLazyListState = listState) }) {
        ScalingLazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth(),
            autoCentering = null, // start at the top: header, then the first train
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = s.dp(28f), vertical = s.dp(40f)),
        ) {
            item {
                Text(
                    board.direction.title, color = AMBER, fontSize = s.sp(24f), fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
                )
            }
            if (trains.isEmpty() && !loading) {
                item { Message(emptyText(board), if (board.error != null) RED else GREY_SUB, s) }
            }
            items(trains, key = { it.id }) { TrainCard(it, s) }

            item {
                when {
                    loading -> Message("Loading later trains…", GREY_SUB, s)
                    laterState == LaterState.LOADING -> Message("Loading…", GREY_SUB, s)
                    laterState == LaterState.UNAVAILABLE -> Message("Later trains: not set up yet", GREY_SUB, s)
                    laterState == LaterState.DONE -> Message("End of list", GREY_SUB, s)
                    trains.isNotEmpty() -> WideChip("Show later trains", BUTTON_DARK, WHITE, s) {
                        laterState = LaterState.LOADING
                        scope.launch {
                            val got = Repository.laterTrains(direction, trains.last().scheduledDep)
                            if (got == null) laterState = LaterState.UNAVAILABLE
                            else { later = later + got; laterState = LaterState.IDLE.takeIf { got.isNotEmpty() } ?: LaterState.DONE }
                        }
                    }
                }
            }
            item { Message(statusText(board), if (board.error == ErrorKind.OFFLINE) AMBER else GREY_SUB, s) }
            item {
                WideChip("Refresh", AMBER, Color.Black, s) {
                    if (!loading) { later = emptyList(); laterState = LaterState.IDLE; refreshCount++ }
                }
            }
            item {
                WideChip("⇄  ${board.direction.opposite.title.lowercaseTitle()}", BUTTON_DARK, WHITE, s) {
                    later = emptyList(); laterState = LaterState.IDLE
                    direction = Repository.swap()
                    board = Repository.cached(direction)
                }
            }
        }
    }
}

private enum class LaterState { IDLE, LOADING, UNAVAILABLE, DONE }

/** "EUSTON → MK" → "Euston → MK". */
private fun String.lowercaseTitle() = split(" ").joinToString(" ") { if (it == "EUSTON") "Euston" else it }

private fun emptyText(b: Board) = when (b.error) {
    ErrorKind.OFFLINE -> "Can't load trains · No connection"
    ErrorKind.KEY -> "Can't load trains · API key problem"
    ErrorKind.UNAVAILABLE -> "Can't load trains · National Rail unavailable"
    null -> "No direct trains in the next 2 hours"
}

private fun statusText(b: Board): String {
    val at = b.fetchedAt?.let { Fmt.time(it) } ?: return ""
    return when {
        b.error == ErrorKind.OFFLINE -> "Offline · from $at"
        b.error != null -> "Couldn't refresh · from $at"
        b.sample -> "Sample data · $at"
        else -> "Updated $at"
    }
}

@Composable
private fun TrainCard(t: Departure, s: Sizes) {
    val cancelled = t.status == Status.CANCELLED
    val late = t.status == Status.LATE || t.status == Status.LATE_NO_ESTIMATE
    val depColor = when { cancelled -> RED; late -> AMBER; else -> WHITE }
    val restColor = if (cancelled) RED else WHITE
    val line2Color = when { cancelled -> RED; late -> AMBER; else -> GREY_SUB }
    val strike = if (cancelled) TextDecoration.LineThrough else null
    val arr = t.shownArr?.let { Fmt.time(it) } ?: "–"

    Column(
        Modifier.fillMaxWidth()
            .background(CARD, RoundedCornerShape(s.dp(26f)))
            .padding(horizontal = s.dp(28f), vertical = s.dp(12f))
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(Fmt.dep(t), color = depColor, fontSize = s.sp(30f), textDecoration = strike)
            Text(" → $arr", color = restColor, fontSize = s.sp(30f), textDecoration = strike, modifier = Modifier.weight(1f))
            if (!cancelled) Text(t.durationMin?.let { "${it}m" } ?: "–", color = WHITE, fontSize = s.sp(30f))
        }
        Text(
            Fmt.details(t), color = line2Color, fontSize = s.sp(20f),
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun Message(text: String, color: Color, s: Sizes) {
    if (text.isEmpty()) return
    Text(
        text, color = color, fontSize = s.sp(20f), textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(vertical = s.dp(6f)),
    )
}

/** A pill button: 80 px high, 34 px text on the 480 canvas (bigger than design/app.svg, which read too small). */
@Composable
private fun WideChip(label: String, bg: Color, fg: Color, s: Sizes, onClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().padding(horizontal = s.dp(30f))
            .height(s.dp(80f))
            .clip(RoundedCornerShape(50))
            .background(bg)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = fg, fontSize = s.sp(34f), fontWeight = FontWeight.Medium, maxLines = 1)
    }
}
