import { createMap, marker, dot, bounds } from './map.js';
import { createPost } from './post.js';
import { createWalk } from './walk.js';
import { clock } from './time.js';
import { texts } from './texts.js';

const $ = (s) => document.querySelector(s);
const $$ = (s) => [...document.querySelectorAll(s)];
const KINDS = ['scenic', 'balanced', 'direct'];
const FEATURES = 12;

const store = {
  get: (k) => { try { return localStorage.getItem(k); } catch { return null; } },
  set: (k, v) => { try { localStorage.setItem(k, v); } catch { /* private window */ } },
};

let lang = (store.get('lang') ?? navigator.language)?.startsWith('de') ? 'de' : 'en';
let t = texts[lang];
let data = null;          // routes.json
let view = null;          // what is currently on the plates and the map
let core = null;          // { ms, bytes } once the compute core is up
let coreError = null;
let request = 0;
let busy = false;
let again = false;        // the question changed while the core was computing
const state = { kind: 'scenic', profile: 'foot', hour: 12, from: null, to: null };

// ---- Language ----

function setLang(next) {
  lang = next;
  t = texts[lang];
  document.documentElement.lang = lang;
  document.title = t.title;
  for (const [attr, key, read, write] of [
    ['data-de', 'en', (el) => el.textContent, (el, v) => { el.textContent = v; }],
    ['data-de-html', 'enHtml', (el) => el.innerHTML, (el, v) => { el.innerHTML = v; }],
    ['data-de-alt', 'enAlt', (el) => el.alt, (el, v) => { el.alt = v; }],
    ['data-de-aria-label', 'enAria', (el) => el.getAttribute('aria-label'), (el, v) => el.setAttribute('aria-label', v)],
  ]) {
    for (const el of $$(`[${attr}]`)) {
      el.dataset[key] ??= read(el);
      write(el, lang === 'de' ? el.getAttribute(attr) : el.dataset[key]);
    }
  }
  $(`input[name=lang][value=${lang}]`).checked = true;
}

// ---- Numbers and sentences ----

const num = (v, digits = 0) => v.toLocaleString(lang, { minimumFractionDigits: digits, maximumFractionDigits: digits });
const dist = (m) => (m < 950 ? `${num(Math.round(m / 10) * 10)} m` : `${num(m / 1000, 1)} km`);
const mins = (s) => `${num(Math.max(1, Math.round(s / 60)))} min`;
const reason = (w) => (t.why[w.k] ? t.why[w.k](dist(w.m)) : null);

/** A missing kind is the same way as the next more scenic one (the core drops duplicates). */
function pick(routes, kind) {
  for (let i = KINDS.indexOf(kind); i >= 0; i--) {
    const r = routes.find((x) => x.kind === KINDS[i]);
    if (r) return r;
  }
  return routes[0];
}

// ---- Fetching data ----

const taste = () => {
  const v = Array(FEATURES).fill(0);
  $$('#taste input:checked').forEach((c) => c.value.split(' ').forEach((i) => { v[i] = 1; }));
  return v;
};
const same = (a, b) => a[0] === b[0] && a[1] === b[1];
const isDefault = () => same(state.from, data.from.at) && same(state.to, data.to.at) && taste().every((v) => !v);
const nearestHour = () => data.hours.reduce((a, b) => (Math.abs(b - state.hour) < Math.abs(a - state.hour) ? b : a));

const worker = new Worker(new URL('./worker.js', import.meta.url), { type: 'module' });

/** Known places are named as on the buttons, the rest after the nearest address. */
const nameOf = (p, fallback) => [data.from, data.to, ...data.places].find((x) => same(x.at, p))?.name ?? (fallback || t.pin);

function update() {
  const preset = isDefault() && data.sets[state.profile];
  if (preset && (preset[state.hour] || !core)) {
    request++;
    busy = again = false;
    const hour = preset[state.hour] ? state.hour : nearestHour();
    show({ routes: preset[hour], sun: data.sun[hour], from: data.from.name, to: data.to.name, ms: null });
  } else if (core) {
    // Only ever one request on the way, else no answer arrives while dragging.
    if (busy) { again = true; return; }
    busy = true;
    status();
    worker.postMessage({ id: ++request, req: { from: state.from, to: state.to, profile: state.profile, taste: taste(), ...clock(data.date, state.hour, data.tz) } });
  }
}

