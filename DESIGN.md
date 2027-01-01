# Train tile: Milton Keynes ⇄ London Euston (Galaxy Watch 8 Classic)

**Status: proposed design, for review. Nothing is built yet.**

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
Opened by tapping the tile. It opens straight away with the tile's data, then refreshes.
- A list you scroll with the bezel or by swiping; the rows scale down towards the screen edges.
- Header: the direction in amber.
- Each train is a card with two lines:
  - Line 1: `07:32 → 08:05` and the journey time `33m` on the right.
  - Line 2: platform · status · operator · number of stops (`direct` if none), e.g. `P3 · On time · LNR · 6 stops`.
  - Delayed: the departure and line 2 in amber, e.g. `7 min late (07:54)`. Cancelled: the whole card in red, with the times struck through.
- **Tap a card** for that train's stops: a second scrollable screen with station names and times.
- More trains load as you scroll. There is no *Later trains* button.
- End of list: `Updated 07:31`, a **Refresh** button (amber) and a **Swap** button (`⇄ Euston → MK`).
- Aims to show every direct train in about the next 4 hours (roughly 25, to be tested: see section 4).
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
| `TrainTileService` | Draws the 6-row tile. Tracks tile enter/leave events so it only fetches while the tile is on screen. Tap targets: header → swap, body → open the app. |
| `TrainActivity` | A scrolling list of about 4 hours of trains, a stops screen per train, Refresh and Swap. Bezel scrolling. |
| `DirectionPolicy` | Picks MKC→EUS or EUS→MKC from the clock, plus the override until the next switch. Stored in preferences. |
| `DeparturesRepository` | A single place for data. Serves from a 60 s memory cache, otherwise fetches. Saves the last good result to disk for offline display and instant start-up. Drops trains that have departed. |
| `LdbClient` | Calls the Live Departure Board `GetDepBoardWithDetails` for station `MKC` with `filterCrs=EUS`, `filterType=to`, `numRows=10`, `timeWindow=120` (or the reverse). The app makes further calls with a later `timeOffset` and merges them, dropping duplicates. Parses the JSON into `Departure`. |
| `Departure` (model) | `std`, `etd`, `platform`, `operator`, `isCancelled`, `arrival` (at the destination, from the calling points: `et`/`at`, else `st`), `stops`, and `durationMin` (computed). |

### Data source
- **National Rail Live Departure Board** (Darwin, real-time), through the **Rail Data Marketplace** (raildata.org.uk). It's free, with no usage limit, and returns JSON.
- Auth: an `x-apikey` header with the consumer key from the user's Rail Data Marketplace subscription.
- The exact endpoint URL will be copied from the product page once subscribed (it's unconfirmed until then).
- Journey time = arrival at the destination − departure, both live where available, crossing midnight correctly. If a train has no destination arrival time, show `–`.

### When it fetches (battery)
```mermaid
sequenceDiagram
    participant U as User
    participant T as Tile
    participant R as Repository
    participant N as National Rail
    U->>T: bezel to tile (enter event)
    T->>R: get(direction)
    alt cache younger than 60 s
        R-->>T: cached list
    else
        R->>N: GetDepBoardWithDetails
        N-->>R: JSON (~10 KB)
        R-->>T: fresh list (and saved to disk)
    end
    loop every 60 s while the tile is visible
        T->>R: refresh
    end
    U->>T: bezel away (leave event)
    Note over T,R: no more fetches until the next visit
```
- No background work, no WorkManager, no GPS.
- Estimated cost: about 0.05–0.1 mAh per fetch, **under 1% of battery a day** at 10 checks. To be measured after the build.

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
Kotlin; Wear OS min SDK 30, target 36. Tiles 1.4 + ProtoLayout 1.2, Compose for Wear OS material 1.4 (`ScalingLazyColumn`, rotary input), `HttpURLConnection` with `org.json` (no extra libraries), and kotlinx coroutines. Unit tests for duration maths, direction policy and JSON parsing, using a recorded sample response.

## 4. To test once we have the API key
**How many trains, and how far ahead, can we get?** This decides whether the watch can be used to plan the return to Milton Keynes, or a later journey, by scrolling.

| Test | Expected (unconfirmed) |
|---|---|
| Rows returned by one `GetDepBoardWithDetails` call | 10; one third-party project suggests 25 |
| Largest `timeOffset` accepted | under 120 minutes |
| Furthest departure reachable by chaining calls | about 4 hours ahead |
| Trains listed in that span, peak and off-peak, both directions | about 25 at most |

Record the results here and set the app's list length from them.

**Next-day journeys:** the live board is not expected to reach tomorrow. Planning the next day from the watch would need a timetable data source, still to be researched.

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
