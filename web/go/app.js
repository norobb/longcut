// The web navigator: open a shared trip or plan one, then be guided along exactly that line.
import { createMap, marker, dot, bounds, keep } from '../js/map.js';
import { morpher, side } from '../js/turn.js';
import * as L from './logic.js';
import { go } from './texts.js';

const $ = (s) => document.querySelector(s);
const $$ = (s) => [...document.querySelectorAll(s)];
const base = new URL('../', location.href);
const reduced = matchMedia('(prefers-reduced-motion: reduce)');
const landscape = matchMedia('(orientation: landscape) and (max-height: 34rem)');   // as in go.css
const canLocate = window.isSecureContext && !!navigator.geolocation;
const RESUME_MS = 6 * 3_600_000;

const store = {
  get: (k) => { try { return localStorage.getItem(k); } catch { return null; } },
  set: (k, v) => { try { localStorage.setItem(k, v); } catch { /* private window or full */ } },
  json: (k) => { try { return JSON.parse(store.get(k)); } catch { return null; } },
  drop: (...k) => { try { k.forEach((x) => localStorage.removeItem(x)); } catch { /* private window */ } },
};

let lang = store.get('lang') ?? (navigator.language?.startsWith('de') ? 'de' : 'en');
let t = go[lang] ?? go.en;
const imperial = () => lang === 'en' && navigator.language === 'en-US';
const dist = (m) => L.distance(m, lang, imperial());
const el = (tag, props = {}, ...kids) => { const e = Object.assign(document.createElement(tag), props); e.append(...kids); return e; };

// ---- Worker ----

const worker = new Worker(new URL('./worker.js', import.meta.url), { type: 'module' });
const waiting = new Map();
let calls = 0;
async function addressSearch({ q, near, lang }) {
  const coords = q.match(/^(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)$/);
  if (coords && Math.abs(+coords[1]) <= 85 && Math.abs(+coords[2]) <= 180) {
    return [{ name: q, at: coords.slice(1).map(Number) }];
  }
  const res = await fetch(new URL('search', base), {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ q, lang, near: near?.map((n) => +n.toFixed(2)) }),
    signal: pendingSearch.signal,
  });
  if (!res.ok) throw new Error('unavailable');
  return res.json();
}

function call(m, p = {}, progress) {
  const world = list?.[0]?.online;
  if (world && m === 'search') return addressSearch(p);
  const regions = world && ['route', 'round', 'warm'].includes(m) ? list[0].regions : undefined;
  return new Promise((ok, fail) => {
    waiting.set(++calls, { ok, fail, progress });
    worker.postMessage({ id: calls, m, p, regions });
  });
}
worker.onmessage = ({ data }) => {
  const w = waiting.get(data.id);
  if ('progress' in data) return w.progress?.(data.progress);
  waiting.delete(data.id);
  if ('err' in data) w.fail(new Error(data.err));
  else w.ok(data.ok);
};
worker.onerror = () => {
  waiting.forEach((w) => w.fail(new Error('no_core')));
  waiting.clear();
  message(t.noCore);
};

// ---- Regions and the map ----

let list = null;
async function regions() {
  if (!list) {
    try {
      const r = await fetch(new URL('regions/index.json', base));
      if (r.ok) {
        list = await r.json();
        document.body.classList.toggle('world', !!list[0]?.online);
        $('#online-info').hidden = !list[0]?.online;
      }
    } catch { /* offline: try again next time */ }
  }
  return list ?? [];
}
const inWorker = new Set();
const loads = new Map();
/** Once per region, also when the planner and the guidance both ask. */
function load(region, progress) {
  if (!loads.has(region.id)) {
    loads.set(region.id, call('load', region, progress).then(
      () => { inWorker.add(region.id); },
      (err) => { loads.delete(region.id); throw err; },
    ));
  }
  return loads.get(region.id);
}
const tilesOf = (r) => r?.online ? 'world' : (r ? new URL(`regions/${r.id}/map.pmtiles`, base).href : null);
const mb = (r) => Math.ceil(r.size / 1e6);

let map = null, noMap = false, pins = [];
function showMap(region, view) {
  $('#map').classList.add('on');
  if (noMap) return null;
  if (!map) {
    try {
      map = createMap($('#map'), { view, lang, tiles: tilesOf(region), cooperative: false });
    } catch {
      noMap = true;
      $('#map').textContent = t.noMap;
      return null;
    }
    map.map.on('click', (ev) => tap([ev.lngLat.lat, ev.lngLat.lng]));
    // The arrow to the line is relative to the map, which may still be turning.
    map.map.on('moveend', () => render());
    for (const move of ['dragstart', 'zoomstart', 'rotatestart', 'pitchstart']) {
      map.map.on(move, (ev) => { if (g && ev.originalEvent) { g.follow = false; $('#g-centre').hidden = false; } });
    }
  }
  map.setTiles(tilesOf(region));
  const sources = $('#sources');
  sources.hidden = !region || !!region.online;
  if (region && !region.online) sources.href = new URL(`regions/${region.id}/NOTICE.txt`, base).href;
  return map;
}
const clearPins = () => { pins.forEach((p) => p.remove()); pins = []; marks = {}; };
const fit = (points, padding = 48) => map?.map.fitBounds(bounds(points), { padding, maxZoom: 16, bearing: 0, pitch: 0, duration: 0 });

// ---- Views ----

let view = null;      // 'trip' | 'plan' | 'broken'
let current = null;   // { route, profile, title, code }: what "start" and "share" mean

function message(text) {
  $('#message').textContent = text;
  $('#message').hidden = !text;
}

function section(name) {
  view = name;
  for (const id of ['broken', 'trip', 'plan']) $(`#${id}`).hidden = id !== name;
  $('#own').hidden = name !== 'trip';
  $('#link').hidden = true;
  $('#share-state').textContent = '';
  actions();
}

function actions() {
  $('#actions').hidden = !current || view === 'broken';
  if (!current) {
    $('#link').hidden = true;
    $('#share-state').textContent = '';
  }
  $('#go').hidden = !!list?.[0]?.online && !canLocate;
  $('#share').disabled = !current?.code;
  const app = $('#app-link');
  // The app on this device gets the whole way; only what is passed on is cut.
  app.hidden = !current?.whole || !/android/i.test(navigator.userAgent);
  if (current?.whole) app.href = `longcut://go/#${current.whole}`;
}

