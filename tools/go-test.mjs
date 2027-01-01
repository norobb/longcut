// node --test tools/go-test.mjs: the pure parts of the web navigator.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createEngine } from '../web/js/engine.js';
import * as L from '../web/go/logic.js';
import { go } from '../web/go/texts.js';

// A hairpin: 1 km north, then back south 11 m further east.
const loop = [[38.84, 0.1], [38.849, 0.1], [38.849, 0.10013], [38.84, 0.10013]];

test('nearest place on the line, the earlier pass wins', () => {
  const n = L.nearest(loop, [38.8445, 0.10008]);
  assert.ok(n.d < 8 && Math.abs(n.m - 500) < 5, `${n.d} ${n.m}`);
  assert.ok(Math.abs(n.len - 2012) < 5);
  assert.ok(Math.abs(L.nearest(loop, [38.84, 0.0999]).m) < 1);
});

test('joining: from the top, in the middle, or not yet', () => {
  const at = (p) => L.join(loop, { at: p, acc: 5 });
  assert.deepEqual(at([38.8401, 0.1]), { state: null });
  assert.equal(Math.round(at([38.8445, 0.1]).state.m / 10), 50);
  assert.equal(at([38.8445, 0.102]), null);
  // Standing at the far end of a straight way is not arriving.
  assert.equal(L.join(loop.slice(0, 2), { at: [38.849, 0.1], acc: 5 }), null);
});

test('region of a line and of a position', () => {
  const regions = [{ id: 'big', bbox: [38, -1, 40, 1] }, { id: 'small', bbox: [38.5, -0.3, 39.02, 0.26] }, { id: 'north', bbox: [53, 9, 54, 11] }];
  assert.equal(L.regionFor(regions, loop).id, 'small');
  assert.equal(L.regionFor(regions, [[38.6, 0], [39.5, 0]]).id, 'big');
  assert.equal(L.regionFor(regions, [[0, 0]]), null);
  assert.equal(L.nearestRegion(regions, [52, 10]).id, 'north');
});

test('tiles along the way: zooms 12 to 14, capped', () => {
  const keys = L.tilesAlong(loop);
  assert.ok([12, 13, 14].every((z) => keys.some((k) => k.startsWith(`${z}/`))), keys.join(' '));
  assert.ok(keys.every((k) => /^1[234]\/\d+\/\d+$/.test(k)));
  assert.equal(L.tilesAlong([[38, 0], [40, 2]], 50).length, 50);
});

test('a fix leaves unknown speed and heading out', () => {
  const coords = { latitude: 1, longitude: 2, accuracy: 3, speed: null, heading: NaN };
  assert.deepEqual(L.toFix({ coords, timestamp: 4.4 }), { at: [1, 2], acc: 3, t: 4 });
  assert.deepEqual(L.toFix({ coords: { ...coords, speed: 0, heading: 90 }, timestamp: 4 }), { at: [1, 2], acc: 3, t: 4, speed: 0, bearing: 90 });
});

test('without GPS a car goes on, and the next fix still counts', async () => {
  const e = await createEngine(readFileSync(new URL('../web/wasm/longcut_wasm.wasm', import.meta.url)));
  const line = Array.from({ length: 21 }, (_, i) => [38.84 + i * 0.0009, 0.1]);
  const route = { kind: 'direct', line, len_m: 2001, dur_s: 100, up_m: 0, down_m: 0, beauty: 0, segs: [], why: [], pois: [], steps: [], warn: [] };
  e.call('nav_start', { route, profile: 'car' });
  let v, fix;
  for (let i = 0; i <= 5; i++) v = e.call('nav_fix', (fix = { at: line[i], acc: 5, t: 1_766_750_400_000 + i * 5000, speed: 20 }));
  const before = v.left_m;
  v = e.call('nav_fix', L.placeless(fix, 10000));
  assert.ok(Math.abs(before - v.left_m - 200) < 20, `${before} ${v.left_m}`);
  v = e.call('nav_fix', { ...fix, at: line[8], t: fix.t + 15000 });
  assert.ok(Math.abs(v.left_m - 1200) < 30, `${v.left_m}`);
});

