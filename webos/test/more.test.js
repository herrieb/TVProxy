'use strict';
// 1.15: the clock, search everything, details & trailer, subtitles, cast, reminders from Today, radio history
// (docs/MORE-FEATURES.md), in jsdom (see helpers.js).
const test = require('node:test');
const assert = require('node:assert');
const { boot, closeAll, settle, key, overlayText, button } = require('./helpers');

test.afterEach(closeAll);
const now = () => Date.now() / 1000;
const BACK = 461, RED = 403;
const L = require('../app/js/logic.js');
const hhmm = (d) => String(d.getHours()).padStart(2, '0') + ':' + String(d.getMinutes()).padStart(2, '0');

const FILM = { id: 'p555', kind: 'provider', vod: 555, title: 'The Godfather', year: '1972', group: 'Drama', state: 'ready',
  container: 'mkv', duration_s: 10500, sources: [], posters: [], poster: '', progress: null, overview: 'A family.' };
const DETAILS = { tmdb_id: 238, kind: 'movie', title: 'The Godfather', year: '1972', overview: 'The aging patriarch…', rating: 8.7,
  runtime_min: 175, genres: ['Drama', 'Crime'], director: 'Francis Ford Coppola', poster: '',
  cast: [{ name: 'Marlon Brando', character: 'Don Vito Corleone', photo: '' }, { name: 'Al Pacino', character: 'Michael', photo: '' }],
  trailer: { youtube: 'UaVTIH8mujA', url: 'https://www.youtube.com/watch?v=UaVTIH8mujA', name: 'Official Trailer' }, subtitles: true };
const SUBS = { available: true, items: [{ id: '5', lang: 'nl', name: 'Nederlands', release: 'Godfather.NL', downloads: 7 },
  { id: '2', lang: 'en', name: 'English', release: 'Godfather.EN', downloads: 500 }] };

function bootFilms(extra = {}) {
  const routes = Object.assign({
    '/films': () => ({ available: false, reason: 'away', items: [FILM] }),
    '/details': () => DETAILS,
    '/subtitles': (body, p) => (p.indexOf('.vtt') >= 0 ? 'WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nHallo\n' : SUBS),
  }, extra.routes || {});
  return boot(Object.assign({}, extra, { routes }));
}

// --- the clock ----------------------------------------------------------------------------------------

test('the clock: HH:MM (24 h) top right on every screen, and in the player bar with "until"', async () => {
  assert.strictEqual(L.clockText(new Date(2026, 11, 1, 9, 5)), '09:05');
  assert.strictEqual(L.clockText(new Date(2026, 11, 1, 21, 34)), '21:34');
  const { d, w, app } = boot();
  await settle(); await settle();
  const clock = () => d.querySelector('#app .page .clock');
  assert.ok(clock(), 'a clock on Today');
  assert.strictEqual(clock().textContent, hhmm(new Date()));
  d.querySelector('[data-id="menu-live"]').click(); await settle();
  assert.strictEqual(clock().textContent, hhmm(new Date()), 'and on Live TV');
  clock().textContent = '--:--';
  app.tickClock();
  assert.strictEqual(clock().textContent, hhmm(new Date()), 'updated by the minute tick');
  // playing live: the bar has the time and "until" the end of the programme; no clock once the bar is gone
  const g = app.state.groups.find((x) => x.name === 'NL: ESPN 1');
  app.state.nowNext[g.ids[0]] = { channel_id: g.ids[0], now: { id: 1, title: 'Match', start: now() - 600, end: now() + 1800 }, next: null };
  d.querySelector('[data-id="ch-' + g.key + '"]').click(); await settle();
  const osd = d.querySelector('#overlay .osd .osd-clock');
  assert.ok(osd, 'the time in the player bar');
  const end = new Date((now() + 1800) * 1000);
  assert.strictEqual(osd.textContent, hhmm(new Date()) + ' · until ' + hhmm(end));
  d.querySelector('#overlay .osd').remove();
  assert.strictEqual(d.querySelector('#overlay .clock-t'), null, 'nothing over the picture without the bar');
  key(w, BACK); await settle();
});