const whys = (route) => route.why.map((w) => t.why[w.k]?.(dist(w.m))).filter(Boolean);

function tripText() {
  const { route, profile, title } = current;
  $('#trip-title').textContent = title || t.shared;
  document.title = `${title || t.shared} · Longcut`;
  $('#trip-time').textContent = L.duration(route.dur_s);
  $('#trip-len').textContent = `${dist(route.len_m)} · ${t.profile[profile]}`;
  $('#trip-from').textContent = current.from ? t.startsAt(current.from) : '';
  $('#trip-why').textContent = whys(route).slice(0, 3).join(', ');
  $('#trip-warn').replaceChildren(...route.warn.map((w) => el('li', { textContent: t.warn[w] ?? w })));
}

async function showTrip() {
  const trip = current;
  section('trip');
  tripText();
  encode();
  const { route } = trip;
  const region = L.regionFor(await regions(), route.line);
  if (current !== trip || g) return;
  trip.region = region;
  $('#trip-about').hidden = !!region?.online;
  actions();
  // Name the start where that costs no download.
  trip.from = route.steps[0]?.name || (region && inWorker.has(region.id) ? (await call('reverse', { at: route.line[0] }).catch(() => null))?.name : '') || '';
  if (current !== trip || g) return;
  tripText();
  if (!showMap(region, bounds(route.line))) return;
  map.map.resize();
  clearPins();
  pins = [dot(map.map, 'pin pin-from', route.line[0]), dot(map.map, 'pin pin-to', route.line.at(-1))];
  map.show([route], route.kind);
  fit(route.line);
  if (!region) message(t.noRegion);
}

async function fromHash() {
  const code = location.hash.slice(1);
  cancelSearch();
  asked++;
  message('');
  current = null;
  document.title = t.title;
  if (!code) return showPlan();
  try {
    const trip = await call('open_share', { code });
    current = { ...trip, code, received: code };
    await showTrip();
    $('#trip-title').focus({ preventScroll: true });
  } catch (err) {
    if (err.message !== 'bad_request') return message(t.noCore);
    section('broken');
    clearPins();
    map?.show([], '');
    $('#broken h1').focus({ preventScroll: true });
  }
}

// ---- Planning ----

let region = null;               // chosen in the list
const ends = { from: null, to: null };
let marks = {};
let active = 'from';             // which end a tap on the map sets
let options = [], chosen = 0, asked = 0, seed = 0, searching = 0;
const mode = () => $('input[name=mode]:checked').value;
const profile = () => $('input[name=profile]:checked').value;
/** Weights by feature of the core: a switch turns up the ones it names. */
const taste = () => {
  const v = Array(12).fill(0);
  $$('#taste input:checked').forEach((c) => c.value.split(' ').forEach((i) => { v[i] = 1; }));
  return v;
};
/** What to keep away from, as the core names it; switches that do not apply do not count. */
const avoid = () => $$('#avoid input:checked').map((c) => c.value).filter((v) => L.avoidable(v, profile()));
const ready = () => region && (region.online || inWorker.has(region.id));

function regionList() {
  const world = list?.[0]?.online;
  $('#region-controls').hidden = !!world;
  $('#here').hidden = !!world && !canLocate;
  if (world) {
    for (const id of ['from', 'to']) $(`#${id}`).placeholder = t.address;
    return;
  }
  const select = $('#region');
  select.replaceChildren(
    el('option', { value: '', textContent: t.regions, disabled: true }),
    ...(list ?? []).map((r) => el('option', { value: r.id, textContent: `${r.name[lang] ?? r.name.en} · ${mb(r)} MB` })),
  );
  select.value = region?.id ?? '';
  $('#load').textContent = region ? t.load(region.name[lang] ?? region.name.en, mb(region)) : '';
}

// The form opens GitHub in a new tab; a workflow of the repository reads the issue, builds the map and adds it.
$('#ask-town').addEventListener('input', () => { $('#ask-state').textContent = ''; });
$('#ask').addEventListener('submit', (ev) => {
  const input = $('#ask-town'), q = input.value.replace(/\p{C}/gu, '').trim();
  $('#ask-state').textContent = q.length < 2 ? t.askShort : t.asked;
  if (q.length < 2) {
    ev.preventDefault();
    return input.focus();
  }
  $('#ask-title').value = L.mapRequestTitle(q);
});

async function showPlan() {
  section('plan');
  document.title = t.title;
  await regions();
  if (view !== 'plan' || g) return;
  regionList();
  if (!list) return message(t.noRegions);
  if (list[0]?.online) {
    region = list[0];
    $('#fields').disabled = false;
    planMap();
    if ((ends.to || (mode() === 'round' && ends.from)) && !options.length) compute();
    return;
  }
  if (region) return choose(region);
  const last = list.find((r) => r.id === store.get('go.region'));
  // Only a position the browser hands out without asking; where you are beats where you were.
  const allowed = await navigator.permissions?.query({ name: 'geolocation' }).catch(() => null);
  const at = allowed?.state === 'granted' ? (await position(4000, 600_000).catch(() => null))?.at : null;
  if (view !== 'plan' || g || region) return;
  const next = (at && L.regionFor(list, [at])) || last || (at && L.nearestRegion(list, at));
  if (next) return choose(next);
  // All regions on one blank overview until one is chosen.
  clearPins();
  map?.show([], '');
}

// A fresh fix unless asked otherwise: a cached one may be half a street behind.
const position = (timeout = 15000, maximumAge = 0) => new Promise((ok, fail) => {
  if (!navigator.geolocation) return fail(new Error('no geolocation'));
  navigator.geolocation.getCurrentPosition((p) => ok(L.toFix(p)), fail, { enableHighAccuracy: true, timeout, maximumAge });
});

async function nearMe() {
  try {
    const { at } = await position();
    const best = L.nearestRegion(await regions(), at);
    if (best && view === 'plan') choose(best);
  } catch {
    message(t.noPosition);
  }
}

const boxOf = ({ bbox: [s, w, n, e] }) => [[s, w], [n, e]];

