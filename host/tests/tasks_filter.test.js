// Jalankan dengan node --test host/tests/tasks_filter.test.js
const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { join } = require('node:path');
const { test } = require('node:test');
const vm = require('node:vm');

function loadTasks() {
  const elements = new Map();
  const document = { activeElement: null };

  const makeEl = (tag = 'div', props = {}, children = []) => {
    let _value = props.value ?? 'all';
    const isSelect = tag === 'select';
    const el = {
      tag,
      ...props,
      children: [...children],
      dataset: {},
      style: { setProperty() {} },
      replaceCalls: 0,
      valueSets: 0,
      get value() { return _value; },
      set value(v) {
        el.valueSets += 1;
        if (isSelect && !el.children.some((c) => c.value === v)) {
          _value = '';
        } else {
          _value = v;
        }
      },
      focus() { document.activeElement = el; },
      blur() { if (document.activeElement === el) document.activeElement = null; },
      replaceChildren(...nodes) {
        el.replaceCalls += 1;
        el.children = nodes.filter(Boolean);
        // Tiru perilaku DOM <select>: mengganti option me-reset pilihan & dapat memicu hilangnya fokus.
        if (isSelect) {
          _value = el.children[0]?.value ?? '';
          if (document.activeElement === el) document.activeElement = null;
        }
      },
    };
    return el;
  };

  // Pre-seed elemen <select> seperti di web/index.html.
  const statusSelect = makeEl('select', { id: 'task-filter-status', value: 'all' }, [
    makeEl('option', { value: 'all', textContent: 'Semua status' }),
  ]);
  const kindSelect = makeEl('select', { id: 'task-filter-kind', value: 'all' }, [
    makeEl('option', { value: 'all', textContent: 'Semua jenis' }),
  ]);
  const accountSelect = makeEl('select', { id: 'task-filter-account', value: 'all' }, [
    makeEl('option', { value: 'all', textContent: 'Semua akun' }),
  ]);
  elements.set('task-filter-status', statusSelect);
  elements.set('task-filter-kind', kindSelect);
  elements.set('task-filter-account', accountSelect);

  const ctx = vm.createContext({
    $: (id) => {
      if (!elements.has(id)) elements.set(id, makeEl('div', { id, value: '' }));
      return elements.get(id);
    },
    document,
    localStorage: { getItem: () => null, setItem() {} },
    state: { accounts: [] },
    h: (tag, props = {}, ...children) => makeEl(tag, props, children.filter((c) => c !== null && c !== undefined)),
    avatar: () => makeEl('span'),
    select: () => {},
    go: () => {},
    ago: () => 'baru saja',
    message: (e) => e?.message ?? String(e),
    api: async () => ({}),
    put: () => {},
    STALE_MS: 15 * 60 * 1000,
    AbortController,
    Intl,
    Array, Set, Map, JSON, Object, String, Number, Boolean, Date, Math,
  });

  const source = readFileSync(join(__dirname, '../../web/js/tasks.js'), 'utf8');
  vm.runInContext(source, ctx);
  return { ctx, elements, accountSelect, document };
}

function acct(id, alias, extra = {}) {
  return { id, alias, logged_in: true, tasks: null, ...extra };
}

test('renderTasks berulang dengan daftar akun sama tidak membangun ulang option', () => {
  const { ctx, accountSelect } = loadTasks();
  ctx.state.accounts = [acct('a1', 'Utama'), acct('a2', 'Kerja')];

  ctx.renderTasks();
  assert.equal(accountSelect.replaceCalls, 1);
  const firstOptions = [...accountSelect.children];
  assert.deepEqual(firstOptions.map((o) => [o.value, o.textContent]), [
    ['all', 'Semua akun'],
    ['a1', 'Utama'],
    ['a2', 'Kerja'],
  ]);

  ctx.renderTasks();
  ctx.renderTasks();
  assert.equal(accountSelect.replaceCalls, 1, 'option tidak boleh dibangun ulang bila id/alias sama');
  assert.equal(accountSelect.children.length, firstOptions.length);
  firstOptions.forEach((opt, i) => assert.equal(accountSelect.children[i], opt));
});

test('dropdown mempertahankan nilai terpilih saat render ulang', () => {
  const { ctx, accountSelect } = loadTasks();
  ctx.state.accounts = [acct('a1', 'Utama'), acct('a2', 'Kerja')];
  ctx.renderTasks();

  accountSelect.onchange({ target: { value: 'a2' } });
  assert.equal(vm.runInContext('taskFilters.accountId', ctx), 'a2');
  assert.equal(accountSelect.value, 'a2');

  const setsBefore = accountSelect.valueSets;
  ctx.renderTasks();
  assert.equal(accountSelect.replaceCalls, 1);
  assert.equal(accountSelect.value, 'a2');
  assert.equal(accountSelect.valueSets, setsBefore, 'value tidak perlu ditulis ulang bila sudah sinkron');
});

