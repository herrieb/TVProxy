// Screenshots of the real webOS app (1920x1080) for the website, with a demo dataset in the API's own shapes.
// node shoot2.js <repo> <out> <demo-art-dir>
const { chromium } = require('playwright');
const fs = require('fs'), path = require('path');
const [ROOT, OUT, ART] = process.argv.slice(2);

const NOW = Math.floor(Date.now() / 1000);
const CH = [
  ['Arena 1', 'Sport'], ['Arena 2', 'Sport'], ['Arena 4K', 'Sport'], ['Kick', 'Sport'], ['Süper', 'Türkiye'], ['Eén', 'Nederland'],
  ['Twee', 'Nederland'], ['News 24', 'News'], ['World', 'News'], ['Cinema', 'Films'], ['Cine Max', 'Films'], ['Nature', 'Docu'],
  ['Discover', 'Docu'], ['Kids Club', 'Kids'], ['Toons', 'Kids'], ['Hits', 'Music'], ['Jazz', 'Music'], ['Travel+', 'Docu'],
  ['Laugh', 'Films'], ['Haber', 'Türkiye']];
const SHOWS = {
  Sport: ['Eredivisie: PSV – Ajax', 'Champions League: Galatasaray – Liverpool', 'Studio Sport', 'Formula 1: Qualifying', 'Darts: World Championship', 'Tennis: ATP Finals', 'Match of the Week'],
  Türkiye: ['Süper Lig: Galatasaray – Beşiktaş', 'Akşam Haberleri', 'Maç Önü', 'Spor Gündemi', 'Belgesel Kuşağı'],
  Nederland: ['Journaal', 'Studio Sport', 'De Wereld Draait Door', 'Natuur in Nederland', 'Weekend Live'],
  News: ['World Tonight', 'Business Live', 'The Briefing', 'Weather', 'Global Report'],
  Films: ['The Long Light', 'Harbour of Glass', 'Northbound', 'Copper Season', 'Quiet Orbit', 'Midnight Atlas'],
  Docu: ['Oceans Deep', 'Planet of Ice', 'The Silk Road', 'Wild Coasts', 'Cities at Night'],
  Kids: ['Robo Pals', 'The Bubble Club', 'Forest Friends', 'Moon Mice'],
  Music: ['Top 40', 'Late Night Jazz', 'Unplugged', 'Classics'],
};
const channels = CH.map(([n, g], i) => ({ base_name: n.toLowerCase(), favorite: i < 4, group: g, id: i + 1, logo: `https://demo.art/logo-${i}.png`,
  name: n + (i === 2 ? ' 4K' : ' HD'), number: i + 1, quality: i === 2 ? '4K' : 'FHD', quality_rank: 0, slug: 'c' + i, streams: { direct: 'https://tv.example/live/c' + i + '.m3u8' } }));
let pid = 1;
const guide = [];
channels.forEach((c, i) => {
  const list = SHOWS[CH[i][1]];
  let t = NOW - 3600 * 2 - (i * 977) % 3600;
  for (let k = 0; t < NOW + 3600 * 40; k++) {
    const dur = [45, 60, 90, 105, 120, 30][(i + k) % 6] * 60;
    guide.push({ channel_id: c.id, id: pid++, start: t, end: t + dur, title: list[(i + k) % list.length],
      description: CH[i][1] === 'Sport' ? 'Live, with the build-up and analysis.' : 'A programme on ' + c.name + '.' });
    t += dur;
  }
});
const nownext = channels.map((c) => { const g = guide.filter((p) => p.channel_id === c.id); const k = g.findIndex((p) => p.start <= NOW && p.end > NOW); return { channel_id: c.id, now: g[k], next: g[k + 1] }; });
const FILMS = ["Midnight Atlas", "Marigold", "Moonwake", "Meridian", "Mirror Lake", "Monsoon", "Maple & Smoke", "Morning Static", "Salt & Ember", "Static Bloom", "Silver Harbour", "Summer of Glass", "Saltwater Kings", "Signal Fire", "Slow Orbit", "Stone Garden"];
const films = FILMS.map((t, i) => ({ container: 'mp4', duration_s: 5400 + i * 420, dvd: false, group: 'Films', id: 'f' + i, kind: 'films', title: `${t} (${2016 + (i % 9)})`,
  year: 2016 + (i % 9), rating: Math.round((6.4 + (i % 7) * 0.4) * 10) / 10, overview: 'A demo film for the screenshots.', poster: `https://demo.art/poster-${i}.jpg`,
  progress: i % 5 === 1 ? { duration_s: 6000, position_s: 2400, updated_at: NOW - 9000, watched: 0 } : null, progress_convert: 1, sources: [], start: null, state: 'ready' }));
