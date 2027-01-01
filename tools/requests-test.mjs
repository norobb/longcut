// Tests for the request logic of the "Regions" workflow.
//   node --test tools/requests-test.mjs
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { mapRequestTitle } from '../web/go/logic.js';
import { MAX_AGE_DAYS, MAX_ASSETS, MAX_DUE, MAX_PER_DAY, MAX_PER_RUN, MAX_TRIES, PREFIX, answers, boxAround, covered, due, findTown, merge, parseIssues, parseMessages, parsePlace, plan, record, request, sound, townIndex } from './requests.mjs';

const line = (id, message, event = 'message') => JSON.stringify({ id, event, message: typeof message === 'string' ? message : JSON.stringify(message) });
const empty = { seen: {}, builds: [] };
const run = (messages, more) => plan({ messages, boxes: [], state: empty, now: 1e9, assets: 0, geocode: async () => [50, 8], ...more });
// Places far enough apart to be regions of their own.
const at = (n) => ({ id: `m${n}`, at: [40 + n, 0] });

test('only the two forms get through', () => {
  const lines = [
    'not json',
    '{"event":"open","id":"a"}',
    line('b', 'hello'),
    line('c', [1, 2]),
    line('d', { at: [91, 0] }),
    line('e', { at: ['38', '0'] }),
    line('f', { at: [38, 0], q: 'both' }),
    line('g', { q: 'x' }),
    line('h', { q: 'x'.repeat(81) }),
    line('i', { q: 'two\nlines' }),
    line('j', { q: 'turned\u202eround' }),
    line('../k', { q: 'Elche' }),
    line('l', { at: [38.3, -0.5] }),
    line('m', { q: ' Elche ' }),
    line('n', { q: 'Elche' }, 'keepalive'),
    'null',
  ].join('\n');
  assert.deepEqual(parseMessages(lines), [{ id: 'l', at: [38.3, -0.5] }, { id: 'm', q: 'Elche' }]);
  assert.equal(request({ at: [NaN, 0] }), null);
  assert.equal(request(null), null);
});

test('text that looks like code stays text', async () => {
  const evil = '"; rm -rf / $(id) ${{ github.token }}';
  const asked = [];
  const got = await run(parseMessages(line('a', { q: evil })), { geocode: async (q) => (asked.push(q), [50, 8]) });
  assert.deepEqual(asked, [evil]);
  assert.ok(!JSON.stringify(got).includes('rm -rf'), 'nothing typed reaches the job or the state');
});

test('a manual place', () => {
  assert.deepEqual(parsePlace(' 38.35, -0.48 '), { at: [38.35, -0.48] });
  assert.deepEqual(parsePlace('Elche'), { q: 'Elche' });
  assert.equal(parsePlace('95, 0'), null);
});

test('about 40 km around the spot', () => {
  assert.deepEqual(boxAround([38.35, -0.48]), [38.17, -0.71, 38.53, -0.25]);
  assert.equal(boxAround([0, 179.95]), null);
});

test('covered means 5 km inside', async () => {
  const boxes = [[38, -1, 39, 0]];
  assert.ok(covered([38.5, -0.5], boxes));
  assert.ok(!covered([38.99, -0.5], boxes), 'at the northern edge');
  assert.ok(!covered([38.5, -0.01], boxes), 'at the eastern edge');
  const got = await run([{ id: 'in', at: [38.5, -0.5] }, { id: 'edge', at: [38.99, -0.5] }], { boxes });
  assert.deepEqual(got.outcomes, { in: 'covered' });
  assert.deepEqual(got.items.map((i) => i.request), ['edge']);
});

test('the same town twice is built once and asked once', async () => {
  let calls = 0;
  const got = await run([{ id: 'a', q: 'Elche' }, { id: 'b', q: 'elche' }, { id: 'c', at: [50.01, 8.01] }], {
    geocode: async () => (calls++, [50, 8]),
  });
  assert.equal(calls, 1);
  assert.deepEqual(got.items.map((i) => i.request), ['a']);
  assert.deepEqual(got.outcomes, {});
});

