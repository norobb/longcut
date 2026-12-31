// Precomputes the website's starting routes with the built core and checks the data while doing so.
//   node tools/site-routes.mjs <region> <web dir>
import { readFileSync, writeFileSync, statSync } from 'node:fs';
import assert from 'node:assert/strict';
import { createEngine } from '../web/js/engine.js';
import { clock } from '../web/js/time.js';

const [id, web] = process.argv.slice(2);
// All public places.
const SITES = {
  'new-york': {
    tz: 'America/New_York',
    from: ['Grand Central', [40.75270, -73.97720]],
    to: ['The Met', [40.77920, -73.96250]],
    places: [['Times Square', [40.75800, -73.98550]], ['Battery Park', [40.70330, -74.01700]], ['Washington Square', [40.73095, -73.99735]], ['Domino Park', [40.71400, -73.96770]], ['Brooklyn Bridge Park', [40.70230, -73.99640]]],
  },
  denia: {
    tz: 'Europe/Madrid',
    from: ['Dénia station', [38.84080, 0.11010]],
    to: ['Les Rotes', [38.82720, 0.14420]],
    places: [['Dénia castle', [38.84270, 0.10720]], ['Les Marines beach', [38.85350, 0.08500]], ['Marina El Portet', [38.84150, 0.12200]]],
  },
};
const site = SITES[id];
assert(site, `no places for region ${id}`);

const dir = `${web}/data/new-york`;
const files = ['graph.bin', 'search.bin', 'map.pmtiles'].map((f) => `${dir}/${f}`);
const engine = await createEngine(readFileSync(`${web}/wasm/longcut_wasm.wasm`));
engine.addRegion(id, readFileSync(files[0]), readFileSync(files[1]));
const meta = engine.call('regions')[0];

const date = new Date().toISOString().slice(0, 10);
const when = (h) => clock(date, h, site.tz);

// Midtown Manhattan has no sea, the Hudson shore does. Else the coast data is wrong.
if (id === 'new-york') {
  const sea = (from, to) => engine.call('route', { from, to, profile: 'foot', ...when(12) }).routes[0].why.some((w) => w.k === 'sea');
  assert(!sea([40.75270, -73.97720], [40.75800, -73.98550]), 'sea in Midtown');
  assert(sea([40.74240, -74.00940], [40.71950, -74.00890]), 'no sea along the Hudson');
}

const HOURS = [8, 12, 16, 22];
const r5 = (v) => Math.round(v * 1e5) / 1e5;
const slim = (routes) => routes.map((r) => ({
  kind: r.kind, dur_s: Math.round(r.dur_s), len_m: Math.round(r.len_m), beauty: Math.round(r.beauty),
  line: r.line.map(([a, b]) => [r5(a), r5(b)]),
  segs: r.segs.map((s) => ({ i: s.i, beauty: s.beauty })),
  why: r.why.map((w) => ({ k: w.k, m: Math.round(w.m) })),
  steps: r.steps.map((s) => ({ i: s.i, m: Math.round(s.m), turn: s.turn, name: s.name })),
  warn: r.warn,
}));

const sets = {}, sun = {};
for (const profile of ['foot', 'bike', 'car']) {
  sets[profile] = {};
  for (const h of HOURS) {
    const res = engine.call('route', { from: site.from[1], to: site.to[1], profile, ...when(h) });
    assert(res.routes.some((r) => r.kind === 'scenic'), `${profile} ${h} h: no scenic route`);
    sets[profile][h] = slim(res.routes);
  }
}
for (const h of HOURS) sun[h] = engine.call('sun', { at: site.from[1], time: when(h).time });

const named = ([name, at]) => ({ name, at });
writeFileSync(`${dir}/routes.json`, JSON.stringify({
  region: id, tz: site.tz, date, osm_date: meta.osm_date, bbox: meta.bbox, attribution: meta.attribution,
  from: named(site.from), to: named(site.to), places: site.places.map(named), hours: HOURS, sets, sun,
}));

const bytes = [...files, `${dir}/routes.json`].reduce((n, f) => n + statSync(f).size, 0);
for (const r of sets.foot[12]) console.log(`${r.kind}: ${Math.round(r.dur_s / 60)} min, ${r.len_m} m, beauty ${r.beauty}`);
console.log(`data ${(bytes / 1e6).toFixed(1)} MB`);
assert(bytes <= 25e6, 'data is over 25 MB, narrow the box in tools/site-data.sh');
