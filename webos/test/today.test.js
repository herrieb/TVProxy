'use strict';
// The Today page, continue watching and the series (Films → Series), in jsdom (see helpers.js).
// /today, /continue and /series are mocked in the shapes of docs/TODAY-SERIES.md.
const test = require('node:test');
const assert = require('node:assert');
const { boot, closeAll, settle, key, overlayText, fixture } = require('./helpers');

test.afterEach(closeAll);
const now = () => Date.now() / 1000;
const BACK = 461;

function today() {
  const t = now();
  return {
    date: new Date().toISOString().slice(0, 10), generated_at: t,
    weather: { place: 'Weert', temp_c: 6.1, min_c: 2.0, max_c: 8.4, code: 61, text: 'Light rain', rain_mm: 3.2, wind_kmh: 18,
      hours: [{ t: t + 3600, temp_c: 6, code: 3 }, { t: t + 7200, temp_c: 5, code: 71 }] },
    tip: { kind: 'film', title: 'Meg 2: The Trench', subtitle: 'RTL 7 · 20:30', reason: 'Best-rated film tonight', poster: '', ref: { film: 0 } },
    matches: [
      { competition: 'Eredivisie', title: 'Ajax – PSV', home: 'Ajax', away: 'PSV', start: t - 1800, end: t + 5400, live: true,
        channels: [{ channel_id: 1, name: 'NL: ESPN 1 FHD', start: t - 1800, end: t + 5400 }], program_id: 99881, recording: null },
      { competition: 'Süper Lig', title: 'Fenerbahçe – Galatasaray', home: 'Fenerbahçe', away: 'Galatasaray', start: t + 7200, end: t + 14400, live: false,
        channels: [{ channel_id: 3, name: 'NL: NPO 1' }], program_id: 99882, recording: { id: 5, state: 'planned' } },
      { competition: 'F1', title: 'Formule 1: GP Qatar', start: t + 9000, end: t + 16200, live: false,
        channels: [{ channel_id: 3, name: 'NL: NPO 1' }], program_id: 99883, recording: null },
    ],
    films: [{ title: 'Meg 2: The Trench', year: '2023', genre: 'Actie', start: t + 3600, end: t + 10800, channel_id: 3, channel: 'NL: NPO 1',
      program_id: 4433, poster: 'https://tv.example/api/app/v1/img/meg', rating: 6.6, overview: 'A deep dive.', recording: null }],
    highlight: { id: 'p555', vod: 555, title: 'The Godfather', year: '1972', poster: '', rating: 8.7, overview: 'A family.', reason: 'Best films: one every day' },
    new_recordings: [{ id: 1, title: 'F1: GP Qatar', end: t - 3600 }],
    leagues: { selected: ['eredivisie', 'super lig'],
      all: [{ id: 'eredivisie', name: 'Eredivisie' }, { id: 'super lig', name: 'Süper Lig' },
        { id: 'premier league', name: 'Premier League' }] },
    national_highlights: [{ competition: 'National teams', title: 'Nederland – Slovenië', home: 'Nederland', away: 'Slovenië',
      start: t + 3600, end: t + 9000, live: false, channels: [{ channel_id: 3, name: 'NL: NPO 1' }], program_id: 99884 }],
  };
}
const CONTINUE = () => ({ items: [
  { kind: 'provider', id: 'p777', title: 'Heat', subtitle: '', poster: '', position_s: 812, duration_s: 9000, updated_at: now(),
    vod: 777, film_id: null, recording_id: null, show_id: null },
  { kind: 'episode', id: 'p102', title: 'The Simpsons', subtitle: 'S01 E02 · Bart the Genius', poster: '', position_s: 300, duration_s: 1320,
    updated_at: now(), vod: 102, film_id: null, recording_id: null, show_id: 's1' },
] });
const ep = (vod, season, episode, title, progress) => ({ id: 'p' + vod, vod, season, episode, title, container: 'mkv', progress: progress || null });
const SERIES = () => ({ items: [
  { id: 's1', title: 'The Simpsons', year: '1989', poster: '', overview: 'Springfield.', rating: 8.7, seasons: [
    { season: 1, episodes: [ep(101, 1, 1, 'Roasting on an Open Fire', { position_s: 1300, duration_s: 1320, watched: 1, updated_at: 0 }),
      ep(102, 1, 2, 'Bart the Genius', { position_s: 300, duration_s: 1320, watched: 0, updated_at: 0 })] },
    { season: 2, episodes: [ep(201, 2, 1, 'Bart Gets an F'), ep(202, 2, 2, 'Simpson and Delilah')] }] },
  { id: 's2', title: 'Andor', year: '2022', poster: '', overview: '', rating: 8.4, seasons: [{ season: 1, episodes: [ep(301, 1, 1, 'Kassa')] }] },
] });
function channels() {
  const c = fixture('channels');
  c.items = c.items.map((x) => Object.assign({}, x, { favorite: x.id === 3 }));
  return c;
}
const RADIO = () => ({ items: [{ id: 1, name: 'NPO 3FM', country: 'Nederland', stream_url: 'https://x/a', logo: '', hls: false },
  { id: 2, name: 'Power FM', country: 'Türkiye', stream_url: 'https://x/b', logo: '', hls: false }] });

