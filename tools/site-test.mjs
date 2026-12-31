// node --test tools/site-test.mjs
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { at, clock } from '../web/js/time.js';
import { platePath, side } from '../web/js/turn.js';
// walk.js only reads the motion setting while loading.
globalThis.matchMedia = () => ({ matches: false, addEventListener() {} });
const { measure, along, turnsOf } = await import('../web/js/walk.js');

const utc = (date, h, tz) => new Date(at(date, h, tz) * 1000).toISOString().slice(11, 16);

test('local time, also across the clock change', () => {
  assert.equal(utc('2026-12-25', 12, 'America/New_York'), '17:00');
  assert.equal(utc('2026-07-01', 12, 'America/New_York'), '16:00');
  assert.equal(utc('2026-12-25', 8, 'Europe/Madrid'), '07:00');
});

test('the core gets the offset of that day', () => {
  assert.equal(clock('2026-12-25', 12, 'America/New_York').tz_s, -5 * 3600);
  assert.equal(clock('2026-07-01', 8, 'Europe/Madrid').tz_s, 2 * 3600);
});

test('the point shows the turn direction', () => {
  assert.deepEqual(side('slight_left'), [1, 0, 0]);
  assert.deepEqual(side('sharp_right'), [0, 1, 0]);
  assert.deepEqual(side('steps_up'), [0, 0, 1]);
  assert.deepEqual(side('arrive'), [0, 0, 0]);
  assert.match(platePath(0, 1, 0), /360\.0|359\./);
  assert.doesNotMatch(platePath(0.3, 0.7, 0.2), /NaN/);
});

test('place and beauty along the route', () => {
  const route = { line: [[0, 0], [0.001, 0], [0.003, 0]], segs: [{ i: 0, beauty: 10 }, { i: 1, beauty: 90 }] };
  const sum = measure(route.line);
  assert.equal(Math.round(sum.at(-1)), 334);
  assert.deepEqual(along(route, sum, 0).beauty, 10);
  assert.equal(along(route, sum, 0.5).beauty, 90);
  assert.equal(along(route, sum, 0.5).at[0].toFixed(4), '0.0015');
  assert.deepEqual(along(route, sum, 2).at, [0.003, 0]);
});

test('only turns worth an announcement', () => {
  const steps = [['depart', 0], ['left', 40], ['straight', 80], ['right', 50], ['arrive', 60]].map(([turn, m]) => ({ turn, m }));
  assert.deepEqual(turnsOf(steps).map((s) => s.turn), ['left', 'arrive']);
});

test('the page names exactly the regions from regions.json', () => {
  const read = (p) => readFileSync(new URL(p, import.meta.url), 'utf8');
  const names = Object.values(JSON.parse(read('../packer/regions.json'))).map((r) => r.name.en);
  const shown = read('../web/index.html').match(/id="regions">([^<]*)</)[1].replaceAll('&amp;', '&').split(', ');
  assert.deepEqual(shown.sort(), names.sort());
  assert.match(read('../web/index.html'), new RegExp(`>${names.length} regions<`));
});