// --- search ---------------------------------------------------------------------------------------------

test('Search: a menu item; one search over channels, guide, films, series and radio', async () => {
  const t = now();
  const RES = { channels: [{ channel_id: 3, name: 'NL: NPO 1' }],
    programmes: [{ id: 701, channel_id: 3, start: t + 3600, end: t + 7200, title: 'PSV - Ajax', description: '', channel: 'NL: NPO 1',
      recording: { id: 9, state: 'planned' }, reminder: false }],
    films: [{ id: 'p555', vod: 555, title: 'The Godfather', year: '1972', poster: '' }], series: [], radio: [] };
  const { d, calls } = bootFilms({ routes: { '/search': () => RES } });
  await settle(); await settle();
  d.querySelector('[data-id="menu-search"]').click(); await settle();
  const input = d.querySelector('#app [data-id="search-in"]');
  assert.ok(input, 'the search field');
  input.value = 'psv';
  d.querySelector('[data-id="search-go"]').click(); await settle(); await settle();
  assert.ok(calls.some((c) => c.url.endsWith('/search?q=psv')));
  const text = d.getElementById('app').textContent;
  assert.match(text, /Channels/); assert.match(text, /Guide/); assert.match(text, /Films/);
  assert.match(d.querySelector('[data-id="p-701"]').textContent, /PSV - Ajax\s+·\s+NL: NPO 1/);
  assert.match(d.querySelector('[data-id="p-701"]').textContent, /planned/);
  // a programme: Record / Remind me
  d.querySelector('[data-id="p-701"]').click();
  assert.ok(button(d, /Remind me/)); assert.ok(button(d, /Record/));
  key(d.defaultView, BACK);
  // a film: its details page
  d.querySelector('#app [data-id="f-p555"]').click(); await settle(); await settle();
  assert.ok(calls.some((c) => c.url.endsWith('/details?vod=555')));
  assert.match(d.getElementById('app').textContent, /Francis Ford Coppola/);
  key(d.defaultView, BACK); await settle();
  assert.ok(d.querySelector('#app [data-id="search-in"]'), 'Back: the search again');
});

// --- details & trailer -------------------------------------------------------------------------------------

test('details: facts, cast and the trailer in the YouTube app', async () => {
  const { d, w, calls } = bootFilms();
  const launched = [];
  w.PalmServiceBridge = function () { this.call = (uri, params) => launched.push([uri, JSON.parse(params)]); };
  await settle(); await settle();
  d.querySelector('[data-id="menu-films"]').click(); await settle();
  d.querySelector('[data-id="f-p555"]').click(); await settle(); await settle();
  const text = d.getElementById('app').textContent;
  assert.match(text, /The Godfather \(1972\)/);
  assert.match(text, /2 h 55 min · ★ 8.7 · Drama, Crime/);
  assert.match(text, /Director: Francis Ford Coppola/);
  assert.match(text, /Marlon Brando/); assert.match(text, /Don Vito Corleone/);
  assert.ok(d.querySelector('[data-id="d-play"]') && d.querySelector('[data-id="d-cast"]') && d.querySelector('[data-id="d-subs"]'));
  d.querySelector('[data-id="d-trailer"]').click();
  assert.deepStrictEqual(launched, [['luna://com.webos.applicationManager/launch',
    { id: 'youtube.leanback.v4', params: { contentTarget: 'https://www.youtube.com/tv?v=UaVTIH8mujA' } }]]);
  key(w, BACK); await settle();
  assert.ok(d.querySelector('#app [data-id="f-p555"]'), 'Back: the films');
  assert.ok(calls.some((c) => c.url.endsWith('/details?vod=555')));
});