function bootToday(extra = {}) {
  const T = today();
  const ctx = boot(Object.assign({ routes: { '/today': () => T, '/continue': CONTINUE, '/series': SERIES, '/radio': RADIO, '/channels': channels },
    store: { lastStation: 2 } }, extra));
  ctx.T = T;
  return ctx;
}
const inDialog = (d, re) => [...d.querySelectorAll('#overlay .btn')].find((b) => re.test(b.textContent));
const sections = (d) => [...d.querySelectorAll('#app .today .section')].map((s) => s.textContent);
const video = (d) => d.getElementById('video');
/** The video's position, settable (jsdom has no media). */
function seekable(d) { Object.defineProperty(video(d), 'currentTime', { value: 0, writable: true, configurable: true }); }

test('the app opens on Today, with all its rows from /today and /continue', async () => {
  const { d, calls, app, errors } = bootToday();
  await settle(); await settle(); await settle();
  assert.strictEqual(app.state.view, 'today');
  assert.ok(d.querySelector('[data-id="menu-today"].active'), 'Today is the first menu item, chosen');
  assert.strictEqual(d.querySelector('#app .menu .item').getAttribute('data-id'), 'menu-today');
  assert.ok(calls.some((c) => c.url.endsWith('/today')) && calls.some((c) => c.url.endsWith('/continue')));
  assert.deepStrictEqual(sections(d), ['Continue watching', 'Competitions', 'Matches today', 'Highlights: the national teams', 'Live now', 'Films tonight', 'Best film of the day: today and the next 2 days', 'Recorded today and yesterday', 'Berrie picks', 'Radio']);
  const text = d.getElementById('app').textContent;
  assert.match(text, /Weert · Light rain/);
  assert.match(text, /6°/);
  assert.strictEqual(d.querySelector('.weather .wx-icon').getAttribute('data-kind'), 'rain');
  assert.match(text, /Tip of the day · Best-rated film tonight/);
  assert.match(d.querySelector('[data-id="m-99881"]').textContent, /● LIVE/);
  assert.match(d.querySelector('[data-id="m-99882"]').textContent, /⏺ planned/);
  assert.doesNotMatch(d.querySelector('[data-id="m-99883"]').textContent, /LIVE|⏺/);
  assert.match(d.querySelector('[data-id^="tl-"]').textContent, /NPO 1/);                 // favourites with what is on
  assert.match(d.querySelector('[data-id="ft-4433"]').textContent, /Meg 2.*NPO 1.*★ 6\.6/);
  assert.match(d.querySelector('[data-id="hl-p555"]').textContent, /The Godfather/);
  assert.match(d.querySelector('[data-id="nr-1"]').textContent, /F1: GP Qatar/);
  const radio = [...d.querySelectorAll('[data-id^="tr-"]')].map((x) => x.getAttribute('data-id'));
  assert.deepStrictEqual(radio, ['tr-2', 'tr-1']);                                        // the last station first
  assert.ok(d.querySelector('[data-id="c-provider-p777"] .poster-bar'), 'a progress bar on continue watching');
  assert.ok(d.querySelector('.trow[data-scroll]'), 'rows scroll sideways');
  assert.deepStrictEqual(errors, []);
});

