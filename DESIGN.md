# Train tile: Milton Keynes ⇄ London Euston (Galaxy Watch 8 Classic)

**Status: step 1 built (tile and app on sample data). Live data waits for the API key.**

Turn the bezel to one tile and see the next trains between Milton Keynes Central (MKC) and London Euston (EUS). Tap it for a longer list you can scroll.

Mockups (480x480 design canvas; the watch is 438x438 and scales down):

| Tile | Tile states (old row layout, to be redrawn) | App |
|---|---|---|
| ![tile](design/tile.png) | ![states](design/tile-states.png) | ![app](design/app.png) |

Sources: `design/*.svg`. Architecture diagram (editable): `design/architecture.drawio`. Sample times are made up.

## 1. What the user sees

### Tile (next 6 trains)
A tile can't scroll (the bezel moves to the next tile), so it shows 6 rows with room to breathe.

| Element | Content | Style |
|---|---|---|
| Header | `MK → EUSTON` or `EUSTON → MK` | 28, medium, amber `#FFB000`. **Tap to swap direction** |
| Sub-header | `Updated 07:26` | 22, grey `#B3B3B3` |
| Row × 6 | departure · minutes late · platform · journey time, e.g. `07:29  +43  P4  34m` | 36 |

Tap anywhere except the header to open the app. Arrival times are shown in the app only.

**Refresh (changed after testing on the watch):** the tile never refreshes on its own. This watch doesn't tell a tile when it's on screen (no enter events, with Tiles 1.4 or 1.6), and a freshness timer fires every 60-80 s all day, screen off included. That would be more than 1,000 calls a day. So:
- The tile keeps showing the last list fetched. Trains still drop off as they leave (timeline entries, no fetch).
- After **5 minutes** the rows dim and the sub-header says `From 14:02 · tap to refresh` in amber. **One tap fetches** (1 call).
- When fresh, a tap opens the app. The app always fetches when it opens, and also updates the tile.
- The first time the tile is added, it fetches once.
- Cost when unused: **zero**.

The platform column is wider than in `design/tile.svg`, because Euston platforms have two digits (`P13`).

Row rules:
- Rows are ordered by **expected** departure, so a very late train appears where it will actually leave.
- A row stays until its expected departure passes the watch clock, however late it is. Timeline entries drop it without a new fetch (the redraw may lag slightly).
- **On time**: departure white, delay column empty.
- **Delayed**: *expected* departure in amber, plus minutes late (`+7`). Journey time uses live times.
- **Delayed, no estimate**: scheduled departure in amber, `late` in the delay column, scheduled journey time.
- **Cancelled**: departure and `Canc` in red, nothing else.
- **Platform unknown** (not announced yet): `–` in grey.

To check at build: the live board still returns a train running an hour late. If not, request earlier departures too.

Tile states (see `design/tile-states.png`):
- **Offline**: keep the last list (dimmed), sub-header `Offline · from 07:20` in amber, footer `Tap to retry`.
- **No trains**: `No direct trains / in the next 2 hours`.
- **Error** (bad key, service down): `Can't load trains` in red, the reason in grey, `Tap to retry`.

### App (about 4 hours of trains, scrollable)
Opened by tapping the tile. It opens straight away with the tile's data.
- **Everything is fetched up front, in parallel**, when the app opens (see *Fetch plan* in section 2). While the calls run, the tile's trains are shown with a **`Loading later trains…`** row at the end. Once they finish, the whole list is in memory, so scrolling never waits for the network.
- A list you scroll with the bezel or by swiping; the rows scale down towards the screen edges.
- Header: the direction in amber.
- Each train is a card with two lines:
  - Line 1: `07:32 → 08:05` and the journey time `33m` on the right.
  - Line 2: platform · status · operator · number of stops (`direct` if none), e.g. `P3 · On time · LNR · 6 stops`.
  - Delayed: the departure and line 2 in amber, e.g. `7 min late (07:54)`. Cancelled: the whole card in red, with the times struck through.
- Every card shows the total number of stops. There is no stops screen, and tapping a card does nothing.
- At the end of the fetched range (about 3–4 hours, see *Fetch plan*), a **`Show later trains`** button calls the second data source (section 4) to go further: the rest of the day, or tomorrow. It shows `Loading…` while it runs, then adds the trains to the list.
- End of list: `Updated 07:31`, a **Refresh** button (amber) and a **Swap** button (`⇄ Euston → MK`).
- Shows every direct train in about the next 3–4 hours (roughly 20–25, to be confirmed: see section 4).
- App mockups in `design/app.svg` do not show these changes yet.

