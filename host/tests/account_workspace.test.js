// Jalankan dengan node --test host/tests/account_workspace.test.js
const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { join } = require('node:path');
const { test } = require('node:test');
const vm = require('node:vm');

function loadAccounts() {
  const elements = new Map();
  const makeEl = (tag = 'div', props = {}, children = []) => {
    const el = {
      tag,
      ...props,
      children: [...children],
      dataset: {},
      style: { setProperty() {} },
      classList: { toggle() {}, contains: (c) => String(el.className || '').split(/\s+/).includes(c) },
      value: props.value ?? 'all',
      get firstChild() { return el.children[0] ?? null; },
      get lastChild() { return el.children[el.children.length - 1] ?? null; },
      querySelectorAll: () => [],
      setAttribute(k, v) { el[k] = v; },
      replaceChildren(...nodes) { el.children = nodes.filter(Boolean); },
      insertBefore(node, ref) {
        const idx = el.children.indexOf(node);
        if (idx >= 0) el.children.splice(idx, 1);
        const refIdx = ref ? el.children.indexOf(ref) : -1;
        if (refIdx >= 0) el.children.splice(refIdx, 0, node);
        else el.children.push(node);
      },
      replaceWith(newNode) {
        for (const container of elements.values()) {
          const idx = container.children.indexOf(el);
          if (idx >= 0) container.children[idx] = newNode;
        }
      },
      remove() {},
    };
    return el;
  };
  const ctx = vm.createContext({
    $: (id) => {
      if (!elements.has(id)) elements.set(id, makeEl('div', { id, value: id === 'filter' ? 'all' : '' }));
      return elements.get(id);
    },
    document: {
      addEventListener() {},
      body: { dataset: { screen: 'siap', tab: 'akun' } },
      visibilityState: 'visible',
      hidden: false,
      hasFocus: () => false,
    },
    localStorage: { getItem: () => null, setItem() {} },
    state: { accounts: [], network: { enabled: false, country: '' }, account_networks: {}, local: true },
    busy: new Set(),
    waitingLogin: new Set(),
    current: null,
    tagFilter: null,
    api: async () => ({}),
    h: (tag, props = {}, ...children) => makeEl(tag, props, children.filter((c) => c !== null && c !== undefined)),
    icon: () => makeEl('svg'),
    select: () => {},
    go: () => {},
    toast: () => {},
    guard: (fn) => fn,
    Array, Set, Map, JSON, Object, String, Number, Boolean, Date, Math,
  });
  const source = readFileSync(join(__dirname, '../../web/js/accounts.js'), 'utf8');
  vm.runInContext(source, ctx);
  return { ctx, elements };
}

test('stationCacheKey avoids collisions on same-length avatars with identical PNG trailer and stays compact', () => {
  const { ctx } = loadAccounts();
  const trailer = 'AAAAAElFTkSuQmCC';
  const avatarA = 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAA' + 'BBBB'.repeat(100) + trailer;
  const avatarB = 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAA' + 'CCCC'.repeat(100) + trailer;
  assert.equal(avatarA.length, avatarB.length);
  assert.equal(avatarA.slice(-12), avatarB.slice(-12));

  const base = {
    id: 'acc-1', alias: 'Utama', pinned: false, logged_in: true, direct: false, tags: [],
    quota: { plan_used_percent: 20, extra_used_percent: null, updated_at_ms: 1000 },
  };
  const keyA1 = vm.runInContext(`stationCacheKey(${JSON.stringify({ ...base, avatar: avatarA })}, 0)`, ctx);
  const keyA2 = vm.runInContext(`stationCacheKey(${JSON.stringify({ ...base, avatar: avatarA })}, 0)`, ctx);
  const keyB = vm.runInContext(`stationCacheKey(${JSON.stringify({ ...base, avatar: avatarB })}, 0)`, ctx);

  assert.equal(keyA1, keyA2, 'unchanged avatar must hit cache');
  assert.notEqual(keyA1, keyB, 'changed avatar with same length and trailer must invalidate cache');
  assert.ok(keyA1.length < 200, 'cache key must never embed raw base64 avatar');
  assert.ok(!keyA1.includes('BBBB'), 'cache key must not contain base64 content');
});

test('renderBoard rebuilds card when avatar changes to same-length PNG and reuses card when unchanged', () => {
  const { ctx, elements } = loadAccounts();
  const trailer = 'AAAAAElFTkSuQmCC';
  const avatarA = 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAA' + 'DDDD'.repeat(60) + trailer;
  const avatarB = 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAA' + 'EEEE'.repeat(60) + trailer;

  ctx.state.accounts = [{
    id: 'acc-1', alias: 'Kerja', pinned: false, logged_in: true, direct: false, tags: [],
    avatar: avatarA,
    quota: { plan_used_percent: 30, extra_used_percent: null, updated_at_ms: 1000 },
  }];
  vm.runInContext('renderBoard()', ctx);
  const firstNode = elements.get('stations').children[0];

  vm.runInContext('renderBoard()', ctx);
  const cachedNode = elements.get('stations').children[0];
  assert.equal(cachedNode, firstNode, 'unchanged account must reuse DOM node');

  ctx.state.accounts = [{ ...ctx.state.accounts[0], avatar: avatarB }];
  vm.runInContext('renderBoard()', ctx);
  const updatedNode = elements.get('stations').children[0];
  assert.notEqual(updatedNode, firstNode, 'same-length avatar update must rebuild DOM node');
});

test('station exposes accessible full-width open button isolated from More menu button', () => {
  const { ctx } = loadAccounts();
  const opened = [];
  const edited = [];
  ctx.select = (id, flag) => opened.push([id, flag]);
  ctx.go = (tab) => opened.push(['go', tab]);
  ctx.editAccount = (a) => edited.push(a.id);
  const acct = {
    id: 'acc-42', alias: 'Produksi', pinned: false, logged_in: true, direct: false, tags: [],
    quota: { plan_used_percent: 10, extra_used_percent: null, updated_at_ms: 1000 },
  };
  const card = vm.runInContext(`station(${JSON.stringify(acct)}, 0)`, ctx);
  const room = card.children[0];
  const info = card.children[1];
  const moreBtn = room.children.find((c) => c?.tag === 'button' && String(c.ariaLabel || '').startsWith('Atur akun'));
  const faceBtn = room.children.find((c) => c?.tag === 'button' && String(c.className || '').includes('face'));
  const whoBtn = info.children.find((c) => c?.tag === 'button' && String(c.className || '').includes('station-open'));

  assert.ok(moreBtn, 'More button must exist outside station-open');
  assert.ok(faceBtn, 'Avatar face button must exist');
  assert.ok(whoBtn, 'station-who must be a semantic clickable button');

  moreBtn.onclick();
  assert.deepEqual(edited, ['acc-42']);
  assert.equal(opened.length, 0, 'More button must not open account chat');

  whoBtn.onclick();
  assert.deepEqual(opened, [['acc-42', false], ['go', 'chat']]);
});