test('Today is asked again every 5 minutes while open, and Back from another page returns to it', async () => {
  const { d, w, calls, app } = bootToday();
  await settle(); await settle(); await settle();
  d.querySelector('[data-id="menu-guide"]').click(); await settle();
  const before = calls.filter((c) => c.url.endsWith('/continue')).length;
  key(w, BACK); await settle(); await settle();
  assert.strictEqual(app.state.view, 'today');
  assert.strictEqual(calls.filter((c) => c.url.endsWith('/continue')).length, before + 1, '/continue each time Today opens');
});

test('OK on a live match plays its channel; a later match offers Watch / Cancel recording', async () => {
  const { d, app, calls } = bootToday();
  await settle(); await settle(); await settle();
  d.querySelector('[data-id="m-99881"]').click(); await settle();
  assert.ok(d.body.classList.contains('playing'));
  assert.strictEqual(app.state.playing.variant.id, 1);
  key(d.defaultView, BACK); await settle();
  d.querySelector('[data-id="m-99882"]').click();
  assert.ok(inDialog(d, /^Watch$/));
  inDialog(d, /Cancel recording/).click(); await settle();
  assert.ok(calls.some((c) => c.method === 'POST' && c.url.endsWith('/recordings/5/cancel')));
  assert.doesNotMatch(d.querySelector('[data-id="m-99882"]').textContent, /⏺/);
});

test('the card of a match names the channel and the dialog says when it is on there', async () => {
  const T = today();
  const m = T.matches[1];
  m.channels = [{ channel_id: 3, name: 'TR: Bein Sports 1 4K', start: m.start, end: m.end },
                 { channel_id: 9, name: 'NL: ESPN 3 4K', start: m.start + 3600, end: m.end + 3600 }];
  const { d } = bootToday({ routes: { '/today': () => T } });
  await settle(); await settle(); await settle();
  const card = d.querySelector('[data-id="m-99882"]').textContent;
  assert.match(card, /Bein Sports 1 4K \+1/, 'the first channel and how many others there are');
  d.querySelector('[data-id="m-99882"]').click();
  assert.match(overlayText(d), /Bein Sports 1 4K \d\d:\d\d/, 'the time it is on there');
  assert.match(overlayText(d), /ESPN 3 4K \d\d:\d\d/, 'and the rerun on the other channel');
});

test('Record on a match and on a film tonight posts /recordings with the program_id; the marker updates', async () => {
  const { d, calls } = bootToday();
  await settle(); await settle(); await settle();
  d.querySelector('[data-id="m-99883"]').click();
  inDialog(d, /● Record/).click(); await settle(); await settle();
  const m = calls.find((c) => c.method === 'POST' && c.url.endsWith('/recordings'));
  assert.strictEqual(m.body.program_id, 99883);
  assert.match(d.getElementById('toast').textContent, /Scheduled: Formule 1/);
  assert.match(d.querySelector('[data-id="m-99883"]').textContent, /⏺ planned/);
  d.querySelector('[data-id="ft-4433"]').click();
  assert.match(overlayText(d), /A deep dive/);
  assert.ok(!inDialog(d, /^Watch$/), 'no Watch: the film is not on yet');
  inDialog(d, /● Record/).click(); await settle(); await settle();
  const f = calls.filter((c) => c.method === 'POST' && c.url.endsWith('/recordings')).pop();
  assert.strictEqual(f.body.program_id, 4433);
  assert.ok(d.querySelector('[data-id="ft-4433"] .poster-badge.rec'), 'the film shows ⏺');
});

test('the tip: Record (the film is later), and the best film of the day plays the provider film', async () => {
  const { d, calls } = bootToday();
  await settle(); await settle(); await settle();
  assert.ok(!d.querySelector('[data-id="tip-watch"]'));
  d.querySelector('[data-id="tip-rec"]').click(); await settle(); await settle();
  assert.strictEqual(calls.filter((c) => c.method === 'POST' && c.url.endsWith('/recordings')).pop().body.program_id, 4433);
  assert.match(d.querySelector('.tip').textContent, /⏺ planned/);
  d.querySelector('[data-id="hl-p555"]').click(); await settle(); await settle();   // its details page
  assert.ok(calls.some((c) => c.url.endsWith('/details?vod=555')));
  d.querySelector('[data-id="d-play"]').click(); await settle(); await settle();
  assert.ok(calls.some((c) => c.url.includes('/media-link?path=' + encodeURIComponent('/vod/555'))));
});

