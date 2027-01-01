// Pure logic of the web navigator, tested in tools/go-test.mjs. No DOM in here.
const K = 111195;
const MILE = 1609.344;
/** `format::Class::Motorway`. */
const MOTORWAY = 17;

/** Metres between two `[lat, lon]`. */
export const metres = (a, b) => Math.hypot(b[0] - a[0], (b[1] - a[1]) * Math.cos((a[0] * Math.PI) / 180)) * K;

/** Degrees from a to b, 0 = north. */
export const heading = (a, b) => (Math.atan2((b[1] - a[1]) * Math.cos((a[0] * Math.PI) / 180), b[0] - a[0]) * 180 / Math.PI + 360) % 360;

/**
 * Nearest place on `line`: distance `d`, metres `m` from the start, the point `at`, length `len`.
 * Where the way passes twice (a loop, there and back), the earlier pass wins.
 */
export function nearest(line, at, slack = 15) {
  const k = Math.cos((at[0] * Math.PI) / 180);
  let m = 0;
  const feet = line.slice(1).map((q, i) => {
    const p = line[i];
    const [ax, ay] = [(p[1] - at[1]) * k * K, (p[0] - at[0]) * K];
    const [dx, dy] = [(q[1] - p[1]) * k * K, (q[0] - p[0]) * K];
    const sq = dx * dx + dy * dy;
    const f = sq ? Math.min(1, Math.max(0, -(ax * dx + ay * dy) / sq)) : 0;
    const len = metres(p, q);
    const foot = { d: Math.hypot(ax + f * dx, ay + f * dy), m: m + f * len, at: [p[0] + (q[0] - p[0]) * f, p[1] + (q[1] - p[1]) * f] };
    m += len;
    return foot;
  });
  const limit = Math.min(...feet.map((f) => f.d)) + slack;
  let i = feet.findIndex((f) => f.d <= limit), best = feet[i];
  for (; feet[i]?.d <= limit; i++) if (feet[i].d < best.d) best = feet[i];
  return { ...best, len: m };
}

/** How to start guiding at a fix: null while not on the way, else the state for `nav_start` (null = from the top). */
export function join(line, fix, off = Math.max(40, Math.min(2 * fix.acc, 80))) {
  const n = nearest(line, fix.at);
  // Standing at the far end of a way is not having walked it.
  if (n.d > off || (n.m > n.len - 50 && n.len > 100)) return null;
  // said_stage 4 = "now" was said: no "set off" in the middle of the way.
  return { state: n.m < 100 ? null : { m: n.m, peak_m: n.m, said_stage: 4 } };
}

const inside = ([s, w, n, e], [lat, lon]) => lat >= s && lat <= n && lon >= w && lon <= e;
const area = ([s, w, n, e]) => (n - s) * (e - w);

/** The smallest region that holds the whole line, or null. */
export const regionFor = (regions, line) =>
  regions.filter((r) => line.every((p) => inside(r.bbox, p))).sort((a, b) => area(a.bbox) - area(b.bbox))[0] ?? null;

export function nearestRegion(regions, at) {
  const off = ({ bbox: [s, w, n, e] }) => metres(at, [Math.min(n, Math.max(s, at[0])), Math.min(e, Math.max(w, at[1]))]);
  return [...regions].sort((a, b) => off(a) - off(b) || area(a.bbox) - area(b.bbox))[0] ?? null;
}

/** Map tiles `z/x/y` along the line, from the start on. */
export function tilesAlong(line, cap = 600) {
  const out = new Set();
  const add = ([lat, lon], z, around) => {
    const n = 2 ** z, r = (lat * Math.PI) / 180;
    const x = Math.floor(((lon + 180) / 360) * n), y = Math.floor(((1 - Math.asinh(Math.tan(r)) / Math.PI) / 2) * n);
    for (let i = -around; i <= around; i++) for (let j = -around; j <= around; j++) out.add(`${z}/${x + i}/${y + j}`);
  };
  // shortcut: a very long drive is only covered up to the cap; load more on the way when that matters.
  for (let i = 1; i < line.length && out.size < cap; i++) {
    const [a, b] = [line[i - 1], line[i]];
    const steps = Math.ceil(metres(a, b) / 500) || 1;
    for (let k = 0; k <= steps; k++) {
      const p = [a[0] + ((b[0] - a[0]) * k) / steps, a[1] + ((b[1] - a[1]) * k) / steps];
      add(p, 14, 1); add(p, 13, 0); add(p, 12, 0);
    }
  }
  return [...out].slice(0, cap);
}