worker.onmessage = ({ data: msg }) => {
  if (msg.type === 'ready') {
    core = msg;
    $('#taste').disabled = false;
    $('#places').hidden = !main;
    $$('.mark').forEach((m) => { m.disabled = false; });
    status();
    if (data && (!isDefault() || !data.sets[state.profile]?.[state.hour])) update();
  } else if (msg.type === 'fail') {
    coreError = msg.message;
    status();
  } else if (msg.id === request) {
    busy = false;
    if (msg.type === 'error') {
      status(t.errors[msg.code] ?? t.errors.internal);
    } else {
      show({ ...msg, from: nameOf(msg.req.from, msg.from), to: nameOf(msg.req.to, msg.to) });
    }
    if (again) { again = false; update(); }
  }
};
worker.onerror = (ev) => { coreError = ev.message || 'worker'; status(); };

// ---- Display ----

let post = null, main = null, walkMap = null, hourMap = null, hourLine = null, ends = null;

function show(next) {
  view = next;
  render();
}

function status(error) {
  const el = $('#status');
  if (error) el.textContent = error;
  else if (coreError) el.textContent = t.failed(coreError);
  else if (!core) el.textContent = t.loading;
  else if (busy) el.textContent = t.working;
  else el.textContent = `${t.ready(num(core.ms / 1000, core.ms < 100 ? 2 : 1), num(core.bytes / 1e6, 1))} ${view?.ms != null ? t.took(num(Math.max(1, view.ms))) : ''} ${main ? t.drag : ''}`;
}

function signs() {
  return KINDS.map((kind) => {
    const own = view.routes.find((r) => r.kind === kind);
    const r = own ?? pick(view.routes, kind);
    const why = r.why.map(reason).find(Boolean);
    return {
      kind, on: kind === state.kind, title: t[kind], time: mins(r.dur_s),
      detail: own ? (why ? `${dist(r.len_m)}, ${why}` : dist(r.len_m)) : t.same(t[r.kind]),
    };
  });
}

function facts(route) {
  const direct = pick(view.routes, 'direct');
  const extra = Math.round(route.dur_s / 60) - Math.round(direct.dur_s / 60);
  const why = route.why.slice(0, 3).map(reason).filter(Boolean);
  return [
    t.trip(view.from, view.to, mins(route.dur_s), dist(route.len_m)),
    route === direct ? t.shortest : extra > 0 ? t.longer(num(extra)) : t.noLonger,
    why.length ? `${why.join(', ')}.`.replace(/^./, (c) => c.toUpperCase()) : '',
    ...route.warn.map((w) => t.warn[w]),
  ].filter(Boolean).join(' ');
}

function render() {
  if (!view) return;
  const list = signs();
  const route = pick(view.routes, state.kind);
  $$('.plate').forEach((label, i) => {
    label.querySelector('strong').textContent = list[i].time;
    label.querySelector('small').textContent = list[i].detail;
    label.classList.toggle('on', list[i].on);
    label.querySelector('input').checked = list[i].on;
  });
  post?.show(list);
  $('#facts').textContent = facts(route);
  main?.show(view.routes, route.kind);
  walk.show(route, pick(view.routes, route.kind === 'direct' ? 'scenic' : 'direct'), view.to);
  hours(route);
  status();
}

// ---- Walking along ----

const reduced = matchMedia('(prefers-reduced-motion: reduce)');
const say = { get t() { return t; }, dist, num, mins, bounds, to: '' };
const walk = createWalk(say);

// ---- Time of day ----

const clockText = () => `${String(state.hour).padStart(2, '0')}:00`;

// The shipped routes are rounded, those computed in the browser are not: equal to about a metre is equal.
const sameWay = (a, b) => a.length === b.length && a.every((p, i) => Math.abs(p[0] - b[i][0]) < 1e-5 && Math.abs(p[1] - b[i][1]) < 1e-5);

function hours(route) {
  $('#clock').textContent = clockText();
  $('#hour-in').setAttribute('aria-valuetext', clockText());
  const alt = view.sun.alt;
  const dot = $('#sun-dot');
  dot.setAttribute('cx', 30 + (state.hour / 23) * 340);
  dot.setAttribute('cy', Math.max(24, Math.min(96, 90 - alt * 1.6)));
  dot.classList.toggle('down', alt < 0);
  $('#hour').classList.toggle('night', alt < 0);
  const noon = isDefault() ? pick(data.sets[state.profile]?.[12] ?? view.routes, state.kind) : null;
  const moved = noon && !sameWay(noon.line, route.line);
  $('#sun').textContent = [
    alt < 0 ? t.night : t.sun(num(alt)),
    noon && state.hour !== 12 ? (moved ? t.moved(mins(route.dur_s)) : t.unmoved) : '',
  ].filter(Boolean).join(' ');
  hourMap?.show(moved ? [{ ...noon, kind: 'noon' }, route] : [route], route.kind);
  if (hourMap && route.line !== hourLine) {
    hourLine = route.line;
    hourMap.map.fitBounds(bounds(route.line), { padding: 48, duration: reduced.matches ? 0 : 600 });
  }
}

