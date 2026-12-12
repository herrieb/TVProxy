'use strict';
// The features of the webOS app one by one, in jsdom (see helpers.js).
const test = require('node:test');
const assert = require('node:assert');
const { boot, closeAll, settle, key, overlayText, button, fixture, openLive } = require('./helpers');

test.afterEach(closeAll);
const now = () => Date.now() / 1000;
const RED = 403, BACK = 461, OK = 13, CH_UP = 33;

// --- remote navigation (nav.js), with a layout given to the elements -------------------

function layout(w, rects) {
  // jsdom lays nothing out: give each element its rectangle and a parent
  Object.defineProperty(w.HTMLElement.prototype, 'offsetParent', { get() { return this.ownerDocument.body; } });
  w.HTMLElement.prototype.getBoundingClientRect = function () {
    const r = rects[this.getAttribute('data-id')] || [0, 0, 0, 0];
    return { left: r[0], top: r[1], width: r[2], height: r[3], right: r[0] + r[2], bottom: r[1] + r[3] };
  };
}

test('arrows move the focus to the nearest element in that direction; OK presses it', () => {
  const { w, d } = boot({ scripts: ['nav.js'] });
  //   a  b  c
  //   d     e
  const rects = { a: [0, 0, 100, 50], b: [200, 0, 100, 50], c: [400, 0, 100, 50], d: [0, 100, 100, 50], e: [400, 100, 100, 50] };
  layout(w, rects);
  const app = d.getElementById('app');
  const clicked = [];
  for (const id of Object.keys(rects)) {
    const el = d.createElement('div'); el.className = 'f'; el.setAttribute('data-id', id);
    el.addEventListener('click', () => clicked.push(id)); app.appendChild(el);
  }
  d.querySelector('[data-id="b"]').setAttribute('data-autofocus', '');
  w.Nav.refresh();
  assert.strictEqual(w.Nav.currentId(), 'b');
  const press = (code) => w.Nav.handle({ keyCode: code });
  press(39); assert.strictEqual(w.Nav.currentId(), 'c');
  press(40); assert.strictEqual(w.Nav.currentId(), 'e');
  press(37); assert.strictEqual(w.Nav.currentId(), 'd');      // left from e: d (b is up, not left)
  press(38); assert.strictEqual(w.Nav.currentId(), 'a');
  assert.strictEqual(press(38), false);                       // nothing above: not handled
  press(13); assert.deepStrictEqual(clicked, ['a']);
  // an open dialog is the only layer that can get the focus
  const scrim = d.createElement('div'); scrim.className = 'scrim';
  const inDialog = d.createElement('div'); inDialog.className = 'f'; inDialog.setAttribute('data-id', 'x');
  rects.x = [800, 800, 100, 50]; scrim.appendChild(inDialog); d.getElementById('overlay').appendChild(scrim);
  w.Nav.refresh();
  assert.strictEqual(w.Nav.currentId(), 'x');
  press(37); assert.strictEqual(w.Nav.currentId(), 'x');      // nothing else in the dialog
});

// --- the 5-minute warning and watch & record --------------------------------------------------

function soonItem(startIn) {
  const u = fixture('upcoming').items[0];
  return Object.assign({}, u, { id: 2, start: now() + startIn, end: now() + startIn + 3600, channel_id: 3, channel: 'NL: NPO 1', state: 'scheduled', can_cancel: true });
}

test('5 minutes before a recording: a choice; watch & record switches to the recording when it starts', async () => {
  let status = fixture('status');
  const { w, d, calls, errors, app } = boot({ routes: { '/upcoming': () => ({ items: [soonItem(240)] }), '/status': () => status } });
  await settle(); await settle();
  assert.match(overlayText(d), /Recording at/);
  assert.ok(button(d, /Cancel recording/));
  button(d, /Watch & record/).click(); await settle();
  assert.ok(d.body.classList.contains('playing'));
  assert.match(app.state.playing.title, /NPO 1/);
  // the recording starts on another channel (the provider stream goes there): follow it
  status = Object.assign({}, status, { state: 'recording', recording: { id: 2, title: 'Late film', channel: 'NL: ESPN 1 FHD', start: now(), end: now() + 3600 } });
  await app.tick(); await settle(); await settle();
  assert.strictEqual(app.state.playing.mode, 'reclive');
  assert.ok(calls.some((c) => c.url.includes('/media-link?path=' + encodeURIComponent('/recordings/2/live'))));
  assert.deepStrictEqual(errors, []);
});

test('watch & record on the same channel: keeps playing (the stream is shared)', async () => {
  let status = fixture('status');
  const item = Object.assign(soonItem(240), { channel_id: 1, channel: 'NL: ESPN 1 FHD' });
  const { app, d } = boot({ routes: { '/upcoming': () => ({ items: [item] }), '/status': () => status } });
  await settle(); await settle();
  button(d, /Watch & record/).click(); await settle();
  status = Object.assign({}, status, { state: 'recording', recording: { id: 2, title: 'Late film', channel: 'NL: ESPN 1 FHD', start: now(), end: now() + 3600 } });
  await app.tick(); await settle();
  assert.strictEqual(app.state.playing.mode, 'live');
});

test('the warning comes once, and cancel sends the cancel', async () => {
  const item = soonItem(240);                                   // one planned recording: the same start on every load
  const { app, d, calls } = boot({ routes: { '/upcoming': () => ({ items: [item] }) } });
  await settle(); await settle();
  button(d, /Cancel recording/).click(); await settle();
  assert.ok(calls.some((c) => c.method === 'POST' && c.url.endsWith('/recordings/2/cancel')));
  app.tick(); await settle();
  assert.doesNotMatch(overlayText(d), /Recording at/);        // not again
});

test('no warning for a recording more than 5 minutes away', async () => {
  const { d } = boot({ routes: { '/upcoming': () => ({ items: [soonItem(1200)] }) } });
  await settle(); await settle();
  assert.doesNotMatch(overlayText(d), /Recording at/);
});

// --- reminders ------------------------------------------------------------------------------------