function planMap() {
  const points = [ends.from?.at, ends.to?.at].filter(Boolean);
  const overview = region.online ? [[46, 3], [55, 17]] : boxOf(region);
  if (!showMap(region, bounds(overview))) return;
  map.map.resize();
  clearPins();
  for (const end of ['from', 'to']) if (ends[end]) mark(end);
  if (options.length) select(chosen);
  else {
    map.show([], '');
    fit(points.length ? points : overview, points.length ? 48 : 8);
  }
}

async function choose(next) {
  if (region?.id !== next.id) {
    for (const end of ['from', 'to']) { ends[end] = null; $(`#${end}`).value = ''; }
    options = [];
    active = 'from';
    plates();
    $('#from-note').textContent = '';
    current = null;
    actions();
    // Only here: coming back from guidance must keep what it had to say.
    message('');
  }
  region = next;
  store.set('go.region', region.id);
  regionList();
  planMap();
  $('#fields').disabled = !ready();
  $('#load').hidden = true;
  $('#load-state').textContent = ready() && !region.online ? t.loaded : '';
  if (ready()) return !options.length && (ends.to || (mode() === 'round' && ends.from)) ? compute() : undefined;
  const cache = await self.caches?.open('longcut-region').catch(() => null);
  const dir = new URL(`regions/${next.id}/`, base).href;
  const stored = (await Promise.all(['graph', 'search'].map((n) => cache?.match(`${dir}${n}.bin.gz?d=${next.osm_date}`)))).every(Boolean);
  if (region !== next) return;
  if (stored) download();
  else $('#load').hidden = false;
}

async function download() {
  const want = region;
  const bar = $('#progress');
  $('#load').hidden = true;
  bar.hidden = false;
  bar.value = 0;
  let shown = -1;
  try {
    await load(want, (p) => {
      if (region !== want) return;
      bar.value = p;
      // Screen readers get every quarter, not every chunk.
      const step = Math.floor(p * 4) * 25;
      if (step !== shown) $('#load-state').textContent = t.loading((shown = step));
    });
    if (region !== want) return;
    $('#load-state').textContent = t.loaded;
    $('#fields').disabled = false;
    compute();
  } catch {
    if (region !== want) return;
    $('#load-state').textContent = t.loadFailed;
    $('#load').hidden = false;
  }
  bar.hidden = true;
}

function mark(end) {
  if (!map) return;
  marks[end]?.set(ends[end].at);
  if (marks[end]) return;
  marks[end] = marker(map.map, end, ends[end].at, (at) => setEnd(end, at), () => {});
  marks[end].el.setAttribute('aria-label', end === 'from' ? t.startMark : t.endMark);
  pins.push(marks[end]);
}

async function setEnd(end, at, name, country) {
  // A position that arrives late must not wipe the suggestions for the other field.
  if (active === end) cancelSearch();
  const item = (ends[end] = { at, country, name: name ?? t.pin });
  $(`#${end}`).value = item.name;
  mark(end);
  active = end === 'from' ? 'to' : 'from';
  if (region.online && mode() !== 'round' && !ends[active]) call('warm', { at }).catch(() => {});
  if (!name && !region.online) {
    const hit = await call('reverse', { at }).catch(() => null);
    if (ends[end] !== item) return;
    if (hit?.name) $(`#${end}`).value = item.name = hit.name;
  }
  compute();
}

/** The start at the person's own position, remembered as such so that it can be renewed. */
function setMine(at) {
  setEnd('from', at, t.myPosition);
  ends.from.mine = Date.now();
}

function tap(at) {
  if (g || view !== 'plan' || !ready()) return;
  setEnd(mode() === 'round' ? 'from' : active, [at[0], ((at[1] + 540) % 360) - 180]);
}

let typing, pendingSearch;
function cancelSearch() {
  clearTimeout(typing);
  pendingSearch?.abort();
  searching++;
  $('#hits').replaceChildren();
}

async function search(input, submit = false) {
  cancelSearch();
  const typed = input.value.trim(), token = searching;
  const link = L.pasted(typed);
  if (link?.code) {
    input.value = '';
    // The same link again changes no address.
    if (location.hash.slice(1) === link.code) fromHash();
    else location.hash = link.code;
    return;
  }
  // Only here the length is cut: a pasted link is longer than any address.
  const q = link?.q ?? typed.slice(0, 200);
  if (q.length < 2) return;
  const center = map?.map.getCenter();
  const other = ends[input.id === 'from' ? 'to' : 'from'];
  const focus = center && [center.lat, center.lng];
  const near = region.online ? other?.at ?? (map?.map.getZoom() >= 10 ? focus : undefined) : ends.from?.at ?? focus;
  const hitsList = $('#hits');
  (input.id === 'from' ? $('#from-note') : $('#to-row')).after(hitsList);
  pendingSearch = new AbortController();
  hitsList.replaceChildren(el('li', {}, el('p', { textContent: t.searching })));
  let hits;
  try {
    hits = await call('search', { q, near, limit: 6, lang });
  } catch {
    if (token === searching) hitsList.replaceChildren(el('li', {}, el('p', { textContent: t.errors.unavailable })));
    return;
  }
  // Two hits of one name: the address next to each tells them apart.
  if (!region.online) {
    await Promise.all(hits.filter((h) => hits.some((o) => o !== h && o.name === h.name)).map(async (h) => {
      const by = (await call('reverse', { at: h.at }).catch(() => null))?.name;
      if (by && by !== h.name) h.street = by;
    }));
  }
  if (token !== searching) return;
  // A match that lacks a word of the query is a suggestion, not the place asked for.
  const unsure = !!hits[0]?.partial;
  $('#hits').replaceChildren(...(unsure ? [el('li', {}, el('p', { textContent: t.notOnMap(q) }))] : []), ...(hits.length ? hits.map((h) => {
    const b = el('button', { type: 'button' }, h.name, el('small', { textContent: [h.street, h.area, h.dist_m != null ? dist(h.dist_m) : ''].filter(Boolean).join(' · ') }));
    if (h.partial) b.dataset.unsure = '1';
    b.addEventListener('click', () => {
      setEnd(input.id, h.at, h.name, h.country);
      if (input.id === 'from' && !ends.to && mode() !== 'round') $('#to').focus({ preventScroll: true });
      fit([ends.from?.at, ends.to?.at].filter(Boolean), 64);
    });
    return el('li', {}, b);
  }) : [el('li', {}, el('p', { textContent: t.noHit }))]));
  if (submit && !unsure) $('#hits button')?.click();
  else if (region.online) hitsList.firstElementChild?.scrollIntoView({ block: 'nearest' });
}