test('limits per run, per day and per release', async () => {
  const many = [1, 2, 3, 4, 5].map(at);
  assert.equal((await run(many)).items.length, MAX_PER_RUN);
  const state = { seen: {}, builds: Array(MAX_PER_DAY - 1).fill(1e9 - 100) };
  assert.equal((await run(many, { state })).items.length, 1);
  assert.equal((await run(many, { state: { seen: {}, builds: Array(MAX_PER_DAY).fill(1e9 - 90000) } })).items.length, MAX_PER_RUN);
  const full = await run([...many, { id: 'q', q: 'Elche' }], { assets: MAX_ASSETS, geocode: () => assert.fail('no room, no call') });
  assert.deepEqual(full, { items: [], outcomes: {} });
});

test('built ones are done, failed ones are tried MAX_TRIES times', async () => {
  let state = record(empty, { m1: 'built', m2: 'failed' }, 2, 1e9);
  assert.deepEqual((await run([at(1), at(2)], { state })).items.map((i) => i.request), ['m2']);
  for (let i = 1; i < MAX_TRIES; i++) state = record(state, { m2: 'failed' }, 1, 1e9);
  assert.deepEqual((await run([at(1), at(2)], { state })).items, []);
  assert.equal(state.builds.length, 1 + MAX_TRIES);
  assert.deepEqual(record(state, {}, 0, 1e9 + 3 * 86400), { seen: {}, builds: [] });
});

test('a geocoder that is down leaves the request, one that finds nothing ends it', async () => {
  const down = await run([{ id: 'a', q: 'Elche' }], { geocode: async () => { throw new Error('503'); } });
  assert.deepEqual(down, { items: [], outcomes: {} });
  const none = await run([{ id: 'a', q: 'Nowhereville' }], { geocode: async () => null });
  assert.deepEqual(none.outcomes, { a: 'unknown' });
  assert.deepEqual((await run([{ id: 'a', q: 'Nowhereville' }], { state: record(empty, none.outcomes, 0, 1e9), geocode: () => assert.fail('asked again') })).items, []);
});

test('issues with the prefix are requests, the oldest first', () => {
  const issue = (number, title) => ({ number, title });
  assert.deepEqual(parseIssues([
    issue(9, `${PREFIX} ${'x'.repeat(80)}`), issue(8, `${PREFIX} ${'x'.repeat(81)}`), issue(7, 'Map request:'), issue(6, 'Map request: turned\u202eround'),
    issue(5, 'map request:Elche, Spain'), issue(4, 'Map request: 38.3, -0.5'), issue(3, 'The Map request: button'), issue(2, 'bug: Map request: Elche'), issue(1, mapRequestTitle('Elche')),
  ]), [
    { id: 'issue-1', q: 'Elche' }, { id: 'issue-4', at: [38.3, -0.5] }, { id: 'issue-5', q: 'Elche, Spain' },
    { id: 'issue-6' }, { id: 'issue-7' }, { id: 'issue-8' }, { id: 'issue-9', q: 'x'.repeat(80) },
  ]);
});

test('website, issue template and workflow use the same prefix', () => {
  const read = (path) => readFileSync(new URL(path, import.meta.url), 'utf8');
  assert.ok(read('../.github/ISSUE_TEMPLATE/map.md').includes(`\ntitle: "${PREFIX} "\n`));
  assert.ok(read('../.github/workflows/regions.yml').includes(`startsWith(github.event.issue.title, '${PREFIX}')`));
  assert.ok(read('../web/go/index.html').includes('name="template" value="map.md"'));
});

test('an issue is answered once it is settled, and again if it is still open', async () => {
  const issues = [{ id: 'issue-1', at: [38.5, -0.5] }, { id: 'issue-2' }, { id: 'issue-3', at: [50, 8] }, { id: 'ntfy', at: [38.5, -0.5] }];
  const got = await run(issues, { boxes: [[38, -1, 39, 0]] });
  assert.deepEqual(got.outcomes, { 'issue-1': 'covered', 'issue-2': 'unknown', ntfy: 'covered' });
  assert.deepEqual(got.items.map((i) => i.request), ['issue-3']);
  const outcomes = { ...got.outcomes, 'issue-3': 'failed' };
  let state = record(empty, outcomes, 1, 1e9);
  assert.deepEqual(answers(outcomes, state), [['1', 'covered'], ['2', 'unknown']]);
  assert.deepEqual((await run(issues, { state })).outcomes, { 'issue-1': 'covered', 'issue-2': 'unknown' });
  for (let i = 1; i < MAX_TRIES; i++) state = record(state, { 'issue-3': 'failed' }, 1, 1e9);
  assert.deepEqual(answers({ 'issue-3': 'failed' }, state), [['3', 'failed']]);
  assert.deepEqual((await run([issues[2]], { state })), { items: [], outcomes: { 'issue-3': 'failed' } });
});

