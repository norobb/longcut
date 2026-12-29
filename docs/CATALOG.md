# Regions in the release

The app loads regions from the GitHub release `regions`. The address is in the app in one place (`data/Regions.kt`):
`https://github.com/norobb/longcut/releases/download/regions/catalog.json`

## region.json

`id`, `name` (language → name), `country`, `bbox` (south, west, north, east), `osm_date`, `format` (version of `graph.bin`) and `files` with `name`, `size`, `sha256`. A region consists of `NOTICE`, `graph.bin`, `search.bin`, one `map-<date>.pmtiles` and one `relief-<date>.pmtiles`.

`graph.bin` may end with a section of opening hours (since 2026-12-29). `format` stays the same: older apps ignore the section, and files without it load.

## catalog.json

`format` is 1. `regions` is sorted by `id`; each entry is the `region.json` with `size` (total) and with the file names in the release, `<id>-<name>`. The files sit next to `catalog.json`, the catalogue contains no addresses. A file must be smaller than 2 GB.

## Building

One command builds a region from public sources into `<out>/<id>/` (Linux; needs cargo, curl, jq, osmium, gdal and python3 with duckdb):

```
tools/region.sh <id> <out>
```

It picks the smallest set of Geofabrik extracts, fetches only the raster tiles and windows it needs, cuts map and relief and writes `NOTICE`, `region.json` and `def.json`. The relief credits come from Mapterhorn's coverage, the Places credits from what `places.py` printed; house numbers only for Spain. `LONGCUT_REGIONS=<file>` (format of `packer/regions.json`) builds regions that are not in the repository; for `release catalog` and `check` point it at `<out>/<id>/def.json`.

The workflow "Regions" (`.github/workflows/regions.yml`) does the same and publishes: by hand with `ids` of `packer/regions.json` or with `place` ("lat,lon" or a town).

## Requests

The app posts `{"at":[lat,lon]}` or `{"q":"<town>"}` to `https://ntfy.sh/longcut-map-requests`. The website opens a prefilled issue, `Map request: <town>`, because ntfy.sh has refused posts from other websites [since 2026-12-16](https://blog.ntfy.sh/2026/12/16/abuse-cross-site-publishing/). Blank issues are off, so the address names the template `.github/ISSUE_TEMPLATE/map.md`; the workflow goes by the title, since outsiders cannot set labels.

A new request issue starts the workflow at once; besides, the workflow looks every 10 minutes (GitHub often starts scheduled runs late, and stops them after 60 days without activity in the repository). Anyone can write in both places, so only numbers reach a build; the name comes from the biggest town in OpenStreetMap, the extent is about 40 x 40 km. A spot at least 5 km inside a region is already covered. Limits (`tools/requests.mjs`): 3 builds a run, 24 a day, a failure is tried five times, nothing new once the release holds 800 files. A town that is not found is not tried again. What happened to a request is in the asset `requests.json`, by the ntfy message id or `issue-<number>` and without its text. An issue gets a short comment and is closed once its map is built, exists already, has no such town or failed five times; until then it stays open and waits. After a build with request issues around, the workflow starts itself once more, for those that failed or found no room.

Requested regions are not on the website: GitHub Pages only carries the regions of `packer/regions.json`.

## Publishing by hand

`search.bin` of the Spanish regions (`denia`, `barcelona`) also holds the register's house numbers, named in their `NOTICE`:

```
tools/addresses.py <id> <id>.tsv        # pip install duckdb; prints datasets and licences
cargo run --release -p longcut-packer --bin search -- build <S,W,N,E> <regions>/<id>/search.bin <extract>.osm.pbf… <id>.tsv
```

`search.bin` also holds places from Overture Maps. The `NOTICE` names the sources and carries the licence texts and Foursquare's notice (`packer/licences/`); after a change of release or region, compare the sources the tool prints with `places()` in `packer/src/bin/release.rs`.

```
tools/places.py <id> <id>.places.tsv    # pip install duckdb; prints datasets and licences
```

Pass it to `search build` beside the other files.

Then, for every region:

```
OSM_DATE=YYYY-MM-DD cargo run -p longcut-packer --bin release -- region <id> <regions>/<id>
cargo run -p longcut-packer --bin release -- catalog <output> <regions>/<id> …
cargo run -p longcut-packer --bin release -- check <output>/catalog.json <regions>
```

Then upload everything from `<output>` to the release. `check` recomputes all checksums and compares catalogue entries and `NOTICE`.

A `.longcut` file for import is a ZIP of the five files and `region.json`, without folders.

Towns that people ask for are looked up in GeoNames' `cities500` ([geonames.org](https://www.geonames.org), CC BY 4.0). No row of it ends up in a region.