test('a reminder: 2 minutes before the start a dialog with Watch (from the server\'s list)', async () => {
  const reminders = { items: [] };
  const { app, d } = boot({ routes: { '/reminders': () => reminders } });
  await settle(); await settle();
  const g = app.state.groups.find((x) => x.name === 'NL: NPO 1');
  reminders.items = [{ program_id: 99, channel_id: g.ids[0], channel: 'NL: NPO 1', title: 'Journaal', start: now() + 100, end: now() + 900 },
                     { program_id: 98, channel_id: g.ids[0], channel: 'NL: NPO 1', title: 'Later', start: now() + 3600, end: now() + 4000 }];
  app.state.reminders = reminders.items;
  app.tick(); await settle();
  assert.match(overlayText(d), /Starts in 2 min — Journaal/);
  assert.doesNotMatch(overlayText(d), /Later/);
  button(d, /^Watch$/).click(); await settle();
  assert.match(app.state.playing.title, /NPO 1/);
  app.tick(); await settle();
  assert.doesNotMatch(overlayText(d), /Journaal/, 'shown once');
});

test('remind me from the guide goes to the server, and can be removed', async () => {
  const reminders = { items: [] };
  const { app, d, calls } = boot({ routes: { '/reminders': (body, p, h) => reminders } });
  await settle(); await settle();
  const g = app.state.groups[0];
  const p = { id: 77, channel_id: g.ids[0], start: now() + 7200, end: now() + 9000, title: 'Derby', description: '' };
  d.querySelector('[data-id="menu-guide"]').click(); await settle();
  app.state.guideItems = [p];
  app.state.guideLoaded = g.key + '|' + (new Date().setHours(0, 0, 0, 0) / 1000);
  d.querySelector('[data-id="menu-guide"]').click(); await settle();
  const row = d.querySelector('[data-id="p-77"]');
  assert.ok(row, 'the programme is listed');
  row.click();
  reminders.items = [{ program_id: 77, channel_id: g.ids[0], channel: g.name, title: 'Derby', start: p.start, end: p.end }];
  button(d, /Remind me/).click(); await settle(); await settle();
  const post = calls.filter((c) => c.method === 'POST' && c.url.endsWith('/reminders')).pop();
  assert.deepStrictEqual(post.body, { program_id: 77 });
  assert.match(d.querySelector('[data-id="p-77"]').textContent, /reminder/);
  d.querySelector('[data-id="p-77"]').click();
  reminders.items = [];
  button(d, /Remove reminder/).click(); await settle(); await settle();
  assert.ok(calls.some((c) => c.method === 'DELETE' && c.url.endsWith('/reminders/77')));
  assert.doesNotMatch(d.querySelector('[data-id="p-77"]').textContent, /reminder/);
});

test('reminders the TV kept itself (before 1.15) move to the server once', async () => {
  const { calls, w } = boot({ store: { reminders: [{ id: 55, title: 'X', start: now() + 3600 }, { id: 54, title: 'Old', start: now() - 60 }] } });
  await settle(); await settle();
  assert.deepStrictEqual(calls.filter((c) => c.method === 'POST' && c.url.endsWith('/reminders')).map((c) => c.body), [{ program_id: 55 }]);
  assert.deepStrictEqual(JSON.parse(w.localStorage.getItem('tvproxy.reminders')), []);
});

// --- error reports (opt-in) -----------------------------------------------------------------------

test('error reports: asked once; with consent an error is sent, without it nothing', async () => {
  const a = boot({ store: { errorReports: '' } });          // not asked yet
  await settle(); await settle();
  assert.match(overlayText(a.d), /Send error reports\?/);
  button(a.d, /Send reports/).click();
  assert.strictEqual(JSON.parse(a.w.localStorage.getItem('tvproxy.errorReports')), 'yes');
  a.w.dispatchEvent(new a.w.ErrorEvent('error', { message: 'boom', error: new a.w.Error('boom') }));
  await settle();
  const sent = a.calls.find((c) => c.url.endsWith('/errors'));
  assert.ok(sent, 'the report went out');
  assert.strictEqual(sent.body.items[0].kind, 'crash');
  assert.strictEqual(sent.body.items[0].platform, 'webos');
  assert.match(sent.body.items[0].message, /boom/);
  assert.deepStrictEqual(JSON.parse(a.w.localStorage.getItem('tvproxy.pendingReports')), []);

  const b = boot({ store: { errorReports: 'no' } });
  await settle(); await settle();
  assert.doesNotMatch(overlayText(b.d), /Send error reports/);
  b.w.dispatchEvent(new b.w.ErrorEvent('error', { message: 'boom', error: new b.w.Error('boom') }));
  await settle();
  assert.ok(!b.calls.some((c) => c.url.endsWith('/errors')));
});

// --- channel options -------------------------------------------------------------------------------

test('red button: favourite and record now send the right requests', async () => {
  const { w, d, calls, app } = boot();
  await settle(); await settle();
  await openLive(d);
  const npo = d.querySelector('[data-id^="ch-"][data-id*="npo"]');
  w.Nav.focus(npo); key(w, RED);
  button(d, /Favourite/).click(); await settle();
  const fav = calls.find((c) => c.url.endsWith('/favorites'));
  assert.ok(fav.body.channel_ids.includes(3));
  // record now on ESPN 1: the best variant, until the end of what is on + 5 min
  const espn = d.querySelector('[data-id^="ch-"][data-id*="espn"]');
  w.Nav.focus(espn); key(w, RED);
  button(d, /Record now/).click(); await settle();
  const rec = calls.find((c) => c.method === 'POST' && c.url.endsWith('/recordings'));
  const nowEnd = fixture('guide_now').items.find((n) => n.channel_id === 1).now.end;
  assert.strictEqual(rec.body.channel_id, 1);
  assert.ok(Math.abs(rec.body.end - (nowEnd + 300)) < 2);
  assert.strictEqual(rec.body.title, 'Studio Sport');
  assert.ok(app.state);
});

// --- the player ---------------------------------------------------------------------------------------

test('number keys jump to that channel', async () => {
  const { w, d, app } = boot();
  await settle(); await settle();
  await openLive(d);
  d.querySelector('[data-id^="ch-"]').click(); await settle();
  key(w, 48 + 3);
  assert.match(d.querySelector('.digits').textContent, /3/);
  await settle(1700);
  assert.match(app.state.playing.title, /^3 /);
});

