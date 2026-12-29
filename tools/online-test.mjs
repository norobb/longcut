import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { crc32 } from 'node:zlib';
import { roadCell } from './roads.mjs';
import { createEngine } from '../web/js/engine.js';
import { places, point, search } from './online.mjs';
import { corridor, pack, planner } from '../web/go/cells.js';

test('world search keeps addresses, drops duplicate businesses and preserves coordinate order', () => {
  const properties = { city: 'Berlin', postcode: '10115', street: 'Invalidenstraße', housenumber: '117' };
  const features = ['Shop', 'Cafe'].map((name) => ({
    properties: { ...properties, name },
    geometry: { coordinates: [13.385, 52.53] },
  }));
  const hits = places(features, 'Invalidenstraße 117 Berlin', [52.53, 13.385]);
  assert.deepEqual(hits, [
    { name: 'Invalidenstraße 117', area: '10115, Berlin', street: '', at: [52.53, 13.385], country: undefined, dist_m: 0 },
  ]);
  assert.equal(places(features, 'Cafe')[1].name, 'Cafe');
});

test('coordinates work without geocoding or region data', async () => {
  assert.deepEqual((await search({ q: '-33.857, 151.215' }))[0].at, [-33.857, 151.215]);
  for (const p of [[91, 0], [1, 181], [0, NaN], [5], ['0', 88]]) assert.equal(point(p), false);
});

const wasm = () => readFile(new URL('../web/wasm/longcut_wasm.wasm', import.meta.url)).then(createEngine);

test('a short trip uses a small corridor of fixed cell keys, including across zero', () => {
  const keys = corridor({ from: [51.5, -0.003], to: [51.505, 0.003] }, null).map((c) => c.key);
  assert.deepEqual(new Set(keys), new Set(['rd5/5759/4527', 'rd5/5759/4528', 'rd5/5760/4527', 'rd5/5760/4528']));
  assert.throws(() => corridor({ from: [45, 7], to: [45, 60] }, null), /too_far/);
});

// Synthetic MicroCache2 with one residential way from (x, 15000) to a
// junction in the next cell. No downloaded fixtures or network in this test.
function rd5(x, delta) {
  const bits = [];
  const low = (value, n) => {
    for (let i = 0; i < n; ++i) bits.push((value >> i) & 1);
  };
  const variable = (value) => {
    const n = Math.floor(Math.log2(value + 1));
    low(0, n);
    bits.push(1);
    low(value + 1, n);
  };
  bits.push(0);
  variable(1);
  variable(0);
  variable(0); // highway=residential
  bits.push(0);
  variable(0); // empty node dictionary
  for (let i = 0; i < 5; i++) variable(0);
  low(1, 5);
  variable(0);
  for (let i = 14; i >= 0; i--) bits.push((15000 >> i) & 1, (x >> i) & 1);
  low(40, 10);
  variable(0);
  variable(0);
  variable(0); // extra features and height
  low(1, 1);
  variable(0); // one link
  variable(0);
  bits.push(0); // external, forward
  variable(delta);
  bits.push(0);
  variable(0);
  variable(0);
  const bytes = new Uint8Array(Math.ceil(bits.length / 8));
  bits.forEach((v, i) => {
    bytes[i >> 3] |= v << i % 8;
  });
  return bytes;
}

test('the shipped Wasm joins RD5 cells and recomputes routes and shares with no network', async (t) => {
  const e = await wasm();
  t.mock.method(globalThis, 'fetch', () => assert.fail('unexpected network request'));
  const cells = [
    { x: 5760, y: 2880, data: rd5(29000, 3000) },
    { x: 5761, y: 2880, data: rd5(750, 3000) },
  ];
  e.setCells(pack(cells, false, 'DE', 'foot'));
  const p = { from: [0.015, 0.0292], to: [0.015, 0.0348], profile: 'foot' };
  const {
    routes: [r],
  } = e.call('route', p);
  assert.ok(r.len_m > 600 && r.len_m < 640);
  assert.ok(e.call('route', { ...p, profile: 'bike' }).routes[0].dur_s < r.dur_s);
  const { code } = e.call('share', { route: r, profile: 'foot', title: 'Trip' });
  assert.equal(e.call('open_share', { code }).title, 'Trip');
  assert.throws(() => e.setCells(pack([{ ...cells[0], data: cells[0].data.slice(0, 5) }], false, 'DE', 'foot')), /bad_cells/);
});