test('details of a show: from the show page, Episodes goes back to it', async () => {
  const SERIES = { items: [{ id: 's1', title: 'Andor', year: '2022', poster: '', overview: 'Rebels.', rating: 8.4,
    seasons: [{ season: 1, episodes: [{ id: 'p301', vod: 301, season: 1, episode: 1, title: 'Kassa', container: 'mkv', progress: null }] }] }] };
  const { d, calls } = bootFilms({ routes: { '/series': () => SERIES, '/details': () => Object.assign({}, DETAILS, { kind: 'tv', title: 'Andor', director: 'Tony Gilroy', trailer: null }) } });
  await settle(); await settle();
  d.querySelector('[data-id="menu-films"]').click(); await settle();
  d.querySelector('[data-id="tab-series"]').click(); await settle();
  d.querySelector('[data-id="f-s1"]').click(); await settle();
  d.querySelector('[data-id="show-details"]').click(); await settle(); await settle();
  assert.ok(calls.some((c) => c.url.endsWith('/details?show=s1')));
  assert.match(d.getElementById('app').textContent, /Created by Tony Gilroy/);
  assert.ok(!d.querySelector('[data-id="d-trailer"]'), 'no trailer: no button');
  d.querySelector('[data-id="d-episodes"]').click(); await settle();
  assert.ok(d.querySelector('[data-id="ep-p301"]'), 'the episodes');
});

// --- subtitles ------------------------------------------------------------------------------------------------

test('subtitles: in the player options; the language is remembered and switched on for the next film', async () => {
  const { d, w, calls } = bootFilms({ store: { email: 'twan@x.nl' } });
  await settle(); await settle();
  d.querySelector('[data-id="menu-films"]').click(); await settle();
  d.querySelector('[data-id="f-p555"]').click(); await settle(); await settle();
  d.querySelector('[data-id="d-play"]').click(); await settle(); await settle();
  key(w, RED); await settle();
  assert.match(overlayText(d), /Subtitles: Off/);
  d.querySelector('[data-id="opt-subs"]').click(); await settle(); await settle();
  assert.ok(calls.some((c) => c.url.endsWith('/subtitles?vod=555')));
  button(d, /^NL · Godfather.NL/).click(); await settle(); await settle();
  assert.ok(calls.some((c) => c.url.includes('/media-link?path=' + encodeURIComponent('/subtitles/5.vtt'))), 'a signed link');
  const track = d.querySelector('#video track');
  assert.ok(track, 'a <track> on the video');
  assert.strictEqual(track.getAttribute('srclang'), 'nl');
  assert.strictEqual(track.getAttribute('kind'), 'subtitles');
  assert.deepStrictEqual(JSON.parse(w.localStorage.getItem('tvproxy.subLang')), { 'twan@x.nl': 'nl' });
  key(w, BACK); await settle();
  assert.strictEqual(d.querySelector('#video track'), null, 'gone with the film');
  // the next film: on by itself
  d.querySelector('[data-id="d-play"]').click(); await settle(); await settle(); await settle();
  assert.ok(d.querySelector('#video track'), 'switched on by itself');
});

test('subtitles without a key on the server: a clear message', async () => {
  const { d, w } = bootFilms({ routes: { '/subtitles': () => ({ available: false, reason: 'NO_KEY', items: [] }) } });
  await settle(); await settle();
  d.querySelector('[data-id="menu-films"]').click(); await settle();
  d.querySelector('[data-id="f-p555"]').click(); await settle(); await settle();
  d.querySelector('[data-id="d-play"]').click(); await settle(); await settle();
  key(w, RED); await settle();
  d.querySelector('[data-id="opt-subs"]').click(); await settle(); await settle();
  assert.match(overlayText(d), /not set up on the server/);
});

// --- cast -----------------------------------------------------------------------------------------------------