test('a playback error while a recording has the stream: the busy screen with "watch the recording"', async () => {
  const status = Object.assign({}, fixture('status'), { state: 'recording', recording: { id: 2, title: 'Late film', channel: 'NL: NPO 1', start: now(), end: now() + 3600 } });
  const { d, calls } = boot({ routes: { '/status': () => status } });
  await settle(); await settle();
  await openLive(d);
  d.querySelector('[data-id^="ch-"]').click(); await settle();
  d.getElementById('video').dispatchEvent(new d.defaultView.Event('error'));
  await settle(); await settle();
  assert.match(overlayText(d), /Watch the recording/);
  button(d, /Watch the recording/).click(); await settle(); await settle();
  assert.ok(calls.some((c) => c.url.includes(encodeURIComponent('/recordings/2/live'))));
});

test('the position in a recording is saved when you stop (from a jump point: offset + time)', async () => {
  const { w, d, calls } = boot();
  await settle(); await settle();
  d.querySelector('[data-id="menu-recordings"]').click(); await settle();
  d.querySelector('[data-id^="r-"]').click();
  button(d, /Aftrap/).click(); await settle(); await settle();
  const video = d.getElementById('video');
  Object.defineProperty(video, 'currentTime', { value: 600, configurable: true });
  key(w, BACK); await settle();
  const put = calls.find((c) => c.method === 'PUT' && c.url.includes('/progress/1'));
  assert.ok(put, 'progress saved');
  const rec = fixture('library').items[0];
  const offset = rec.markers[0].at - rec.start;
  assert.ok(Math.abs(put.body.position_s - (offset + 600)) < 1);
  assert.strictEqual(put.body.position_byte, rec.markers[0].byte);
  assert.ok(!d.body.classList.contains('playing'));
});

test('channel up and down go through the channels in order, and around', async () => {
  const { w, d, app } = boot();
  await settle(); await settle();
  await openLive(d);
  const names = app.state.groups.map((g) => g.name);
  d.querySelector('[data-id^="ch-"]').click(); await settle();
  const first = app.state.playing.group.name;
  key(w, CH_UP); await settle();
  assert.strictEqual(app.state.playing.group.name, names[(names.indexOf(first) + 1) % names.length]);
  key(w, 34); key(w, 34); await settle();
  assert.strictEqual(app.state.playing.group.name, names[(names.indexOf(first) - 1 + names.length) % names.length]);
});

// --- settings -----------------------------------------------------------------------------------------

test('start on the last channel', async () => {
  const probe = boot(); await settle(); await settle();
  const npo = probe.app.state.groups.find((g) => g.name === 'NL: NPO 1').key;
  closeAll();
  const { d, app } = boot({ store: { startLast: true, lastChannel: npo } });
  await settle(); await settle(); await settle();
  assert.ok(d.body.classList.contains('playing'));
  assert.match(app.state.playing.title, /NPO 1/);
});

test('hidden groups are left out of the live list', async () => {
  const { d } = boot({ store: { hiddenGroups: ['Netherland - Sport'] } });
  await settle(); await settle();
  await openLive(d);
  const sections = [...d.querySelectorAll('#app .section')].map((s) => s.textContent);
  assert.ok(!sections.includes('Netherland - Sport'));
});

// --- guide grid -----------------------------------------------------------------------------------------

test('the grid puts each programme at its time', async () => {
  const { w, d, app } = boot();
  await settle(); await settle();
  d.querySelector('[data-id="menu-guide"]').click(); await settle();
  d.querySelector('[data-id="gt-grid"]').click(); await settle(); await settle();
  const cell = d.querySelector('[data-id^="gp-"]');
  assert.ok(cell, 'a programme in the grid');
  const id = Number(cell.getAttribute('data-id').slice(3));
  const p = fixture('guide').items.find((x) => x.id === id);
  const t = Date.now() / 1000, from = Math.floor((t - 1800) / 1800) * 1800;
  const left = 260 + (Math.max(p.start, from) - from) / 60 * 7;
  assert.ok(Math.abs(parseFloat(cell.style.left) - left) < 2, `left ${cell.style.left} vs ${left}`);
  assert.ok(app.state && w);
});

// --- upcoming ---------------------------------------------------------------------------------------------

test('upcoming: cancel a recording', async () => {
  const { d, calls } = boot();
  await settle(); await settle();
  d.querySelector('[data-id="menu-recordings"]').click(); await settle();
  d.querySelector('[data-id="tab-up"]').click(); await settle();
  d.querySelector('[data-id^="u-"]').click();
  button(d, /Cancel recording/).click(); await settle();
  assert.ok(calls.some((c) => c.method === 'POST' && c.url.endsWith('/recordings/2/cancel')));
});

test('a 401 (device signed out on the server) brings back the sign-in screen', async () => {
  const { d, w, app } = boot();
  await settle(); await settle();
  w.fetch = async () => ({ ok: false, status: 401, text: async () => JSON.stringify({ error: { code: 'INVALID_TOKEN', message: 'This device is not signed in' } }) });
  d.querySelector('[data-id="menu-guide"]').click();          // the guide asks the server: 401
  await settle(); await settle();
  assert.strictEqual(app.state.token, null);
  assert.strictEqual(JSON.parse(w.localStorage.getItem('tvproxy.token')), null);
  assert.match(d.getElementById('app').textContent, /Sign in with your Berrie TV account/);
  assert.match(d.getElementById('toast').textContent, /Signed out/);
});

test('recordings: each ◀ ▶ ⏪ ⏩ press is one minute; presses add up into one jump', async () => {
  const size = 8400 * 1000000;
  const lib = fixture('library');
  lib.items[0].sources[0].size = size;
  const { w, d, calls } = boot({ routes: { '/library': () => lib } });
  await settle(); await settle();
  d.querySelector('[data-id="menu-recordings"]').click(); await settle();
  d.querySelector('[data-id^="r-"]').click();
  button(d, /Aftrap/).click(); await settle(); await settle();
  const offset = lib.items[0].markers[0].at - lib.items[0].start;      // 1000 s
  const links = () => calls.filter((c) => c.url.includes('/media-link')).length;
  const before = links();
  key(w, 39); key(w, 39); key(w, 417); key(w, 37);                     // +1 +1 +1 -1 = +2 min
  assert.match(overlayText(d), /⏩ to 18:40 of 2:20:00/);              // 1000 s + 2 min
  await settle(900);
  assert.strictEqual(links(), before + 1, 'one jump for four presses');
  const last = calls.filter((c) => c.url.includes('/media-link')).pop();
  const want = Math.floor((offset + 120) / 8400 * size / 188) * 188;
  assert.ok(decodeURIComponent(last.url).includes('/recordings/1/file?skip=' + want), last.url);
});