/** "+6 min" against the direct way; without a card of its own the shortest of the others is it. */
function against(r) {
  if (r.kind === 'round') return '';
  const direct = options.find((o) => o.kind === 'direct');
  if (direct) return r.dur_s - direct.dur_s >= 60 ? `+${L.duration(r.dur_s - direct.dur_s)}` : '';
  return options.every((o) => r.dur_s <= o.dur_s + 30) ? t.quickest : '';
}

function plates() {
  const rows = options.map((r, i) => {
    const input = el('input', { type: 'radio', name: 'kind', checked: i === chosen });
    input.addEventListener('change', () => {
      select(i);
      // On a phone the map is above the signs, out of sight.
      $('#map').scrollIntoView({ block: 'nearest', behavior: reduced.matches ? 'auto' : 'smooth' });
    });
    const icon = el('i', { className: `blaze ${{ balanced: 'bars', direct: 'bar' }[r.kind] ?? 'diamond'}` });
    const name = r.kind === 'round' ? t.roundN(i + 1) : t[r.kind];
    return el('label', { className: `plate${i === chosen ? ' on' : ''}` }, input, el('span', { className: 'face' },
      el('b', {}, icon, name), el('strong', { textContent: L.duration(r.dur_s) }),
      el('small', { textContent: [against(r), dist(r.len_m), whys(r)[0]].filter(Boolean).join(', ') })));
  });
  $('#plates').replaceChildren($('#plates legend'), ...rows);
  $('#post').hidden = !rows.length;
}

/** What the chosen way needs saying. */
function planNote(route) {
  const pushed = profile() === 'scooter' && route.segs.reduce((m, s) => m + (s.push ? s.len_m : 0), 0) > route.len_m / 2;
  // Pushing is said once, in the longer sentence.
  const warn = route.warn.filter((k) => !(pushed && k === 'push')).map((k) => t.warn[k] ?? k);
  $('#plan-state').textContent = [pushed ? t.pushed : '', ...warn].filter(Boolean).join(' ');
}

async function select(i) {
  chosen = i;
  $$('#plates .plate').forEach((p, k) => p.classList.toggle('on', k === i));
  const route = options[i];
  planNote(route);
  current = { route, country: ends.from?.country ?? ends.to?.country, profile: profile(), taste: taste(), avoid: avoid(), title: route.kind === 'round' ? t.roundTrip : ends.to?.name ?? '', region, code: null };
  encode();
  if (map) {
    // The map draws by kind; two round trips share one.
    map.show(options.map((r, k) => ({ ...r, kind: k === i ? 'sel' : `other${k}` })), 'sel');
    fit(route.line);
  }
}

let coded = 0;
let hiding = false;    // what the person ticked; a way too short to cut only shows it unticked
/** The code of the link: the whole way, or without its ends while "hide" is ticked. */
async function encode() {
  const trip = current, token = ++coded;
  if (!trip) return;
  const can = !!L.kept(trip.route.line);
  $('#hide').disabled = !can;
  const hide = ($('#hide').checked = can && hiding);
  $('#hide-short').hidden = can;
  trip.code = null;
  // A link shown for copying belongs to the old code.
  $('#link').hidden = true;
  $('#share-state').textContent = '';
  actions();
  const req = L.linkRequest(trip.route, trip.profile, trip.title, hide);
  const share = (r) => call('share', r).then((res) => res.code).catch(() => null);
  // A received link stays as it came unless its ends are to be hidden.
  const whole = trip.received ?? await share(L.linkRequest(trip.route, trip.profile, trip.title, false));
  const code = hide ? await share(req) : whole;
  if (token !== coded || current !== trip) return;
  Object.assign(trip, { code, whole, linkTitle: req.title });
  actions();
}
$('#hide').addEventListener('change', () => {
  hiding = $('#hide').checked;
  encode();
});

async function compute() {
  const token = ++asked;
  options = [];
  chosen = 0;
  plates();
  current = null;
  actions();
  map?.show([], '');
  $('#plan-state').textContent = '';
  $('#from-note').textContent = '';
  const round = mode() === 'round';
  if (!ready() || (!round && !ends.to)) return;
  if (!ends.from) return needStart(token);
  $('#plan-state').textContent = t.working;
  // "My position" is where the person is now, not where they were when they tapped it.
  if (ends.from.mine && Date.now() - ends.from.mine > 30_000) {
    const at = (await position(5000).catch(() => null))?.at;
    if (token !== asked) return;
    if (at && L.regionFor([region], [at])) {
      Object.assign(ends.from, { at, mine: Date.now() });
      mark('from');
    }
  }
  const req = { from: ends.from.at, country: ends.from.country ?? ends.to?.country, profile: profile(), taste: taste(), avoid: avoid(), ...localNow() };
  try {
    const res = round
      ? await call('round', { ...req, dur_s: Number($('#dur').value), seed })
      : await call('route', { ...req, to: ends.to.at });
    if (token !== asked) return;
    if (!res.routes.length) throw new Error('no_route');
    options = res.routes;
    $('#plan-state').textContent = '';
    plates();
    select(0);
    if (region.online && matchMedia('(max-width: 59.99rem)').matches) {
      document.activeElement?.blur();
      $('#map').scrollIntoView({ block: 'start' });
    }
  } catch (err) {
    if (token === asked) $('#plan-state').textContent = t.errors[err.message] ?? t.errors.internal;
  }
}

/** Now, with this device's time zone: the hours of gates and parks count in local time. */
const localNow = () => ({ time: Math.round(Date.now() / 1000), tz_s: -60 * new Date().getTimezoneOffset() });

/** A destination or a round trip without a start: begin where the person is, else ask. */
async function needStart(token) {
  const ask = (text) => {
    $('#from-note').textContent = text;
    $('#from').focus();
  };
  if ($('#from').value || !canLocate) return ask(t.whereStart);
  $('#from-note').textContent = t.locating;
  const at = (await position().catch(() => null))?.at;
  if (token !== asked || $('#from').value) return;
  if (at && L.regionFor([region], [at])) return setMine(at);
  ask(at ? `${t.outside} ${t.whereStart}` : t.whereStart);
}

