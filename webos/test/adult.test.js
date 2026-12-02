'use strict';
// The locked section of the app: the menu item with a lock, the PIN, the
// categories, the search, the refresh and the playing of a video.
const test = require('node:test');
const assert = require('node:assert');
const { boot, closeAll, settle, button } = require('./helpers');

test.afterEach(closeAll);

const CATEGORIES = [{ id: '98', name: 'Arab', count: 2 }, { id: '22', name: 'Asian', count: 0 }];
const ITEMS = { items: [
  { id: 1, title: 'First video', duration_s: 959, category: '98', poster: 'https://tv.example/api/app/v1/img/x?u=y' },
  { id: 2, title: 'Second video', duration_s: 3723, category: '98', poster: '' },
] };

/** The app with the server answering the locked section (unlocked once the PIN is given). */
function bootAdult(opts = {}) {
  const state = { unlocked: false, available: opts.available !== false, pin: '1234', calls: [] };
  const routes = {
    '/adult/unlock': (body) => {
      state.calls.push('unlock');
      if (body && body.pin !== state.pin) return { __status: 403, body: { error: { code: 'WRONG_PIN', message: 'That PIN is not right' } } };
      state.unlocked = true;
      return { key: '9999999999.sig', expires: 9999999999 };
    },
    '/adult/items': () => { state.calls.push('items'); return ITEMS; },
    '/adult/search': () => { state.calls.push('search'); return { items: [ITEMS.items[0]] }; },
    '/adult/pin': (body) => {
      state.calls.push('pin');
      if (body.old !== state.pin) return { __status: 403, body: { error: { code: 'WRONG_PIN', message: 'The current PIN is not right' } } };
      state.pin = body['new']; return { ok: true };
    },
    '/adult/refresh': () => { state.calls.push('refresh'); return { categories: 1, videos: 2, failed: [] }; },
    // like the server: unlocked only when the request carries the key
    '/adult': (b, p, headers) => {
      const ok = state.unlocked && headers['X-Adult-Key'] === '9999999999.sig';
      return { available: state.available, unlocked: ok, categories: ok ? CATEGORIES : [] };
    },
  };
  const booted = boot(Object.assign({ routes }, opts));
  return Object.assign(booted, { state });
}

function menuItem(d, label) {
  return [...d.querySelectorAll('#app .menu .item')].find((e) => e.textContent.includes(label));
}

/** Settings -> Adult section -> Show (the menu item is hidden until then, every start again). */
async function showAdult(d) {
  menuItem(d, 'Settings').click();
  await settle();
  const on = d.querySelector('[data-id="adult-on"]');
  assert.ok(on, 'Settings has no Adult switch');
  on.click();
  await settle();
}

async function openAdult(w, d) {
  if (!menuItem(d, 'Adult')) await showAdult(d);
  const item = menuItem(d, 'Adult');
  assert.ok(item, 'the menu has no Adult item');
  item.click();
  await settle();
}

test('the menu item is hidden at the start, shown from Settings, hidden and locked again by Hide', async () => {
  const { d } = bootAdult();
  await settle(); await settle(); await settle();
  assert.strictEqual(menuItem(d, 'Adult'), undefined, 'Adult is in the menu before it was switched on');
  await showAdult(d);
  assert.ok(menuItem(d, 'Adult'), 'no Adult item in the menu after Show');
  assert.match(menuItem(d, 'Adult').textContent, /🔒/);
  d.querySelector('[data-id="adult-off"]').click();
  await settle();
  assert.strictEqual(menuItem(d, 'Adult'), undefined, 'still in the menu after Hide');
});

test('opened again from the launcher: hidden again', async () => {
  const { d } = bootAdult();
  await settle(); await settle(); await settle();
  await showAdult(d);
  assert.ok(menuItem(d, 'Adult'));
  d.dispatchEvent(new d.defaultView.Event('webOSRelaunch'));
  await settle(); await settle();
  assert.strictEqual(menuItem(d, 'Adult'), undefined, 'still in the menu after a relaunch');
});

test('no section on this TV: no menu item', async () => {
  const { d } = bootAdult({ available: false });
  await settle(); await settle(); await settle();
  assert.strictEqual(menuItem(d, 'Adult'), undefined, 'the menu has an Adult item');
  menuItem(d, 'Settings').click();
  await settle();
  assert.strictEqual(d.querySelector('[data-id="adult-on"]'), null, 'an Adult switch without the section');
});