test('a town is found by any of its names, the country decides between namesakes', () => {
  const row = (name, others, lat, lon, country, people) => ['1', name, name, others, lat, lon, 'P', 'PPL', country, '', '', '', '', '', people].join('\t');
  const rows = townIndex([
    row('Valencia', 'València,Valence', 39.47, -0.38, 'ES', 800000),
    row('Valencia', '', 10.16, -68, 'VE', 1600000),
    row('New York City', 'New York,Nueva York', 40.71, -74, 'US', 8000000),
    row('York', '', 53.96, -1.08, 'GB', 150000),
    row('Frankfurt am Main', 'Frankfurt', 50.11, 8.68, 'DE', 750000),
    '',
  ]);
  assert.deepEqual(findTown('Valencia, España', rows), [39.47, -0.38]);
  assert.deepEqual(findTown('valencia spanien', rows), [39.47, -0.38]);
  assert.deepEqual(findTown('Valencia', rows), [10.16, -68]);
  assert.deepEqual(findTown('new york', rows), [40.71, -74]);
  assert.deepEqual(findTown('Frankfurt (Main)', rows), [50.11, 8.68]);
  assert.equal(findTown('Nowhereville', rows), null);
  assert.equal(findTown('!!', rows), null);
});

test('a country may be named short or by its code, a US state is not taken for one', () => {
  const row = (name, country, lat, people) => ['1', name, name, '', lat, 0, 'P', 'PPL', country, '', '', '', '', '', people].join('\t');
  const rows = townIndex([
    row('Cambridge', 'GB', 52, 145000), row('Cambridge', 'US', 42, 118000),
    row('Pasadena', 'US', 34, 140000), row('Pasadena', 'CA', 49, 3000),
    row('Halle', 'DE', 51, 240000), row('Halle', 'BE', 50, 400000),
  ]);
  for (const q of ['Cambridge, USA', 'Cambridge, US', 'Cambridge, U.S.A.', 'Cambridge, United States']) assert.deepEqual(findTown(q, rows), [42, 0], q);
  for (const q of ['Cambridge, UK', 'Cambridge, U.K.', 'Cambridge, GB', 'Cambridge']) assert.deepEqual(findTown(q, rows), [52, 0], q);
  assert.deepEqual(findTown('Pasadena, CA', rows), [34, 0]);
  assert.deepEqual(findTown('Pasadena, Canada', rows), [49, 0]);
  assert.deepEqual(findTown('Halle, DE', rows), [51, 0]);
});

test('old regions are due, the oldest first and not all at once', () => {
  const now = Date.parse('2027-02-01');
  const aged = (id, days) => ({ id, osm_date: new Date(now - days * 86400e3).toISOString().slice(0, 10) });
  assert.deepEqual(due([aged('fresh', MAX_AGE_DAYS), aged('old', MAX_AGE_DAYS + 1), aged('older', 90)], now), ['older', 'old']);
  assert.equal(due(Array.from({ length: 40 }, (_, i) => aged(`r${i}`, 60)), now).length, MAX_DUE);
});

test('publishing keeps the other regions', () => {
  const entry = (id, date) => ({ id, size: 1, files: ['NOTICE', 'graph.bin', 'search.bin', `map-${date}.pmtiles`, `relief-${date}.pmtiles`].map((n) => ({ name: `${id}-${n}` })) });
  const live = { format: 1, regions: [entry('b', 1), entry('d', 1)] };
  const got = merge(live, [{ entry: entry('d', 2), isNew: false }, { entry: entry('a', 2), isNew: true }, { entry: entry('b', 2), isNew: true }]);
  assert.deepEqual(got.catalog.regions.map((r) => r.id), ['a', 'b', 'd']);
  assert.deepEqual(got.catalog.regions[1], live.regions[0], 'a request never replaces a region');
  assert.deepEqual(got.rejected, ['b']);
  assert.deepEqual(got.dropped, ['d-map-1.pmtiles', 'd-relief-1.pmtiles']);
  assert.ok(sound(entry('a', 2)));
  assert.ok(!sound(entry('../a', 2)));
  assert.ok(!sound({ id: 'a', files: entry('b', 2).files }));
});