$('#region').addEventListener('change', (ev) => choose(list.find((r) => r.id === ev.target.value)));
$('#near').addEventListener('click', nearMe);
$('#load').addEventListener('click', download);
$('#here').addEventListener('click', async () => {
  try {
    const { at } = await position();
    if (L.regionFor([region], [at])) {
      setMine(at);
      fit([at, ends.to?.at].filter(Boolean), 64);
    } else $('#plan-state').textContent = t.outside;
  } catch {
    $('#plan-state').textContent = t.noPosition;
  }
});
for (const input of [$('#from'), $('#to')]) {
  input.addEventListener('focus', () => {
    if (active !== input.id) cancelSearch();
    active = input.id;
  });
  input.addEventListener('input', () => {
    cancelSearch();
    active = input.id;
    if (input.id === 'from') $('#from-note').textContent = '';
    if (ends[input.id]) {
      ends[input.id] = null;
      clearPins();
      for (const end of ['from', 'to']) if (ends[end]) mark(end);
      asked++;
      options = [];
      current = null;
      plates();
      actions();
      map?.show([], '');
      $('#plan-state').textContent = '';
    }
    if (input.value.trim().length >= 2) typing = setTimeout(() => search(input), 220);
  });
  input.addEventListener('keydown', (ev) => {
    if (ev.key === 'Escape') cancelSearch();
    if (ev.key === 'ArrowDown') $('#hits button')?.focus();
  });
}
$('#form').addEventListener('submit', (ev) => {
  ev.preventDefault();
  const first = $('#hits button');
  // Enter never picks a mere suggestion.
  if (first) { if (!first.dataset.unsure) first.click(); }
  else if (document.activeElement?.type === 'search') search(document.activeElement, true);
});
function showMode() {
  cancelSearch();
  $('#to-row').hidden = mode() === 'round';
  $('#round-row').hidden = mode() !== 'round';
  $$('#avoid label').forEach((l) => { l.hidden = !L.avoidable(l.firstElementChild.value, profile()); });
}
$$('input[name=mode]').forEach((r) => r.addEventListener('change', () => {
  showMode();
  if (mode() === 'round') active = 'from';
  compute();
}));
$$('input[name=profile]').forEach((r) => r.addEventListener('change', () => {
  showMode();
  compute();
}));
$('#dur').addEventListener('change', compute);
$('#taste').addEventListener('change', compute);
$('#avoid').addEventListener('change', compute);
$('#another').addEventListener('click', () => { seed++; compute(); });

/** From a received trip to the planner: same region, same destination. */
function keepGoal({ region: from, route, profile: by }) {
  region = from;
  options = [];
  plates();
  ends.from = ends.to = null;
  $('#from').value = $('#to').value = '';
  $('#hits').replaceChildren();
  active = 'from';
  $('input[name=mode][value=ab]').checked = true;
  $(`input[name=profile][value=${by}]`).checked = true;
  showMode();
  // A round trip ends where it began: nothing to keep but the region.
  const at = route.line.at(-1);
  if (L.metres(route.line[0], at) < 100) return;
  ends.to = { at, name: t.tripEnd };
  $('#to').value = t.tripEnd;
}

$('#own a').addEventListener('click', () => {
  if (current?.region) keepGoal(current);
  // A link to "#" does not fire when the address already ends like that.
  if (location.href.endsWith('#')) fromHash();
});

$('#app-link').addEventListener('click', () => {
  let left = false;
  const gone = () => { left = true; };
  document.addEventListener('visibilitychange', gone, { once: true });
  setTimeout(() => {
    document.removeEventListener('visibilitychange', gone);
    // Still here: nothing took the link.
    if (left || document.visibilityState !== 'visible') return;
    $('#share-state').replaceChildren(`${t.noApp} `, el('a', { href: 'https://github.com/norobb/longcut/releases/latest', target: '_blank', rel: 'noopener', textContent: t.getApp }));
  }, 1500);
});

// ---- Share ----

$('#share').addEventListener('click', async () => {
  const link = `${new URL('go/', base).href}#${current.code}`;
  if (navigator.share) {
    try {
      // Never the name of a hidden destination.
      return await navigator.share({ title: current.linkTitle || t.shared, url: link });
    } catch (err) {
      if (err.name === 'AbortError') return;
    }
  }
  try {
    await navigator.clipboard.writeText(link);
    $('#share-state').textContent = t.copied;
  } catch {
    $('#share-state').textContent = t.copyThis;
    Object.assign($('#link'), { value: link, hidden: false });
    $('#link').select();
  }
});

// A file made on this device, for a watch, a bike computer or another app.
$('#gpx').addEventListener('click', () => {
  const text = L.gpx(current.route, current.title, $('#hide').checked, t.shared);
  const url = URL.createObjectURL(new Blob([text], { type: 'application/gpx+xml' }));
  el('a', { href: url, download: 'longcut.gpx' }).click();
  setTimeout(() => URL.revokeObjectURL(url), 10_000);
});

// ---- Guiding ----

let g = null;          // the running guidance
let wake = null;
let muted = store.get('go.muted') === '1';
const morph = morpher($('#turn-shape'));

/** iOS only speaks once a tap has started speech. */
function prime() {
  if (!window.speechSynthesis) return;
  const u = new SpeechSynthesisUtterance(' ');
  u.volume = 0;
  speechSynthesis.speak(u);
}

function say(text, urgent) {
  if (!text) return;
  $('#live').textContent = text;
  if (muted || !window.speechSynthesis) return;
  if (urgent) speechSynthesis.cancel();
  const u = new SpeechSynthesisUtterance(text);
  u.lang = lang === 'de' ? 'de-DE' : imperial() ? 'en-US' : 'en-GB';
  speechSynthesis.speak(u);
}

async function lock() {
  try { wake = await navigator.wakeLock?.request('screen'); } catch { /* low battery or not allowed */ }
}

const note = (text) => {
  $('#g-note').textContent = text;
  $('#g-note').hidden = !text;
};

