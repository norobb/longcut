# Longcut on the iPhone

The port of the Android app in `ios/`: SwiftUI, MapLibre Native iOS 7.1.0 and the same Rust core (`ffi/`, a C ABI with JSON in and out). iOS 17 or newer. Live maps and on-device routing outside downloaded regions are off on a new installation. An upgrade keeps the saved online map setting.

**Tried only briefly on a real iPhone** (as of 2026-12-29). Most of it has run in the simulator only.

## Plan without a download

Turn on **Live map and routes** in the welcome, in the hint on the home screen or in the settings. Tap the start field, choose an address or coordinates, then choose the destination. You can also start from your current location. The phone computes alternatives as soon as both points are set. Change either endpoint above the map to plan again. Use the map button at the bottom to download regions for offline use.

In **Settings → Internet**, **Live map and routes** controls OpenFreeMap tiles and on-demand roads. While it is on, OpenFreeMap sees which map area you view and BRouter which road sections you load. For opening hours outside the regions, Overpass (OpenStreetMap) is asked for a box around the destination and, on foot or by bike, boxes along the way (`Data/Hours.swift`). **Online search** controls address lookup separately. A search the regions cannot answer sends the query and, if available, a coarse location rounded to 0.1° to Photon; any other text without digits goes there too, to look for a town of that name. Spanish house numbers may also use CartoCiudad. Coordinate pairs can be resolved locally. A search along the route while guided uses the same switches: where no region lies it asks Photon around up to three points of the next 40 km, rounded to 0.1°, and measures the detours on the roads of the trip or on road sections loaded beside that piece. If those take longer than four seconds, the list shows how far a place lies beside the route instead of the time.

The app tries the installed routing graphs first. Outside their coverage, it reads fixed 1/32-degree road sections directly from BRouter over HTTPS. A manual start can preload one section. The requested byte ranges can reveal the approximate trip area. The phone checks the file version and checksums, joins the sections using the shared Rust decoder in `cells/` and runs Longcut's own router. There is no routing API. Guidance and rerouting use the same local engine.

Up to 400 km in a straight line the app first tries a strip along that line, then a wider one, each only up to 1,200 sections. Beyond that, or if neither holds a way, it finds a rough way over land from the sizes in RD5's directories (`RoadStore.guide`), loads two sections to each side (up to 8,000 sections and 96 MB), keeps only the bigger roads far from the stops, and where the core reports a break (`gap`) loads more there, up to eight times. One such plan runs at a time. Round trips only use the strip. Neighbouring sections travel in one request (up to 512 KB), six at once; where one fails, its sections are read one by one. The planning screen shows a progress bar (`Bar`). After a wrong turn with more than 50 km left and no region here, guidance leads back to the way about 50 km further on (`wayBackOn`) instead of planning all of it again.

**What is checked:** on 2026-12-29 the Swift sources `RoadCells.swift`, `Core.swift`, `Api.swift` and `Http.swift` were built on Linux (Swift 6.1, language mode 5, with stand-ins for the time zone helpers), the road tests and the test of `wayBackOn` passed there and Dénia → Hamburg by car was planned in about 22 s with about 500 MB peak memory. The progress bar and the leading back inside `GuideService` are SwiftUI and app code and were not even compiled. That is not an iPhone build: Xcode, the simulator, a real device, Apple's `URLSession` path in `Http.swift` (read byte by byte there) and iOS's memory limit are **unchecked** until `ios.yml` runs. The in-memory road cache lasts up to an hour. New areas need connectivity. Downloaded regions offer richer scenery, local place search and street names for directions. On-demand routes estimate scenery from road attributes and lack spoken street names.

For an optional live latency check, set `LONGCUT_LIVE_TEST=1` in the Xcode test scheme and run `RoadCellsTests/testLivePlanningTime`. It prints the time for two public address lookups plus planning, then repeats the route on the warm cache. Use a release build on an iPhone to evaluate the two-second target. Network and trip length affect the result.

## What is in it
Welcome with picture pairs, regions (background download with resume, SHA-256 and format check, automatic updates, `.longcut` import, asking for a new map), search (offline, online, voice, AI), places with photos and reviews, routes and round trips with taste, via points and another start, guidance with rerouting, stops searched along the route and added while guided (with the detour each costs, on the phone and in CarPlay), avoiding stairs, natural or system voice, resume after the app was closed, shared trips and links, live traffic and speed cameras (on the map with and without a route, only where the law allows it and only with a downloaded region: the regions bring them), walk history and learning, favourites and home/work/school, the optional Google account with the next events of its calendar as destinations, settings, reports, update and crash hints, satellite imagery, easter eggs, Live Activity, home screen widget, CarPlay (switched off, see below). Ten languages, light and dark, Dynamic Type, VoiceOver labels.