/** A `GeolocationPosition` as the core's `Fix`; unknown speed and heading are left out. */
export function toFix({ coords: c, timestamp }) {
  const fix = { at: [c.latitude, c.longitude], acc: c.accuracy, t: Math.round(timestamp) };
  if (Number.isFinite(c.speed) && c.speed >= 0) fix.speed = c.speed;
  if (Number.isFinite(c.heading) && c.heading >= 0) fix.bearing = c.heading;
  return fix;
}

/** A fix without a place, `gone` ms after the last one: the core lets a car go on by itself, as in a tunnel. */
export const placeless = (last, gone) => ({ at: [999, 999], acc: 0, t: last.t + gone });

const number = (v, lang, digits = 0) => v.toLocaleString(lang, { maximumFractionDigits: digits });
const feet = (m) => { const v = m / 0.3048; return v < 300 ? Math.round(v / 10) * 10 : Math.round(v / 50) * 50; };

/** A distance to read; miles and feet where `imperial`. */
export function distance(m, lang, imperial) {
  if (imperial) return m < MILE / 10 ? `${number(feet(m), lang)} ft` : `${number(m / MILE, lang, m < 99.5 * MILE ? 1 : 0)} mi`;
  return m < 950 ? `${number(Math.round(m / 10) * 10, lang)} m` : `${number(m / 1000, lang, m < 99_500 ? 1 : 0)} km`;
}

export function duration(s) {
  const min = Math.max(1, Math.round(s / 60));
  return min < 60 ? `${min} min` : `${Math.floor(min / 60)} h${min % 60 ? ` ${min % 60} min` : ''}`;
}

// ---- What is said, like app/.../nav/Phrases.kt and SpeechRules.kt ----

/** "Turn left", "Roundabout, exit 2" … */
export const turnText = (step, t) =>
  step.turn === 'roundabout' && step.exit > 0 ? t.roundaboutExit(step.exit) : t.turn[step.turn] ?? t.turn.straight;

const bare = new Set(['steps_up', 'steps_down', 'push', 'ride', 'ferry', 'arrive']);
const instruction = (step, t) => {
  const onto = bare.has(step.turn) ? '' : step.name?.trim() ? t.ontoNamed(step.name) : t.ontoClass[step.class] ?? '';
  return `${turnText(step, t)} ${onto}`.trim();
};

function sentence(steps, k, profile, now, speed, t) {
  const step = steps[k], next = steps[k + 1];
  // Two flights of stairs are one "stairs down" to the ear.
  const again = next?.turn === step.turn && step.turn.startsWith('steps');
  const then = next && !again && next.turn !== 'arrive' && next.m - step.m <= Math.max(35, (speed ?? 0) * 8) ? next : null;
  let first;
  if ((step.class === MOTORWAY || steps[k - 1]?.class === MOTORWAY) && step.exit_ref?.trim()) first = t.sayExit(step.exit_ref.trim());
  else {
    const motorway = step.class === MOTORWAY || steps[k - 1]?.class === MOTORWAY;
    const town = [2, 6, 7, 8, 10, 11, 12].includes(step.class);
    const helps = !motorway && (profile === 'car' ? !now && town && (speed ?? 0) <= 16.7
      : profile === 'foot' && ['depart', 'straight', 'slight_left', 'slight_right'].includes(step.turn));
    first = helps || (!motorway && !step.name?.trim()) ? instruction(step, t) : turnText(step, t);
  }
  return then ? t.sayThen(first, turnText(then, t)) : first;
}

/** "In 250 metres: …" */
function ahead(m, rest, lang, imperial, t) {
  if (imperial) {
    if (m < MILE / 4) return t.sayFt(feet(m), rest);
    const q = Math.round((m / MILE) * 4);
    return t.sayMi(t.quarterMiles[q - 1] ?? t.miles(number(m / MILE, lang, q < 12 ? 1 : 0)), rest);
  }
  const v = m < 200 ? Math.max(1, Math.round(m / 10)) * 10 : Math.round(m / 50) * 50;
  return v < 1000 ? t.sayM(v, rest) : t.sayKm(number(m / 1000, lang, 1), rest);
}

/** The sentence for a `NavEvent`, or null where the route gives nothing to say. */
export function spoken(e, { route, profile, speed, t, lang, imperial }) {
  if (e.e === 'turn') {
    const step = route.steps[e.step];
    if (!step) return null;
    // The destination is announced by `arrived`; here only ahead of time.
    if (step.turn === 'arrive') return e.stage >= 2 ? null : ahead(e.dist_m, t.turn.arrive, lang, imperial, t);
    const text = sentence(route.steps, e.step, profile, e.stage >= 2, speed, t);
    return e.stage >= 2 ? t.sayNow(text) : ahead(e.dist_m, text, lang, imperial, t);
  }
  if (e.e === 'poi') {
    const name = route.pois[e.idx]?.name?.trim();
    return name ? t.saySight(ahead(e.dist_m, name, lang, imperial, t)) : null;
  }
  return { off_route: t.sayOff, back_on_route: t.sayBack, weak_gps: t.weakGps, arrived: t.sayArrived }[e.e] ?? null;
}