test('continue watching resumes at its position; the progress is saved as a provider film', async () => {
  const { d, w, calls } = bootToday();
  await settle(); await settle(); await settle();
  seekable(d);
  d.querySelector('[data-id="c-provider-p777"]').click(); await settle(); await settle();
  assert.ok(calls.some((c) => c.url.includes('/media-link?path=' + encodeURIComponent('/vod/777'))));
  video(d).dispatchEvent(new w.Event('loadedmetadata'));
  assert.strictEqual(video(d).currentTime, 812);
  key(w, BACK); await settle();
  const put = calls.find((c) => c.method === 'PUT' && c.url.endsWith('/films/p777/progress'));
  assert.ok(put && put.body.position_s === 812, 'progress saved');
});

test('Series: tab after Provider, a show page, the season remembered, an episode plays from /vod with resume', async () => {
  const mk = (n, title) => ({ id: 'p' + n, kind: 'provider', vod: n, title, year: '2017', group: 'Action', state: 'ready', container: 'mkv',
    duration_s: 0, sources: [], posters: [], poster: '', progress: null });
  const { d, w, calls, app } = bootToday({ routes: { '/today': today, '/continue': CONTINUE, '/series': SERIES, '/radio': RADIO,
    '/films': () => ({ available: false, items: [mk(51, 'Coco')] }) } });
  await settle(); await settle(); await settle();
  d.querySelector('[data-id="menu-films"]').click(); await settle();
  const tabs = [...d.querySelectorAll('#app .filmbar .tabs .btn')].map((b) => b.textContent);
  assert.deepStrictEqual(tabs, ['Films', 'Provider', 'Series']);
  d.querySelector('[data-id="tab-series"]').click(); await settle();
  assert.deepStrictEqual([...d.querySelectorAll('#app .poster-title')].map((t) => t.textContent), ['Andor', 'The Simpsons']);
  const q = d.querySelector('[data-id="film-q"]');
  q.value = 'simp'; q.dispatchEvent(new w.Event('input'));
  assert.deepStrictEqual([...d.querySelectorAll('#app .poster-title')].map((t) => t.textContent), ['The Simpsons']);
  d.querySelector('[data-id="f-s1"]').click(); await settle();
  let text = d.getElementById('app').textContent;
  assert.match(text, /The Simpsons \(1989\)/); assert.match(text, /★ 8\.7/); assert.match(text, /Springfield\./);
  assert.match(text, /S01E01/); assert.match(text, /✓ watched/); assert.match(text, /S01E02/);
  assert.ok(d.querySelector('[data-id="ep-p102"]').hasAttribute('data-autofocus'), 'the focus goes to the first episode not watched');
  d.querySelector('[data-id="ss-1"]').click(); await settle();
  text = d.getElementById('app').textContent;
  assert.match(text, /S02E01 Bart Gets an F|S02E01.*Bart Gets an F/); assert.doesNotMatch(text, /S01E02/);
  assert.deepStrictEqual(JSON.parse(w.localStorage.getItem('tvproxy.seriesSeason')), { s1: 2 });
  key(w, BACK); await settle();                                         // Back: the series list
  assert.strictEqual(app.state.seriesShow, null);
  d.querySelector('[data-id="f-s1"]').click(); await settle();
  assert.match(d.getElementById('app').textContent, /S02E01/, 'season 2 remembered');
  d.querySelector('[data-id="ss-0"]').click(); await settle();
  seekable(d);
  d.querySelector('[data-id="ep-p102"]').click(); await settle(); await settle();
  assert.ok(calls.some((c) => c.url.includes('/media-link?path=' + encodeURIComponent('/vod/102'))));
  video(d).dispatchEvent(new w.Event('loadedmetadata'));
  assert.strictEqual(video(d).currentTime, 300);
  assert.match(app.state.playing.title, /The Simpsons · S01E02 · Bart the Genius/);
  video(d).currentTime = 600;
  key(w, BACK); await settle();
  const put = calls.find((c) => c.method === 'PUT' && c.url.endsWith('/films/p102/progress'));
  assert.ok(put && put.body.position_s === 600, 'progress saved as for provider films');
  assert.match(d.querySelector('[data-id="ep-p102"]').textContent, /10 min watched/);
});