test('distances and times to read', () => {
  assert.equal(L.distance(444, 'en'), '440 m');
  assert.equal(L.distance(1549, 'de'), '1,5 km');
  assert.equal(L.distance(100, 'en', true), '350 ft');
  assert.equal(L.distance(1609.344 * 2.5, 'en', true), '2.5 mi');
  assert.equal(L.duration(20), '1 min');
  assert.equal(L.duration(4800), '1 h 20 min');
  assert.equal(L.duration(3600), '1 h');
});

test('announcements are worded like the app', () => {
  const step = (turn, m, name = '') => ({ turn, m, name, class: 8, exit: 0 });
  const route = { steps: [step('depart', 0, 'Carrer Major'), step('left', 300), step('right', 320, 'Carrer de la Mar'), step('arrive', 900)], pois: [{ name: 'Castell' }] };
  const say = (e, more = {}) => L.spoken(e, { route, profile: 'foot', speed: 1.4, t: go.en, lang: 'en', ...more });
  assert.equal(say({ e: 'turn', step: 0, stage: 2 }), 'Now: Set off onto Carrer Major');
  assert.equal(say({ e: 'turn', step: 1, stage: 1, dist_m: 62 }), 'In 60 metres: Turn left into the residential street, then Turn right');
  assert.equal(say({ e: 'turn', step: 2, stage: 2 }), 'Now: Turn right');
  assert.equal(say({ e: 'turn', step: 3, stage: 1, dist_m: 1200 }), 'In 1.2 kilometres: Destination');
  assert.equal(say({ e: 'turn', step: 3, stage: 2, dist_m: 5 }), null);
  assert.equal(say({ e: 'poi', idx: 0, dist_m: 60 }, { imperial: true }), 'On your way in 200 feet: Castell');
  assert.equal(say({ e: 'poi', idx: 0, dist_m: 30 }, { t: go.de, lang: 'de' }), 'Unterwegs in 30 Metern: Castell');
  assert.equal(say({ e: 'off_route' }, { t: go.de, lang: 'de' }), 'Du bist neben der Route.');
  assert.deepEqual(L.ordered([{ e: 'poi' }, { e: 'arrived' }]), [{ e: 'arrived' }]);
});

test('two flights of stairs are said once, the end of the way to the start is the start', () => {
  const step = (turn, m) => ({ turn, m, name: '', class: 3, exit: 0 });
  const route = { steps: [step('steps_down', 100), step('steps_down', 120), step('arrive', 500)], pois: [] };
  const say = (e, t = go.de) => L.spoken(e, { route, profile: 'foot', speed: 1.4, t, lang: 'de' });
  assert.equal(say({ e: 'turn', step: 0, stage: 2 }), 'Jetzt: Treppe hinunter');
  const leg = { ...go.de, turn: { ...go.de.turn, arrive: go.de.start } };
  assert.equal(say({ e: 'turn', step: 2, stage: 1, dist_m: 30 }, leg), 'In 30 Metern: Start');
});

test('on the way to the start, only a fix close to the shared line takes it up', () => {
  const at = (lon, off) => L.join(loop.slice(0, 2), { at: [38.8445, lon], acc: 5 }, off);
  // 30 m beside the way: near enough to begin with, not to leave the approach for.
  assert.ok(at(0.10035));
  assert.equal(at(0.10035, 20), null);
  assert.ok(at(0.10005, 20));
});