### Direction
- Automatic by time of day: **before 12:00 → MK → Euston**, **from 12:00 → Euston → MK**.
- Swapping (tile header or app button) overrides that until the next 12:00 or midnight switch, then it goes back to automatic.
- Stations are fixed for now: MKC and EUS. *Open question:* make them configurable?

### Colours (same family as the Smartphone Face watch face)
Black `#000000` background, white `#FFFFFF` main text, greys `#D1D1D1` / `#B3B3B3`, amber `#FFB000` for the accent and delays, red `#E53935` for cancellations, card background `#1C1C1C`, divider `#854F0B`.

## 2. Architecture

The watch only. **No server and no phone app**: the watch calls National Rail directly, going online through the phone's Bluetooth link or Wi-Fi.

```mermaid
flowchart LR
    subgraph Watch["Galaxy Watch (Wear OS app)"]
        Tile["TrainTileService<br/>(Tiles / ProtoLayout)"]
        App["TrainActivity<br/>(Compose for Wear OS)"]
        Repo["DeparturesRepository<br/>60 s memory cache<br/>+ last result on disk"]
        Dir["DirectionPolicy<br/>time of day + override"]
        Client["LdbClient<br/>HTTPS + JSON"]
        Tile --> Repo
        App --> Repo
        Tile --> Dir
        App --> Dir
        Repo --> Client
    end
    Client -- "HTTPS, x-apikey<br/>via phone Bluetooth or Wi-Fi" --> RDM["Rail Data Marketplace<br/>National Rail Live Departure Board<br/>(Darwin)"]
```

| Component | Job |
|---|---|
| `TrainTileService` | Draws the 6-row tile. Fetches only when tapped (refresh or swap), when the app fetches, or when first added; no timer. Tap targets: header → swap, body → open the app (or refresh, when stale or offline). |
| `TrainActivity` | A scrolling list of about 3–4 hours of trains (all fetched on open), `Show later trains`, Refresh and Swap. Bezel scrolling. |
| `DirectionPolicy` | Picks MKC→EUS or EUS→MKC from the clock, plus the override until the next switch. Stored in preferences. |
| `DeparturesRepository` | A single place for data. Serves from a 60 s memory cache, otherwise fetches. Saves the last good result to disk for offline display and instant start-up. Drops trains that have departed. |
| `LdbClient` | Runs the fetch plan below: all calls in parallel, then merges them by `serviceID`, dropping duplicates, and sorts by expected departure. Parses the JSON into `Departure`. |
| `LaterTrainsClient` | The second data source behind `Show later trains` (Staff board or Realtime Trains, chosen after testing). |
| `Departure` (model) | `std`, `etd`, `platform`, `operator`, `isCancelled`, `arrival` (at the destination, from the calling points: `et`/`at`, else `st`), `stops`, and `durationMin` (computed). |