/** Everything a reload needs; the state is written with every fix, the routes only when they change. */
const saveTrip = (s) => store.set('go.trip', JSON.stringify({ trip: { ...s.trip, region: undefined }, route: s.route }));
const saveState = (state) => store.set('go.state', JSON.stringify({ state, t: Date.now() }));

async function start(trip, saved) {
  if (!navigator.geolocation) return message(t.noGeo);
  // Planned here: ending leads back to the planner. Kept with the trip, so also after a reload.
  if (!saved && view === 'plan') trip.plan = { from: ends.from, to: ends.to, round: mode() === 'round', dur: $('#dur').value, region: region?.id, seed };
  prime();
  message('');
  $('#resume').hidden = true;
  online();
  const s = (g = { trip, route: saved?.route ?? trip.route, leg: null, joined: false, follow: true, me: null, view: null, chain: Promise.resolve() });
  document.body.classList.add('guiding');
  $('#guide').hidden = false;
  $('#g-told').hidden = !!store.get('go.told');
  $('#g-centre').hidden = true;
  note('');
  saveTrip(s);
  saveState(saved?.state ?? null);
  lock();
  render();
  $('#g-mute').focus({ preventScroll: true });
  if (saved?.state) {
    enqueue(s, async () => {
      s.view = await call('nav_start', { route: s.route, profile: trip.profile, state: saved.state });
      s.joined = true;
    });
  }
  // GPS first: the map may take a while on a bad connection.
  s.watch = navigator.geolocation.watchPosition(
    (p) => enqueue(s, () => step(s, L.toFix(p))),
    (err) => {
      if (s !== g || s.done) return;
      if (err.code === err.PERMISSION_DENIED) {
        // Nothing was under way yet: no "continue?" after a reload.
        if (!s.joined) store.drop('go.trip', 'go.state');
        stop();
        message(t.denied);
      } else note(t.unavailable);
    },
    { enableHighAccuracy: true, maximumAge: 1000, timeout: 30000 },
  );
  s.timer = setInterval(() => {
    const gone = s.fixed ? Date.now() - s.fixed : 0;
    if (gone > 20000) note(t.noFix);
    if (gone > 3000 && s.trip.profile === 'car') enqueue(s, () => coast(s));
  }, 1000);
  trip.region = L.regionFor(await regions(), trip.route.line);
  if (s !== g) return;
  if (showMap(trip.region, bounds(trip.route.line))) {
    map.map.resize();
    clearPins();
    pins = [dot(map.map, 'pin pin-to', trip.route.line.at(-1))];
    paint(s);
    if (!s.me) fit(s.route.line);
    if (trip.region && !trip.region.online) keep(tilesOf(trip.region), L.tilesAlong(s.route.line));
  }
  render();
}

/** Fixes and new routes one after the other: the core holds a single guidance. */
function enqueue(s, job) {
  s.chain = s.chain.then(() => (s === g && !s.done ? job() : null)).catch((err) => note(t.errors[err.message] ?? t.errors.internal));
  return s.chain;
}

/** On the way to the start its end is the "start", not the "destination". */
const words = (s) => (s.leg ? { ...t, turn: { ...t.turn, arrive: t.start } } : t);

async function step(s, fix) {
  s.fix = fix;
  s.me = fix.at;
  s.fixed = Date.now();
  s.course = fix.bearing;
  note(fix.acc > 60 ? t.weakGps : '');
  if (s.leg) {
    // Already on the shared way: take it up here instead of going on to its start. Closer than
    // the first join, so that a parallel street does not count.
    const found = L.join(s.route.line, fix, Math.max(20, Math.min(fix.acc, 40)));
    s.onSince = L.follows(found, s.onSince);
    if (s.onSince === true) {
      await call('nav_start', { route: s.route, profile: s.trip.profile, state: found.state });
      if (s !== g) return;
      s.leg = s.view = null;
      s.joined = true;
      say(t.onRoute, true);
    }
  }
  if (!s.joined && !s.leg) {
    const found = L.join(s.route.line, fix);
    if (!found) {
      if (!s.told) say(t.toStartSay(dist(L.metres(fix.at, s.route.line[0]))));
      s.told = true;
      paint(s);
      return render();
    }
    await call('nav_start', { route: s.route, profile: s.trip.profile, state: found.state });
    s.joined = true;
  }
  await advance(s, fix);
}

/** Without GPS a car goes on by estimate, so that the turn behind the tunnel is still announced. */
async function coast(s) {
  const gone = Date.now() - s.fixed;
  if (gone > 3000 && s.view && !s.view.off_route) await advance(s, L.placeless(s.fix, gone));
}

async function advance(s, fix) {
  const v = await call('nav_fix', fix);
  if (s !== g) return;
  s.view = v;
  const route = s.leg ?? s.route;
  for (const e of L.ordered(v.events)) {
    const text = e.e === 'arrived' && s.leg ? t.atStart
      : L.spoken(e, { route, profile: s.trip.profile, speed: v.state.speed, t: words(s), lang, imperial: imperial() });
    say(text, e.e === 'off_route' || e.e === 'arrived' || e.stage >= 2);
  }
  if (s.joined) saveState(v.state);
  if (v.state.arrived) {
    if (s.leg) {
      // At the start: the next fix takes up the shared line.
      s.leg = null;
      s.view = null;
      s.told = true;
    } else {
      s.done = true;
      release(s);
      store.drop('go.trip', 'go.state');
    }
  }
  paint(s);
  render();
}

/** The line being guided; the shared one stays in grey, and a grey stroke leads back to it. */
function paint(s) {
  if (!map) return;
  const line = s.leg ?? s.route;
  const routes = [{ ...line, kind: 'sel' }];
  if (line !== s.trip.route) routes.unshift({ ...s.trip.route, kind: 'shared' });
  const away = s.me && !s.joined && !s.leg;
  if (s.me && (away || s.view?.off_route)) {
    const to = away ? s.route.line[0] : L.nearest(line.line, s.me).at;
    routes.push({ kind: 'back', line: [s.me, to], segs: [] });
  }
  map.show(routes, 'sel');
  if (!s.me) return;
  const on = !away && s.view;
  const at = on ? s.view.at : s.me;
  const heading = on && !s.view.off_route ? s.view.bearing : s.course;
  s.dot ??= dot(map.map, 'me', at).setRotationAlignment('map');
  s.dot.setLngLat([at[1], at[0]]).setRotation(heading ?? 0);
  s.dot.getElement().classList.toggle('heading', heading != null);
  camera(s);
}