test('perubahan alias memperbarui label dan tetap mempertahankan pilihan aktif', () => {
  const { ctx, accountSelect } = loadTasks();
  ctx.state.accounts = [acct('a1', 'Utama'), acct('a2', 'Kerja')];
  ctx.renderTasks();
  accountSelect.onchange({ target: { value: 'a1' } });

  ctx.state.accounts = [acct('a1', 'Utama Baru'), acct('a2', 'Kerja')];
  ctx.renderTasks();
  assert.equal(accountSelect.replaceCalls, 2);
  assert.deepEqual(accountSelect.children.map((o) => [o.value, o.textContent]), [
    ['all', 'Semua akun'],
    ['a1', 'Utama Baru'],
    ['a2', 'Kerja'],
  ]);
  assert.equal(accountSelect.value, 'a1');
  assert.equal(vm.runInContext('taskFilters.accountId', ctx), 'a1');

  ctx.renderTasks();
  assert.equal(accountSelect.replaceCalls, 2, 'render ulang setelah alias baru tidak rebuild lagi');
});

test('penambahan dan penghapusan akun memperbarui option secara akurat', () => {
  const { ctx, accountSelect } = loadTasks();
  ctx.state.accounts = [acct('a1', 'Utama')];
  ctx.renderTasks();
  assert.equal(accountSelect.replaceCalls, 1);
  accountSelect.onchange({ target: { value: 'a1' } });

  // Tambah akun login dan akun belum login tanpa cache task (tidak masuk dropdown).
  ctx.state.accounts = [
    acct('a1', 'Utama'),
    acct('a2', 'Kedua'),
    acct('a3', 'Belum Login', { logged_in: false, tasks: null }),
  ];
  ctx.renderTasks();
  assert.equal(accountSelect.replaceCalls, 2);
  assert.deepEqual(accountSelect.children.map((o) => o.value), ['all', 'a1', 'a2']);
  assert.equal(accountSelect.value, 'a1');

  // Hapus akun a2 (bukan yang dipilih).
  ctx.state.accounts = [acct('a1', 'Utama')];
  ctx.renderTasks();
  assert.equal(accountSelect.replaceCalls, 3);
  assert.deepEqual(accountSelect.children.map((o) => o.value), ['all', 'a1']);
  assert.equal(accountSelect.value, 'a1');
});

test('akun terpilih yang dihapus atau keluar tanpa task kembali aman ke all', () => {
  const { ctx, accountSelect } = loadTasks();
  ctx.state.accounts = [acct('a1', 'Utama'), acct('a2', 'Kerja')];
  ctx.renderTasks();
  accountSelect.onchange({ target: { value: 'a2' } });
  assert.equal(accountSelect.value, 'a2');

  // Skenario 1: akun terpilih logout dan tidak punya cache tasks.
  ctx.state.accounts = [acct('a1', 'Utama'), acct('a2', 'Kerja', { logged_in: false, tasks: null })];
  ctx.renderTasks();
  assert.equal(vm.runInContext('taskFilters.accountId', ctx), 'all');
  assert.equal(accountSelect.value, 'all');

  // Skenario 2: akun terpilih dihapus dari state.accounts.
  ctx.state.accounts = [acct('a1', 'Utama'), acct('a2', 'Kerja')];
  ctx.renderTasks();
  accountSelect.onchange({ target: { value: 'a2' } });
  ctx.state.accounts = [acct('a1', 'Utama')];
  ctx.renderTasks();
  assert.equal(vm.runInContext('taskFilters.accountId', ctx), 'all');
  assert.equal(accountSelect.value, 'all');
});

test('render selama sinkronisasi tidak menghilangkan fokus atau mereset dropdown', async () => {
  const { ctx, accountSelect, document } = loadTasks();
  ctx.state.accounts = [acct('a1', 'Utama'), acct('a2', 'Kerja')];
  ctx.renderTasks();
  accountSelect.onchange({ target: { value: 'a2' } });
  accountSelect.focus();

  const pendingResolvers = [];
  ctx.api = () => new Promise((resolve) => { pendingResolvers.push(resolve); });

  const pending = ctx.refreshTasks(ctx.state.accounts);
  const callsDuringSync = accountSelect.replaceCalls;
  const setsDuringSync = accountSelect.valueSets;

  assert.equal(pendingResolvers.length, 1, 'sinkronisasi pertama harus sedang berjalan');
  assert.equal(callsDuringSync, 1, 'sinkronisasi tidak boleh membangun ulang option');
  assert.equal(document.activeElement, accountSelect, 'fokus pada dropdown tidak boleh hilang saat sinkronisasi');
  assert.equal(accountSelect.value, 'a2');
  assert.equal(setsDuringSync, accountSelect.valueSets);

  // Selesaikan akun pertama lalu akun kedua sambil dropdown tetap fokus.
  pendingResolvers.shift()({ id: 'a1', alias: 'Utama', logged_in: true, tasks: { updated_at_ms: Date.now(), items: [] } });
  await new Promise((r) => setImmediate(r));
  assert.equal(accountSelect.replaceCalls, 1, 'transisi antar akun saat sinkronisasi tidak boleh rebuild option');
  assert.equal(document.activeElement, accountSelect);
  assert.equal(accountSelect.value, 'a2');

  pendingResolvers.shift()({ id: 'a2', alias: 'Kerja', logged_in: true, tasks: { updated_at_ms: Date.now(), items: [] } });
  await pending;

  assert.equal(accountSelect.replaceCalls, 1, 'selesai sinkronisasi dengan akun sama tidak boleh rebuild option');
  assert.equal(document.activeElement, accountSelect, 'fokus harus tetap berada pada dropdown');
  assert.equal(accountSelect.value, 'a2');
  assert.equal(vm.runInContext('taskFilters.accountId', ctx), 'a2');
});
