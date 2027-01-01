# Smartwatch Train App

A Wear OS tile for the Galaxy Watch 8 Classic showing live trains between **Milton Keynes Central** and **London Euston**, with an app screen you can scroll for more.

**Status:** step 1 built. Tile and app run on **sample data** until a National Rail API key is added. See [DESIGN.md](DESIGN.md).

![tile](design/tile.png)

## Setup
Add to `local.properties` (ignored by git, never commit it):
```
RAIL_API_KEY=your-rail-data-marketplace-consumer-key
RAIL_API_URL=base URL from the Live Departure Board product page
```
With no key, the app uses sample data and shows "Sample data" under the header.

## Build and install
```sh
./gradlew testDebugUnitTest assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```
Then add the **Trains MK ⇄ Euston** tile on the watch (long-press a tile → +).

## Code
- `data/`: model, JSON parser, fetch plan (5 parallel calls), direction policy, sources (live and sample), repository (60 s cache, disk copy for offline).
- `tile/TrainTileService.kt`: the 6-row tile, fetches only while on screen.
- `app/TrainActivity.kt`: the scrolling list with Show later trains, Refresh and Swap.