test('at the end of an episode the next one starts after a 10 s countdown; Back cancels it', async () => {
  const { d, w, calls, app } = bootToday();
  await settle(); await settle(); await settle();
  // from continue watching: the episode of a known show
  d.querySelector('[data-id="c-episode-p102"]').click(); await settle(); await settle();
  assert.ok(app.state.playing.rec.episode, 'played as an episode of its show');
  video(d).dispatchEvent(new w.Event('ended')); await settle();
  assert.match(overlayText(d), /Next episode/);
  assert.match(overlayText(d), /S02E01 · Bart Gets an F/);           // the last of season 1: the first of season 2
  assert.ok(calls.some((c) => c.method === 'PUT' && c.url.endsWith('/films/p102/progress') && c.body.watched === true));
  key(w, BACK); await settle(1200);
  assert.doesNotMatch(overlayText(d), /Next episode/);
  assert.strictEqual(app.state.playing, null, 'cancelled: nothing plays');
  // again, and let the countdown run out
  d.querySelector('[data-id="c-episode-p102"]').click(); await settle(); await settle();
  video(d).dispatchEvent(new w.Event('ended')); await settle(1100);
  assert.match(d.querySelector('#overlay .next-count').textContent, /^9$/);
  await settle(9300);
  assert.ok(app.state.playing && app.state.playing.rec.id === 'p201', 'the next episode plays');
  assert.ok(calls.some((c) => c.url.includes('/media-link?path=' + encodeURIComponent('/vod/201'))));
});

test('the weather picture follows the WMO code', () => {
  const L = require('../app/js/logic.js');
  assert.deepStrictEqual([0, 2, 3, 45, 61, 81, 73, 86, 95, 99].map(L.weatherKind),
    ['sun', 'partly', 'cloud', 'fog', 'rain', 'rain', 'snow', 'snow', 'thunder', 'thunder']);
  assert.strictEqual(L.episodeCode({ season: 1, episode: 3 }), 'S01E03');
});

test('Today\'s rows: left/right move along a row (it scrolls sideways), down goes to the next row (the list scrolls down)', () => {
  const { w, d } = boot({ scripts: ['nav.js'] });
  // list at y 0..500; row 1 with a0 a1 a2 (a2 right of the screen), row 2 with b0 below the list's bottom
  const rects = { list: [0, 0, 1500, 500], r1: [0, 50, 1500, 300], r2: [0, 600, 1500, 300],
    a0: [20, 70, 300, 260], a1: [340, 70, 300, 260], a2: [1600, 70, 300, 260], b0: [20, 620, 300, 260] };
  Object.defineProperty(w.HTMLElement.prototype, 'offsetParent', { get() { return this.ownerDocument.body; } });
  w.HTMLElement.prototype.getBoundingClientRect = function () {
    const r = rects[this.getAttribute('data-id')] || [0, 0, 0, 0];
    return { left: r[0], top: r[1], width: r[2], height: r[3], right: r[0] + r[2], bottom: r[1] + r[3] };
  };
  const mk = (id, parent, cls, attrs) => {
    const el = d.createElement('div'); el.className = cls || 'f'; el.setAttribute('data-id', id);
    for (const k of Object.keys(attrs || {})) el.setAttribute(k, attrs[k]);
    Object.defineProperty(el, 'scrollLeft', { value: 0, writable: true }); Object.defineProperty(el, 'scrollTop', { value: 0, writable: true });
    parent.appendChild(el); return el;
  };
  const list = mk('list', d.getElementById('app'), 'scroll');
  const r1 = mk('r1', list, 'trow', { 'data-scroll': '' }), r2 = mk('r2', list, 'trow', { 'data-scroll': '' });
  const a0 = mk('a0', r1); mk('a1', r1); mk('a2', r1); mk('b0', r2);
  w.Nav.focus(a0);
  w.Nav.handle({ keyCode: 39 }); assert.strictEqual(w.Nav.currentId(), 'a1');
  w.Nav.handle({ keyCode: 39 }); assert.strictEqual(w.Nav.currentId(), 'a2');
  assert.strictEqual(r1.scrollLeft, 400, 'the row scrolled sideways');
  w.Nav.handle({ keyCode: 37 }); assert.strictEqual(w.Nav.currentId(), 'a1');
  w.Nav.handle({ keyCode: 40 }); assert.strictEqual(w.Nav.currentId(), 'b0');
  assert.strictEqual(list.scrollTop, 400, 'the list scrolled down to the row');
  w.Nav.handle({ keyCode: 38 }); assert.ok(['a0', 'a1'].includes(w.Nav.currentId()));
});