test('a link with hidden ends shows nothing within 200 m of them, nor the destination name', async () => {
  const e = await createEngine(readFileSync(new URL('../web/wasm/longcut_wasm.wasm', import.meta.url)));
  // About 1.1 km due north, one highlight by the start, one in the middle.
  const line = Array.from({ length: 11 }, (_, i) => [38.84 + i * 0.001, 0.1]);
  const poi = (i, name) => ({ at: line[i], m: i * 111.195, off_m: 0, kind: 'viewpoint', name, rank: 1 });
  const route = { kind: 'direct', line, len_m: 1112, dur_s: 800, up_m: 0, down_m: 0, beauty: 0, segs: [], why: [], pois: [poi(1, 'Door'), poi(5, 'Tower')], steps: [], warn: [] };
  const open = (hide) => e.call('open_share', { code: e.call('share', L.linkRequest(route, 'foot', 'Home', hide)).code });
  assert.equal(open(false).title, 'Home');
  assert.ok(L.metres(open(false).route.line[0], line[0]) < 2);
  const hidden = open(true);
  assert.equal(hidden.title, '');
  assert.deepEqual(hidden.route.pois.map((p) => p.name), ['Tower']);
  for (const p of hidden.route.line) for (const end of [line[0], line.at(-1)]) assert.ok(L.metres(p, end) >= 200, `${L.metres(p, end)}`);
  // Too short to cut: the caller has to say so.
  assert.equal(L.kept(line.slice(0, 5)), null);
  assert.ok(L.kept(line));
});

test('GPX: escaped names, waypoints and one track, hidden ends left out', () => {
  const line = Array.from({ length: 11 }, (_, i) => [38.84 + i * 0.001, 0.1]);
  const pois = [{ at: line[1], m: 111, name: 'Door' }, { at: line[5], m: 556, name: 'Bar <"Sol" & \x01Mar>' }];
  const full = L.gpx({ line, pois }, 'Home', false, 'Shared trip');
  assert.match(full, /<wpt lat="38\.841000" lon="0\.100000"><name>Door<\/name><\/wpt>/);
  assert.match(full, /<name>Bar &lt;&quot;Sol&quot; &amp; Mar&gt;<\/name>/);
  assert.match(full, /<trk><name>Home<\/name>/);
  assert.equal(full.match(/<trkpt /g).length, 11);
  const hidden = L.gpx({ line, pois }, 'Home', true, 'Shared trip');
  assert.doesNotMatch(hidden, /Door|Home/);
  assert.match(hidden, /<trk><name>Shared trip<\/name>/);
  const points = [...hidden.matchAll(/<trkpt lat="([^"]+)" lon="([^"]+)"/g)].map((m) => [+m[1], +m[2]]);
  for (const p of points) for (const end of [line[0], line.at(-1)]) assert.ok(L.metres(p, end) >= 199.8, `${L.metres(p, end)}`);
});

test('what can be avoided: the switches, by way of travelling, known to the core', async () => {
  const read = (p) => readFileSync(new URL(`../web/${p}`, import.meta.url));
  const html = String(read('go/index.html'));
  const all = [...html.match(/id="avoid">.*?<\/fieldset>/s)[0].matchAll(/value="(\w+)"/g)].map((m) => m[1]);
  assert.deepEqual(all.filter((v) => L.avoidable(v, 'foot')), ['ferry', 'unpaved', 'stairs']);
  assert.deepEqual(all.filter((v) => L.avoidable(v, 'car')), ['motorway', 'toll', 'ferry', 'unpaved']);
  const e = await createEngine(read('wasm/longcut_wasm.wasm'));
  e.addRegion('new-york', read('data/new-york/graph.bin'), read('data/new-york/search.bin'));
  const { routes } = e.call('route', { from: [40.7527, -73.9772], to: [40.7794, -73.9632], profile: 'foot', time: 1766750400, avoid: all });
  assert.ok(routes.length);
});

