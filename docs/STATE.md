# Status

Read first: `BRIEF.md`, `DESIGN-LANGUAGE.md`, `ARCHITECTURE.md`. Evidence in `research/`.

## Decided
- Name **Longcut**, package `io.github.norobb.longcut`. No server, no trackers, no account needed; a Google account is optional.
- Modes: on foot, ordinary bicycle, e-scooter, car. The “car mode” is read as car navigation.
- A single public repo, `norobb/longcut`: source code, website (`web/`, on GitHub Pages via `.github/workflows/pages.yml`), README and the regions as release `regions`. Source-available under MITNC-1.0.
- 16 regions in the web navigator and the app, more in the app on request, format v2 (`GRAPH_FORMAT`), catalogue v1. Boundaries in `packer/regions.json`; rebuild the packer after a change.
- Languages: en (default), de, es, ca, fr, it, pt, nl, pl, tr. No native speaker has read the last seven.
- AI services only with your own key: OpenRouter first, then Gemini. TomTom key for traffic outside the open sources.

## New in 1.1 and 1.2
- Units (metric, miles with feet or yards), home, work and school, online search (Photon, CartoCiudad), AI wish with waypoints, self-update, satellite imagery, photos (Wikimedia Commons) and reviews (Mangrove), easter eggs, e-scooter is pushed where riding is forbidden.
- Trip links (`core/src/share.rs`), opened by the app and by the navigator `web/go/`. A shared route is never swapped for another one: after leaving it, both lead back to it.
- Every release has a normal and a debug APK; the `ci` prerelease always holds the newest build of `main`. The updater offers both choices. All builds carry the same signature.
- `-Pplay`: variant without the self-updater, for Google Play.
- Real cars without Google Play: Settings → Android Auto (`CarInstall.kt`). Android Auto wants the system installer as initiator and Play as installer; through Shizuku the app starts that installer over itself. An ordinary update loses it again, one through Shizuku keeps it. Where Shizuku runs as root, the service becomes the shell user first: the installer closes at once for uid 0 ("Invalid URI: content"). The button of 1.2.1 did it on a rooted phone with Android 17 (2026-12-26).
- Reports without a GitHub account go to the public ntfy topic `longcut-app-reports`; `.github/workflows/reports.yml` turns them into issues labelled `from-app` every two hours. ntfy keeps them for 12 hours.
- House numbers of Dénia and Barcelona come from the official register besides OSM (`tools/addresses.py`, steps in `CATALOG.md`).
- Places come from Overture Maps besides OSM (`tools/places.py`). In a sample of Dénia, 16 % lay more than 250 m from their registered address.
- Regions are built by the workflow `regions.yml` (`tools/region.sh`), by hand or on request: the app posts to the public ntfy topic `longcut-map-requests`, the web navigator opens a prefilled issue `Map request: <town>` (ntfy.sh refuses posts from other websites since 2026-12-16), which the workflow answers and closes. It looks every ten minutes and when such an issue is opened, builds at most 3 per run and 24 per day and tries each five times. GitHub's schedule skips runs for hours, so a timer on the owner's server starts the workflow when a request waits on ntfy.sh; building stays with GitHub. Its memory is `requests.json` in the release `regions`. Some GitHub machines are refused by Geofabrik; that run fails early, start it again.
- Region updates: the workflow rebuilds regions whose data is older than 30 days (`ids` = `old`, daily), the app loads newer data once a day on unmetered networks, never during guidance (`RegionLoader.autoUpdate`).
- Sand beaches can be walked (`packer/src/beaches.rs`): a line along the water, joined to the ways that reach it, on foot only. Dry river beds may be crossed too; not checked on site.
- iPhone app: the port of the Android app in `ios/` with the core through `ffi/`, built and tested by `ios.yml` in the simulator only, first released on its own as prerelease `ios-v1.3.0`, from 1.3.1 on attached to the normal release, never tried on an iPhone. What differs and what is unchecked: `IOS.md`. A feature added to Android belongs in `ios/` too.
- Way wish (`data/WayWish.kt`): on a planned way, say or type how you would like to go ("rather by the sea"). Simple wishes are understood without AI, others need it. The points come from the region's map and the core routes over them.
- AI search (`data/AiSearch.kt`): the AI turns a sentence into search texts, a kind and a town; the hits always come from the region's map and Photon. The core understands plain sentences without AI too (`find` in `core/src/search.rs`).
- `tools/serve.mjs` (`tools/serve.md`): the web navigator without regions, for local use only. Its road cells come from brouter.de, whose owner does not want products on that server ([issue 1002](https://github.com/abrensch/brouter/issues/1002)).
- Live planning on Android (`data/RoadCells.kt`) and iPhone (`ios/App/Data/RoadCells.swift`) reads the same files from brouter.de, decodes them with `cells/` and routes on the phone. **Open before a wide release:** host an own copy of the RD5 files and change the address in both. Access can end without notice; installed regions keep working.
- Vehicles on the map are drawn in code (`map/Vehicles.kt`). Favourites are in `favourites.json`, home, work and school still in `spots.json`.
- `avoid` (toll, motorway, ferry, unpaved) in route and round trip requests is a surcharge, not a ban.
- Places one keeps are `favourites.json`, the parked car is `parked.json`; both stay on the device. A long press on the map sets a point instead of starting a route (`ui/spots/PointOverlay.kt`): go, save, park, share, look around.
- Google sign-in is optional; the owner decided on 2026-12-28 to add it, against the earlier "no Google sign-in". It reads name, e-mail address, picture and the next events of the own calendar with an address (`data/Google.kt`), which the destination search offers. On Android Play services' AuthorizationClient hands out the tokens; nothing is saved but the profile in `google.json`. The iPhone does without an SDK (`ios/App/Data/Google.swift`): the system's sign-in window, a code with PKCE, the refresh token in the Keychain; the row in the settings stays hidden while `GOOGLE_CLIENT_ID` is empty. An event's address goes the way of one from the contacts. Setup in the Google console: README, "Google sign-in setup".
- Google has no interface that hands an app somebody's saved places; the Data Portability API needs a client checked by Google. So they come in as files (`data/PlacesFile.kt`: KML, KMZ, GPX, GeoJSON, CSV, Takeout among them) and as shared links that name their point. Takeout's lists often hold only a link without a position; the app says how many. What a link without a point names becomes a search text.
- Short Google links (`maps.app.goo.gl`, `goo.gl/maps`) are resolved since 2026-12-29, against the earlier "not followed", because most links people share are short. Limits that must stay (`longLink` in `data/PlacesFile.kt` and `ios/App/Geo/GeoLink.swift`): only when somebody opens, shares or pastes one, HEAD over https to these two hosts only, no cookies, at most three hops, and the answer is only read, never loaded, and only if it is a map address. File imports never resolve. If a name with its address finds nothing, the address alone is searched once.
- Android offers itself for Google's map links without `autoVerify`; the user ticks each host in the system settings, so the list is short (`LinkManifestTest`). Google's page for reviews is opened with a browser selector, otherwise it would come back to Longcut. The cost, on Android 10 and 11 only: there one `autoVerify` filter makes the system check the hosts of all filters (AOSP `verifyIntentFiltersIfNeeded`), Google's fail, and so a trip link of norobb.github.io asks once which app to use. From Android 12 on each host counts for itself.
- An address from the contacts comes through the contacts app's own picker, so there is no permission for the address book. It is looked up on the device; the web and the AI only see it after a tap.
- The own position moves by `nav/Motion.kt` on the phone and in the car: `going` picks the direction, `Glide` moves the marker between fixes, `Lens` the camera. The compass counts on foot and without guidance, never while driving.
- Rerouting starts with the first "off route", waits 3 s after a new route and 5 to 30 s after failures. The direct route is computed beside the wished kind and taken if that is not there after 1.5 s.
- While guiding, `Guide.choose` takes another kind of way and `Guide.stopAt` adds a stop. With live traffic a quicker way is offered from two minutes saved on, or around a closure or an accident; one refused comes back only for two minutes more. Without live traffic nothing is offered: the choice of ways is in the list.
- An accident without a reported delay weighs 180 s when a route is chosen. That is a weight, not a measurement; it is never shown.
- Live sources since 2026-12-27 also: Servei Català de Trànsit (points only; a closure counts only where both directions are shut) and Bison Futé (a closure that is a single point only warns). Cameras: besides the region's (OSM) the DGT's official list, off by default (`live/CameraList.kt`, weekly, kept on the device, no limits in it, without Catalonia and the Basque Country). Commercial camera databases do not allow reuse; no open list with positions was found for the other regions.
- Android Auto starts with nothing but the map; search, destinations, kinds of places and settings are buttons. Only signposted limits are shown there, no assumed ones. A turn pops up as a notification only while another app is in front in the car (`nav/Seen.kt`).
- Light is a guess on ways without a `lit` tag (streets in town count as lit, everything else as dark). Where that guess carries what is said (over a tenth of the lit metres, or no more than 150 m tagged as unlit), the reason is `lit_estimated` and the warning `dark_estimated`, and the interface says "(estimated)".
- The widget “Where to?” is a phone widget. Android Auto had no public widgets for other apps on 2026-12-27; Google has announced them, built with Glance.
- On by default: online search, photos and reviews, update check. Short Google links have no switch: they are asked for when one is used. Everything else on the network is off by default, also live map and routes: the owner decided on 2026-12-28 that people opt in (welcome, hint on the home screen, settings). A saved choice survives. README, website, the location permission text and the privacy text in the settings say so; update them there when this changes.

## Route selection
- “Most scenic” looks for detours via scenic places. By car at most 1.4 · t + 5 min, otherwise 1.6 · t + 15 min, never more than 45 min extra.
- Paths that run back close alongside themselves are penalised. A route that is worse in everything is dropped.
- Closed parks and gates (2026-12-29): the packer cuts ways at the border of parks and cemeteries with `opening_hours`, and at gates with hours of their own, and puts the hours on that zero-length piece (`borders` in `packer/src/graph.rs`, section `hours` in `graph.bin`). The core blocks what is closed at the expected arrival, plans again at most twice when the real arrival says otherwise, and opens the gates around a start or destination inside (`shut`, `unlock`, `until_open` in `core/src/route.rs`). If it cannot go around, it goes through and says `closed`. Unknown hours never close anything. A gate without hours of its own never closes by itself; the hours of the park around it count at the park's border. Public holidays: only those in `holiday` (`core/src/hours.rs`); on one, hours that do not mention holidays are unknown.
- Opening hours need the local time: route and round trip requests carry `tz_s` (seconds east of UTC, filled in `Core.kt` and `Core.swift` from the region's zone, by the website from the device). Without it nothing is evaluated.
- After leaving the route, “Most scenic” may take at most 1.3 · remaining time + 3 min, otherwise “Balanced” is used.

## Checking the core on real regions
- `cargo run --release -p longcut-core --example soak -- 20 <region>/graph.bin` plans and drives 20 random trips per profile and prints what went wrong, each with a request to repeat it; `SEED` for other trips. Run it after changes to `route.rs`, `solve.rs`, `describe.rs` or `nav.rs` and compare with the version before.

## Publishing
- Signing: `~/.config/longcut/signing.properties`; without the file an unsigned APK is produced. The key is on the laptop and, encrypted, in the repository secrets.
- Regions: `CATALOG.md`. Website: `web/`, its data is built by `tools/site-data.sh`; `graph.bin`, `search.bin`, `map.pmtiles` and `web/wasm/` are checked in because the Action only uploads `web/`.
- README images: `docs/readme/make.py` (header, signs, GeoJSON and STL block), `tools/readme-shots.sh` (screenshots; look at each before checking in for whether an address is on it).

## Open
- Next release: raise `versionCode` and `versionName` in `app/build.gradle.kts` and `MARKETING_VERSION` in `ios/project.yml`, push, wait for the workflows CI and iOS, then `git tag -a vX.Y.Z` with the release notes as message (the updater shows them) and `git push origin vX.Y.Z`. CI signs and publishes the APKs; the IPA is the artifact `Longcut-unsigned-ipa` of the iOS run, uploaded by hand as `longcut-X.Y.Z-ios-alpha-unsigned.ipa`. The key is in the repository secrets since 2026-12-26 (`tools/ci-secrets.sh`).
- Closed parks only work in regions built after 2026-12-29. Rebuild them with the workflow Regions and explicit `ids`, then run Pages. Old region files keep working, and new ones open in old apps.
- App Links: `.well-known/assetlinks.json` lives in the repo norobb.github.io. For a Play release, Google's signing certificate has to be added there.

## Unverified
- Tried on an Android 16 emulator on 2026-12-27 (Dénia, made-up fixes): point, saving, parking, places in view, compass with a turned sensor, a drive with missed turns, turns ahead, and the car's map surface in the debug gallery (`car-map`, `car-map-off`, `car-map-routes`, 160 dpi). The emulator's own GL translator draws no map symbols, also with older versions; ANGLE does (`settings put global angle_gl_driver_selection_pkgs`).
- Everything new in Android Auto of 2026-12-27 in a real car or the Desktop Head Unit (the emulator image only holds a stub of Android Auto): search with the car's keyboard and voice, the lists, the limit sign (since 2026-12-28 drawn as the real road sign and placed inside the car's visible and stable area; neither seen in a car), the smoother map, the notification rule. The car's own test library has run them.
- The compass on a real phone, position updates faster than once a second, the marker's gliding on a real drive.
- The new voice phrases and the choice of system voices by ear. The texts in the seven languages besides English, German and Spanish have not been read by a native speaker.
- Google Takeout files were tested with made-up ones in Google's format, not with a real export.
- SCT, Bison Futé and the DGT's camera list have been read with real answers of 2026-12-27, not on a drive. The exact terms of the SCT feed are only known from the Generalitat's general open data page.
- A whole drive guided in Android Auto, battery on long distances, TalkBack. Longcut has opened in a real car (Android 17, 2026-12-26).
- AI and TomTom with a real key.
- Route time on a phone.
- Closed parks: routes were compared on real map data of Hamburg, Dénia, Barcelona and Alicante at noon and at night; no gate has been looked at on site.
- No lawyer has checked whether Copernicus and WorldCover are compatible with the ODbL. Sources and terms are in the `NOTICE` of each region.
- Google sign-in on Android (2026-12-28): built, parsing tested, never run against Google. No OAuth client existed yet, so signing in, a refused calendar, signing out and the message for a missing setup are untried. On the iPhone likewise: tested against made-up answers only, the window and the pages never seen.

## Releases
- Updater (install, wrong checksum, wrong certificate, same version, interrupted download) and minified release APK were tried on the simulator on 2026-12-26. Not yet on a phone.
- On ARM Linux, without `-Pandroid.enableResourceOptimizations=false` the release APK lacks manifest and resources, although the build reports success.
- `versionCode` must rise with every release and never be higher in a release than in a later CI build: Android refuses to go back.
