// The "Regions" workflow without the build: which requests (the app's on ntfy.sh, the website's as GitHub issues)
// become maps, and how finished maps get into the release without touching the others.
//   node tools/requests.mjs collect           IDS / PLACE (manual run, IDS=old: what is due), else the requests; writes the job matrix
//   node tools/requests.mjs publish <dir>     uploads every built region below <dir>, answers the issues; PLAN is what collect wrote
// Both need gh (GH_TOKEN, GH_REPO). EVERYTHING in a request is written by strangers.
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { appendFileSync, existsSync, mkdtempSync, readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { pathToFileURL } from 'node:url';

export const TOPIC = 'longcut-map-requests';
/** How the title of a request issue begins; also in regions.yml, web/go/logic.js and ISSUE_TEMPLATE/map.md. */
export const PREFIX = 'Map request:';
export const MAX_PER_RUN = 3;
export const MAX_PER_DAY = 24;
/** GitHub allows 1000 files in one release. */
export const MAX_ASSETS = 800;
/** Some of GitHub's machines are turned away by Geofabrik; the next run gets another one. */
export const MAX_TRIES = 5;
/** Every region is built anew after this time; the apps then load it by themselves. */
export const MAX_AGE_DAYS = 30;
export const MAX_DUE = 12;
/** A place this far inside a region counts as covered. */
export const EDGE_KM = 5;
/** Half the side of a requested region. */
export const HALF_KM = 20;
const KEEP_S = 2 * 86400;
const KM_PER_DEG = 111.195;

const isObject = (v) => v !== null && typeof v === 'object' && !Array.isArray(v);
const inRange = (v, max) => typeof v === 'number' && Number.isFinite(v) && Math.abs(v) <= max;

/** {at: [lat, lon]} or {q: town}, or null. */
export function request(v) {
  if (!isObject(v) || Object.keys(v).length !== 1) return null;
  if (Array.isArray(v.at) && v.at.length === 2 && inRange(v.at[0], 80) && inRange(v.at[1], 180)) return { at: [v.at[0], v.at[1]] };
  if (typeof v.q !== 'string' || v.q.length > 80 || /\p{C}/u.test(v.q)) return null;
  const q = v.q.trim();
  return q.length < 2 ? null : { q };
}

/** The lines of ntfy's ?poll=1 answer. */
export function parseMessages(jsonl) {
  const out = [];
  for (const line of jsonl.split('\n')) {
    try {
      const m = JSON.parse(line);
      if (m.event !== 'message' || !/^[A-Za-z0-9]{1,64}$/.test(m.id) || m.message.length > 300) continue;
      const req = request(JSON.parse(m.message));
      if (req) out.push({ id: m.id, ...req });
    } catch {
      // Not JSON: not from us.
    }
  }
  return out;
}

/** The input of a manual run: "lat,lon" or a town. */
export function parsePlace(text) {
  const numbers = /^\s*(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)\s*$/.exec(text);
  return request(numbers ? { at: [Number(numbers[1]), Number(numbers[2])] } : { q: text });
}

/** Open issues, newest first → the requests among them, oldest first. A title that names no place comes without `q` and `at`. */
export const parseIssues = (issues) => issues
  .filter((i) => i.title.toLowerCase().startsWith(PREFIX.toLowerCase()))
  .map((i) => ({ id: `issue-${i.number}`, ...parsePlace(i.title.slice(PREFIX.length).trim()) }))
  .reverse();

/** The ids of ntfy have no hyphen. */
const issueNo = (id) => /^issue-(\d+)$/.exec(id)?.[1];
const settled = (v) => v.r !== 'failed' || v.tries >= MAX_TRIES;

const kmPerLon = (lat) => KM_PER_DEG * Math.cos((lat * Math.PI) / 180);

export function covered([lat, lon], boxes) {
  return boxes.some(([s, w, n, e]) =>
    Math.min(lat - s, n - lat) * KM_PER_DEG >= EDGE_KM && Math.min(lon - w, e - lon) * kmPerLon(lat) >= EDGE_KM);
}

/** About 40 x 40 km around the spot; null across the date line. */
export function boxAround([lat, lon]) {
  const dy = HALF_KM / KM_PER_DEG, dx = HALF_KM / kmPerLon(lat);
  const box = [lat - dy, lon - dx, lat + dy, lon + dx].map((v) => Math.round(v * 100) / 100);
  return box[1] < -180 || box[3] > 180 ? null : box;
}

/**
 * What to build now. `geocode(q)` gives [lat, lon] or null if there is no such town, and throws when the service
 * is down: then the request waits for the next run. Requests over a limit wait too.
 */
export async function plan({ messages, boxes, state, now, assets, geocode }) {
  const today = state.builds.filter((t) => now - t < 86400).length;
  const room = assets >= MAX_ASSETS ? 0 : Math.max(0, Math.min(MAX_PER_RUN, MAX_PER_DAY - today));
  const items = [], outcomes = {}, towns = new Map();
  for (const m of messages) {
    const old = Object.hasOwn(state.seen, m.id) ? state.seen[m.id] : undefined;
    if (old && settled(old)) {
      // Still open: closing it did not work last time.
      if (issueNo(m.id)) outcomes[m.id] = old.r;
      continue;
    }
    let at = m.at;
    if (!at && m.q) {
      if (items.length >= room) continue;
      const key = m.q.toLowerCase();
      if (!towns.has(key)) {
        try {
          towns.set(key, await geocode(m.q));
        } catch (e) {
          console.log(`a request waits, the town search failed: ${e.cause?.code ?? e.message}`);
          continue;
        }
      }
      at = towns.get(key);
    }
    const box = at && boxAround(at);
    if (!box) outcomes[m.id] = 'unknown';
    else if (covered(at, boxes)) outcomes[m.id] = 'covered';
    // The same place twice in one run: the next run finds it covered, or tries again.
    else if (!covered(at, items.map((i) => i.bbox)) && items.length < room) items.push({ request: m.id, bbox: box });
  }
  return { items, outcomes };
}

/** `outcomes`: request id → built | covered | unknown | failed. Nothing a stranger typed is kept. */
export function record(state, outcomes, builds, now) {
  const seen = {};
  for (const [id, v] of Object.entries(state.seen)) if (now - v.t < KEEP_S) seen[id] = v;
  for (const [id, r] of Object.entries(outcomes)) seen[id] = { t: now, r, tries: (seen[id]?.tries ?? 0) + (r === 'failed') };
  return { seen, builds: [...state.builds.filter((t) => now - t < KEEP_S), ...Array(builds).fill(now)] };
}

/** [number, outcome] of every issue that is done; a failed one stays open while there are tries left. */
export const answers = (outcomes, state) => Object.keys(outcomes)
  .filter((id) => issueNo(id) && settled(state.seen[id]))
  .map((id) => [issueNo(id), state.seen[id].r]);

const ANSWERS = {
  built: ['completed', 'The map is ready. You find it in the app under Regions; the web navigator does not get it.'],
  covered: ['completed', 'There is already a map for this place. You find it in the app under Regions.'],
  unknown: ['not planned', 'No town of this name was found. Please open a new request with another spelling and the country, like "Map request: Elche, Spain".'],
  failed: ['not planned', `The map could not be built, after ${MAX_TRIES} tries. You can ask again in a few days.`],
};

/** Ids of the regions whose map data is too old, the oldest first. */
export const due = (regions, now) => regions
  .filter((r) => now - Date.parse(r.osm_date) > MAX_AGE_DAYS * 86400e3)
  .sort((a, b) => (a.osm_date < b.osm_date ? -1 : 1))
  .slice(0, MAX_DUE)
  .map((r) => r.id);

const LANGUAGES = ['en', 'de', 'es', 'ca', 'fr', 'it', 'pt', 'nl', 'pl', 'tr'];
const words = (s) => s.normalize('NFKD').replace(/\p{M}/gu, '').toLowerCase().split(/[^\p{L}\p{N}]+/u).filter(Boolean);

/** Every name in the rows of GeoNames' cities500.txt → its towns. */
export function townIndex(rows) {
  const index = new Map();
  for (const row of rows) {
    const c = row.split('\t');
    if (c.length < 15) continue;
    const town = { at: [Number(c[4]), Number(c[5])], people: Number(c[14]), code: c[8] };
    for (const key of new Set([c[1], c[2], ...c[3].split(',')].map((n) => words(n).join(' ')))) {
      if (!index.has(key)) index.set(key, []);
      index.get(key).push(town);
    }
  }
  return index;
}

// A US state in two letters is not meant as a country ("Pasadena, CA" is not the one in Canada). DE stays Germany.
const US_STATES = new Set('al ak az ar ca co ct fl ga hi id il in ia ks ky la me md ma mi mn ms mo mt ne nv nh nj nm ny nc nd oh ok or pa ri sc sd tn tx ut vt va wa wv wi wy'.split(' '));

/** Is `text` (words, no blanks: "U.S.A." is "usa") this country: its code, or its long or short name in one of our languages? */
const isCountry = (code, text) => (text === code.toLowerCase() && !US_STATES.has(text)) ||
  LANGUAGES.some((l) => ['long', 'short'].some((style) => words(new Intl.DisplayNames([l], { type: 'region', style }).of(code)).join('') === text));

/**
 * [lat, lon] or null. The longest beginning of `q` that is a town counts, the rest may name the country, the biggest town wins.
 * shortcut: a state or province in the rest is ignored ("Paris, Texas"); read admin1CodesASCII.txt if people ask that way.
 */
export function findTown(q, index) {
  const asked = words(q);
  for (let n = asked.length; n > 0; n--) {
    const found = index.get(asked.slice(0, n).join(' '));
    if (!found) continue;
    const inCountry = found.filter((t) => isCountry(t.code, asked.slice(n).join('')));
    return (inCountry.length ? inCountry : found).reduce((a, b) => (b.people > a.people ? b : a)).at;
  }
  return null;
}

const ID = /^[a-z0-9]+(-[a-z0-9]+)*$/;
const FILE = /^(NOTICE|graph\.bin|search\.bin|(map|relief)-[0-9-]{1,20}\.pmtiles)$/;

/** Is this an entry `release catalog` wrote? */
export const sound = (r) => ID.test(r.id) && r.files.length === 5 &&
  r.files.every((f) => f.name.startsWith(`${r.id}-`) && FILE.test(f.name.slice(r.id.length + 1)));

/**
 * The live catalogue with `fresh` in it. A requested region (`fresh: true`) never replaces one that is there.
 * `dropped` are the files of replaced entries that nothing names any more.
 */
export function merge(live, fresh) {
  const byId = new Map(live.regions.map((r) => [r.id, r]));
  const rejected = [], dropped = [];
  for (const { entry, isNew } of fresh) {
    const old = byId.get(entry.id);
    if (old && isNew) {
      rejected.push(entry.id);
      continue;
    }
    const kept = new Set(entry.files.map((f) => f.name));
    dropped.push(...(old?.files ?? []).map((f) => f.name).filter((n) => !kept.has(n)));
    byId.set(entry.id, entry);
  }
  const regions = [...byId.values()].sort((a, b) => (a.id < b.id ? -1 : 1));
  return { catalog: { format: 1, regions }, rejected, dropped };
}

// ---- Everything below talks to the outside. ----

const gh = (...args) => execFileSync('gh', args, { encoding: 'utf8', maxBuffer: 1 << 26, stdio: ['ignore', 'pipe', 'inherit'] });
const regionsJson = () => JSON.parse(readFileSync(new URL('../packer/regions.json', import.meta.url), 'utf8'));
const sha256 = (file) => createHash('sha256').update(readFileSync(file)).digest('hex');
const output = (name, value) => appendFileSync(process.env.GITHUB_OUTPUT ?? '/dev/stdout', `${name}=${value}\n`);

async function fetchText(url) {
  const res = await fetch(url, { headers: { 'User-Agent': 'Longcut' }, signal: AbortSignal.timeout(30000) });
  if (!res.ok) throw new Error(`${new URL(url).host}: HTTP ${res.status}`);
  return res.text();
}

let towns;
/** GeoNames' list of towns (CC BY 4.0), fetched once and only when a request names one. */
async function geocode(q) {
  if (!towns) {
    const res = await fetch('https://download.geonames.org/export/dump/cities500.zip', { signal: AbortSignal.timeout(60000) });
    if (!res.ok) throw new Error(`geonames.org: HTTP ${res.status}`);
    const zip = join(mkdtempSync(join(tmpdir(), 'towns-')), 'towns.zip');
    writeFileSync(zip, Buffer.from(await res.arrayBuffer()));
    towns = townIndex(execFileSync('unzip', ['-p', zip, 'cities500.txt'], { encoding: 'utf8', maxBuffer: 1 << 28 }).split('\n'));
  }
  return findTown(q, towns);
}

const assetNames = () => {
  const id = gh('api', `repos/${process.env.GH_REPO}/releases/tags/regions`, '-q', '.id').trim();
  return gh('api', '--paginate', `repos/${process.env.GH_REPO}/releases/${id}/assets?per_page=100`, '-q', '.[].name').split('\n').filter(Boolean);
};

/** A file of the release as JSON. Throws when it cannot be had: an empty catalogue must never replace a full one. */
const releaseJson = (name) => JSON.parse(gh('release', 'download', 'regions', '-p', name, '-O', '-'));

async function collect() {
  const { IDS = '', PLACE = '' } = process.env;
  const catalog = releaseJson('catalog.json');
  const names = assetNames();
  const state = names.includes('requests.json') ? releaseJson('requests.json') : { seen: {}, builds: [] };
  const own = regionsJson();
  const taken = [...new Set([...catalog.regions.map((r) => r.id), ...Object.keys(own)])];

  let items = [], outcomes = {}, again = false;
  if (IDS.trim()) {
    const ids = IDS.trim() === 'old' ? due(catalog.regions, Date.now()) : [...new Set(IDS.trim().split(/\s+/))];
    items = ids.map((id) => {
      if (Object.hasOwn(own, id)) return { id };
      const live = catalog.regions.find((r) => r.id === id);
      if (!live) throw new Error('`ids` takes ids of the catalogue or of packer/regions.json');
      return { id, def: { name: live.name, country: live.country, bbox: live.bbox } };
    });
  } else if (PLACE.trim()) {
    const wanted = parsePlace(PLACE);
    const at = wanted && (wanted.at ?? await geocode(wanted.q));
    const bbox = at && boxAround(at);
    if (!bbox) throw new Error('`place` is "lat,lon" or the name of a town');
    items = [{ id: '_new', bbox }];
  } else {
    const issues = parseIssues(JSON.parse(gh('issue', 'list', '--state', 'open', '--limit', '1000', '--json', 'number,title')));
    let jsonl = '';
    try {
      jsonl = await fetchText(`https://ntfy.sh/${TOPIC}/json?poll=1&since=12h`);
    } catch (e) {
      // The issues must not wait for ntfy.sh.
      console.log(`::warning::requests from the app wait: ${e.cause?.code ?? e.message}`);
    }
    const messages = [...parseMessages(jsonl), ...issues];
    const now = Math.floor(Date.now() / 1000);
    const planned = await plan({ messages, boxes: catalog.regions.map((r) => r.bbox), state, now, assets: names.length, geocode });
    items = planned.items.map((i) => ({ id: '_new', ...i }));
    outcomes = planned.outcomes;
    again = issues.length > 0 && items.length > 0;
    console.log(`${messages.length} requests, ${items.length} to build, ${names.length} files in the release`);
  }
  items = items.map((i, n) => ({ key: n, ...i }));
  output('items', JSON.stringify(items));
  output('taken', taken.join(' '));
  output('plan', JSON.stringify({ items, outcomes, again }));
  output('publish', items.length > 0 || Object.keys(outcomes).length > 0);
}

/** Every folder below `dir` that a build job filled: catalog.json, the files and `key`. */
const built = (dir) => (existsSync(dir) ? readdirSync(dir, { recursive: true }) : [])
  .filter((f) => f.endsWith('catalog.json'))
  .map((f) => ({ dir: join(dir, dirname(f)), key: Number(readFileSync(join(dir, dirname(f), 'key'), 'utf8')) }));

function publish(dir) {
  const { items, outcomes, again } = JSON.parse(process.env.PLAN);
  const work = mkdtempSync(join(tmpdir(), 'publish-'));
  const failed = new Set(items.map((i) => i.key));
  const added = [];

  // Whatever happens up there, what was tried gets counted.
  try {
    const folders = built(dir);
    const live = folders.length ? releaseJson('catalog.json') : null;
    const fresh = [];
    for (const { dir: folder, key } of folders) {
      const item = items.find((i) => i.key === key);
      const isNew = item?.id === '_new';
      // One failing region must not stop the others.
      try {
        const [entry] = JSON.parse(readFileSync(join(folder, 'catalog.json'), 'utf8')).regions;
        if (!item || !sound(entry) || (isNew ? Object.hasOwn(regionsJson(), entry.id) : entry.id !== item.id)) throw new Error('not what was asked for');
        if (!entry.files.every((f) => sha256(join(folder, f.name)) === f.sha256)) throw new Error('a file is damaged');
        // Checked before the upload: it would replace the other region's files.
        if (isNew && live.regions.some((r) => r.id === entry.id)) throw new Error('the id is taken');
        if (fresh.some((f) => f.entry.id === entry.id)) throw new Error('two requests got the same name');
        gh('release', 'upload', 'regions', ...entry.files.map((f) => join(folder, f.name)), '--clobber');
        fresh.push({ entry, isNew, key });
      } catch (e) {
        console.log(`::error::region of job ${key}: ${e.message}`);
      }
    }
    if (fresh.length) {
      const { catalog, dropped } = merge(live, fresh);
      const file = join(work, 'catalog.json');
      writeFileSync(file, `${JSON.stringify(catalog, null, 2)}\n`);
      gh('release', 'upload', 'regions', file, '--clobber');
      const probe = fresh[0].entry.files.find((f) => f.name.endsWith('-graph.bin'));
      gh('release', 'download', 'regions', '-p', probe.name, '-D', work);
      if (sha256(join(work, probe.name)) !== probe.sha256) throw new Error(`${probe.name} arrived damaged`);
      for (const f of fresh) {
        failed.delete(f.key);
        added.push(f.entry.id);
      }
      // Only now does nothing name the old map and relief any more; they would pile up to the limit.
      for (const name of dropped) gh('release', 'delete-asset', 'regions', name, '-y');
      console.log(`published: ${added.join(' ')}`);
    }
  } finally {
    for (const i of items) if (i.request) outcomes[i.request] = failed.has(i.key) ? 'failed' : 'built';
    if (Object.keys(outcomes).length) {
      const old = assetNames().includes('requests.json') ? releaseJson('requests.json') : { seen: {}, builds: [] };
      const state = record(old, outcomes, items.filter((i) => i.request).length, Math.floor(Date.now() / 1000));
      const file = join(work, 'requests.json');
      writeFileSync(file, `${JSON.stringify(state)}\n`);
      gh('release', 'upload', 'regions', file, '--clobber');
      // Only once the builds are counted: the daily limit is what ends the chain of runs. Not after a failed
      // build: an outage would use up all tries within minutes.
      output('again', again && !failed.size);
      for (const [number, r] of answers(outcomes, state)) {
        const [reason, comment] = ANSWERS[r];
        try {
          gh('issue', 'close', number, '--reason', reason, '--comment', comment);
        } catch {
          console.log(`::warning::issue ${number} stays open, the next run closes it`);
        }
      }
    }
  }
  output('pages', added.some((id) => Object.hasOwn(regionsJson(), id)));
  if (failed.size) process.exitCode = 1;
}

if (import.meta.url === pathToFileURL(process.argv[1] ?? '').href) {
  const [cmd, dir] = process.argv.slice(2);
  if (cmd === 'collect') await collect();
  else if (cmd === 'publish') publish(dir);
  else {
    console.error('usage: requests.mjs collect | publish <dir>');
    process.exit(1);
  }
}