/** Arrival makes the rest pointless; otherwise the urgent one first. */
export function ordered(events) {
  const rank = (e) => ({ arrived: 0, off_route: 1, back_on_route: 3, poi: 5, weak_gps: 6 })[e.e] ?? (e.stage >= 2 ? 2 : 4);
  const all = [...events].sort((a, b) => rank(a) - rank(b));
  return all[0]?.e === 'arrived' ? all.slice(0, 1) : all;
}

/** Metres one has to go along the shared way before it counts as taken up; less is only crossing it. */
const FOLLOW = 60;
/** Feeds every `join` result on the way to the start: true once the way is followed, else what to pass in next time. */
export function follows(found, since) {
  if (!found) return null;
  const m = found.state?.m ?? 0;
  // At its start there is nothing to skip.
  return m < FOLLOW || m - (since ?? m) >= FOLLOW || (since == null ? m : Math.min(since, m));
}

// ---- Sharing with hidden ends, as in app/.../data/Share.kt ----

/** What lies this close to a hidden end is cut off (straight-line distance). */
const TRIM_M = 200;
/** Below this hardly any way would remain after trimming. */
const MIN_LEFT_M = 100;
/** The code is stored to about a metre: cut a little more, so no point ends up inside the hidden circle. */
const ROUNDING_M = 2;

/** Metres from the start at every point of the line. */
const running = (line) => line.reduce((at, p, i) => (at.push(i ? at[i - 1] + metres(line[i - 1], p) : 0), at), []);

/** Metre at which the line is `TRIM_M` away from its start for the first time; null if it never is. */
function leaves(line) {
  const end = line[0];
  const i = line.findIndex((p) => metres(end, p) >= TRIM_M);
  if (i < 1) return null;
  let inside = 0, outside = 1;
  for (let k = 0; k < 30; k++) {
    const f = (inside + outside) / 2;
    const p = [line[i - 1][0] + (line[i][0] - line[i - 1][0]) * f, line[i - 1][1] + (line[i][1] - line[i - 1][1]) * f];
    if (metres(end, p) < TRIM_M) inside = f;
    else outside = f;
  }
  const at = running(line);
  return at[i - 1] + outside * (at[i] - at[i - 1]);
}

/** `[from, to]` in metres that is left with both ends hidden; null if the way is too short for that. */
export function kept(line) {
  if (line.length < 2) return null;
  const from = leaves(line), back = leaves([...line].reverse());
  if (from == null || back == null) return null;
  const to = running(line).at(-1) - back;
  return to - from >= MIN_LEFT_M ? [from, to] : null;
}

/** What goes into a link. A hidden end takes its highlights and, being the destination, the title with it. */
export function linkRequest(route, profile, title, hide) {
  const cut = hide && kept(route.line);
  if (!cut) return { route, profile, title };
  const [from, to] = cut;
  const ends = [route.line[0], route.line.at(-1)];
  const pois = route.pois.filter((p) => p.name.trim() && p.m >= from && p.m <= to && ends.every((e) => metres(e, p.at) >= TRIM_M));
  return { route: { ...route, pois }, profile, title: '', from_m: from + ROUNDING_M, to_m: to - ROUNDING_M };
}

/** The `[lat, lon]` line between two distances from its start. */
function cut(line, from, to) {
  const at = running(line);
  const on = (m) => {
    const i = Math.max(1, at.findIndex((x) => x >= m));
    const f = (m - at[i - 1]) / (at[i] - at[i - 1] || 1);
    return [0, 1].map((k) => line[i - 1][k] + (line[i][k] - line[i - 1][k]) * f);
  };
  return [on(from), ...line.filter((_, i) => at[i] > from && at[i] < to), on(to)];
}