$('#hour-in').addEventListener('input', (ev) => {
  state.hour = Number(ev.target.value);
  $('#clock').textContent = clockText();
  update();
});

// ---- Start ----

$$('input[name=kind]').forEach((r) => r.addEventListener('change', () => { state.kind = r.value; render(); }));
$$('input[name=profile]').forEach((r) => r.addEventListener('change', () => { state.profile = r.value; update(); }));
$('#taste').addEventListener('change', update);
$$('input[name=lang]').forEach((r) => r.addEventListener('change', () => {
  // Only a choice is remembered: the navigator otherwise follows the browser's language.
  store.set('lang', r.value);
  setLang(r.value);
  main?.restyle(lang);
  hourMap?.restyle(lang);
  walkMap?.restyle(lang);
  render();
}));
setLang(lang);
post = createPost($('#post'));
status();

async function start() {
  data = await (await fetch(new URL('../data/new-york/routes.json', import.meta.url))).json();
  state.from = data.from.at;
  state.to = data.to.at;
  update();

  const all = Object.values(data.sets.foot[12]).flatMap((r) => r.line);
  const locale = { 'CooperativeGesturesHandler.WindowsHelpText': t.zoomWin, 'CooperativeGesturesHandler.MacHelpText': t.zoomMac, 'CooperativeGesturesHandler.MobileHelpText': t.zoomTouch };
  const options = { view: bounds(all), box: data.bbox, lang };
  try {
    main = createMap($('#map'), { ...options, locale, onSelect: (kind) => $(`input[name=kind][value=${kind}]`)?.click() });
  } catch {
    $('#map').textContent = t.noMap;
    $('#map-hour').textContent = t.noMap;
    $('#map-walk').textContent = t.noMap;
    return;
  }

  const move = (end) => (p) => {
    state[end] = p;
    ends[end].set(p);
    update();
  };
  // While dragging the marker is already under the finger, only the route has to catch up.
  const drag = (end) => (p) => { state[end] = p; update(); };
  ends = { from: marker(main.map, 'from', state.from, move('from'), drag('from')), to: marker(main.map, 'to', state.to, move('to'), drag('to')) };
  ends.from.el.setAttribute('aria-label', t.startMark);
  ends.to.el.setAttribute('aria-label', t.endMark);
  if (!core) $$('.mark').forEach((m) => { m.disabled = true; });
  main.map.on('click', (ev) => { if (core && !ev.defaultPrevented) move('to')([ev.lngLat.lat, ev.lngLat.lng]); });

  const places = $('#places');
  for (const place of [data.to, ...data.places]) {
    const b = document.createElement('button');
    b.type = 'button';
    b.className = 'btn';
    b.textContent = place.name;
    b.addEventListener('click', () => {
      state.from = data.from.at;
      ends.from.set(state.from);
      move('to')(place.at);
      main.map.fitBounds(bounds([state.from, state.to]), { padding: 80, maxZoom: 15 });
    });
    places.append(b);
  }
  main.show(view.routes, pick(view.routes, state.kind).kind);
  // The core may have finished before the map.
  places.hidden = !core;
  status();

  // The lower maps only once they are about to come into view.
  const soon = (el, make) => {
    const near = new IntersectionObserver(([entry]) => {
      if (!entry.isIntersecting) return;
      near.disconnect();
      make(el);
    }, { rootMargin: '600px' });
    near.observe(el);
  };
  soon($('#map-walk'), (el) => {
    walkMap = createMap(el, { ...options, locale, extrude: true });
    walk.attach(walkMap, (cls) => dot(walkMap.map, cls, state.from));
  });
  soon($('#map-hour'), (el) => {
    hourMap = createMap(el, { ...options, lang, interactive: false });
    render();
  });

  for (const line of data.attribution.slice(1)) {
    const li = document.createElement('li');
    li.lang = 'en';
    li.textContent = line;
    $('#attribution').append(li);
  }
}

start().catch((err) => { coreError = err.message; status(); });