function camera(s) {
  if (!map || !s.follow || !s.me) return;
  const sign = $('#sign'), dock = $('#dock');
  const away = !s.joined && !s.leg;
  if (away || s.view?.off_route) {
    // Show the way back as a whole: from here to the start, or to the nearest point of the line.
    const to = away ? s.route.line[0] : L.nearest((s.leg ?? s.route).line, s.me).at;
    // Padding left over from following would be counted twice.
    map.map.setPadding({ top: 0, bottom: 0, left: 0, right: 0 });
    map.map.fitBounds(bounds([s.me, to]), {
      padding: landscape.matches
        ? { top: 40, bottom: 40, left: sign.offsetWidth + 40, right: dock.offsetWidth + 40 }
        : { top: sign.offsetHeight + 40, bottom: dock.offsetHeight + 40, left: 48, right: 88 },
      maxZoom: 17, bearing: 0, pitch: 0, duration: 0,
    });
    return;
  }
  const at = s.view?.at ?? s.me;
  // On a phone held sideways the sign is on the left and the dock on the right.
  const padding = landscape.matches
    ? { top: 120, bottom: 0, left: sign.offsetWidth, right: dock.offsetWidth }
    : { top: sign.offsetHeight + 60, bottom: dock.offsetHeight, left: 0, right: 0 };
  map.map.easeTo({ center: [at[1], at[0]], bearing: s.view?.bearing ?? map.map.getBearing(), pitch: 45, zoom: s.trip.profile === 'car' ? 16 : 17, padding, duration: reduced.matches ? 0 : 900 });
}

/** What the button on the bar would do: lead to the start, or lead on from here. */
function offer(s) {
  if (!s.me || s.done || !s.trip.region) return null;
  if (!s.joined && !s.leg) return L.metres(s.me, s.route.line[0]) > 60 ? 'start' : null;
  // A round trip is never recalculated: its destination is its start.
  return s.view?.off_route && (s.leg || s.route.kind !== 'round') ? 'way' : null;
}

function render() {
  const s = g;
  if (!s) return;
  const v = s.view, away = !s.joined && !s.leg;
  const route = s.leg ?? s.route;
  let big = '', what = t.waiting, name = '', shape = 'straight', target = null;
  if (s.done) [what, shape] = [t.sayArrived, 'arrive'];
  else if (s.me && away) [big, what, shape, target] = [dist(L.metres(s.me, route.line[0])), t.toStart, 'arrive', route.line[0]];
  else if (s.me && v?.off_route) {
    const near = L.nearest(route.line, s.me);
    [big, what, name, shape, target] = [dist(near.d), t.offRoute, t.wayBack, 'arrive', near.at];
  } else if (s.me && v) {
    const next = route.steps[v.step];
    if (next) [big, what, name, shape] = [dist(v.step_dist_m), L.turnText(next, words(s)), next.name, next.turn];
  }
  $('#g-dist').textContent = big;
  $('#g-what').textContent = what;
  $('#g-name').textContent = name;
  const form = side(shape);
  morph(form);
  const sign = $('#sign');
  sign.classList.toggle('up', form[2] > 0);
  sign.classList.toggle('off', !away && !s.done && !!v?.off_route);
  const arrow = $('#g-arrow');
  arrow.toggleAttribute('hidden', !target);
  if (target) arrow.style.rotate = `${L.heading(s.me, target) - (map?.map.getBearing() ?? 0)}deg`;

  // Before the start the approach and the trip are two things, not one arrival time.
  let time = '', rest = '';
  const [left_s, left_m] = v && !away ? [v.left_s, v.left_m] : [route.dur_s, route.len_m];
  if (s.leg) [time, rest] = [L.duration(left_s), t.toStartLeft(dist(left_m))];
  else if (s.joined && !s.done) {
    const locale = navigator.language?.startsWith(lang) ? navigator.language : lang;
    const clock = new Date(Date.now() + left_s * 1000).toLocaleTimeString(locale, { hour: '2-digit', minute: '2-digit' });
    [time, rest] = [L.duration(left_s), t.left(L.duration(left_s), dist(left_m), clock)];
  } else if (s.me && !s.done) [time, rest] = [dist(L.metres(s.me, route.line[0])), t.toStartLine];
  $('#g-time').textContent = time;
  $('#g-rest').textContent = rest;
  $('#g-sum').hidden = !time;
  $('#g-then').textContent = s.joined || s.done ? '' : t.thenTrip(L.duration(s.trip.route.dur_s), dist(s.trip.route.len_m));
  $('#g-feedback').hidden = !s.done;

  const kind = offer(s), button = $('#g-offer');
  button.hidden = !kind;
  if (kind && !s.busy) button.textContent = (kind === 'start' ? t.toStartButton : t.newWay) + (s.trip.region.online || inWorker.has(s.trip.region.id) ? '' : t.costs(mb(s.trip.region)));
  $('#g-mute').textContent = muted ? t.unmute : t.mute;
  $('#g-end').textContent = s.done ? t.done : s.sure ? t.endSure : t.end;
}

$('#g-offer').addEventListener('click', async () => {
  const s = g, button = $('#g-offer'), { region: here } = s.trip;
  s.busy = true;
  button.disabled = true;
  try {
    if (!here.online && !inWorker.has(here.id)) await load(here, (p) => { button.textContent = t.loading(Math.round(p * 100)); });
  } catch {
    note(t.loadFailed);
    s.busy = false;
    button.disabled = false;
    return render();
  }
  button.textContent = t.working;
  await enqueue(s, async () => {
    const kind = offer(s);
    if (!kind) return;
    // Back to the start or on to the end of the shared line, never anything the sharer did not choose.
    const toStart = !s.joined;
    const line = s.trip.route.line;
    const res = await call('route', {
      from: s.me, country: s.trip.country, to: toStart ? line[0] : line.at(-1), profile: s.trip.profile,
      only: toStart ? 'direct' : s.route.kind, heading: s.course, taste: s.trip.taste, avoid: s.trip.avoid, ...localNow(),
    });
    const route = res.routes[0];
    if (!route) throw new Error('no_route');
    await call('nav_start', { route, profile: s.trip.profile });
    s.view = null;
    if (toStart) s.leg = route;
    else {
      s.route = route;
      saveTrip(s);
      saveState(null);
    }
    s.follow = true;
    $('#g-centre').hidden = true;
    say(t.newRoute);
    note('');
    if (!here.online) keep(tilesOf(here), L.tilesAlong(route.line));
    // The new way shows at once, not only with the next fix.
    await step(s, s.fix);
  });
  s.busy = false;
  button.disabled = false;
  render();
});

