# Architecture

## Decisions
| Topic | Decision | Reason |
|---|---|---|
| Routing | Own Rust core (`core/`), the same on the phone (JNI) and in the browser (WASM) | Scenicness per edge, personal taste, time of day and a hard time budget at once; evidence in `research/routing.md` |
| Method | Minimise displeasure `Σ t·(1−scenicness+λ)` subject to `Σ t ≤ Budget`; Lagrange, then exact label search | Provably optimal on small graphs, on large ones the remaining gap is reported |
| Map | MapLibre Native (OpenGL), Protomaps extract and Mapterhorn relief as PMTiles | Ready to cut, offline, free licence; `research/map.md` |
| Interface | JSON in, JSON out (`core/src/api.rs`) | One contract for JNI and WASM |
| Data | Code AGPL-3.0; region packages ODbL 1.0 with `NOTICE` | Share-alike of the OSM data |

## Folders
- `core/` format, cost, search, guidance, description. No network or Android dependency.
- `packer/` builds regions from OSM and rasters. One program with subcommands.
- `ml/` training and testing of the scenicness model (Python), result `ml/model.json`.
- `jni/`, `wasm/`, `ffi/` (C ABI for the iPhone) thin wrappers around `core::Engine`.
- `web/` website with the core in the browser.
- `app/` Android (Kotlin, Compose).
- `ios/` iPhone (SwiftUI, MapLibre Native), state and limits in `IOS.md`.
- Raw data `build/umweg/data`, map tiles `build/umweg/maps`, finished regions `build/umweg/regions/<id>/`.

## Region
`<id>/`: `graph.bin` (`core/src/format.rs`), `search.bin` (`core/src/search.rs`), `map-<date>.pmtiles`, `relief-<date>.pmtiles`, `region.json` (name, data date, sizes, SHA-256), `NOTICE`.
Extents (south, west, north, east) are in `packer/regions.json`; requested regions are only in the catalogue (`docs/CATALOG.md`).

## Steps in the packer
1. `osm.rs` reads the extracts, limited to the extent.
2. `access.rs` derives the access bits per profile from tags (rules in `research/rules.md`).
3. `graph.rs` splits ways at junctions, removes disconnected islands per profile, sorts spatially.
4. `features.rs`: `Env::new(bbox, …)` loads rasters and OSM areas; `Env::at(point)` returns features for edge (u8) and model (f32); `Model` evaluates `ml/model.json`. The same function produces the training data for Great Britain.
5. `search.rs` collects places, streets, house numbers, categories. Where OSM lacks house numbers (Spain: Dénia, Barcelona), `tools/addresses.py` writes the official ones from Overture Maps as a TSV that `search build` takes beside the extracts; for the same street and number OSM wins. A street the register alone knows is one entry per municipality. Where OSM lacks restaurants and shops (Dénia, Barcelona, Hamburg), `tools/places.py` adds those from Overture Maps as a `.places.tsv`, leaving out closed ones, low confidence and positions that can't be right. OSM always wins: a row of a similar name and trade within about 150 m (hotels and malls: a two-word name within 1.5 km) is dropped and at most fills an empty phone, website and address. Listed places rank below the same place from OSM.

## Cost (`core/src/cost.rs`)
Time, safety time (also applies to “Direct”) and displeasure. Dangerous roads, unlit remote ways at night and pushing have fixed surcharges that scenicness cannot offset. `avoid` (`toll`, `motorway`, `ferry`, `unpaved` = gravel, ground, sand) is a strong surcharge of the same kind, not a ban: a place only reachable that way still gets a route. The e-scooter is pushed where riding is forbidden and walking is allowed. `sac_scale` (hiking difficulty) from grade 3 is blocked.

## Rules for everyone
- Docs, commit messages, pull request texts and new code comments are English; existing German comments stay until the code around them is touched. Identifiers are English, and as little code as necessary.
- No number in the docs or the app without a measurement.
- Keep commands short: split long ones and run them in parallel or in the background, at most one heavy build at a time.

## Contract app ↔ core
Kotlin class `io.github.norobb.longcut.core.Native` (library `liblongcut.so`, crate `jni/`):
```kotlin
object Native {
    external fun open(root: String): Long          // folder with <id>/graph.bin etc.; 0 = error
    external fun call(handle: Long, req: ByteArray): ByteArray   // UTF-8 JSON, from any thread
    external fun close(handle: Long)
}
```
Request `{"m":"<method>","p":{…}}`, response `{"ok":…}` or `{"err":"<Err>"}`. Types: `core/src/api.rs`.

| Method | Input | Output |
|---|---|---|
| `regions` | `{}` | `[Meta]` of the loaded regions |
| `reload` | `{}` | like `regions`, after loading/deleting a package |
| `route` | `RouteReq`, `via`: up to 10 waypoints `[lat,lon]` in order; `avoid`: any of `toll`, `motorway`, `ferry`, `unpaved` (also when rerouting) | `Routes`; one continuous route, `skipped_via`: indices left out (>500 m from the way or unreachable) |
| `round` | `RoundReq`, `avoid` as above | `Routes` (up to 3 suggestions, `kind` = `round`) |
| `detours` | `DetoursReq`: `line` of the running route or a piece of it, also one from a link, `at`: up to 200 points, `profile`, `time`, `live`, `avoid`, `tz_s` as for the route | `[seconds or null]`, one per point: what leaving the route for it and coming back takes longer; `null` = no way there and back, or over 40 minutes for both; a stretch of the route that is not the quickest does not count as time saved when the stop misses it; `outside_region` if no loaded region knows the line. With stops ahead ask once per piece between them |
| `search` | `SearchReq`; `q` may also be coordinates (decimal or degrees/minutes/seconds, `O` = east) | `[Hit]`; `kind` = `coordinate` even without a region; `missing`: requested house number that the street lacks |
| `reverse` | `{"at":[lat,lon]}` | `Hit` or `null` |
| `sun` | `{"at":[lat,lon],"time":unix}` | `{"az":…,"alt":…,"sunset":unix or null}` |
| `nav_start` | `{"route":Route,"profile":…,"state":NavState?}` | `NavView` or `null` |
| `nav_fix` | `Fix` | `NavView` |
| `nav_stop` | `{}` | `null` |
| `share` | `{"route":Route,"profile":…,"title":"…","from_m":…?,"to_m":…?}`; the metres cut off the ends (hiding home) | `{"code":"…"}`; `too_close` if the cut leaves under 50 m |
| `open_share` | `{"code":"…"}` | `{"route":Route,"profile":…,"title":"…"}`; `bad_request` for anything damaged, cut off or from a newer version |

`route` and `round` compute for 0.1–2 s: never on the main thread, and only the latest request counts.

## Trip links
`https://norobb.github.io/longcut/go/#<code>`, in the app also `longcut://go/#<code>`. The code (`core/src/share.rs`) holds the complete route, so the receiver needs neither the region nor the same data version and is guided the same way, turn for turn (`tools/share-test.mjs`). It sits behind the `#`, which browsers do not send to the server. A shared route carries no scenery features (`Seg.f` is zero): never learn taste from it. A new layout gets a new version byte; old codes have to stay readable.

## App
- Package `io.github.norobb.longcut`, minSdk 29, targetSdk 37, only `arm64-v8a` (release) and additionally `x86_64` (debug, emulator).
- Region packages under `filesDir/regions/<id>/`. Map and relief via `pmtiles://file://…`.
