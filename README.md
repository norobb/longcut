<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/hero-dark.svg">
  <img src="docs/readme/hero-light.svg" width="100%" alt="Longcut. Take the long way. A fingerpost offers three ways on foot from Grand Central to The Met: scenic 79 minutes, balanced 57, direct 54.">
</picture>

<p align="center">
  <b>Navigation that finds the prettiest way instead of the fastest.</b><br>
  On foot, by bike, e-scooter or car. Offline once a region is on your phone. No account needed, no server of its own.
</p>

<p align="center">
  <a href="https://github.com/norobb/longcut/releases/latest"><img src="docs/readme/cta-android.svg" height="44" alt="Download for Android"></a>
  <a href="https://norobb.github.io/longcut/go/"><img src="docs/readme/cta-browser.svg" height="44" alt="Try it in the browser"></a>
  <a href="#iphone-alpha"><img src="docs/readme/cta-iphone.svg" height="44" alt="iPhone (alpha)"></a>
</p>

<p align="center"><sub>The browser navigator covers 16 regions and runs on an iPhone too.</sub></p>

<p align="center">
  <a href="https://github.com/norobb/longcut/releases/latest"><img src="https://img.shields.io/github/v/release/norobb/longcut?label=release&color=FFCB1F" alt="Latest release"></a>
  <a href="https://github.com/norobb/longcut/actions/workflows/ci.yml"><img src="https://github.com/norobb/longcut/actions/workflows/ci.yml/badge.svg?branch=main" alt="CI status"></a>
  <a href="#install"><img src="https://img.shields.io/badge/Android-10%2B%20arm64-2C7548" alt="Android 10 and newer, arm64"></a>
  <a href="#iphone-alpha"><img src="https://img.shields.io/badge/iOS-17%2B%20alpha-59615B" alt="iOS 17 and newer, alpha"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-AGPL--3.0-59615B" alt="Licence: AGPL-3.0"></a>
</p>

<p align="center">
  <a href="#screenshots">Screenshots</a> ·
  <a href="#features">Features</a> ·
  <a href="#regions">Regions</a> ·
  <a href="#install">Install</a> ·
  <a href="#how-it-works">How it works</a> ·
  <a href="#privacy">Privacy</a> ·
  <a href="#build">Build</a>
</p>