test('cast: says hello with its own id, plays what another device sends, and sends to another device', async () => {
  const waiting = { item: null };
  const { d, w, app, calls } = bootFilms({ routes: {
    '/cast/next': () => { const r = waiting.item ? { item: waiting.item, position_s: 0, from: "Twan's phone" } : { item: null, position_s: 0, from: '' }; waiting.item = null; return r; },
    '/devices': () => ({ items: [{ device_id: 'ph-1', name: "Twan's phone", kind: 'phone', seen_at: now(), playing: '' }] }),
  } });
  await settle(); await settle();
  const id = app.deviceId;
  assert.match(id, /^webos-/);
  assert.strictEqual(JSON.parse(w.localStorage.getItem('tvproxy.deviceId')), id, 'kept on the TV');
  const hello = calls.find((c) => c.url.endsWith('/devices/hello'));
  assert.ok(hello, 'hello at the start');
  assert.deepStrictEqual(hello.body, { device_id: id, name: 'LG TV', kind: 'webos', can_play: true, playing: '' });
  // something sent to this TV
  const g = app.state.groups.find((x) => x.name === 'NL: NPO 1');
  waiting.item = { kind: 'live', channel_id: g.ids[0] };
  await app.pollCast(); await settle();
  assert.ok(calls.some((c) => c.url.endsWith('/cast/next?device_id=' + id)));
  assert.match(app.state.playing.title, /NPO 1/);
  assert.match(d.getElementById('toast').textContent, /From Twan's phone/);
  // and from this TV to the phone
  key(w, RED); await settle();
  d.querySelector('[data-id="opt-cast"]').click(); await settle(); await settle();
  assert.ok(calls.some((c) => c.url.endsWith('/devices?self=' + id)));
  button(d, /Twan's phone/).click(); await settle();
  const cast = calls.filter((c) => c.method === 'POST' && c.url.endsWith('/cast')).pop();
  assert.deepStrictEqual(cast.body, { device_id: 'ph-1', from_device_id: id, item: { kind: 'live', channel_id: g.ids[0] }, position_s: 0 });
  // a provider film sent: played through the server
  waiting.item = { kind: 'provider', vod: 555 };
  await app.pollCast(); await settle(); await settle();
  assert.ok(calls.some((c) => c.url.includes('/media-link?path=' + encodeURIComponent('/vod/555'))));
});

test('cast: no polling while the app is in the background', async () => {
  const { w, app, calls } = boot();
  await settle(); await settle();
  Object.defineProperty(w.document, 'hidden', { value: true, configurable: true });
  const before = calls.filter((c) => c.url.includes('/cast/next')).length;
  await app.pollCast();
  assert.strictEqual(calls.filter((c) => c.url.includes('/cast/next')).length, before);
});

// --- reminders on Today -------------------------------------------------------------------------------------

test('Today: a match later today has Remind me', async () => {
  const t = now();
  const T = { date: '', matches: [{ competition: 'Eredivisie', title: 'Ajax – PSV', home: 'Ajax', away: 'PSV', start: t + 7200, end: t + 14000,
    live: false, channels: [{ channel_id: 3, name: 'NL: NPO 1' }], program_id: 4242, recording: null }], films: [], new_recordings: [] };
  const { d, calls } = boot({ routes: { '/today': () => T, '/continue': () => ({ items: [] }) } });
  await settle(); await settle(); await settle();
  d.querySelector('[data-id="m-4242"]').click();
  button(d, /Remind me/).click(); await settle();
  assert.deepStrictEqual(calls.filter((c) => c.method === 'POST' && c.url.endsWith('/reminders')).pop().body, { program_id: 4242 });
});

// --- radio: played before -------------------------------------------------------------------------------------

test('radio: "Played before" with the time, artist – song', async () => {
  const at = now() - 300;
  const { d } = boot({ routes: {                 // (the more specific paths first: the mock matches prefixes)
    '/radio/1/now': () => ({ id: 1, title: 'ABBA - SOS', at: now() }),
    '/radio/1/history': () => ({ items: [{ title: 'SOS', artist: 'ABBA', raw: 'ABBA - SOS', at: now() },
      { title: 'Bohemian Rhapsody', artist: 'Queen', raw: 'Queen - Bohemian Rhapsody', at }] }),
    '/radio': () => ({ items: [{ id: 1, name: 'NPO 3FM', country: 'Nederland', stream_url: 'https://x/a', logo: '', hls: false }] }),
  } });
  await settle(); await settle();
  d.querySelector('[data-id="menu-radio"]').click(); await settle();
  d.querySelector('[data-id="st-1"]').click(); await settle(); await settle(); await settle();
  const box = d.getElementById('radio-info');
  assert.match(box.querySelector('.radio-history').textContent, /Played before/);
  const rows = [...box.querySelectorAll('.rh-row')].map((r) => r.textContent);
  assert.deepStrictEqual(rows, [hhmm(new Date(at * 1000)) + 'Queen – Bohemian Rhapsody'], 'the song on now is not repeated');
  assert.ok(box.querySelector('.clock'), 'the clock on the radio screen too');
});

const RELAY = '/cg/123-' + 'a'.repeat(32) + '/radio/1';

/** The radio with the visualizer (a pretend canvas: jsdom draws nothing) and a clock for audio.currentTime. */
function bootRadio(routes) {
  const stations = { items: [{ id: 1, name: 'NPO 3FM', country: 'Nederland', stream_url: 'https://station.example/a', logo: '', hls: false }] };
  const booted = boot({ scripts: ['i18n.js', 'logic.js', 'cache.js', 'nav.js', 'visualizer.js', 'app.js'], routes: Object.assign({
    '/radio/1/relay': () => ({ id: 1, path: '/api/app/v1' + RELAY }),
    '/radio/1/now': () => ({ id: 1, title: '', at: now() }), '/radio/1/history': () => ({ items: [] }),
    '/radio': () => stations,
  }, routes) });
  const { w } = booted;
  w.HTMLCanvasElement.prototype.getContext = () => new Proxy({}, { get: (o, k) => (k in o ? o[k] : () => ({ addColorStop() {} })), set: (o, k, v) => { o[k] = v; return true; } });
  const clock = { t: 0 };
  Object.defineProperty(w.HTMLMediaElement.prototype, 'currentTime', { configurable: true, get: () => clock.t, set: () => {} });
  Object.defineProperty(w.HTMLMediaElement.prototype, 'paused', { configurable: true, get: () => false });
  return Object.assign(booted, { clock });
}
async function startRadio(d) {
  await settle(); await settle();
  d.querySelector('[data-id="menu-radio"]').click(); await settle();
  d.querySelector('[data-id="st-1"]').click(); await settle(); await settle();
}
const waitFor = async (cond, ms = 2000) => { for (let i = 0; i < ms / 20 && !cond(); i++) await new Promise((r) => setTimeout(r, 20)); return cond(); };

test('radio: through the server relay with a visualizer id; the levels the server measured drive the visualizer', async () => {
  const asked = [];
  const { d, w, clock } = bootRadio({ [RELAY + '/viz']: (b, p) => {
    asked.push(p);
    return { fps: 20, bands: 8, start: 0, levels: Array.from({ length: 80 }, () => [90, 80, 70, 60, 50, 40, 30, 20]), ended: false };
  } });
  clock.t = 1.0;
  await startRadio(d);
  const audio = d.getElementById('radio-audio');
  const id = (audio.src.match(/\?viz=([a-z0-9]+)$/) || [])[1];
  assert.ok(audio.src.indexOf('/api/app/v1' + RELAY + '?viz=') > 0 && id, 'not through the relay with an id: ' + audio.src);
  assert.ok(await waitFor(() => asked.length > 0), 'the levels were not fetched');
  assert.match(asked[0], new RegExp('/viz\\?s=' + id + '&from=0\\.50$'), 'from where the TV plays (minus a little)');
  assert.ok(await waitFor(() => w.TVProxyApp.vizReal()), 'the visualizer does not use the measured levels');
  clock.t = 10;                                       // past what was fetched: made-up again after a moment
  assert.ok(await waitFor(() => !w.TVProxyApp.vizReal(), 3000), 'stale levels kept for ever');
});

test('radio: no measured sound (an old server, or too many TVs): plays on with the made-up visualizer', async () => {
  const { d, w } = bootRadio({ [RELAY + '/viz']: () => ({ __status: 404, body: { error: { code: 'NOT_FOUND', message: 'x' } } }) });
  await startRadio(d);
  assert.match(d.getElementById('radio-audio').src, /\?viz=/);
  await new Promise((r) => setTimeout(r, 300));
  assert.strictEqual(w.TVProxyApp.vizReal(), false);
});

test('radio: pause and rewind read the relay\'s buffer; the levels follow the stream clock; stop ends the buffer', async () => {
  const asked = [];
  let live = 120;
  const { d, w, clock, calls } = bootRadio({ [RELAY + '/viz']: (b, p) => {
    asked.push(p);
    if (p.includes('&pos=1')) return { live_s: live, since_s: 0, ended: false };
    if (p.includes('&stop=1')) return { stopped: true };
    return { fps: 20, bands: 8, start: 0, levels: [], ended: false };
  } });
  clock.t = 100;
  await startRadio(d);
  const audio = d.getElementById('radio-audio');
  const base = audio.src;
  // ⏪ twice: 60 s back from 100 s -> from=40, one new source after the presses
  key(w, 37); key(w, 37);                               // ◀ ◀
  await settle(); clock.t = 0;                           // (the new source's clock starts at 0)
  assert.ok(await waitFor(() => audio.src !== base, 3000), 'no jump');
  assert.strictEqual(audio.src, base + '&from=40.00');
  assert.match(d.getElementById('radio-info').textContent, /1:\d\d behind live/);
  // the levels are asked by stream time: 40 + the new source's own clock
  clock.t = 5; asked.length = 0;
  assert.ok(await waitFor(() => asked.some((p) => /&from=44\.50$/.test(p)), 3000), asked.join(' '));
  // ⏩ far past live: live again
  key(w, 39); key(w, 39); key(w, 39); key(w, 39);       // ▶ x4
  assert.ok(await waitFor(() => /&from=12\d\./.test(audio.src), 3000), audio.src);
  assert.doesNotMatch(d.getElementById('radio-info').textContent, /behind live/);
  // pause: the sound stops where it is; a long pause later reads the buffer from that point
  clock.t = 2;                                           // stream time 120 + 2
  const offset = +audio.src.split('&from=')[1];
  key(w, 13);                                            // OK: pause
  assert.match(d.getElementById('radio-info').textContent, /paused/);
  const t0 = Date.now(); const realNow = Date.now; w.Date.now = Date.now = () => t0 + 60000; live += 60;
  try {
    key(w, 13);                                          // OK: play
    assert.ok(await waitFor(() => audio.src.endsWith('&from=' + (offset + 2).toFixed(2)), 3000), audio.src);
  } finally { w.Date.now = Date.now = realNow; }
  d.querySelector('#radio-audio');
  key(w, 413);                                           // stop: meter and buffer go
  assert.ok(await waitFor(() => calls.some((c) => c.url.endsWith('&stop=1&end=1'))), 'the buffer is not ended');
});

test('radio: the Lyrics view shows the line sung now, timed from the song\'s start in the stream', async () => {
  const lyr = { found: true, artist: 'Queen', title: 'Bohemian Rhapsody', duration_s: 355, instrumental: false, plain: 'a\nb',
    lines: [[0.5, 'Is this the real life?'], [4, 'Is this just fantasy?'], [8, 'Caught in a landslide']] };
  const asked = [];
  const { d, w, clock } = bootRadio({
    [RELAY + '/viz']: (b, p) => (p.includes('&pos=1')
      ? { live_s: 60, since_s: 0, ended: false, songs: [{ at_s: 0, title: 'ABBA - Waterloo', exact: false }, { at_s: 30, title: 'Queen - Bohemian Rhapsody', exact: true }] }
      : { fps: 20, bands: 8, start: 0, levels: [], ended: false }),
    '/lyrics': (b, p) => { asked.push(decodeURIComponent(p)); return p.includes('Queen') ? lyr : { found: false, lines: [], plain: '' }; },
  });
  w.localStorage.setItem('tvproxy.vizMode', JSON.stringify('lyrics'));
  clock.t = 35;                                            // 5 s into Bohemian Rhapsody
  await startRadio(d);
  const box = d.getElementById('lyrics');
  assert.ok(d.body.classList.contains('radio-lyrics'));
  assert.ok(await waitFor(() => box.querySelector('.ly-line.now')), box.textContent);
  assert.strictEqual(box.querySelector('.ly-line.now').textContent, 'Is this just fantasy?');
  assert.deepStrictEqual(asked, ['/lyrics?title=Queen - Bohemian Rhapsody']);
  clock.t = 39;
  assert.ok(await waitFor(() => box.querySelector('.ly-line.now').textContent === 'Caught in a landslide'));
  clock.t = 10;                                            // (rewound) the song before: no lyrics for it
  assert.ok(await waitFor(() => /No lyrics found for ABBA - Waterloo/.test(box.textContent)), box.textContent);
  key(w, 38);                                              // another visualization: the words go
  assert.ok(await waitFor(() => !box.textContent && !d.body.classList.contains('radio-lyrics')));
});

test('radio: the relay fails: straight from the station', async () => {
  const { d } = bootRadio({ '/radio/1/relay': () => ({ __status: 404, body: { error: { code: 'NOT_FOUND', message: 'x' } } }) });
  await startRadio(d);
  assert.strictEqual(d.getElementById('radio-audio').src, 'https://station.example/a');
});

test('radio: a relay stream that breaks: the same station again, straight from the station', async () => {
  const { d, w } = bootRadio({ [RELAY + '/viz']: () => ({ fps: 20, start: 0, levels: [], ended: false }) });
  await startRadio(d);
  d.getElementById('radio-audio').dispatchEvent(new w.Event('error'));
  await settle(); await settle();
  assert.strictEqual(d.getElementById('radio-audio').src, 'https://station.example/a');
});

test('radio: the RED key records the station, and stops it when it is recording already', async () => {
  const { d, w, calls } = bootRadio({});
  await startRadio(d);
  key(w, RED); await settle(); await settle();
  const post = calls.filter((c) => c.method === 'POST' && /\/radio\/1\/record$/.test(c.url));
  assert.strictEqual(post.length, 1, 'the station was not recorded');
  assert.strictEqual(post[0].body.end, 0, 'no end: the recording goes on until the user stops it');
  assert.match(d.getElementById('toast').textContent, /Recording the station until you stop it/);
  // the station is being recorded now: the RED key stops it
  const upcoming = { items: [{ kind: 'recording', id: 42, title: 'Radio 1', radio_id: 1, state: 'recording' }] };
  const { d: d2, w: w2, calls: calls2 } = bootRadio({ '/upcoming': () => upcoming });
  await startRadio(d2);
  await settle();
  key(w2, RED); await settle(); await settle();
  const stop = calls2.filter((c) => c.method === 'POST' && /\/recordings\/42\/stop$/.test(c.url));
  assert.strictEqual(stop.length, 1, 'the recording was not stopped');
});

test('radio: Dimmed (only the station and the song) pauses measuring; switching modes never reloads the stream', async () => {
  const asked = [];
  const { d, w, calls } = bootRadio({ [RELAY + '/viz']: (b, p) => { asked.push(p); return { fps: 20, start: 0, levels: [], ended: false }; } });
  w.localStorage.setItem('tvproxy.vizMode', JSON.stringify('dim'));
  const relays = () => calls.filter((c) => c.url.indexOf('/relay') > 0).length;
  await startRadio(d);
  const audio = d.getElementById('radio-audio');
  const src = audio.src;
  assert.match(src, /\?viz=[a-z0-9]+&dim=1$/, 'Dimmed: the server measures only the first seconds: ' + src);
  await new Promise((r) => setTimeout(r, 200));
  assert.strictEqual(asked.length, 0, 'no levels asked for in Dimmed');
  const before = relays();
  // → a picture: measuring resumes, the levels come, the same stream plays on
  key(w, 38); await settle(); await settle();
  assert.ok(await waitFor(() => asked.some((p) => p.endsWith('&resume=1'))), 'measuring was not resumed');
  assert.ok(await waitFor(() => asked.some((p) => /&from=/.test(p))), 'no levels asked for');
  assert.strictEqual(audio.src, src, 'the sound was restarted');
  // ← back to Dimmed: paused; still the same stream
  key(w, 40); await settle(); await settle();
  assert.ok(await waitFor(() => asked.some((p) => p.endsWith('&pause=1'))), 'the meter was not paused');
  assert.strictEqual(audio.src, src, 'the sound was restarted');
  assert.strictEqual(relays(), before, 'the relay was asked again');
  assert.ok(!asked.some((p) => p.endsWith('&stop=1')));
});