test('seeking stays inside the recording', () => {
  const { w } = boot({ scripts: ['logic.js'] });
  const L = w.Logic;
  assert.strictEqual(L.seekTarget(30, -60, 8400), 0);
  assert.strictEqual(L.seekTarget(8380, 60, 8400), 8395);
  assert.strictEqual(L.seekTarget(100, 60, 0), 160);                     // unknown length: no upper limit
  assert.strictEqual(L.seekByte(4200, 8400, 188 * 2000000) % 188, 0);
  assert.strictEqual(L.seekByte(4200, 8400, 188 * 2000000), 188 * 1000000);
  assert.strictEqual(L.seekByte(0, 8400, 188 * 2000000), 0);
  assert.strictEqual(L.seekByte(100, 0, 188 * 2000000), 0);              // no length: no byte
  assert.strictEqual(L.recSize({ sources: [{ where: 'home' }, { where: 'server', size: 5 }] }), 5);
});

test('back in a recording also restarts the file at the right byte (the TV cannot seek in TS)', async () => {
  const size = 8400 * 1000000;
  const lib = fixture('library');
  lib.items[0].sources[0].size = size;
  const { w, d, calls } = boot({ routes: { '/library': () => lib } });
  await settle(); await settle();
  d.querySelector('[data-id="menu-recordings"]').click(); await settle();
  d.querySelector('[data-id^="r-"]').click();
  button(d, /Aftrap/).click(); await settle(); await settle();
  const video = d.getElementById('video');
  Object.defineProperty(video, 'seekable', { value: { length: 1, start: () => 0, end: () => 600 }, configurable: true });
  Object.defineProperty(video, 'currentTime', { value: 300, writable: true, configurable: true });
  key(w, 37); key(w, 412);                                              // -2 min: 1000 + 300 - 120
  assert.match(overlayText(d), /⏪ to 19:40/);
  await settle(900);
  const last = calls.filter((c) => c.url.includes('/media-link')).pop();
  const want = Math.floor(1180 / 8400 * size / 188) * 188;
  assert.ok(decodeURIComponent(last.url).includes('?skip=' + want), last.url);
});

test('resume: the position is remembered after stopping, and Resume starts the file at that byte', async () => {
  const size = 8400 * 1000000;
  const lib = fixture('library');
  lib.items[0].sources[0].size = size;
  lib.items[0].progress = null;
  const { w, d, calls } = boot({ routes: { '/library': () => lib } });
  await settle(); await settle();
  d.querySelector('[data-id="menu-recordings"]').click(); await settle();
  d.querySelector('[data-id^="r-"]').click();
  button(d, /^Play$/).click(); await settle(); await settle();
  const video = d.getElementById('video');
  Object.defineProperty(video, 'currentTime', { value: 1500, writable: true, configurable: true });
  key(w, BACK); await settle();
  d.querySelector('[data-id^="r-"]').click();
  const resume = button(d, /Resume at 25 min/);
  assert.ok(resume, 'Resume offered straight after stopping');
  resume.click(); await settle(); await settle();
  const last = calls.filter((c) => c.url.includes('/media-link')).pop();
  assert.ok(decodeURIComponent(last.url).includes('?skip=' + Math.floor(1500 / 8400 * size / 188) * 188), last.url);
});

const FILMS = () => ({ available: true, items: [
  { id: 'aaaaaaaaaaaa', kind: 'films', title: 'Hidden Figures (2016)', group: 'Films', state: 'ready', container: 'mp4', duration_s: 7620,
    sources: [{ where: 'home', url: 'http://192.168.1.35:8090/T/files/films/hf.mp4', auth: false, size: 2e9 }], progress: null,
    posters: ['http://192.168.1.35:8090/T/posters/aaaaaaaaaaaa.jpg'], year: '2016', rating: 8.1, overview: 'Three women at NASA.' },
  { id: 'bbbbbbbbbbbb', kind: 'films', title: 'The Upside (2019)', group: 'Films', state: 'converting', progress_convert: 0.42, container: '', duration_s: 7500, sources: [], progress: null },
  { id: 'cccccccccccc', kind: 'recordings', title: 'Eredivisie SC Cambuur – PSV', group: 'Archive', state: 'ready', container: 'ts', duration_s: 7200, start: 1794000000,
    sources: [{ where: 'home', url: 'http://192.168.1.35:8090/T/files/archive/x-110.ts', auth: false, size: 7200 * 1e6 }], progress: null },
] });

test('films: the home server\'s films, converting ones shown, play from home with the TV\'s own seek, resume saved per film', async () => {
  const { w, d, calls } = boot({ routes: { '/films': FILMS }, homeReachable: true });
  await settle(); await settle();
  d.querySelector('[data-id="menu-films"]').click(); await settle();
  const text = d.getElementById('app').textContent;
  assert.match(text, /Hidden Figures \(2016\)/);
  assert.match(text, /converting 42%/);
  assert.doesNotMatch(text, /Cambuur/);                                 // in the archive tab
  d.querySelector('[data-id="f-aaaaaaaaaaaa"]').click(); await settle();      // the details page
  button(d, /^▶ Play$/).click(); await settle();
  const video = d.getElementById('video');
  assert.strictEqual(video.getAttribute('src'), 'http://192.168.1.35:8090/T/files/films/hf.mp4');
  Object.defineProperty(video, 'currentTime', { value: 600, writable: true, configurable: true });
  key(w, 39); key(w, 39); await settle(900);                            // +2 min: the TV seeks itself (MP4)
  assert.strictEqual(video.currentTime, 720);
  assert.strictEqual(video.getAttribute('src'), 'http://192.168.1.35:8090/T/files/films/hf.mp4');
  key(w, BACK); await settle();
  const put = calls.find((c) => c.method === 'PUT' && c.url.includes('/films/aaaaaaaaaaaa/progress'));
  assert.ok(put && Math.abs(put.body.position_s - 720) < 1, 'resume position saved');
  assert.ok(button(d, /Resume at 12 min/), 'back on the details page, with Resume');
  key(w, BACK); await settle();                                          // Back: the films again
  d.querySelector('[data-id="f-aaaaaaaaaaaa"]').click(); await settle();
  assert.ok(button(d, /Resume at 12 min/));
});