### Data source
- **National Rail Live Departure Board** (Darwin, real-time), through the **Rail Data Marketplace** (raildata.org.uk). It's free, with no usage limit, and returns JSON.
- Auth: an `x-apikey` header with the consumer key from the user's Rail Data Marketplace subscription.
- The exact endpoint URL will be copied from the product page once subscribed (it's unconfirmed until then).
- Journey time = arrival at the destination − departure, both live where available, crossing midnight correctly. If a train has no destination arrival time, show `–`.

### Fetch plan (app open: all calls at once)
Documented limits of the public board: `numRows` up to 9 with details and 149 without; `timeOffset` and `timeWindow` up to 119 minutes each. It can't start more than 119 minutes ahead, so the furthest it reaches is about 3 h 58 min from now.

Every call is the *details* version (`GetDepBoardWithDetails`), so every train has its stop count and arrival time. The windows are spaced so no call hits the 9-train cap.

| # | Call (MK → Euston shown: MKC, `filterCrs=EUS`, `filterType=to`; reversed for Euston → MK) | Covers |
|---|---|---|
| 1 | offset 0, window 30, 9 rows | 0–30 min |
| 2 | offset 30, window 30, 9 rows | 30–60 min |
| 3 | offset 60, window 30, 9 rows | 60–90 min |
| 4 | offset 90, window 29, 9 rows | 90–119 min |
| 5 | offset 119, window 119, 9 rows | the next 9 trains after 2 h |

- Reach: 2 h plus 9 trains, about **3 h at peak and close to 4 h off-peak**. Anything later comes from `Show later trains`.
- If a 30-minute call ever returns 9 trains (the cap), the list may be missing a train, so split that window in two. Check this in testing.
- Stops = the calling points between the two stations, excluding both ends. 0 shows as `direct`.
- Journey time = arrival at the destination (from the calling points) − departure.
- About 5 small calls per app open, roughly 1–2 s in total over Bluetooth, and none while scrolling. Estimated ~0.3 mAh per open.
- The tile makes only call 1 with a 119-minute window, because it needs just 6 trains.

### When it fetches (battery)
```mermaid
sequenceDiagram
    participant U as User
    participant T as Tile
    participant A as App
    participant R as Repository
    participant N as National Rail
    U->>T: bezel to tile
    T-->>U: last list (trains that left are gone); dimmed + "tap to refresh" if over 5 min old
    U->>T: tap (stale)
    T->>R: tileBoard(direction)
    R->>N: 1 call
    N-->>R: JSON
    R-->>T: fresh list
    U->>T: tap (fresh)
    T->>A: open app
    A->>R: appBoard(direction)
    R->>N: 5 calls in parallel
    N-->>R: JSON × 5
    R-->>A: ~3-4 h of trains (the tile is updated too)
```
- No background work, no timers, no WorkManager, no GPS. Nothing runs when you don't use it.
- Estimated cost: about 0.05-0.1 mAh per call, so a tile refresh plus opening the app is about 0.3-0.6 mAh. To be measured with live data.

### Errors
| Case | Behaviour |
|---|---|
| No connection / timeout (5 s) | Show the cached list dimmed, `Offline · from HH:MM` |
| HTTP 401/403 | `Can't load trains / API key problem` |
| HTTP 5xx | `Can't load trains / National Rail unavailable` |
| Empty board | `No direct trains in the next 2 hours` |

### API key
- Stored in `local.properties` (`RAIL_API_KEY=...`), which git ignores, and compiled into `BuildConfig`. It is **never committed**, because this repo is public.
- The key is inside the APK, which is fine for a personal app installed over adb. Don't publish the APK.

## 3. Tech
Kotlin; Wear OS min SDK 30, target 36. Tiles 1.6 + ProtoLayout 1.4, Compose for Wear OS material 1.4 (`ScalingLazyColumn`, rotary input), `HttpURLConnection` with `org.json` (no extra libraries), and kotlinx coroutines. Unit tests for duration maths, direction policy and JSON parsing, using a recorded sample response.

## 4. To test once we have the API key
**How many trains, and how far ahead, can we get?** This decides whether the watch can be used to plan the return to Milton Keynes, or a later journey, by scrolling.

| Test | Documented limit (from the National Rail docs) | Result |
|---|---|---|
| Rows from one `GetDepBoardWithDetails` call | up to 9 ("between 0 and 10 exclusive") | |
| Largest `timeOffset` / `timeWindow` | 119 minutes each | |
| Furthest departure reachable | 3 h 58 min at most (offset 119 + window 119); with the 9-row cap, 2 h + 9 trains | |
| Most trains in any 30-minute window (peak, both directions) | about 5 (estimate; must stay under 9) | |
| Trains in that span, peak and off-peak, both directions | about 25 (estimate) | |
| Time for the 5 parallel calls on the watch | 1–2 s (estimate) | |
| How far the list reaches, peak and off-peak | about 3–4 h (estimate) | |

Record the results here and set the app's list length from them.

Example: at 12:00 on a weekday the Euston → MK list should reach roughly 15:30–16:00. If that's not enough to plan the 4pm train, use `Show later trains`.

**Second data source for `Show later trains` (to test):**
- **National Rail Staff Live Departure Board** (`GetDepartureBoardByCRS`). It takes a start `time` and a `timeWindow` of up to 1440 minutes, with up to 149 rows. To check: whether it accepts a future time, and whether it's free for ordinary users on Rail Data Marketplace.
- **Realtime Trains API** (api-portal.rtt.io). It's built for searches by date and time. Rate limits are 10 a minute, 100 an hour and 1,000 a day. To check: the endpoint shape, whether it shows live platforms, and whether personal use is free.

Sources: lite.realtime.nationalrail.co.uk/OpenLDBWS, lite.realtime.nationalrail.co.uk/OpenLDBSVWS, blog.realtimetrains.com (March 2026 API announcement).

## 5. Open questions (for review)
1. Should the direction switch at 12:00, or at a different time?
2. In the app, should there be a *Fast only* filter (Avanti), or just the journey time?
3. Should the stations be configurable, or stay fixed MKC ⇄ EUS?
4. Should there be a notification or complication ("your usual 07:32 is delayed")? It's left out for now to stay light on battery.

## Done when (later, build phase)
1. The tile shows live MKC ⇄ EUS trains on the watch, matching `design/tile.svg`.
2. Tapping opens the app list, which scrolls with the bezel.
3. The offline, no-trains and error states look like `design/tile-states.svg`.
4. Measured battery use is under 1% a day at 10 checks.