test('follow a series: the button on the show page; new episodes on Today with a message, opening the show sees them', async () => {
  const series = SERIES();
  const simpsons = series.items[0];
  simpsons.following = true; simpsons.new_episodes = ['p202'];
  const T = today();
  T.new_episodes = [{ show_id: 's1', title: 'The Simpsons', count: 1, poster: '', episode: { id: 'p202', vod: 202, season: 2, episode: 2, title: 'Simpson and Delilah' } }];
  const { d, w, calls } = bootToday({ routes: { '/today': () => T, '/continue': CONTINUE, '/series': () => series, '/radio': RADIO, '/channels': channels,
    '/films': () => ({ available: false, items: [] }), '/series/s1': () => ({ ok: true }), '/series/s2': () => ({ show_id: 's2', title: 'Andor', following: true }) } });
  await settle(); await settle(); await settle();
  assert.ok(sections(d).includes('New episodes'), sections(d).join(', '));
  const card = d.querySelector('[data-id="ne-s1"]');
  assert.match(card.textContent, /S02E02 · Simpson and Delilah/);
  assert.match(d.getElementById('toast').textContent, /New episode: The Simpsons S02E02/);
  assert.deepStrictEqual(JSON.parse(w.localStorage.getItem('tvproxy.toldEpisodes')), { p202: 1 }, 'told once');
  // the show page: Following, the new episode marked; opening it posts "seen"
  d.querySelector('[data-id="menu-films"]').click(); await settle();
  d.querySelector('[data-id="tab-series"]').click(); await settle();
  d.querySelector('[data-id="f-s1"]').click(); await settle(); await settle();
  assert.ok(calls.some((c) => c.method === 'POST' && c.url.endsWith('/series/s1/seen')));
  assert.match(d.querySelector('[data-id="show-follow"]').textContent, /Following/);
  d.querySelector('[data-id="ss-1"]') && d.querySelector('[data-id="ss-1"]').click(); await settle();
  assert.match(d.querySelector('[data-id="ep-p202"]').textContent, /new/);
  // follow another show
  key(w, BACK); await settle();
  d.querySelector('[data-id="f-s2"]').click(); await settle();
  d.querySelector('[data-id="show-follow"]').click(); await settle(); await settle();
  assert.ok(calls.some((c) => c.method === 'PUT' && c.url.endsWith('/series/s2/follow')));
  assert.match(d.querySelector('[data-id="show-follow"]').textContent, /Following/);
  d.querySelector('[data-id="show-follow"]').click(); await settle(); await settle();
  assert.ok(calls.some((c) => c.method === 'DELETE' && c.url.endsWith('/series/s2/follow')));
  assert.match(d.querySelector('[data-id="show-follow"]').textContent, /☆ Follow/);
});

test('Because you watched: rows from /today; a film opens its details, a series its page', async () => {
  const T = today();
  T.suggestions = [{ because: 'Heat', items: [
    { type: 'film', id: 'p901', vod: 901, title: 'Collateral', year: '2004', poster: '', rating: 7.5, overview: 'A cab.' },
    { type: 'series', id: 's2', title: 'Andor', year: '2022', poster: '', rating: 8.4, overview: '' }] }];
  const { d, app } = bootToday({ routes: { '/today': () => T, '/continue': CONTINUE, '/series': SERIES, '/radio': RADIO, '/channels': channels,
    '/films': () => ({ available: false, items: [] }), '/details': () => ({ title: 'Collateral', overview: 'A cab.' }) } });
  await settle(); await settle(); await settle();
  assert.ok(sections(d).includes('Berrie advises to watch this'), sections(d).join(', '));
  d.querySelector('[data-id="sg-s2"]').click(); await settle();
  assert.strictEqual(app.state.seriesShow, 's2');
  d.querySelector('[data-id="menu-today"]').click(); await settle(); await settle();
  d.querySelector('[data-id="sg-p901"]').click(); await settle(); await settle();
  assert.strictEqual(app.state.view, 'details');
});