const ENTITIES = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&apos;' };
// Control characters are forbidden in XML 1.0.
const xml = (s) => s.replace(/[\0-\x08\x0b-\x1f]/g, '').replace(/[&<>"']/g, (c) => ENTITIES[c]);
const point = (p) => `lat="${p[0].toFixed(6)}" lon="${p[1].toFixed(6)}"`;

/** GPX 1.1 without times, as `gpx` in data/Share.kt: waypoints, then one track. Hidden ends as in the link. */
export function gpx(route, title, hide, generic) {
  const ends = hide && kept(route.line);
  const req = linkRequest(route, '', title, hide);
  const line = ends ? cut(route.line, ...ends) : route.line;
  const pois = req.route.pois.filter((p) => p.name.trim());
  return [
    '<?xml version="1.0" encoding="UTF-8"?>',
    '<gpx version="1.1" creator="Longcut" xmlns="http://www.topografix.com/GPX/1/1">',
    ...pois.map((p) => `  <wpt ${point(p.at)}><name>${xml(p.name)}</name></wpt>`),
    `  <trk><name>${xml(req.title || generic)}</name><trkseg>`,
    ...line.map((p) => `    <trkpt ${point(p)}/>`),
    '  </trkseg></trk>',
    '</gpx>',
    '',
  ].join('\n');
}

/** Which ways of travelling a switch under "Avoid" is for; what is not named here is for all. */
const ONLY = { toll: ['car'], motorway: ['car'], stairs: ['foot', 'bike', 'scooter'] };
export const avoidable = (feature, profile) => ONLY[feature]?.includes(profile) ?? true;

// ---- A link pasted into the search, as in geo/GeoLink.kt and data/PlacesFile.kt of the app ----

const TRIP = /(?:longcut:\/\/go\/?|https:\/\/norobb\.github\.io\/longcut\/go\/?(?:index\.html)?)(?:\?[^#\s]*)?#([A-Za-z0-9_-]+)/i;
const TLD = '(?:com|cat|(?:com?\\.)?[a-z]{2})';
const MAPS = new RegExp(`^https?://(?:(?:www\\.)?google\\.${TLD}/maps|maps\\.google\\.${TLD}|maps\\.apple(?:\\.com)?|(?:www\\.)?openstreetmap\\.org)(?=[/?#]|$)`, 'i');
const NUM = '(-?\\d{1,3}\\.\\d+)';
/** In the order of how exactly they name the place: its own pin or marker, a query, the middle of the view. */
const PLACE = [`!3d${NUM}!4d${NUM}`, `[?&]mlat=${NUM}&mlon=${NUM}`, `[?&/](?:q|query|ll|destination|daddr|search|viewpoint)[=/](?:loc:)?${NUM},\\+?\\s?${NUM}`].map((r) => new RegExp(r));
const VIEW = [`(?:/@|[?&]center=)${NUM},${NUM}`, `#map=[\\d.]+/${NUM}/${NUM}`].map((r) => new RegExp(r));
const PAIR = /^\s*([+-]?\d+(?:\.\d+)?)\s*,\s*([+-]?\d+(?:\.\d+)?)\s*$/;

const onEarth = (m) => (m && Math.abs(m[1]) <= 90 && Math.abs(m[2]) <= 180 ? `${(+m[1]).toFixed(6)}, ${(+m[2]).toFixed(6)}` : null);

/** The point a Google, Apple or OpenStreetMap link names itself, as "lat, lon"; short links hold none and are not followed. */
function linkPoint(link) {
  let s = link;
  try { s = decodeURIComponent(link); } catch { /* a stray % */ }
  const way = s.split('/maps/dir/')[1]?.split('?')[0].split('/').filter((x) => x && !/^(@|am=|data=)/.test(x));
  const last = onEarth(way?.at(-1)?.match(PAIR));
  if (last) return last;
  // The view of a search or of a way shows where one looked, not the place.
  const looked = way || s.includes('/maps/search/') || /[?&]q(uery)?=/.test(s);
  for (const r of looked ? PLACE : [...PLACE, ...VIEW]) {
    const at = onEarth(s.match(r));
    if (at) return at;
  }
  return null;
}

/** A pasted trip link as `{ code }`, a `geo:` or map link as `{ q }` to search for; null for anything else. */
export function pasted(text) {
  const code = text.match(TRIP)?.[1];
  if (code) return { code };
  const geo = text.match(/^geo:([^?]*)(?:\?(.*))?$/i);
  if (geo) {
    const q = new URLSearchParams(geo[2]).get('q')?.trim();
    if (q) return { q: onEarth(q.replace(/\(.*\)$/s, '').match(PAIR)) ?? q.slice(0, 200) };
    const at = onEarth(geo[1].split(';')[0].split(',').slice(0, 2).join(',').match(PAIR));
    // 0,0 is only the placeholder in front of a search.
    return at && at !== '0.000000, 0.000000' ? { q: at } : null;
  }
  const link = text.match(/https?:\/\/\S+/)?.[0];
  const at = link && MAPS.test(link) ? linkPoint(link) : null;
  return at ? { q: at } : null;
}

/** The title of the issue that asks for a map; the beginning is PREFIX in tools/requests.mjs. */
export const mapRequestTitle = (town) => `Map request: ${town}`;