const library = [['Eredivisie: PSV – Ajax', 0], ['Süper Lig: Galatasaray – Beşiktaş', 4], ['Formula 1: Grand Prix', 1], ['Oceans Deep', 11], ['Journaal', 5], ['The Long Light', 9]]
  .map(([t, c], i) => ({ id: i + 1, title: t, channel: channels[c].name, start: NOW - 86400 * (i + 1), end: NOW - 86400 * (i + 1) + 6600, duration_s: 6600,
    badges: [], markers: i === 0 ? [{ at: NOW - 86400 + 900, byte: 0, label: 'Kick-off' }] : [], progress: { duration_s: 6600, position_s: i === 1 ? 3100 : 0, watched: i > 3 ? 1 : 0, updated_at: NOW },
    sources: [{ auth: true, size: 3e9, url: 'https://tv.example/api/app/v1/recordings/' + (i + 1) + '/file', where: 'server' }], time_zone: 'Europe/Amsterdam' }));
const status = { at: NOW, disk: { free_bytes: 412e9, recording_space_available: 380e9, reserve_bytes: 10e9 }, next_recording: { channel: 'Arena 1 HD', start: NOW + 7200, end: NOW + 14400, id: 9, title: 'Eredivisie: PSV – Ajax' }, recording: null, starting_soon: false, state: 'free', streams: [] };
const me = { account: { email: 'alex@example.com', id: 1, name: 'Alex', role: 'owner' }, device: { id: 1, name: 'Living room TV', platform: 'tv' },
  server: { api_version: '1', name: 'tv.example.com', public_url: 'https://tv.example.com', time_zone: 'Europe/Amsterdam', recording_time_zone: 'Europe/Amsterdam', max_recording_hours: 24 }, viewer: { id: 1, name: 'Alex' } };
const profiles = (theme) => ({ pin_set: true, items: [
  { id: 0, name: 'Alex', kind: 'adult', theme, lang: 'en', max_age: null, minutes_per_day: 0, used_s: 0, limit_s: 0, left_s: null },
  { id: 2, name: 'Mila', kind: 'adult', theme: 'aurora', lang: 'nl', max_age: null, minutes_per_day: 0, used_s: 0, limit_s: 0, left_s: null },
  { id: 3, name: 'Deniz', kind: 'adult', theme: 'galatasaray', lang: 'tr', max_age: null, minutes_per_day: 0, used_s: 0, limit_s: 0, left_s: null },
  { id: 4, name: 'Noor', kind: 'kid', theme: 'sunset', lang: 'nl', max_age: 9, minutes_per_day: 90, used_s: 1800, limit_s: 5400, left_s: 3600 }] });
const DATA = { channels, guide, nownext, films, library, status, me };

const FONT_CSS = `
@font-face{font-family:"LG Smart UI";src:url("file:///mnt/c/Windows/Fonts/segoeui.ttf");font-weight:400}
@font-face{font-family:"LG Smart UI";src:url("file:///mnt/c/Windows/Fonts/segoeuisl.ttf");font-weight:300}
@font-face{font-family:"LG Smart UI";src:url("file:///mnt/c/Windows/Fonts/segoeuib.ttf");font-weight:600 900}
@font-face{font-family:"Emo";src:url("file:///mnt/c/Windows/Fonts/seguiemj.ttf")}
body,body *{font-family:"LG Smart UI","Emo",sans-serif}`;

// [file, theme, view, steps]
const ONLY = process.env.ONLY ? process.env.ONLY.split(',') : null;
const SHOTS0 = [
  ['live-psv', 'psv', 'live'], ['live-galatasaray', 'galatasaray', 'live'],
  ['guide-noir', 'noir', 'guide'], ['films-velvet', 'velvet', 'films'], ['films-noir', 'noir', 'films'],
  ['recordings-ocean', 'ocean', 'recordings'], ['themes-picker', 'emerald', 'settings', 'themes'], ['profiles', 'aurora', 'live', 'profiles'],
  ['settings-graphite', 'graphite', 'settings'],
  ...['berrie', 'psv', 'galatasaray', 'noir', 'aurora', 'ocean', 'sunset', 'emerald', 'velvet', 'graphite'].map((t) => ['theme-' + t, t, 'live']),
];