test('films: the recordings archive tab, and a message when the home server is away', async () => {
  let r = boot({ routes: { '/films': FILMS }, homeReachable: true });
  await settle(); await settle();
  r.d.querySelector('[data-id="menu-films"]').click(); await settle();
  r.d.querySelector('[data-id="tab-archive"]').click(); await settle();
  assert.match(r.d.getElementById('app').textContent, /Cambuur/);
  closeAll();
  r = boot({ routes: { '/films': () => ({ available: false, reason: 'home server unreachable', items: [] }) } });
  await settle(); await settle();
  r.d.querySelector('[data-id="menu-films"]').click(); await settle();
  assert.match(r.d.getElementById('app').textContent, /cannot be reached/);
});

test('films: posters, year and rating on the card; the description in the window', async () => {
  const { d } = boot({ routes: { '/films': FILMS }, homeReachable: true });
  await settle(); await settle();
  d.querySelector('[data-id="menu-films"]').click(); await settle();
  const card = d.querySelector('[data-id="f-aaaaaaaaaaaa"]');
  assert.strictEqual(card.querySelector('img').getAttribute('src'), 'http://192.168.1.35:8090/T/posters/aaaaaaaaaaaa.jpg');
  assert.match(card.textContent, /2016 · 2 h 7 min · ★ 8.1/);
  assert.ok(d.querySelector('[data-id="f-bbbbbbbbbbbb"] .poster-none'), 'no poster: the title on a coloured card');
  card.click(); await settle();                                          // the details page
  assert.match(d.getElementById('app').textContent, /Three women at NASA/);
  assert.ok(d.querySelector('#app .details .poster.big img'));
});