> [!NOTE]
> The Android app has been tested in everyday use, the iPhone app only briefly so far. Please report what goes wrong: from the settings of the app, where no account is needed, or [on GitHub](https://github.com/norobb/longcut/issues/new/choose).

## Screenshots

<!-- shots -->
<p align="center">
  <img src="docs/readme/shots/home.webp" width="31%" alt="App screenshot: home">
  <img src="docs/readme/shots/three-routes.webp" width="31%" alt="App screenshot: three routes">
  <img src="docs/readme/shots/guidance.webp" width="31%" alt="App screenshot: guidance">
</p>
<p align="center"><sub>Home · Three routes · Guidance</sub></p>

<p align="center">
  <img src="docs/readme/shots/satellite.webp" width="31%" alt="App screenshot: satellite">
  <img src="docs/readme/shots/place-photos.webp" width="31%" alt="App screenshot: place photos">
  <img src="docs/readme/shots/ai-wish-route.webp" width="31%" alt="App screenshot: AI wish route">
</p>
<p align="center"><sub>Satellite · Place photos · AI wish route</sub></p>

<details>
<summary>More screens</summary>

<br>

<p align="center">
  <img src="docs/readme/shots/satellite-dark.webp" width="31%" alt="App screenshot: satellite dark">
  <img src="docs/readme/shots/saved-place-pick-building.webp" width="31%" alt="App screenshot: saved place pick building">
  <img src="docs/readme/shots/saved-places-list-dark.webp" width="31%" alt="App screenshot: saved places list dark">
</p>
<p align="center"><sub>Satellite dark · Saved place pick building · Saved places list dark</sub></p>

<p align="center">
  <img src="docs/readme/shots/dark-home.webp" width="31%" alt="App screenshot: dark home">
  <img src="docs/readme/shots/on-the-way.webp" width="31%" alt="App screenshot: on the way">
  <img src="docs/readme/shots/just-head-out.webp" width="31%" alt="App screenshot: just head out">
</p>
<p align="center"><sub>Dark home · On the way · Just head out</sub></p>

</details>

<details>
<summary>Spoiler: what happens if you keep zooming out</summary>

<br>

<p align="center">
  <img src="docs/readme/shots/space-earth.webp" width="31%" alt="App screenshot: space earth">
  <img src="docs/readme/shots/space-galaxy.webp" width="31%" alt="App screenshot: space galaxy">
  <img src="docs/readme/shots/space-moon.webp" width="31%" alt="App screenshot: space moon">
</p>
<p align="center"><sub>Space earth · Space galaxy · Space moon</sub></p>

<p align="center">
  <img src="docs/readme/shots/space-solar-system.webp" width="31%" alt="App screenshot: space solar system">
  <img src="docs/readme/shots/easter-egg.webp" width="31%" alt="App screenshot: easter egg">
</p>
<p align="center"><sub>Space solar system · Easter egg</sub></p>

</details>
<!-- /shots -->

## See it move

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/readme/runner-dark.svg">
    <img src="docs/readme/runner-light.svg" width="720" alt="Animation: a runner with a red headband takes the long way past trees, water and a signpost.">
  </picture>
</p>

Recorded from the [website](https://norobb.github.io/longcut/), with the real router and real map data.

<p align="center">
  <img src="docs/readme/showcase-routes.webp" width="720" alt="Animation: tapping the scenic, balanced and direct signs, asking for more water and choosing Brooklyn Bridge Park. The route on the map changes each time.">
  <br><sub>Three signs, three ways. Tap one, ask for more water, send it somewhere else.</sub>
</p>

<p align="center">
  <img src="docs/readme/showcase-walk.webp" width="720" alt="Animation: walking the route in 3D. A sign bends towards the next turn and a chart shows how scenic each stretch is.">
  <br><sub>Both ways walked at once. The sign bends towards your next turn.</sub>
</p>

<p align="center">
  <img src="docs/readme/showcase-hour.webp" width="720" alt="Animation: moving the start time from noon to eleven at night. The sun sets and the route changes.">
  <br><sub>Pretty at noon is not pretty at midnight.</sub>
</p>

## One trip, three ways

Grand Central to The Met, on foot, at noon:

| Sign | Time | Distance | Under trees |
|---|--:|--:|--:|
| &#9670; **Scenic** | 79 min | 5.3 km | 3.2 km |
| &#8214; **Balanced** | 57 min | 3.7 km | 1.7 km |
| &#124; **Direct** | 54 min | 3.5 km | 1.5 km |

- **Set off at ten at night** and scenic takes another line: 57 minutes, 2.7 km of it lit. It knows where the sun is.
- **By bike** scenic takes 58 minutes against 39 direct, and scores 60 of 100 for scenery against 18.
- **By car** at noon the long way takes 18 minutes instead of 14. At ten at night only one way is offered.

**Try it:** [walk it in your browser](https://norobb.github.io/longcut/go/) or [open a shared trip](https://norobb.github.io/longcut/go/#AV1T30tUQRQ-Z-b-3Lt3jfyRGtY1izDdStAsipBYafuJVBQEEaNO3sndudu9cxOFiqi3MJEgosBefIhIxIIgrJck6K23CnrqUSiiPyDp7rZGNi9nzpzvm_PNdxgAaD7FlM_iyFOB118YLPmi4LOwGEjBnzgzbn3LCe3I08-T-u2VcTtDNLfBqXPseZwjPVHrjov7zS32pt7BWkIDuoj1oC_gFkqnscmo3dy7saa2o8Fu2tC-71xrB7VNuq-jo2UKd6HRqlPi1KFGCcIdbMNmXofO5k8UIWt1GaAhQRNMQAqgEQsMHUhzm4YpalHLMdqtbVaXlU2Z6cO9_ak977AZ9n4kRt8NMnAG87E2cATzd4nWfYGkS2TrHpJ7Td0eA7sJ9mjYN0u049-QdG_Dzl6t3cR1JnUtTAursw27t-PeLswdIAPfsQ4A0lVziiwcVQCUJHoMaDgcBkuPuXc08JmUIopUyJKcUjuBlBcCoFGNFNxDgS-5XIMyIX1u6WVhkIeREnykAtXLFLNCcfJB6RKXlbYVApKkppcxkM5xMeT_vc0CcJ1yUwCyGqsaSFXDam5U61rqT3R12DhQYGrCG-ahl-OxioZ8Lr1-IX0uVIVDzaqomgoFNNDHmOLhVwssX0QqCMXQBxv0yGfD_JYGdikMilwmyQqmG2NohxRTidYhJQIJZtXPV3j-OvSBEV2JWcjJA7y2hHAQKAsV1OTHRwQXLHsojGXi2z3c-ZY0djrQkOdCJu38bHnDszkuR4uscHleW6ZzNJ2B9afVTu-kGA0KTHgn4ojHRdXivqAtDjQeE2H5bWGcML1_cM9x0xv8RUkG6s8KHhaWZmVihpCr3dky_qQPDchYj_AHncT3lpEB93SpPIPy8NiwmsZFlDftAxmoXXNerCh4hl_IlH7fbcpAzX__awF3t824u8C-KvhYKRBSgZ7MY4Jd-g1krw) from Hamburg's town hall to the Elbphilharmonie; the whole route is in that link. The numbers come from the routes the website ships ([`routes.json`](web/data/new-york/routes.json)).

## Features

### &#9670; Finding the way

- **Three ways**, each with its extra time. Or say when you have to be there.
- **Say what you want to pass**, "along the sea", and the way is planned again. Sea, woods, old town, views, quiet and shade work without a key.
- **Reasons from the route data:** water, trees, old streets, views, quiet.
- **Round trips** of 30, 60 or 90 minutes.
- **Time of day:** sun position computed offline, for shade in summer, sunsets at viewpoints and lit streets at night.
- **Closed parks and gates:** where the map knows the opening hours, the route goes around. A note says so if your start or destination lies inside.
- **Foot, bike, e-scooter, car.** The scooter is pushed where riding is banned and walking allowed (riding rules modelled for Germany and Spain, elsewhere pushing is assumed).
- **Avoid** toll roads, motorways, ferries, unpaved roads or stairs.

### &#8214; On the road

- **Guidance** on screen, by voice (everything, warnings only or off) and by vibration. Map tilted with buildings or flat, turning with you or north up.
- **Swipe the sign** to see the turns ahead, take another way or add a stop without ending the guidance.
- **Natural voice**, female or male, downloaded once (129 MB) and spoken on the phone. No Catalan.[^voice]
- **Android Auto:** search, destinations, places nearby, speed limits, fuel, chargers, parking and food along the route. Route choice follows live traffic when it is on; voice and settings stay in reach during guidance.
- **Traffic when driving**, off until switched on: accidents, jams, roadworks and closures on German motorways, in Spain, Catalonia, France (national roads), the Netherlands and New York, more with a [TomTom key](docs/LIVE-PLANNING.md) (free). A quicker way is offered, never taken by itself.
- **Speed camera warnings** for fixed cameras. Off out of the box in Germany, France, Switzerland and Italy, where they are banned.
- **Your car on the map:** arrow, city car, estate, sports car, camper van or snail, in six colours.

### &#124; Places and sharing

- **Search** places, addresses, shops with opening hours and coordinates, offline first. Home, work, school and places under your own names. Short plus codes with a town work too.
- **Search in whole sentences**, "where can I eat fish in Dénia tonight", and **AI wishes** that become a route. Your own key.
- **Press and hold the map:** save or share a point, see what is around, or remember where you parked.
- **Trip links:** whoever opens one is guided along exactly the same route, in the app or [in the browser](https://norobb.github.io/longcut/go/). The browser navigator can hide start and destination before sharing, save GPX and read pasted trip, `geo:` and map links.
- **Import** KML, KMZ, GPX, GeoJSON and CSV, Google Takeout among them. Export as GPX, with start and end cut off.
- **Google Maps links:** share one with Longcut or paste it into the search, short ones too. Android can also open them directly after a setting ([how](docs/GOOGLE-MAPS-LINKS.md)).
- **Contacts and calendar:** addresses from your contacts without access to the address book; with a Google sign-in, the next events that have an address.
- **Place pages** with Wikimedia Commons photos, Mangrove reviews and a look-up on Tripadvisor, Yelp or Wikipedia. **Satellite view** from public orthophoto services.

### And the rest

- **Offline:** a region carries map, relief, routing graph and search index.
- **Updates** come by themselves, as release or CI build. Map data is rebuilt about once a month and fetched on Wi-Fi.
- **A first start with picture pairs** instead of sliders; it learns quietly from your feedback.
- A record of past walks, two home screen widgets, `geo:` links. Metric or miles.
- **Ten languages:** English, German, Spanish, Catalan, French, Italian, Portuguese, Dutch, Polish, Turkish.

What changed in each version is on the [releases page](https://github.com/norobb/longcut/releases).

## Regions

> [!IMPORTANT]
> **Download the region you walk, ride or drive in. It is strongly recommended.** [Live map and routes](docs/LIVE-PLANNING.md) (long trips, opening hours, a free TomTom key) is the fallback for places where you have none.

A downloaded region is better in every way:

- **Works without internet**, also in a dead spot or abroad without mobile data.
- **Prettier routes:** scenery is scored from the region's own data, live routes only estimate it.
- **Better directions:** street names, motorway exit numbers and signposts, sights along the way.
- **No waiting for roads** to load, and **less goes online** ([Privacy](#privacy)).

16 regions and those people asked for, downloaded inside the app from the [`regions` release](https://github.com/norobb/longcut/releases/tag/regions) and checked against their SHA-256. Newer map data comes by itself on Wi-Fi.[^sizes]

<details>
<summary><b>All 16 regions and their sizes</b></summary>

<br>

| Region | Country | Size |
|---|:-:|--:|
| Alicante & Elche | ES | 44&nbsp;MB |
| Amsterdam | NL | 118&nbsp;MB |
| Barcelona | ES | 122&nbsp;MB |
| Cinque Terre | IT | 29&nbsp;MB |
| Dénia & Costa Blanca | ES | 59&nbsp;MB |
| Edinburgh | GB | 51&nbsp;MB |
| Hamburg | DE | 165&nbsp;MB |
| Istanbul | TR | 81&nbsp;MB |
| Kraków | PL | 96&nbsp;MB |
| Lisbon | PT | 77&nbsp;MB |
| Madrid | ES | 145&nbsp;MB |
| New York | US | 132&nbsp;MB |
| Paris | FR | 223&nbsp;MB |
| Prague | CZ | 94&nbsp;MB |
| San Francisco | US | 51&nbsp;MB |
| Valencia | ES | 91&nbsp;MB |

</details>

**Your area is missing?** Ask for it on the regions page of the app, no account needed. It usually shows up in about half an hour. In the web navigator, the link under the region list opens a public GitHub issue to send with your GitHub account. Requested regions are for the app only.

## Install

### Android

Android 10 or newer on an arm64 phone (nearly every phone of the last years).

1. Open [the latest release](https://github.com/norobb/longcut/releases/latest) on your phone and tap `longcut-<version>.apk`, the one **without** `-debug`.
2. Open the file. Android asks whether your browser may install apps, because Longcut is not in the Play Store. Allow it and tap **Install**; you can switch that off again afterwards.
3. Open Longcut. A short introduction shows what it can do. **Skip** leaves it, **Settings** shows it again.

<details>
<summary>Updates, debug and CI builds</summary>

<br>

The app looks for new versions and installs them on a tap. The `-debug` APK is larger, slower and only for hunting faults. The newest untested build of `main` is in the [`ci` prerelease](https://github.com/norobb/longcut/releases/tag/ci); the **CI** channel in the settings follows it and takes a release instead when that is newer. All builds can replace each other, except that Android never goes back to an older version.

</details>

> [!TIP]
> Android Auto only shows navigation apps that look as if they came from Google Play. Longcut can arrange that: **Settings → Android Auto**. It needs the free app [Shizuku](https://shizuku.rikka.app/), asks you to confirm one more installation and keeps your data. After an update, do it again if Shizuku was not running.

### iPhone (alpha)

<details>
<summary>iOS 17 or newer, signed with your own free Apple ID</summary>

<br>

1. Set up [SideStore](https://sidestore.io) or [AltStore](https://altstore.io) on your iPhone, following their guide. You need a computer once for that.
2. Download the `.ipa` from [the latest release](https://github.com/norobb/longcut/releases/latest) on the iPhone.
3. Add the file in SideStore or AltStore and sign in with your Apple ID. If it asks about the app extension, keep it: it shows the next turn on the lock screen.
4. Refresh the app there every 7 days, or iOS stops opening it. That is Apple's rule for free accounts.

Tried only briefly on a real device. Use files from 1.3.1 on. What differs from Android: [docs/IOS.md](docs/IOS.md).

</details>

### First steps

1. **Get a map.** Tap **Regions** and download one (recommended), or turn on **Settings → Internet → Live map and routes**.
2. **Choose a destination.** Search, or press and hold the map. The start is your location or any place you pick.
3. **Pick a sign:** Scenic, Balanced or Direct.
4. **Say where you want to walk** with the button below the destination: "along the sea", "through the woods". Whole sentences need a key from an AI service.
5. **Tap Start.** No destination? **Just head out** gives you a round trip.

## How it works

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/readme/how-dark.svg">
    <img src="docs/readme/how-light.svg" width="460" alt="How it works: open data goes into the packer, which builds a region file and rates it for beauty. A Rust core plans, guides and searches on it, for Android, iPhone and browser.">
  </picture>
</p>

One Rust core does the work: the phone calls it through JNI or FFI, the website through WebAssembly, JSON in and out. Every stretch of street has a time and a beauty between 0 and 1. Ugliness counts squared, so a very pretty street is worth a much longer way than a mediocre one. Scenic takes the way with the least discomfort that still fits a time budget.

- The beauty model learned from how people rated **212,212 photos**. On areas it had never seen it agrees with people better than a hand-written rule (rank correlation 0.641 against 0.486).
- The constrained search is checked against exhaustive search on small graphs, **4,000 cases** per run.
- **On a phone** the three signs take about 10 to 120 ms for walks of up to 8 km, and about 1 s for a 17 km bike ride ([measured](docs/ROUTING.md#measured)).

Formulas, diagrams and measurements: [docs/ROUTING.md](docs/ROUTING.md).

## Privacy

No account needed, no tracker, no server of ours. Routes are computed on the phone, and your exact position stays there unless you share it, for example in a trip link. Online search and Live map and routes do tell some services roughly which area you are interested in. Signing in with Google is optional.

**Online out of the box:** online search, photos and reviews, update check. Everything else that goes online is off or happens only when you ask for it. Each feature that is on can be switched off.

<details>
<summary><b>Every feature that goes online, and what it sends</b></summary>

<br>

| Feature | Out of the box | Talks to | What goes out |
|---|:-:|---|---|
| Online search: when the region has nothing fitting, for a town of the name typed, and for the AI search | on | [Photon](https://photon.komoot.io) | What you typed or the AI made of it, the app language, your position or the named town rounded to 0.1°. A search along the route where no region lies: up to three points of the next 40 km, rounded to 0.1°, with the kinds of places or the words searched for |
| Spanish house numbers, part of online search | on | [CartoCiudad](https://www.cartociudad.es) | The address you typed, sometimes with the town |
| Photos and reviews, when a place page opens | on | [Wikimedia Commons](https://commons.wikimedia.org), [Mangrove](https://mangrove.reviews) | The place's coordinates |
| Update check for the app and for your regions, at most daily at start; downloads on Wi-Fi | on | GitHub | Ordinary requests, among them for the regions you have |
| Trip link | when you share it | Whoever you send it to | The route, its name and the way of travelling, start and end cut off if you like. It sits behind the `#`, which browsers do not send to the server |
| Report a problem | when you send it | [ntfy.sh](https://ntfy.sh), from where [a workflow](.github/workflows/reports.yml) makes a public issue within a few hours; or GitHub, in your browser | What you wrote, app version, phone model, Android version, regions, the crash report if attached. Public, also while it waits on ntfy.sh. Shown to you first |
| Region list and downloads | on request | GitHub | An ordinary request |
| Ask for a missing map, in the app | when you send it | [ntfy.sh](https://ntfy.sh), from where a workflow on GitHub builds the map and adds it | The town you typed, or the place rounded to 0.01° (about 1 km). No name. Public there |
| Ask for a missing map, in the web navigator | when you send it | GitHub, in your browser, where the same workflow reads it | The town you typed, in a public issue under your GitHub account |
| Natural voice | on request | GitHub (sherpa-onnx release) | An ordinary request |
| Reviews on Google Maps | on tap | Google, in your browser | The place's name and address |
| Short Google Maps link (`maps.app.goo.gl`, `goo.gl/maps`) | when you open, share or paste one | Google | The link and an ordinary request with the app's name and version. The Google page itself is not loaded. A link without a position becomes a search text and goes the way of the online search |
| Streamed map (Live map and routes) | off | [OpenFreeMap](https://openfreemap.org) | Which map tiles you look at |
| On-demand roads outside installed regions (Live map and routes) | off | [BRouter](https://brouter.de) | Byte ranges for road sections near a chosen start and along the trip. These reveal the approximate area, and along a whole trip roughly where it starts, goes and ends (sections are about 3 km) |
| Opening hours outside installed regions (Live map and routes) | off | [Overpass](https://overpass-api.de) (OpenStreetMap) | A box of about 2 km around the destination or a place you open and, on foot, by bike or e-scooter, boxes along the way. No name and no exact position |
| Opening hours no map has (Live map and routes), for a place you open or plan to | off | The place's website; TomTom with your key | The website sees an ordinary request. TomTom receives the place's name and its position rounded to about 100 m |
| Satellite view | off | EOX, USGS, IGN (France and Spain), PDOK, GUGiK, ČÚZK, Hamburg LGV | Which map tiles you look at |
| Traffic, accidents and closures, car only | off | Autobahn GmbH, DGT, Servei Català de Trànsit, Bison Futé, NDW, NYC Open Data, TomTom with your key | Motorway numbers or, for TomTom, the area |
| Official list of speed cameras in Spain, once a week | off | DGT | An ordinary request; the whole list comes and stays on the phone |
| Google account: name, e-mail address and picture | when you sign in | Google | A request with your access token; on Android through Google Play services. The picture is loaded again when you open the settings |
| Events from your Google calendar, the next 14 days | when you signed in and allowed it | Google | A request with your access token when you open the search or the settings, at most every 5 minutes while it works |
| AI wish | your key | Gemini, OpenAI, Anthropic or your compatible service | Your sentence, names and kinds of places nearby; for a wish about a planned way, of places along it, with roughly how far along and off it they lie. No coordinates |
| AI search, by itself for a sentence or question, else on tap | your key | the same | Your search text, the names of your regions and of the town you are in, the app language. No coordinates or streets |
| AI route description | your key | the same | Numbers, and names along the way. No coordinates, streets or destination |

</details>

An address picked from your contacts is looked up on the phone only; it goes to the online search if you tap that. Saved places, the parked car and suggestions never leave the phone unless you share them. Your saved places in Google Maps come in as a file from Google Takeout: Google has no interface that gives them to an app, signed in or not.

If you sign in with Google, the phone keeps your name, e-mail address and the address of your picture. Events are held in memory only, never written down, and their titles go nowhere. The address of an event is treated like one from your contacts. Access tokens are not saved by the app; on the iPhone, the token that renews them is in the Keychain. Signing out deletes all of it and takes the permission back at Google; without a connection that last part fails, then remove Longcut under [your Google account's connections](https://myaccount.google.com/connections).

Each of the features that is on can be switched off in the settings. The voice of your phone and its location service follow the phone's own rules. The website loads everything from GitHub Pages and contacts nobody else. If you ask for a map in the navigator, it opens GitHub in a new tab.

### Location and permissions

Your location is used to **plan from where you are** and to **guide you**. Longcut does not follow you when you are not using it; while guiding it keeps reading your position with the screen off and shows that with a notification (iPhone: the location indicator and Live Activity). **You may say no:** then pick the start yourself. Turn by turn guidance needs the precise location.

| Permission | What for | Without it |
|---|---|---|
| Notifications (Android) | Next turn with the screen off | Turns only with the app open |
| Microphone and speech | Only when you tap the microphone | You type |
| Install apps (Android) | Longcut's own updates | You update by hand |

## Limits and untested

> [!WARNING]
> Longcut reads a map, not the road. A way it suggests may be closed, locked or unpleasant today. Look up.

- The iPhone app is an [alpha](docs/IOS.md), CarPlay switched off. The browser navigator is tested in Chromium with simulated GPS, not on an iPhone, and browsers pause GPS when the screen locks or the tab is hidden.
- The Android app has been tested in everyday use (2026-12-29), including Android Auto in a real car, battery use, TalkBack, Google sign-in, AI and TomTom with real keys.
- The Shizuku way into Android Auto works in everyday use, but a later Android or Android Auto may close it.
- Trip links open the app directly only in the APKs published here. A build of your own opens the browser, where a button opens the app.
- The beauty model learned in Great Britain; elsewhere it has only been judged by eye. Now and then it likes a wall.

## Build

Rust (pinned in [`rust-toolchain.toml`](rust-toolchain.toml)), JDK 21 and the Android SDK (compile SDK 37.2) with an NDK.

```sh
git clone https://github.com/norobb/longcut
cd longcut
cargo test -p longcut-core        # the routing core
tools/app-native.sh               # Rust library into app/src/main/jniLibs
./gradlew :app:assembleDebug      # the APK
```

Signing, CI, website, regions, README art and Google sign-in: [docs/BUILD.md](docs/BUILD.md). How to contribute: [CONTRIBUTING.md](CONTRIBUTING.md).

## Repository

| Folder | What is in it |
|---|---|
| [`core/`](core/) | Format, costs, search, guidance. No network, no Android |
| [`packer/`](packer/) | Builds regions from OpenStreetMap and rasters |
| [`ml/`](ml/) | The beauty model |
| [`jni/`](jni/), [`wasm/`](wasm/) | Thin shells around the core |
| [`app/`](app/) | Android app |
| [`ios/`](ios/), [`ffi/`](ffi/) | iPhone app and its shell |
| [`web/`](web/) | Website; [`web/go/`](web/go/) is the navigator |
| [`brand/`](brand/) | Mark, icon, font |
| [`tools/`](tools/) | Build and test scripts |
| [`docs/`](docs/) | [Architecture](docs/ARCHITECTURE.md), [routing](docs/ROUTING.md), [design language](docs/DESIGN-LANGUAGE.md), [engineering journal](docs/ENGINEERING_JOURNAL.md), [risks](docs/RISKS.md) |

## Data and licences

The code is [AGPL-3.0](LICENSE). Data keeps its own licence:

| Data | Licence |
|---|---|
| [OpenStreetMap](https://www.openstreetmap.org/copyright), map and routing graph | ODbL 1.0 |
| Region packages | ODbL 1.0, with a `NOTICE` naming every source |
| [ScenicOrNot](https://scenicornot.datasciencelab.co.uk), model training | ODbL 1.0 |
| [ESA WorldCover 2021](https://esa-worldcover.org) | CC BY 4.0 |
| [Meta and WRI canopy height maps](https://ai.meta.com/blog/world-resources-institute-dino-canopy-height-maps-v2/) | CC BY 4.0 |
| [Copernicus DEM](https://dataspace.copernicus.eu/explore-data/data-collections/copernicus-contributing-missions/collections-description/COP-DEM), [Mapterhorn](https://mapterhorn.com/attribution) and national elevation models | their own terms |

The full credit lines are in the app under sources and in each `NOTICE`. No lawyer has checked whether the Copernicus and WorldCover terms sit well with the ODbL.

## Credits

[MapLibre](https://maplibre.org), [Protomaps](https://protomaps.com), [PMTiles](https://github.com/protomaps/PMTiles), [three.js](https://threejs.org), [fst](https://github.com/BurntSushi/fst), [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx), [ONNX Runtime](https://github.com/microsoft/onnxruntime), [Supertonic](https://github.com/supertone-inc/supertonic) (model under [OpenRAIL-M](https://huggingface.co/Supertone/supertonic-3)), Material Symbols, Noto Sans, and [National Park](https://github.com/benhoepner/National-Park), a typeface drawn from the routed wooden signs of the US National Park Service. Design rules owe to Swiss and German trail signs, [unslop](https://github.com/heydamir/unslop) by Damir Sokolovsky (CC BY 4.0) and [Hallmark](https://github.com/Nutlope/hallmark).

[^voice]: Size from `DOWNLOAD_BYTES` in the app, 128,774,318 bytes.
[^sizes]: Sum of the files per region as listed in the release's `catalog.json`, in millions of bytes, on 2026-12-26. Regions are rebuilt from time to time, so sizes change.