test('Today for the one watching: greeting by name, Last watched (channels and radio, newest first)', async () => {
  const L = require('../app/js/logic.js');
  assert.strictEqual(L.greeting(8), 'Good morning'); assert.strictEqual(L.greeting(14), 'Good afternoon');
  assert.strictEqual(L.greeting(20), 'Good evening'); assert.strictEqual(L.greeting(2), 'Good night');
  let r = L.addRecent([], 'live', 'a', 1); r = L.addRecent(r, 'radio', 5, 2); r = L.addRecent(r, 'live', 'a', 3);
  assert.deepStrictEqual(r.map((x) => x.kind + ':' + x.id), ['live:a', 'radio:5']);
  const { boot, settle, closeAll, key } = require('./helpers');
  const { d, w, app } = boot();
  await settle(); await settle();
  assert.match(d.querySelector('#app .today-head .title').textContent, /^Good (morning|afternoon|evening|night), /);
  const g = app.state.groups[1];
  d.querySelector('[data-id="menu-live"]').click(); await settle();
  d.querySelector('[data-id="ch-' + g.key + '"]').click(); await settle();
  key(w, 461); await settle();
  d.querySelector('[data-id="menu-today"]').click(); await settle(); await settle();
  assert.ok(d.querySelector('[data-id="tr-live-' + g.key + '"]'), 'the channel under Last watched');
  closeAll();
});

test('Last watched: the Clear card empties it', async () => {
  const { boot, settle, closeAll, key } = require('./helpers');
  const { d, w, app } = boot();
  await settle(); await settle();
  const g = app.state.groups[1];
  d.querySelector('[data-id="menu-live"]').click(); await settle();
  d.querySelector('[data-id="ch-' + g.key + '"]').click(); await settle();
  key(w, 461); await settle();
  d.querySelector('[data-id="menu-today"]').click(); await settle(); await settle();
  d.querySelector('[data-id="tr-clear"]').click(); await settle();
  assert.strictEqual(d.querySelector('[data-id="tr-live-' + g.key + '"]'), null);
  assert.strictEqual(d.querySelector('[data-id="tr-clear"]'), null);
  closeAll();
});

test('Today: a match or tip that ended since the page loaded is not shown', async () => {
  const t = Date.now() / 1000;
  const T = today();
  T.matches = [Object.assign({}, T.matches[0] || {}, { title: 'Over – Done', home: 'Over', away: 'Done', start: t - 9000, end: t - 60, live: false, channels: [] }),
    Object.assign({}, T.matches[0] || {}, { title: 'Soon – Later', home: 'Soon', away: 'Later', start: t + 3600, end: t + 9000, live: false, channels: [] })];
  T.tip = { kind: 'match', title: 'Over – Done', subtitle: '', reason: 'Top match today', poster: '', ref: { match: 0 } };
  const { d } = bootToday({ routes: { '/today': () => T, '/continue': CONTINUE, '/series': SERIES, '/radio': RADIO, '/channels': channels } });
  await settle(); await settle(); await settle();
  const text = d.getElementById('app').textContent;
  assert.doesNotMatch(text, /Over/);
  assert.match(text, /Soon/);
  assert.doesNotMatch(text, /Tip of the day/);
});

test('the competitions above the matches: switching one on goes to the server; the national team highlights are a row', async () => {
  const T = today();
  let sel = T.leagues.selected.slice();
  const { d, calls } = bootToday({ routes: {
    '/today': () => Object.assign({}, T, { leagues: { selected: sel, all: T.leagues.all } }),
    '/leagues': (body) => { sel = body.leagues; return { selected: sel, all: T.leagues.all }; },
  } });
  await settle(); await settle(); await settle();
  const chips = [...d.querySelectorAll('[data-id^="lg-"]')];
  assert.strictEqual(chips.length, 3, 'every competition is a chip');
  assert.ok(chips[0].classList.contains('on'), 'the chosen competitions are on');
  assert.match(d.getElementById('app').textContent, /Highlights: the national teams/);
  assert.ok(d.querySelector('[data-id="m-99884"]'), 'the highlights of the national teams are shown');
  chips[2].click();                                  // Premier League on
  await settle(); await settle();
  const put = calls.find((c) => c.method === 'PUT' && c.url.endsWith('/leagues'));
  assert.ok(put, 'the competitions go to the server');
  assert.deepStrictEqual(put.body.leagues, ['eredivisie', 'super lig', 'premier league']);
  chips[0].click();                                  // Eredivisie off
  await settle(); await settle();
  const put2 = calls.filter((c) => c.method === 'PUT' && c.url.endsWith('/leagues')).pop();
  assert.deepStrictEqual(put2.body.leagues, ['super lig', 'premier league']);
});