/** GPS, speech queue and screen lock are only needed while on the way. */
function release(s) {
  if (s.watch !== undefined) navigator.geolocation.clearWatch(s.watch);
  clearInterval(s.timer);
  wake?.release().catch(() => {});
  wake = null;
}

function stop(show = true) {
  const s = g;
  if (!s) return;
  g = null;
  release(s);
  window.speechSynthesis?.cancel();
  s.dot?.remove();
  call('nav_stop').catch(() => {});
  document.body.classList.remove('guiding');
  $('#guide').hidden = true;
  if (map) {
    map.map.stop();
    map.map.jumpTo({ pitch: 0, bearing: 0, padding: { top: 0, bottom: 0, left: 0, right: 0 } });
    map.map.resize();
  }
  if (show) {
    current = s.trip;
    (s.trip.plan ? backToPlan(s.trip) : showTrip()).then(() => $('#go').focus({ preventScroll: true }));
  }
}

/** The planner as it was when guidance started. */
async function backToPlan({ plan, route, profile: by, taste: wished, avoid: avoided }) {
  // Cards of another trip, planned since or before a reload, do not belong to these fields.
  if (!options.includes(route)) {
    asked++;
    options = [];
    chosen = 0;
    plates();
    current = null;
    actions();
    seed = plan.seed ?? 0;
  }
  $(`input[name=mode][value=${plan.round ? 'round' : 'ab'}]`).checked = true;
  $(`input[name=profile][value=${by}]`).checked = true;
  $$('#taste input').forEach((c) => { c.checked = !!wished?.[c.value.split(' ')[0]]; });
  $$('#avoid input').forEach((c) => { c.checked = !!avoided?.includes(c.value); });
  $('#dur').value = plan.dur;
  showMode();
  for (const end of ['from', 'to']) {
    ends[end] = plan[end];
    $(`#${end}`).value = plan[end]?.name ?? '';
  }
  // After a reload no region is chosen yet, and choosing one anew would empty the fields.
  region = (await regions()).find((r) => r.id === plan.region) ?? region;
  await showPlan();
}

$('#go').addEventListener('click', () => start(current));
$('#g-end').addEventListener('click', () => {
  if (!g.done && !g.sure) {
    const s = g;
    s.sure = true;
    setTimeout(() => { s.sure = false; render(); }, 4000);
    return render();
  }
  store.drop('go.trip', 'go.state');
  stop();
});
$('#g-mute').addEventListener('click', () => {
  muted = !muted;
  store.set('go.muted', muted ? '1' : '0');
  if (muted) window.speechSynthesis?.cancel();
  else prime();
  render();
});
$('#g-centre').addEventListener('click', () => {
  g.follow = true;
  $('#g-centre').hidden = true;
  camera(g);
});
$('#g-ok').addEventListener('click', () => {
  store.set('go.told', '1');
  $('#g-told').hidden = true;
});
document.addEventListener('visibilitychange', () => { if (document.visibilityState === 'visible' && g && !g.done) lock(); });
const sizes = new ResizeObserver((all) => all.forEach(({ target }) => document.body.style.setProperty(`--${target.id}`, `${target.offsetHeight}px`)));
[$('#dock'), $('#sign')].forEach((n) => sizes.observe(n));

// The browser only; the trip may start at home and stays out of it.
$$('.report').forEach((a) => { a.href += `&details=${encodeURIComponent(`Web navigator, ${navigator.userAgent}`)}`; });

// ---- Start ----

/** Without a connection: say what to tap, if there is something under way. */
function online() {
  $('#offline').hidden = navigator.onLine;
  $('#offline').textContent = $('#resume').hidden ? t.offline : t.offlineResume;
}

function resume() {
  const saved = store.json('go.trip'), last = store.json('go.state');
  const fresh = canLocate && saved?.trip && last && !last.state?.arrived && Date.now() - last.t < RESUME_MS;
  $('#resume').hidden = !fresh;
  online();
  if (!fresh) return;
  $('#resume-text').textContent = t.resume(saved.trip.title || t.shared);
  $('#resume-go').onclick = () => {
    current = saved.trip;
    start(saved.trip, { route: saved.route, state: last.state });
  };
  $('#resume-drop').onclick = () => {
    store.drop('go.trip', 'go.state');
    $('#resume').hidden = true;
    online();
  };
}

function setLang(next) {
  lang = next;
  t = go[lang] ?? go.en;
  document.documentElement.lang = lang;
  for (const node of $$('[data-de]')) {
    node.dataset.en ??= node.textContent;
    node.textContent = lang === 'de' ? node.dataset.de : node.dataset.en;
  }
  for (const node of $$('[data-de-aria-label]')) {
    node.dataset.enAria ??= node.getAttribute('aria-label');
    node.setAttribute('aria-label', lang === 'de' ? node.dataset.deAriaLabel : node.dataset.enAria);
  }
  $(`input[name=lang][value=${lang}]`).checked = true;
}

$$('input[name=lang]').forEach((r) => r.addEventListener('change', () => {
  store.set('lang', r.value);
  setLang(r.value);
  map?.restyle(lang);
  message('');
  resume();
  if (view === 'trip') tripText();
  if (view === 'plan') {
    if (current) planNote(current.route);
    cancelSearch();
    regionList();
    plates();
    $('#load-state').textContent = ready() && !region.online ? t.loaded : '';
  }
}));
addEventListener('online', online);
addEventListener('offline', online);
addEventListener('hashchange', () => {
  stop(false);
  resume();
  fromHash();
});

setLang(lang);
// The browser may bring the form back as it was left.
showMode();
resume();
fromHash();
navigator.serviceWorker?.register(new URL('./sw.js', import.meta.url)).catch(() => {});