test('pop-ups are drawn above the menu and the page (stacking order)', () => {
  const css = require('fs').readFileSync(require('path').join(__dirname, '..', 'app', 'css', 'app.css'), 'utf8');
  const z = (sel) => { const m = css.match(new RegExp(sel.replace(/[#.]/g, '\\$&') + ' \\{[^}]*z-index: (\\d+)')); return m ? +m[1] : null; };
  assert.strictEqual(z('#app'), 0, '#app makes its own layer');
  assert.ok(z('#overlay') > z('.shell'), 'the overlay is above the menu and page');
});

// --- speed: lists kept on the TV, built in pieces, menu and page as zones --------------------

test('the changes from the server are merged into the copy on the TV, in the new order', () => {
  const { w } = boot({ scripts: ['cache.js'] });
  const old = [{ id: 1, n: 'a' }, { id: 2, n: 'b' }, { id: 3, n: 'c' }];
  const got = w.Cache.merge(old, { changed: [{ id: 2, n: 'B' }, { id: 4, n: 'd' }], removed: [1], order: [4, 2, 3] });
  assert.strictEqual(JSON.stringify(got.map((x) => x.n)), '["d","B","c"]');
  assert.strictEqual(w.Cache.merge(old, { changed: [], removed: [], order: [9] }), null);   // does not fit: whole list
});

test('a long channel list is built in pieces, the next piece when the focus comes near the end', async () => {
  const base = fixture('channels').items[0];
  const items = Array.from({ length: 300 }, (_, i) => ({ ...base, id: 1000 + i, number: i + 1, slug: 'c' + i,
    name: 'Channel ' + i, base_name: 'channel ' + i, favorite: false, group: 'Group ' + Math.floor(i / 100) }));
  const { w, d, errors } = boot({ routes: { '/channels': () => ({ items, total: items.length, offset: 0 }) } });
  await settle(200);
  await openLive(d);
  const rows = () => d.querySelectorAll('#app .ch.f').length;
  const before = rows();
  assert.ok(before > 0 && before < 100, 'only a piece: ' + before);
  const all = d.querySelectorAll('#app .ch.f');
  w.Nav.focus(all[all.length - 3]);
  assert.ok(rows() > before, 'the next piece is built');
  assert.deepStrictEqual(errors, []);
});

test('left from the page goes to the menu item of the page, right goes back to the same row', async () => {
  const { w, d } = boot();
  await settle(200);
  await openLive(d);
  const rects = {};
  [...d.querySelectorAll('#app .menu .f')].forEach((el, i) => { rects[el.getAttribute('data-id')] = [0, 100 + i * 80, 300, 70]; });
  [...d.querySelectorAll('#app .page .f')].forEach((el, i) => { rects[el.getAttribute('data-id')] = [400, 100 + i * 120, 1400, 110]; });
  layout(w, rects);
  const rows = [...d.querySelectorAll('#app .page .ch.f')];
  w.Nav.focus(rows[1]);
  w.Nav.handle({ keyCode: 37 });
  assert.strictEqual(w.Nav.currentId(), 'menu-live');
  w.Nav.handle({ keyCode: 40 });
  assert.strictEqual(w.Nav.currentId(), 'menu-guide');          // up/down stay in the menu
  w.Nav.handle({ keyCode: 39 });
  assert.strictEqual(w.Nav.currentId(), rows[1].getAttribute('data-id'));
});

test('a press on OK or with the pointer shows briefly', async () => {
  const { w, d } = boot();
  await settle(200);
  await openLive(d);
  const row = d.querySelector('#app .page .ch.f');
  row.dispatchEvent(new w.MouseEvent('mousemove', { bubbles: true }));
  assert.strictEqual(w.Nav.current(), row);                      // the pointer moves the focus
  row.dispatchEvent(new w.MouseEvent('mousedown', { bubbles: true }));
  assert.ok(row.classList.contains('pressed'));
});

test('up in a scrolled list goes to the row above (out of sight), not to the buttons above the list', () => {
  const { w, d } = boot({ scripts: ['nav.js'] });
  // tabs at y 150; the list starts at y 230 and is scrolled: row r1 is hidden above it, at y 20
  const rects = { tab: [56, 150, 200, 60], r1: [56, 20, 600, 200], r2: [56, 240, 600, 200] };
  layout(w, rects);
  const app = d.getElementById('app');
  const mk = (id, parent) => { const el = d.createElement('div'); el.className = 'f'; el.setAttribute('data-id', id); parent.appendChild(el); return el; };
  mk('tab', app);
  const list = d.createElement('div'); list.className = 'scroll'; app.appendChild(list);
  mk('r1', list); const r2 = mk('r2', list);
  w.Nav.focus(r2);
  w.Nav.handle({ keyCode: 38 });
  assert.strictEqual(w.Nav.currentId(), 'r1');
  rects.r1 = [56, 240, 600, 200]; rects.r2 = [56, 460, 600, 200];   // the list scrolled r1 into view
  w.Nav.handle({ keyCode: 38 });
  assert.strictEqual(w.Nav.currentId(), 'tab');          // past the top of the list: the tabs
});

test('live TV, the channel list and radio have a tab per group', async () => {
  const base = fixture('channels').items[0];
  const items = ['NL Sport', 'NL Sport', 'TR Sport', 'UK News'].map((grp, i) => ({ ...base, id: 500 + i, number: i + 1, slug: 's' + i,
    name: 'Ch ' + i, base_name: 'ch ' + i, favorite: false, group: grp }));
  const { w, d } = boot({ routes: { '/channels': () => ({ items, total: items.length, offset: 0 }),
    '/radio': () => ({ items: [{ id: 1, name: 'NPO 3FM', country: 'Nederland', stream_url: 'https://x/a', logo: '', hls: false },
      { id: 2, name: 'Power FM', country: 'Türkiye', stream_url: 'https://x/b', logo: '', hls: false }] }) } });
  await settle(200);
  await openLive(d);
  const tabs = () => [...d.querySelectorAll('#app .grouptabs .btn')].map((b) => b.textContent);
  const rows = () => [...d.querySelectorAll('#app .page .ch.f .name')].map((n) => n.textContent);
  assert.deepStrictEqual(tabs(), ['NL Sport', 'TR Sport', 'UK News']);
  assert.deepStrictEqual(rows(), ['Ch 0', 'Ch 1']);
  [...d.querySelectorAll('#app .grouptabs .btn')][2].click(); await settle();
  assert.deepStrictEqual(rows(), ['Ch 3']);
  assert.strictEqual(JSON.parse(w.localStorage.getItem('tvproxy.liveTab')), 'UK News');
  d.querySelector('[data-id="menu-radio"]').click(); await settle();
  assert.deepStrictEqual(tabs(), ['Nederland', 'Türkiye']);
  [...d.querySelectorAll('#app .grouptabs .btn')][1].click(); await settle();
  assert.deepStrictEqual([...d.querySelectorAll('#app .station .st-name')].map((n) => n.textContent), ['Power FM']);
});

test('films: one list A–Z under a letter per first letter (no folders), and the search filters as you type', async () => {
  const mk = (id, title, group) => ({ id, kind: 'films', title, group, state: 'ready', container: 'mp4', duration_s: 6000, sources: [], progress: null, posters: [] });
  const items = [mk('a1', 'Rocky II', 'Rocky'), mk('a2', 'Die Hard', 'Bruce'), mk('a3', 'rambo', 'Stallone'), mk('a4', 'Amélie', 'FR'), mk('a5', '12 Angry Men', 'X')];
  const { w, d } = boot({ routes: { '/films': () => ({ available: true, items }) }, homeReachable: true });
  await settle(); await settle();
  d.querySelector('[data-id="menu-films"]').click(); await settle();
  const titles = () => [...d.querySelectorAll('#app .poster-title')].map((t) => t.textContent);
  const letters = () => [...d.querySelectorAll('#app .section.letter')].map((t) => t.textContent);
  assert.strictEqual(JSON.stringify(titles()), JSON.stringify(['12 Angry Men', 'Amélie', 'Die Hard', 'rambo', 'Rocky II']));
  assert.strictEqual(JSON.stringify(letters()), JSON.stringify(['0–9', 'A', 'D', 'R']));
  assert.doesNotMatch(d.getElementById('app').textContent, /Stallone|Bruce/);       // no folders
  const q = d.querySelector('[data-id="film-q"]');
  q.value = 'r'; q.dispatchEvent(new w.Event('input'));
  assert.strictEqual(JSON.stringify(titles()), JSON.stringify(['rambo', 'Rocky II']));             // word starts
  q.value = 'hard die'; q.dispatchEvent(new w.Event('input'));
  assert.strictEqual(JSON.stringify(titles()), JSON.stringify(['Die Hard']));
  q.value = 'ame'; q.dispatchEvent(new w.Event('input'));
  assert.strictEqual(JSON.stringify(titles()), JSON.stringify(['Amélie']));          // without the accent
  assert.strictEqual(d.querySelector('[data-id="film-q"]'), q);                       // the field stays (keyboard open)
  q.value = 'zzz'; q.dispatchEvent(new w.Event('input'));
  assert.match(d.getElementById('app').textContent, /Nothing found for "zzz"/);
});

test('group tabs: favourites, NL Algemeen, NL Sport, TR Sport first, then the usual order', async () => {
  const base = fixture('channels').items[0];
  const groups = ['Netherland - ESPN Play', 'Türkiye', 'Netherland - Sport', 'Türkiye - Sport', 'Netherland - Algemeen', 'Netherland - Kinderen'];
  const items = groups.map((grp, i) => ({ ...base, id: 700 + i, number: i + 1, slug: 'g' + i, name: 'Ch ' + i, base_name: 'ch ' + i,
    favorite: i === 0, group: grp }));
  const { d } = boot({ routes: { '/channels': () => ({ items, total: items.length, offset: 0 }) } });
  await settle(200);
  await openLive(d);
  const tabs = [...d.querySelectorAll('#app .grouptabs .btn')].map((b) => b.textContent);
  assert.strictEqual(JSON.stringify(tabs), JSON.stringify(['★ Favourites', 'Netherland - Algemeen', 'Netherland - Sport', 'Türkiye - Sport',
    'Netherland - ESPN Play', 'Türkiye', 'Netherland - Kinderen']));
});

test('a quality that does not start: quietly the next one (error, or no data for 12 s); a filling buffer is waited for', async () => {
  const base = fixture('channels').items[0];
  const mk = (id, q, rank) => ({ ...base, id, number: 1, slug: 's' + id, name: 'NL: Test ' + q, base_name: 'nl: test', quality: q, quality_rank: rank,
    group: 'Netherland - Sport', favorite: false, streams: { ts: 'http://tv.local/tv/x/s' + id + '.ts', direct: '' } });
  const items = [mk(1, '4K', 0), mk(2, 'FHD', 1), mk(3, 'HD', 2)];
  const { w, d, app } = boot({ routes: { '/channels': () => ({ items, total: 3, offset: 0 }), '/status': () => ({ state: 'idle' }) } });
  await settle(200);
  await openLive(d);
  const video = d.getElementById('video');
  d.querySelector('#app .ch.f').click(); await settle();
  assert.match(video.getAttribute('src'), /s1\.ts$/);                    // auto: 4K first
  video.dispatchEvent(new w.Event('error')); await settle(100);
  assert.match(video.getAttribute('src'), /s2\.ts$/);                    // 4K failed: FHD
  // FHD: data keeps arriving (a big buffer) -> no switch, even after 12 s
  const p = app.state.playing;
  p.since = Date.now() - 20000; p.lastData = Date.now();
  await settle(1300);
  assert.match(video.getAttribute('src'), /s2\.ts$/);
  // ... then nothing for 12 s -> HD
  p.lastData = Date.now() - 13000;
  await settle(1300);
  assert.match(video.getAttribute('src'), /s3\.ts$/);
  // once the picture runs, an error does not switch any more
  w.document.getElementById('video').dispatchEvent(new w.Event('playing'));
  video.dispatchEvent(new w.Event('error')); await settle(100);
  assert.match(video.getAttribute('src'), /s3\.ts$/);
});

test('films: the provider\'s films from the playlist in their own tab, with genre buttons; played through the server', async () => {
  const mk = (n, title, group, extra) => Object.assign({ id: 'p' + n, kind: 'provider', vod: n, title, year: '2017', group, state: 'ready',
    container: 'mkv', duration_s: 0, sources: [], posters: [], poster: n === 51 ? 'https://tv.example/api/app/v1/img/x?u=c' : '', progress: null }, extra || {});
  const items = [mk(51, 'Coco', 'NL - Kids'), mk(52, 'Die Hard', 'Action'), mk(53, 'Ayla', 'Turkish'), mk(54, 'Cars', 'NL - Kids')];
  const { d, calls } = boot({ routes: { '/films': () => ({ available: false, reason: 'home server unreachable', items }) } });
  await settle(); await settle();
  d.querySelector('[data-id="menu-films"]').click(); await settle();
  const titles = () => [...d.querySelectorAll('#app .poster-title')].map((t) => t.textContent);
  // no home films (away from home): the provider tab, without the "cannot be reached" message
  assert.strictEqual(JSON.stringify(titles()), JSON.stringify(['Ayla', 'Cars', 'Coco', 'Die Hard']));
  assert.doesNotMatch(d.getElementById('app').textContent, /cannot be reached/);
  assert.ok(d.querySelector('#app img[src="https://tv.example/api/app/v1/img/x?u=c"]'), 'the cover');
  const genres = [...d.querySelectorAll('#app .grouptabs .btn')].map((b) => b.textContent);
  assert.strictEqual(JSON.stringify(genres), JSON.stringify(['All (4)', 'NL - Kids (2)', 'Action (1)', 'Turkish (1)']));
  d.querySelector('[data-id="fg-1"]').click(); await settle();
  assert.strictEqual(JSON.stringify(titles()), JSON.stringify(['Cars', 'Coco']));
  d.querySelector('[data-id="f-p51"]').click(); await settle();
  assert.ok(calls.some((c) => c.url.endsWith('/details?vod=51')), 'details asked by the provider id');
  button(d, /^▶ Play$/).click(); await settle(); await settle();
  assert.ok(calls.some((c) => c.url.includes('/media-link?path=' + encodeURIComponent('/vod/51'))));
  assert.match(d.getElementById('video').getAttribute('src'), /\/api\/app\/v1\/vod\/51/);
});

test('films: DTS sound (the TV cannot play it) converted on the server; resume and jumps start the stream there', async () => {
  const film = { id: 'p51', kind: 'provider', vod: 51, title: 'Ten Things', year: '1999', group: 'Action', state: 'ready',
    container: 'mkv', duration_s: 0, sources: [], posters: [], poster: '', progress: { position_s: 600, duration_s: 5900, watched: 0, updated_at: 1 } };
  const asked = [];
  const { d, w, calls } = boot({ routes: {
    '/films': () => ({ available: false, items: [film] }),
    '/vod/51/info': () => { asked.push('info'); return { audio: 'dts', duration_s: 5913.8, convert: true, known: true }; },
  } });
  await settle(); await settle();
  d.querySelector('[data-id="menu-films"]').click(); await settle();
  d.querySelector('[data-id="f-p51"]').click(); await settle();
  const resume = button(d, /Resume|Continue|▶/);
  resume.click(); await settle(); await settle(); await settle();
  const video = d.getElementById('video');
  const links = () => calls.filter((c) => c.url.includes('/media-link?path=')).map((c) => decodeURIComponent(c.url.split('path=')[1]));
  assert.ok(asked.length === 1, 'the sound format was asked');
  const first = links().pop();
  assert.match(first, /^\/vod\/51\/film\.ts\?audio=ac3(&start=600)?$/, first);
  assert.match(video.getAttribute('src'), /\/vod\/51\/film\.ts\?audio=ac3/);
  const startedAt = /start=600/.test(first) ? 600 : 0;
  // ▶ one minute on: not the TV's own seek (it cannot seek in this stream) but the stream again, a minute later
  key(w, 39); await settle(1000); await settle();
  const second = links().pop();
  assert.strictEqual(second, '/vod/51/film.ts?audio=ac3&start=' + (startedAt + 60));
  assert.match(video.getAttribute('src'), new RegExp('start=' + (startedAt + 60)));
  assert.strictEqual(asked.length, 1, 'the format is asked once per film');
});

test('films: a film whose sound the TV plays is passed through as before (the TV seeks itself)', async () => {
  const film = { id: 'p52', kind: 'provider', vod: 52, title: 'Plain', year: '2001', group: 'Action', state: 'ready',
    container: 'mkv', duration_s: 0, sources: [], posters: [], poster: '', progress: null };
  const { d, calls } = boot({ routes: {
    '/films': () => ({ available: false, items: [film] }),
    '/vod/52/info': () => ({ audio: 'ac3', duration_s: 5000, convert: false, known: true }),
  } });
  await settle(); await settle();
  d.querySelector('[data-id="menu-films"]').click(); await settle();
  d.querySelector('[data-id="f-p52"]').click(); await settle();
  button(d, /^▶ Play$/).click(); await settle(); await settle(); await settle();
  assert.ok(calls.some((c) => c.url.includes('/media-link?path=' + encodeURIComponent('/vod/52'))));
  assert.match(d.getElementById('video').getAttribute('src'), /\/vod\/52&dev=1/);
});

test('live TV: pause and rewind out of the Pi\'s buffer; forward past live is live again; leaving frees it', async () => {
  const since = Date.now() / 1000 - 1800;           // the Pi holds the last half hour
  const { d, w, app, calls } = boot({ routes: { '/timeshift': (b, p) => (p.endsWith('/stream') ? {} : { buffering: true, since, now: Date.now() / 1000 }) } });
  await settle(); await settle();
  await openLive(d);
  d.querySelector('[data-id^="ch-"]').click(); await settle(); await settle();
  const p = app.state.playing, cid = p.variant.id, liveSrc = d.getElementById('video').getAttribute('src');
  assert.ok(calls.some((c) => c.method === 'POST' && c.url.endsWith('/timeshift/' + cid)), 'the lease is asked');
  const links = () => calls.filter((c) => c.url.includes('/media-link?path=')).map((c) => decodeURIComponent(c.url.split('path=')[1]));
  // pause: the picture stops; the OSD says so
  const PAUSE = 19, PLAY = 415, REW = 412, FF = 417;
  key(w, PAUSE); await settle();
  assert.ok(p.pausedAt > 0 && /Paused/.test(overlayText(d)), overlayText(d));
  // 3 s later: play = from the pause, out of the buffer
  p.pausedAt -= 120;                                   // (as if paused two minutes ago)
  const pausedAt = p.pausedAt;
  key(w, PLAY); await settle(); await settle();
  const l1 = links().pop();
  assert.match(l1, new RegExp('^/timeshift/' + cid + '/stream\\?at=' + Math.floor(pausedAt)));
  assert.match(d.getElementById('video').getAttribute('src'), /\/timeshift\/\d+\/stream\?at=/);
  assert.ok(p.shift && !p.pausedAt);
  // ⏪ twice = two minutes further back (one jump after the last press)
  key(w, REW); key(w, REW); await settle(1000); await settle();
  const at2 = +links().pop().split('at=')[1];
  assert.ok(Math.abs(at2 - (p.shift.at)) < 1 && Math.abs(at2 - (pausedAt - 120)) < 2, at2 + ' vs ' + (pausedAt - 120));
  assert.match(overlayText(d), /behind live/);
  // never before what the Pi holds
  for (let i = 0; i < 40; i++) key(w, REW);
  await settle(1000); await settle();
  assert.ok(+links().pop().split('at=')[1] >= since - 1);
  // ⏩ far past now: live again (the normal stream, not the buffer)
  for (let i = 0; i < 60; i++) key(w, FF);
  await settle(1000); await settle();
  assert.strictEqual(d.getElementById('video').getAttribute('src'), liveSrc);
  assert.ok(!p.shift);
  // stop: the Pi is told at once (the provider connection is free for what comes next)
  key(w, 413); await settle();
  assert.ok(calls.some((c) => c.method === 'DELETE' && c.url.endsWith('/timeshift/' + cid)));
});

test('live TV: without a buffer (the Pi cannot keep it) pause still pauses and play goes live', async () => {
  const { d, w, app, calls } = boot({ routes: { '/timeshift': () => ({ __status: 409, body: { error: { code: 'RECORDING', message: 'busy' } } }) } });
  await settle(); await settle();
  await openLive(d);
  d.querySelector('[data-id^="ch-"]').click(); await settle(); await settle();
  const liveSrc = d.getElementById('video').getAttribute('src');
  key(w, 19); await settle();
  key(w, 415); await settle(); await settle();
  assert.strictEqual(d.getElementById('video').getAttribute('src'), liveSrc);
  assert.ok(!calls.some((c) => c.url.includes('/media-link?path=' + encodeURIComponent('/timeshift'))));
  assert.ok(!app.state.playing.shift);
});

test('live TV with a remote without media keys: OK pauses and plays, ▼ the channel list, ▲▼ do not zap', async () => {
  const since = Date.now() / 1000 - 1800;
  const { d, w, app } = boot({ routes: { '/timeshift': (b, p) => (p.endsWith('/stream') ? {} : { buffering: true, since, now: Date.now() / 1000 }) } });
  await settle(); await settle();
  await openLive(d);
  d.querySelector('[data-id^="ch-"]').click(); await settle(); await settle();
  const p = app.state.playing, group = p.group;
  d.getElementById('overlay').innerHTML = '';
  key(w, 13); await settle();
  assert.ok(p.pausedAt > 0, 'OK: paused');
  assert.ok(!d.querySelector('#overlay .chlist'), 'not the channel list');
  key(w, 13); await settle(); await settle();
  assert.ok(!p.pausedAt, 'OK again: plays');
  key(w, 38); await settle();
  assert.strictEqual(app.state.playing.group, group, '▲ does not zap');
  d.getElementById('overlay').innerHTML = '';
  key(w, 40); await settle();
  assert.ok(d.querySelector('#overlay .chlist'), '▼: the channel list');
  assert.strictEqual(app.state.playing.group, group);
});