test('the PIN opens the section: the categories and the videos are there', async () => {
  const { d, state, calls } = bootAdult();
  await settle(); await settle(); await settle();
  await openAdult(null, d);
  assert.match(d.getElementById('app').textContent, /Locked/);
  assert.ok(button(d, /Enter the PIN/), 'no button to enter the PIN');

  button(d, /Enter the PIN/).click();
  await settle();
  const pad = [...d.querySelectorAll('#overlay .btn')].filter((b) => /^[0-9]$/.test(b.textContent.trim()));
  assert.strictEqual(pad.length, 10, 'the keypad has no ten digits');
  for (const digit of ['1', '2', '3', '4']) {
    [...d.querySelectorAll('#overlay .btn')].find((b) => b.textContent.trim() === digit).click();
    await settle();
  }
  await settle(); await settle();
  assert.ok(state.calls.includes('unlock'), 'the server was not asked for the PIN');
  assert.ok(state.calls.includes('items'), 'the videos were not fetched');
  const text = d.getElementById('app').textContent;
  assert.match(text, /Arab/, 'no category in the tabs');
  assert.match(text, /First video/, 'no video on the screen');
});

test('a wrong PIN: the section stays locked', async () => {
  const { d, state } = bootAdult();
  await settle(); await settle(); await settle();
  await openAdult(null, d);
  button(d, /Enter the PIN/).click();
  await settle();
  for (const digit of ['9', '9', '9', '9']) {
    [...d.querySelectorAll('#overlay .btn')].find((b) => b.textContent.trim() === digit).click();
    await settle();
  }
  await settle();
  assert.strictEqual(state.unlocked, false);
  assert.ok(button(d, /Enter the PIN/), 'the section opened with a wrong PIN');
});

test('the search asks the server and shows what it finds', async () => {
  const { d, state } = bootAdult();
  await settle(); await settle(); await settle();
  await openAdult(null, d);
  button(d, /Enter the PIN/).click();
  await settle();
  for (const digit of ['1', '2', '3', '4']) {
    [...d.querySelectorAll('#overlay .btn')].find((b) => b.textContent.trim() === digit).click();
    await settle();
  }
  await settle(); await settle();
  const search = d.querySelector('#app input[data-id="adult-q"]');
  assert.ok(search, 'no search field');
  search.value = 'first';
  search.dispatchEvent(new search.ownerDocument.defaultView.Event('input', { bubbles: true }));
  await settle(); await settle();
  assert.ok(state.calls.includes('search'), 'the server was not asked');
  assert.match(d.getElementById('app').textContent, /First video/);
});

test('refresh fetches the videos again', async () => {
  const { d, state } = bootAdult();
  await settle(); await settle(); await settle();
  await openAdult(null, d);
  button(d, /Enter the PIN/).click();
  await settle();
  for (const digit of ['1', '2', '3', '4']) {
    [...d.querySelectorAll('#overlay .btn')].find((b) => b.textContent.trim() === digit).click();
    await settle();
  }
  await settle(); await settle();
  const refresh = [...d.querySelectorAll('#app .btn')].find((b) => b.textContent === 'Refresh');
  assert.ok(refresh, 'no refresh button');
  refresh.click();
  await settle(); await settle();
  assert.ok(state.calls.includes('refresh'), 'the server was not asked to refresh');
});

test('a video is played through the server (a signed link)', async () => {
  const { d, calls, state } = bootAdult();
  await settle(); await settle(); await settle();
  await openAdult(null, d);
  button(d, /Enter the PIN/).click();
  await settle();
  for (const digit of ['1', '2', '3', '4']) {
    [...d.querySelectorAll('#overlay .btn')].find((b) => b.textContent.trim() === digit).click();
    await settle();
  }
  await settle(); await settle();
  const card = d.querySelector('#app .poster-card');
  assert.ok(card, 'no video on the screen');
  card.click();
  await settle(); await settle();
  assert.ok(calls.some((c) => c.url.includes('/media-link?path=' + encodeURIComponent('/adult/stream/1'))),
    'the video was not asked for through the server');
});


test('the PIN can be changed in the app: the current one, then the new one twice', async () => {
  const { d, state } = bootAdult();
  await settle(); await settle(); await settle();
  await openAdult(null, d);
  const type = async (digits) => {
    for (const digit of digits) {
      [...d.querySelectorAll('#overlay .btn')].find((b) => b.textContent.trim() === digit).click();
      await settle();
    }
    await settle();
  };
  button(d, /Enter the PIN/).click(); await settle();
  await type('1234');
  button(d, /Change PIN/).click(); await settle();
  await type('1234'); await type('5209'); await type('5209');
  assert.ok(state.calls.includes('pin'), 'the server was not asked');
  assert.strictEqual(state.pin, '5209');
  assert.strictEqual(d.querySelectorAll('#overlay .scrim').length, 0, 'the dialog is closed');
});

test('switched on later on the website: the Settings switch appears without restarting the app (the menu stays clean)', async () => {
  const { w, d, state } = bootAdult({ available: false });
  await settle(); await settle(); await settle();
  assert.ok(!menuItem(d, 'Adult'), 'no item while it is off');
  state.available = true;
  d.dispatchEvent(new w.Event('webOSRelaunch'));
  await settle(); await settle(); await settle();
  assert.ok(!menuItem(d, 'Adult'), 'not in the menu before Show');
  await showAdult(d);
  assert.ok(menuItem(d, 'Adult'), 'no item after Show');
});