test('the copy of Today stays on the TV: the page is there at once, also without a server', async () => {
  const T = today();
  const { d } = bootToday({ routes: { '/today': () => T } });
  await settle(); await settle(); await settle();
  assert.ok(d.querySelector('[data-id="m-99881"]'), 'the matches of today are there');
  const ls = d.defaultView.localStorage;
  const keys = Object.keys(ls).filter((k) => k.indexOf('today.') >= 0);
  assert.ok(keys.length, 'the page is kept on the TV for the day');
  assert.match(ls.getItem(keys[0]), /99881/, 'with the matches');
});

test('Best film of the day: today and the next 2 days, each with its day', async () => {
  const T = today();
  const iso = (n) => { const d = new Date(); d.setDate(d.getDate() + n); return d.getFullYear() + '-' + String(d.getMonth() + 1).padStart(2, '0') + '-' + String(d.getDate()).padStart(2, '0'); };
  const base = T.highlight || { vod: 1, year: '1972', poster: '', rating: 8.7, overview: '', reason: 'Best films: one every day' };
  T.highlights = [Object.assign({}, base, { id: 'p1', title: 'Film A', day: iso(0) }),
    Object.assign({}, base, { id: 'p2', title: 'Film B', day: iso(1) }), Object.assign({}, base, { id: 'p3', title: 'Film C', day: iso(2) })];
  const { d } = bootToday({ routes: { '/today': () => T, '/continue': CONTINUE, '/series': SERIES, '/radio': RADIO, '/channels': channels } });
  await settle(); await settle(); await settle();
  assert.strictEqual(d.querySelector('[data-id="hl-p1"] .hl-day').textContent, 'Today');
  assert.strictEqual(d.querySelector('[data-id="hl-p2"] .hl-day').textContent, 'Tomorrow');
  assert.ok(d.querySelector('[data-id="hl-p3"]'));
});

test('Berrie suggests recording: the tips of 05:00 as a row; OK shows why and Record', async () => {
  const t = Date.now() / 1000;
  const T = today();
  T.record_tips = [
    { title: 'Formule 1: GP Bahrein', genre: '', start: t + 86400, end: t + 86400 + 7200, channel_id: 3, channel: 'NL: NPO 1', program_id: 7001,
      overview: '', poster: '', year: '', rating: null, reason: 'again', because: 'Formule 1: GP Bahrein', recording: null },
    { title: 'Collateral', genre: 'Thriller', start: t + 3600, end: t + 9000, channel_id: 3, channel: 'NL: NPO 1', program_id: 7002,
      overview: 'A cab driver.', poster: '', year: '2004', rating: 7.6, reason: 'alike', because: 'Heat', recording: null },
    { title: 'Over', start: t - 7200, end: t - 3600, channel_id: 3, channel: 'NL: NPO 1', program_id: 7003, reason: 'again', because: 'Over' },
  ];
  const { d } = bootToday({ routes: { '/today': () => T, '/continue': CONTINUE, '/series': SERIES, '/radio': RADIO, '/channels': channels } });
  await settle(); await settle(); await settle();
  assert.ok(sections(d).includes('Berrie suggests recording'), sections(d).join(' | '));
  assert.match(d.querySelector('[data-id="rt-7001"]').textContent, /Tomorrow .* · NPO 1You recorded it before/);
  assert.match(d.querySelector('[data-id="rt-7002"]').textContent, /Because you recorded Heat/);
  assert.strictEqual(d.querySelector('[data-id="rt-7003"]'), null, 'not what ended');
  d.querySelector('[data-id="rt-7002"]').click(); await settle();
  assert.match(d.getElementById('overlay').textContent, /Collateral \(2004\).*Because you recorded Heat.*A cab driver/);
  assert.ok(inDialog(d, /Record/));
});

test('the highlights of the national teams are a row of their own', async () => {
  const T = today();
  const { d } = bootToday({ routes: { '/today': () => T, '/continue': CONTINUE, '/series': SERIES, '/radio': RADIO, '/channels': channels } });
  await settle(); await settle(); await settle();
  assert.ok(sections(d).includes('Highlights: the national teams'), sections(d).join(' | '));
  assert.match(d.querySelector('[data-id="m-99884"]').textContent, /Nederland – Slovenië/);
});
