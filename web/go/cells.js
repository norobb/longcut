// Fixed road cells, never endpoint pairs. The browser selects a corridor, joins
// its cells, then calls the same Longcut engine as the offline planner.
import { metres, regionFor } from './logic.js';

const cache = new Map();
const base = new URL('../roads/', import.meta.url);

async function fetchCell(key) {
  const prior = cache.get(key);
  if (prior) return prior;
  const job = (async () => {
    const res = await fetch(new URL(key, base), { signal: AbortSignal.timeout(9000) });
    if (!res.ok) throw Error('unavailable');
    return new Uint8Array(await res.arrayBuffer());
  })();
  if (cache.size >= 3000) cache.delete(cache.keys().next().value);
  cache.set(key, job);
  try {
    return await job;
  } catch {
    cache.delete(key);
    throw Error('unavailable');
  }
}

const cell = ([lat, lon], scale) => [(lon + 180) * scale, (lat + 90) * scale];
const source = (region) => (region ? region.id + '-' + region.osm_date : 'rd5');

// Intersect a padded segment with the grid, instead of filling the rectangular
// bounding box of a diagonal route. Distances use the local latitude.
export function corridor(p, region, wide = false) {
  const scale = region ? 64 : 32;
  const start = cell(p.from, scale),
    end = cell(p.to ?? p.from, scale);
  const height = 111195 / scale;
  const width = height * Math.cos((p.from[0] * Math.PI) / 180);
  const length = p.to ? metres(p.from, p.to) : 0;
  const radius = p.dur_s * { foot: 0.48, bike: 1.15, scooter: 1.15, car: 2.2 }[p.profile];
  // By bike and car quicker roads and prettier ways lie well off the straight line: in a narrow strip
  // the fastest drive was often half again as long. Long trips get less, or the roads outgrow a phone.
  const [share, min, max] = { car: [0.4, 2500, 9000], bike: [0.3, 1500, 6000], scooter: [0.3, 1500, 6000] }[
    p.profile
  ] ?? [0.19, 550, 1400];
  const far = Math.max(min, Math.min(max, length * share));
  const near = Math.min(far, Math.max(1400, 1.2e9 / length));
  // The retry widens with the length, but not past what a phone holds.
  const padding = p.to
    ? wide
      ? Math.min(12000, Math.max(near * (max === 1400 ? 3 : 2), length * 0.1))
      : near
    : Math.min(Math.sqrt(18 * width * height), Math.max(900, radius) * (wide ? 1.5 : 1));
  const dx = end[0] - start[0],
    dy = end[1] - start[1];
  const count = Math.ceil(Math.max(Math.abs(dx), Math.abs(dy)) * 4) || 1;
  if (count > 4000 || width < 100) throw Error('too_far');
  const cells = new Map();
  for (let i = 0; i <= count; i++) {
    const cx = start[0] + (dx * i) / count,
      cy = start[1] + (dy * i) / count;
    for (let x = Math.floor(cx - padding / width); x <= cx + padding / width; x++) {
      for (let y = Math.floor(cy - padding / height); y <= cy + padding / height; y++) {
        const mx = Math.max(0, Math.abs(x + 0.5 - cx) - 0.5) * width;
        const my = Math.max(0, Math.abs(y + 0.5 - cy) - 0.5) * height;
        if (mx * mx + my * my > padding * padding) continue;
        const key = `${source(region)}/${x}/${y}`;
        cells.set(key, { x, y, key });
        if (cells.size > 3000) throw Error('too_far');
      }
    }
  }
  return [...cells.values()];
}

// Binary framing shared with cells/src/cells.rs. Native cells carry original
// Longcut edge IDs; RD5 cells share junctions by exact microdegree coordinates.
export function pack(cells, native, country, profile) {
  const bytes = new Uint8Array(4 + cells.reduce((n, c) => n + 12 + c.data.length, 0));
  const view = new DataView(bytes.buffer);
  bytes[0] = Number(native);
  bytes[1] = country?.charCodeAt(0) || 45;
  bytes[2] = country?.charCodeAt(1) || 45;
  bytes[3] = { foot: 0, bike: 1, car: 2, scooter: 3 }[profile];
  let at = 4;
  for (const { x, y, data } of cells) {
    for (const v of [x, y, data.length]) {
      view.setUint32(at, v, true);
      at += 4;
    }
    bytes.set(data, at);
    at += data.length;
  }
  return bytes;
}

export function planner(engine, get = fetchCell) {
  let latest = 0,
    installed;
  function warm(at, regions) {
    const region = regionFor(regions, [at]);
    const [x, y] = cell(at, region ? 64 : 32).map(Math.floor);
    return get(`${source(region)}/${x}/${y}`).catch(() => {});
  }
  async function plan(m, p, regions) {
    const token = ++latest;
    const points = [p.from, p.to].filter(Boolean);
    const home = regionFor(regions, points);
    // Fall back to global cells if the crop misses a crossing or runs off a
    // regional boundary. Never ask a server to plan even if a cell is missing.
    let last;
    for (const region of home ? [home, null] : [null]) {
      for (const wide of [false, true]) {
        try {
          let cells = corridor(p, region, wide);
          // An offline change from walking to cycling can still find a loop
          // on the available network. Never drop cells for a point-to-point trip.
          if (m === 'round' && globalThis.navigator?.onLine === false && get === fetchCell) {
            cells = cells.filter((c) => cache.has(c.key));
            if (!cells.length) throw Error('unavailable');
          }
          const country = region?.country ?? p.country;
          const signature = [country, p.profile, ...cells.map((c) => c.key)].join('|');
          if (signature !== installed) {
            let at = 0,
              total = 0,
              stopped = false;
            const next = async () => {
              while (!stopped && at < cells.length && token === latest) {
                const c = cells[at++];
                // One retry: a long trip needs thousands of reads.
                c.data = await get(c.key).catch(() => get(c.key));
                total += c.data.length;
                if (total > 96000000) throw Error('too_far');
              }
            };
            try {
              await Promise.all(Array.from({ length: Math.min(6, cells.length) }, next));
            } finally {
              stopped = true;
            }
            if (token !== latest) throw Error('cancelled');
            engine.setCells(pack(cells, !!region, country, p.profile));
            installed = signature;
          }
          const result = engine.call(m, p);
          if (!result.routes.length) throw Error('no_route');
          return result;
        } catch (e) {
          if (
            token !== latest ||
            !['no_route', 'no_way_start', 'no_way_end', 'too_far', 'unavailable', 'bad_cells'].includes(e.message)
          )
            throw e;
          last = e;
          if (!['no_route', 'no_way_start', 'no_way_end'].includes(e.message)) break;
        }
      }
    }
    throw last;
  }
  return { plan, warm };
}