const SHOTS = ONLY ? SHOTS0.filter((x) => ONLY.includes(x[0])) : SHOTS0;
(async () => {
  const browser = await chromium.launch();
  for (const [file, theme, view, extra] of SHOTS) {
    const page = await browser.newPage({ viewport: { width: 1920, height: 1080 } });
    await page.route(/^https?:\/\/demo\.art\//, (r) => r.fulfill({ path: path.join(ART, r.request().url().split('/').pop()) }));
    await page.addInitScript(([D, P, theme]) => {
      localStorage.setItem('tvproxy.token', '"tok"'); localStorage.setItem('tvproxy.server', '"https://tv.example.com"');
      localStorage.setItem('tvproxy.errorReports', '"no"'); localStorage.setItem('tvproxy.theme', JSON.stringify(theme));
      localStorage.setItem('tvproxy.lang', '"en"');
      window.fetch = async (url, o = {}) => {
        const p = String(url).replace(/^https?:\/\/[^/]+\/api\/app\/v1/, '');
        const reply = (s, b) => ({ ok: s < 300, status: s, headers: { get: () => null }, text: async () => JSON.stringify(b), json: async () => b });
        if (String(url).includes('/health')) throw new TypeError('x');
        if (p.startsWith('/profiles')) return reply(200, P);
        if (p.startsWith('/theme')) return reply(200, { theme, themes: [] });
        if (p.startsWith('/me')) return reply(200, D.me);
        if (p.startsWith('/channels')) return reply(200, { items: D.channels, offset: 0, total: D.channels.length });
        if (p.startsWith('/guide/now')) return reply(200, { at: Date.now() / 1000, items: D.nownext });
        if (p.startsWith('/guide?')) { const ids = (new URLSearchParams(p.split('?')[1]).get('channel_ids') || '').split(',').map(Number);
          return reply(200, { items: D.guide.filter((g) => !ids[0] || ids.includes(g.channel_id)) }); }
        if (p.startsWith('/status')) return reply(200, D.status);
        if (p.startsWith('/library')) return reply(200, { items: D.library });
        if (p.startsWith('/films')) return reply(200, { available: true, items: D.films });
        if (p.startsWith('/upcoming')) return reply(200, { items: [] });
        return reply(404, { error: { code: 'NOT_FOUND', message: '' } });
      };
    }, [DATA, profiles(theme), theme]);
    await page.goto('file://' + path.join(ROOT, 'webos/app/index.html'));
    await page.addStyleTag({ content: FONT_CSS });
    await page.waitForTimeout(1200);
    await page.keyboard.press('Escape').catch(() => {});                       // "who's watching" at the start
    await page.evaluate(() => { const s = document.querySelector('#overlay .scrim'); if (s) s.remove(); });
    await page.click(`[data-id="menu-${view}"]`).catch(() => {});
    await page.waitForTimeout(900);
    await page.keyboard.press('ArrowRight'); await page.waitForTimeout(250);    // the focus into the page: the menu closes
    if (view === 'live' || view === 'guide') { await page.keyboard.press('ArrowDown'); await page.waitForTimeout(150); }
    if (view === 'films') { await page.keyboard.press('ArrowDown'); await page.waitForTimeout(150); await page.keyboard.press('ArrowRight'); await page.waitForTimeout(150); }
    if (extra === 'themes') { await page.click('[data-id="theme"]'); await page.waitForTimeout(600); await page.keyboard.press('ArrowRight'); await page.waitForTimeout(300); }
    if (extra === 'profiles') { await page.click('[data-id="menu-profile"]').catch(() => {}); await page.waitForTimeout(600); await page.keyboard.press('ArrowRight'); await page.waitForTimeout(300); }
    await page.waitForTimeout(700);
    await page.screenshot({ path: path.join(OUT, file + '.png') });
    await page.close();
  }
  await browser.close();
})();