test('a pasted link is a trip, a point or nothing special', () => {
  const q = (text) => L.pasted(text)?.q;
  assert.deepEqual(L.pasted('Look: https://norobb.github.io/longcut/go/#AbC_-9 tonight'), { code: 'AbC_-9' });
  assert.deepEqual(L.pasted('longcut://go/#xyz'), { code: 'xyz' });
  assert.equal(q('geo:40.75,-73.98'), '40.750000, -73.980000');
  assert.equal(q('geo:40.75,-73.98,12;u=5?z=3'), '40.750000, -73.980000');
  assert.equal(q('geo:0,0?q=38.84,0.1(Bar%20Sol)'), '38.840000, 0.100000');
  assert.equal(q('geo:0,0?q=Carrer+Major+1%2C+D%C3%A9nia'), 'Carrer Major 1, Dénia');
  assert.equal(q('https://www.google.com/maps/@40.75,-73.98,15z'), '40.750000, -73.980000');
  // The pin of the place, not the middle of the view.
  assert.equal(q('https://www.google.es/maps/place/Castell/@38.9,0.2,17z/data=!3d38.8408!4d0.1057'), '38.840800, 0.105700');
  assert.equal(q('https://maps.google.com/?q=38.84,0.1'), '38.840000, 0.100000');
  assert.equal(q('https://www.google.com/maps/dir/38.1,0.1/38.2,0.2/@38.9,0.9,10z'), '38.200000, 0.200000');
  assert.equal(q('https://www.openstreetmap.org/?mlat=38.84&mlon=0.1#map=18/38.9/0.2'), '38.840000, 0.100000');
  assert.equal(q('https://www.openstreetmap.org/#map=18/38.84/0.1'), '38.840000, 0.100000');
  for (const text of ['Carrer Major 1', '40.75, -73.98', 'geo:0,0', 'geo:95.0,0.0', 'https://maps.app.goo.gl/AbCd', 'https://example.org/@40.75,-73.98', 'https://norobb.github.io/longcut/go/', 'https://www.google.com/maps/search/cafe/@40.75,-73.98,15z', 'https://www.google.com.evil.example/maps/@40.75,-73.98']) {
    assert.equal(L.pasted(text), null, text);
  }
});

test('both languages say the same things', () => {
  const keys = (o) => Object.entries(o).flatMap(([k, v]) => (v && typeof v === 'object' && !Array.isArray(v) ? keys(v).map((x) => `${k}.${x}`) : [k])).sort();
  assert.deepEqual(keys(go.de), keys(go.en));
});

test('joining a shared trip in the middle neither says "set off" nor "off route"', async () => {
  const read = (p) => readFileSync(new URL(`../web/${p}`, import.meta.url));
  const e = await createEngine(read('wasm/longcut_wasm.wasm'));
  e.addRegion('new-york', read('data/new-york/graph.bin'), read('data/new-york/search.bin'));
  const { routes } = e.call('route', { from: [40.7527, -73.9772], to: [40.7794, -73.9632], profile: 'foot', time: 1766750400 });
  const { code } = e.call('share', { route: routes[0], profile: 'foot', title: 'Met' });
  const { route } = e.call('open_share', { code });
  const i = Math.floor(route.line.length / 2);
  const found = L.join(route.line, { at: route.line[i], acc: 5 });
  assert.ok(found.state.m > 1000);
  e.call('nav_start', { route, profile: 'foot', state: found.state });
  let t = 1_766_750_400_000;
  for (const [latitude, longitude] of route.line.slice(i, i + 5)) {
    const v = e.call('nav_fix', L.toFix({ coords: { latitude, longitude, accuracy: 5 }, timestamp: (t += 20000) }));
    assert.equal(v.off_route, false);
    assert.ok(v.events.every((x) => x.e !== 'off_route' && x.step !== 0), JSON.stringify(v.events));
    assert.ok(v.state.m >= found.state.m - 30);
  }
});

test('crossing the shared way does not skip its beginning, following it does', () => {
  const run = (...ms) => ms.reduce((since, m) => (since === true ? true : L.follows(m == null ? null : { state: { m } }, since)), null);
  assert.equal(run(20), true);
  assert.notEqual(run(500, 510, 520), true);
  assert.notEqual(run(500, 530, null, 540, 565), true);
  assert.notEqual(run(500, 460, 420), true);
  assert.equal(run(500, 460, 490, 525), true);
  assert.equal(run(500, 530, 560), true);
});