Code: `ios/App/{Core,Data,Map,Nav,Live,Voice,Geo,Car,UI}`, widget and Live Activity in `ios/Widgets/`. Strings and icons come from the Android resources (`tools/ios-strings.py`, `tools/ios-icons.py`); run them after changing `app/src/main/res`.

## Checked
In the iPhone simulator with the region `web/data/new-york` and a simulated position, in light/English and dark/German: welcome, catalogue from disk, download, delete, map, settings pages, category and search, place page, routes, guidance, end of a way and the look back, round trip at a large text size, the round trip link, a received trip link, the pages for AI keys and the wish.

Logic tests (`ios/Tests`) run there too, against the real core.

**Not checked yet:**
- On a real iPhone, beyond a first short try: GPS with the screen off, voice over music and during calls, battery, haptics, Live Activity on the lock screen, the widget on the home screen
- CarPlay (never started, needs the entitlement), including the search on the way, its list and marks, traffic and cameras on the car's map, and the second route pass with live traffic (it shows "loading" until that is done)
- The search along the route, adding a stop, cameras without a route and the roundabout signs (2026-12-30): their logic ran in the tests on Linux (Swift 6.0, against the real core), the views were never seen
- The natural voice on iOS (download and playback; the engine itself was run on Linux)
- A real region download over the network, in the background
- AI and TomTom with a real key; live sources in the app
- Signing in with Google: the iOS OAuth client ID is in `ios/App/Data/Google.swift` (setup: `BUILD.md`, "Google sign-in setup"); it has never run against Google. The logic is tested against made-up answers
- Landscape, VoiceOver itself, the eight languages besides English and German

## Different from Android
| Android | iPhone | Why |
|---|---|---|
| Installs its own updates, `ci` and debug channels | Shows the release page | iOS installs no packages |
| Android Auto, instrument cluster | CarPlay with a dashboard scene; three routes to choose from | Needs Apple's `carplay-maps` entitlement: `ios/CarPlay.entitlements` is ready, not switched on (`ios/project.yml`) |
| Android Auto helper through Shizuku | Missing | Does not exist on iOS |
| Places on the way beside the car's map | List and map take turns, a button in each leads to the other | A CarPlay list covers the map |
| Spoken destination or NAVIGATE intent in the car | Missing | Would need SiriKit |
| Notification while guiding | Live Activity | |
| Guidance restarts when the system ends the app | Offered to go on at the next start | iOS does not restart apps |
| Vibration with the screen off | Only in the foreground | Haptics limit of iOS |
| `https://norobb.github.io/longcut/go` opens the app | Only `longcut:`, `geo:`, `google.navigation:` | Universal links need the paid developer account |
| Links to Google Maps can open the app, or be shared with it | Paste them into the search | A universal link needs the site's consent, and Apple does not let a share extension open its app |
| "Other app" asks which | Opens Apple Maps | No chooser |
| Google sign-in through Play services | The system's sign-in window and Google's OAuth addresses, the refresh token in the Keychain | No SDK needed |
| Key page hidden from screenshots | Not hidden | No `FLAG_SECURE` |
| Speech recognition of the system | Apple's; without on-device support the sound goes to Apple | |
| Widget | Medium size only | A small one has one target, not three |
| Natural voice freed after guidance | Freed when memory gets short | |
| Region and voice downloads in the background | Regions only | |

## Not yet ported (Android, 2026-12-27)
The core's quicker notice of a missed turn comes with the next build. Missing on the iPhone: points on the map and the parked car, contacts, places from files, search in the visible part of the map, turns, traffic and cameras ahead as a list, other ways while guiding, the gliding position and the compass, the shorter wait before a new route, voice pace and choice, Catalonia, France and the Spanish camera list, the destinations widget. The texts for them are already in `Localizable.xcstrings`.

## Building without a Mac
`.github/workflows/ios.yml` runs on macOS runners (free for public repositories) for pushes to `ios` and for relevant changes on `main` and in pull requests: tests in the simulator (light mode only, with screenshots as artifacts) and the artifact `Longcut-unsigned-ipa`.

On a Mac: `brew install xcodegen`, `ios/build.sh`, open `ios/Longcut.xcodeproj`.

## Installing
The IPA is **unsigned**; iOS does not run it as it is. These limits are Apple's and were not all tried with this build:

- **SideStore or AltStore with a free Apple ID**: they sign the IPA with your ID. The app expires after 7 days and has to be refreshed, and at most 3 such apps can be active. Keep the app extension (widget, Live Activity) when asked; without it guidance works but shows nothing on the lock screen. If the signing tool leaves out the Keychain entitlement, AI and TomTom keys cannot be saved and signing in with Google does not work.
- **TestFlight and the App Store** need the Apple Developer Program, 99 USD a year.

## Next
1. Use it longer on a real iPhone and walk a route: location and voice with the screen off, over music, battery, Live Activity, natural voice.
2. Decide about the developer account; after that TestFlight, CarPlay and the web links.