test('native cells link by original node IDs and keep road names', async () => {
  const e = await wasm();
  function street(id, a, b, lon) {
    const name = Buffer.from('Park Lane');
    const data = Buffer.alloc(1 + 4 + 16 + 48 + 2 + name.length + 4);
    data[0] = 1;
    data.writeUInt32LE(id, 1);
    data.writeInt32LE(lon, 9);
    data.writeInt32LE(lon + 30000, 17);
    data.writeUInt32LE(a, 21);
    data.writeUInt32LE(b, 25);
    data.writeUInt32LE(3336, 29);
    data.writeUInt16LE(17, 21 + 28);
    data[21 + 30] = 8;
    data.writeUInt16LE(name.length, 69);
    name.copy(data, 71);
    return data;
  }
  e.setCells(
    pack(
      [
        { x: 1, y: 1, data: street(72, 10, 12, 100000) },
        { x: 2, y: 1, data: street(310, 12, 99, 130000) },
      ],
      true,
      'DE',
      'foot',
    ),
  );
  const route = e.call('route', { from: [0, 0.0102], to: [0, 0.0158], profile: 'foot' }).routes[0];
  assert.ok(route.len_m > 600);
  assert.equal(route.steps[0].name, 'Park Lane');
});

test('a missing crossing expands the corridor and stale replies cannot replace the last graph', async () => {
  let installs = 0;
  let unblock;
  const gate = new Promise((ok) => {
    unblock = ok;
  });
  let slow = true;
  const client = planner(
    {
      setCells() {
        installs++;
      },
      call(m) {
        if (installs === 1) throw Error('no_route');
        return { routes: [m] };
      },
    },
    async (key) => {
      assert.match(key, /^rd5\/\d+\/\d+$/);
      if (slow) await gate;
      return new Uint8Array();
    },
  );
  const p = { from: [52.51, 13.4], to: [52.52, 13.41], profile: 'foot' };
  const old = client.plan('route', p, []);
  slow = false;
  assert.deepEqual((await client.plan('route', p, [])).routes, ['route']);
  unblock();
  await assert.rejects(old, /cancelled/);
  assert.equal(installs, 2);
});

test('the road proxy rejects a full download and only reads the requested microcache', async (t) => {
  const payload = Buffer.from(rd5(29000, 3000));
  const chunk = Buffer.alloc(payload.length + 4);
  payload.copy(chunk);
  chunk.writeUInt32BE((~crc32(payload) ^ 2) >>> 0, payload.length);
  const head = Buffer.alloc(200);
  head.writeUInt16BE(11);
  head.writeUIntBE(200 + 4096 + chunk.length, 2, 6);
  const index = Buffer.alloc(4096);
  for (let i = 0; i < 4096; i += 4) index.writeUInt32BE(4096 + chunk.length, i);
  const ranges = [];
  let cancelled = false;
  t.mock.method(globalThis, 'fetch', async (url, { headers }) => {
    assert.ok(url.endsWith('/E0_N0.rd5'));
    ranges.push(headers.Range);
    if (ranges.length === 1)
      return new Response(
        new ReadableStream({
          cancel() {
            cancelled = true;
          },
        }),
      );
    const data = [head, index, chunk][ranges.length - 2];
    if (data !== head) assert.equal(headers['If-Match'], '"v1"');
    return new Response(data, {
      status: 206,
      headers: {
        'content-range': headers.Range.replace('=', ' ') + '/999999',
        'content-length': String(data.length),
        etag: '"v1"',
      },
    });
  });
  await assert.rejects(roadCell(5760, 2880), /range unavailable/);
  assert.equal(cancelled, true);
  const results = await Promise.all([roadCell(5760, 2880), roadCell(5760, 2880)]);
  assert.deepEqual(results, [payload, payload]);
  assert.deepEqual(ranges, ['bytes=0-199', 'bytes=0-199', 'bytes=200-4295', 'bytes=4296-' + (4295 + chunk.length)]);
});
