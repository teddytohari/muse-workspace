// --- Tugas terjadwal & manajemen sinkronisasi ---

const WEEKDAYS = ['sun', 'mon', 'tue', 'wed', 'thu', 'fri', 'sat'];
const TASK_QUEUE_KEY = 'mw-task-queue';
const TASK_HISTORY_KEY = 'mw-task-history';
const TASK_HISTORY_LIMIT = 50;

function taskZoneId() {
  try {
    return Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC';
  } catch (_) {
    return 'UTC';
  }
}

function formatTaskTime(ms, zone = taskZoneId()) {
  if (!Number.isFinite(ms) || ms <= 0) return '—';
  try {
    const parts = new Intl.DateTimeFormat('sv-SE', {
      timeZone: zone,
      year: 'numeric', month: '2-digit', day: '2-digit',
      hour: '2-digit', minute: '2-digit', hour12: false,
    }).format(new Date(ms));
    return `${parts} (${zone})`;
  } catch (_) {
    return new Date(ms).toISOString().slice(0, 16).replace('T', ' ') + ' (UTC)';
  }
}

function isTaskStale(updatedAtMs, nowMs = Date.now(), staleMs = typeof STALE_MS === 'number' ? STALE_MS : 15 * 60 * 1000) {
  return !Number.isFinite(updatedAtMs) || updatedAtMs <= 0 || (nowMs - updatedAtMs) > staleMs;
}

function classifyTaskKind(t) {
  return String(t?.repeat ?? '').trim() ? 'recurring' : 'one_time';
}

function friendlyTaskError(raw) {
  const text = String(raw ?? '').trim();
  if (!text) return 'Jadwal belum terbaca. Periksa halaman Muse.';
  const clean = typeof diagRedact === 'function' ? diagRedact(text) : text;
  const lower = clean.toLowerCase();
  if (lower.includes('batal') || lower.includes('abort')) return 'Dibatalkan pengguna.';
  if (lower.includes('dimuat ulang') || lower.includes('restart')) return 'Terputus saat halaman dimuat ulang.';
  return clean.slice(0, 140);
}

/** "Tomorrow 13.15" yang dibaca pada `readAt` menjadi { day: tengah malam harinya, time: '13.15' }. */
function taskDay(next, readAt) {
  const found = /^(today|hari ini|tomorrow|besok|sun|mon|tue|wed|thu|fri|sat)\w*,?\s+(?:at\s+)?(.+)$/i.exec(next);
  if (!found) return { day: null, time: next };
  const word = found[1].toLowerCase();
  const day = new Date(readAt);
  day.setHours(0, 0, 0, 0);
  const weekday = WEEKDAYS.indexOf(word);
  const ahead = weekday >= 0 ? (weekday - day.getDay() + 7) % 7 || 7 : word === 'tomorrow' || word === 'besok' ? 1 : 0;
  day.setDate(day.getDate() + ahead);
  return { day: day.getTime(), time: found[2] };
}

/** Semua akun digabung: Hari ini, Besok, tanggal berikutnya, lalu yang tanpa hari dan yang dijeda. */
function taskGroups(accounts, now, filters = {}) {
  const { status = 'all', kind = 'all', accountId = 'all' } = filters;
  const today = new Date(now).setHours(0, 0, 0, 0);
  const rows = accounts
    .filter((a) => accountId === 'all' || a.id === accountId)
    .flatMap((a) => (a.tasks?.items ?? []).map((t) => {
      const taskKind = classifyTaskKind(t);
      if (status === 'active' && t.paused) return null;
      if (status === 'paused' && !t.paused) return null;
      if (kind !== 'all' && taskKind !== kind) return null;
      const { day, time } = taskDay(t.next, a.tasks.updated_at_ms);
      const order = t.paused ? Infinity : day ?? Number.MAX_SAFE_INTEGER;
      const diff = day === null ? null : Math.round((day - today) / 864e5);
      const label = t.paused ? 'Dijeda' : diff === null ? 'Lainnya' : diff < 0 ? 'Sudah lewat' : diff === 0 ? 'Hari ini' : diff === 1 ? 'Besok'
        : new Date(day).toLocaleDateString('id-ID', { weekday: 'long', day: 'numeric', month: 'long' });
      const stale = isTaskStale(a.tasks.updated_at_ms, now);
      return { a, t, time, order, label, kind: taskKind, stale, updatedAtMs: a.tasks.updated_at_ms };
    }).filter(Boolean));
  rows.sort((x, y) => (x.order > y.order) - (x.order < y.order) || x.time.localeCompare(y.time, 'id', { numeric: true }));
  const groups = new Map();
  for (const row of rows) groups.set(row.label, [...(groups.get(row.label) ?? []), row]);
  return [...groups];
}

function createTaskQueue(opts = {}) {
  const nowFn = opts.now ?? (() => Date.now());
  const persistQueue = opts.persistQueue ?? (() => {});
  const persistHistory = opts.persistHistory ?? (() => {});
  const limit = opts.limit ?? TASK_HISTORY_LIMIT;
  let queue = [];
  let history = [];
  let nextToken = 1;
  let idSeq = 1;
  const makeId = () => `tq-${nowFn()}-${idSeq++}`;
  const isActive = (s) => s === 'queued' || s === 'running' || s === 'paused';
  const pushHistory = (rec) => {
    history.unshift(rec);
    if (history.length > limit) history.length = limit;
  };
  const restore = (rawQueue, rawHistory) => {
    const now = nowFn();
    history = Array.isArray(rawHistory) ? rawHistory.slice(0, limit) : [];
    queue = [];
    const seen = new Set();
    let qDirty = false;
    let hDirty = false;
    for (const item of Array.isArray(rawQueue) ? rawQueue : []) {
      if (!item || !item.id || !item.accountId) continue;
      if ((item.runToken ?? 0) >= nextToken) nextToken = item.runToken + 1;
      if (item.status === 'running') {
        pushHistory({ ...item, status: 'failed', finishedAtMs: now, error: 'Terputus saat halaman dimuat ulang.' });
        qDirty = true;
        hDirty = true;
      } else if (item.status === 'queued' || item.status === 'paused') {
        if (!seen.has(item.accountId)) {
          seen.add(item.accountId);
          if (item.status === 'queued') qDirty = true;
          queue.push({ ...item, status: 'paused' });
        } else {
          qDirty = true;
        }
      }
    }
    if (qDirty) persistQueue(queue);
    if (hDirty) persistHistory(history);
  };
  const enqueueAll = (accounts) => {
    const now = nowFn();
    const activeIds = new Set(queue.filter((j) => isActive(j.status)).map((j) => j.accountId));
    const added = [];
    for (const a of accounts) {
      if (!a?.id || activeIds.has(a.id)) continue;
      activeIds.add(a.id);
      const job = { id: makeId(), accountId: a.id, accountName: a.alias || a.id, status: 'queued', createdAtMs: now, startedAtMs: null, finishedAtMs: null, error: '', attempt: 1, runToken: 0 };
      queue.push(job);
      added.push(job);
    }
    if (added.length) persistQueue(queue);
    return added;
  };
  const startNext = () => {
    if (queue.some((j) => j.status === 'running')) return null;
    const job = queue.find((j) => j.status === 'queued');
    if (!job) return null;
    job.status = 'running';
    job.startedAtMs = job.startedAtMs ?? nowFn();
    job.runToken = nextToken++;
    job.error = '';
    persistQueue(queue);
    return { ...job };
  };
  const pause = (jobId) => {
    const job = queue.find((j) => j.id === jobId);
    if (!job || (job.status !== 'queued' && job.status !== 'running')) return false;
    job.status = 'paused';
    job.runToken = nextToken++;
    persistQueue(queue);
    return true;
  };
  const pauseAll = () => {
    let changed = 0;
    for (const job of queue) {
      if (job.status === 'queued' || job.status === 'running') {
        job.status = 'paused';
        job.runToken = nextToken++;
        changed++;
      }
    }
    if (changed) persistQueue(queue);
    return changed;
  };
  const resume = (jobId) => {
    const job = queue.find((j) => j.id === jobId);
    if (!job || job.status !== 'paused') return false;
    job.status = 'queued';
    job.error = '';
    persistQueue(queue);
    return true;
  };
  const resumeAll = () => {
    let changed = 0;
    for (const job of queue) {
      if (job.status === 'paused') {
        job.status = 'queued';
        job.error = '';
        changed++;
      }
    }
    if (changed) persistQueue(queue);
    return changed;
  };
  const cancel = (jobId) => {
    const idx = queue.findIndex((j) => j.id === jobId);
    if (idx < 0) return false;
    const [job] = queue.splice(idx, 1);
    pushHistory({ ...job, status: 'cancelled', finishedAtMs: nowFn(), error: 'Dibatalkan pengguna.', runToken: nextToken++ });
    persistQueue(queue);
    persistHistory(history);
    return true;
  };
  const cancelAll = () => {
    if (!queue.length) return 0;
    const now = nowFn();
    const removed = queue.splice(0, queue.length);
    for (const job of removed.reverse()) {
      pushHistory({ ...job, status: 'cancelled', finishedAtMs: now, error: 'Dibatalkan pengguna.', runToken: nextToken++ });
    }
    persistQueue(queue);
    persistHistory(history);
    return removed.length;
  };
  const complete = (jobId, runToken) => {
    const idx = queue.findIndex((j) => j.id === jobId);
    if (idx < 0) return false;
    const job = queue[idx];
    if (job.status !== 'running' || job.runToken !== runToken) return false;
    queue.splice(idx, 1);
    pushHistory({ ...job, status: 'completed', finishedAtMs: nowFn(), error: '' });
    persistQueue(queue);
    persistHistory(history);
    return true;
  };
  const fail = (jobId, runToken, rawError) => {
    const idx = queue.findIndex((j) => j.id === jobId);
    if (idx < 0) return false;
    const job = queue[idx];
    if (job.status !== 'running' || job.runToken !== runToken) return false;
    queue.splice(idx, 1);
    pushHistory({ ...job, status: 'failed', finishedAtMs: nowFn(), error: friendlyTaskError(rawError) });
    persistQueue(queue);
    persistHistory(history);
    return true;
  };
  const retry = (historyId, accountNameOverride) => {
    const old = history.find((j) => j.id === historyId);
    if (!old || (old.status !== 'failed' && old.status !== 'cancelled')) return null;
    if (queue.some((j) => j.accountId === old.accountId && isActive(j.status))) return null;
    const job = { id: makeId(), accountId: old.accountId, accountName: accountNameOverride || old.accountName, status: 'queued', createdAtMs: nowFn(), startedAtMs: null, finishedAtMs: null, error: '', attempt: (old.attempt || 1) + 1, runToken: 0 };
    queue.push(job);
    persistQueue(queue);
    return job;
  };
  const clearHistory = () => {
    history = [];
    persistHistory(history);
  };
  const pruneOrphans = (validIds) => {
    const before = queue.length;
    queue = queue.filter((j) => validIds.has(j.accountId) || j.status === 'running');
    if (queue.length !== before) persistQueue(queue);
  };
  const summary = () => ({
    active: queue.filter((j) => j.status === 'running').length,
    queued: queue.filter((j) => j.status === 'queued').length,
    paused: queue.filter((j) => j.status === 'paused').length,
    completed: history.filter((j) => j.status === 'completed').length,
    failed: history.filter((j) => j.status === 'failed').length,
    cancelled: history.filter((j) => j.status === 'cancelled').length,
  });
  return {
    restore, enqueueAll, startNext, pause, pauseAll, resume, resumeAll,
    cancel, cancelAll, complete, fail, retry, clearHistory, pruneOrphans, summary,
    getQueue: () => queue.map((j) => ({ ...j })),
    getHistory: () => history.map((j) => ({ ...j })),
  };
}

const JOB_LABELS = { queued: 'Antre', running: 'Berjalan', paused: 'Dijeda', completed: 'Selesai', failed: 'Gagal', cancelled: 'Dibatalkan' };
const readingTasks = new Set();
const taskErrors = {};
const taskControllers = new Map();
const taskFilters = { status: 'all', kind: 'all', accountId: 'all' };

const taskQueue = createTaskQueue({
  persistQueue: (q) => { try { localStorage.setItem(TASK_QUEUE_KEY, JSON.stringify(q)); } catch (_) {} },
  persistHistory: (h) => { try { localStorage.setItem(TASK_HISTORY_KEY, JSON.stringify(h)); } catch (_) {} },
});
try {
  taskQueue.restore(
    JSON.parse(localStorage.getItem(TASK_QUEUE_KEY) || '[]'),
    JSON.parse(localStorage.getItem(TASK_HISTORY_KEY) || '[]'),
  );
} catch (_) {}

let pumpingTasks = false;
async function pumpTaskQueue() {
  if (pumpingTasks) return;
  pumpingTasks = true;
  try {
    while (true) {
      const job = taskQueue.startNext();
      if (!job) break;
      const acct = state.accounts.find((a) => a.id === job.accountId);
      if (!acct) {
        taskQueue.fail(job.id, job.runToken, 'Akun tidak ditemukan.');
        continue;
      }
      readingTasks.add(job.accountId);
      delete taskErrors[job.accountId];
      const controller = new AbortController();
      taskControllers.set(job.id, controller);
      renderTasks();
      try {
        put(await api('POST', `/accounts/${job.accountId}/tasks`, undefined, controller.signal));
        taskQueue.complete(job.id, job.runToken);
      } catch (e) {
        const msg = e?.code === 'batal' ? 'Dibatalkan pengguna.' : `${message(e)}${acct.tasks ? ` Daftar ini dari ${ago(acct.tasks.updated_at_ms)}.` : ''}`;
        if (e?.code !== 'batal') taskErrors[job.accountId] = msg;
        taskQueue.fail(job.id, job.runToken, msg);
      } finally {
        taskControllers.delete(job.id);
        readingTasks.delete(job.accountId);
        renderTasks();
      }
    }
  } finally {
    pumpingTasks = false;
    renderTasks();
  }
}

function abortTaskJob(jobId) {
  taskControllers.get(jobId)?.abort();
}

function renderTasks() {
  const validIds = new Set(state.accounts.map((a) => a.id));
  taskQueue.pruneOrphans(validIds);
  if (taskFilters.accountId !== 'all' && !validIds.has(taskFilters.accountId)) taskFilters.accountId = 'all';

  const scheduledActive = state.accounts.reduce((n, a) => n + (a.tasks?.items.filter((t) => !t.paused).length ?? 0), 0);
  const scheduledPaused = state.accounts.reduce((n, a) => n + (a.tasks?.items.filter((t) => t.paused).length ?? 0), 0);
  const qSummary = taskQueue.summary();
  $('task-count').hidden = !scheduledActive;
  $('task-count').textContent = scheduledActive;
  $('open-tasks').title = scheduledActive ? `Tugas terjadwal · ${scheduledActive} aktif` : 'Tugas terjadwal';

  const overviewEl = $('task-overview');
  if (overviewEl) {
    overviewEl.replaceChildren(
      ...[['Aktif', scheduledActive], ['Dijeda', scheduledPaused], ['Antre', qSummary.queued + qSummary.active], ['Selesai', qSummary.completed], ['Gagal', qSummary.failed]]
        .map(([label, val]) => h('div', { className: 'task-stat' },
          h('b', { textContent: String(val), className: label === 'Gagal' && val > 0 ? 'warn' : '' }),
          h('span', { textContent: label }))),
    );
  }

  const accountSelect = $('task-filter-account');
  if (accountSelect) {
    const optionAccounts = state.accounts.filter((a) => a.logged_in || a.tasks);
    const sig = JSON.stringify(optionAccounts.map((a) => [String(a.id), String(a.alias ?? '')]));
    if (accountSelect.dataset.sig !== sig) {
      const options = [h('option', { value: 'all', textContent: 'Semua akun' }),
        ...optionAccounts.map((a) => h('option', { value: a.id, textContent: a.alias }))];
      accountSelect.replaceChildren(...options);
      accountSelect.dataset.sig = sig;
    }
    if (taskFilters.accountId !== 'all' && !optionAccounts.some((a) => a.id === taskFilters.accountId)) {
      taskFilters.accountId = 'all';
    }
    if (accountSelect.value !== taskFilters.accountId) accountSelect.value = taskFilters.accountId;
  }

  const queueItems = taskQueue.getQueue();
  const queueEl = $('task-queue');
  if (queueEl) {
    queueEl.hidden = !queueItems.length;
    queueEl.replaceChildren(
      ...(queueItems.length ? [
        h('div', { className: 'row task-section-head' },
          h('h3', { textContent: `Antrean sinkronisasi (${queueItems.length})` }),
          queueItems.some((j) => j.status === 'running' || j.status === 'queued')
            ? h('button', { type: 'button', textContent: 'Jeda semua', onclick: () => { taskQueue.pauseAll(); for (const [id] of taskControllers) abortTaskJob(id); renderTasks(); } })
            : h('button', { type: 'button', textContent: 'Lanjutkan', onclick: () => { taskQueue.resumeAll(); pumpTaskQueue(); } }),
          h('button', { type: 'button', textContent: 'Batal semua', onclick: () => { taskQueue.cancelAll(); for (const [id] of taskControllers) abortTaskJob(id); renderTasks(); } })),
        h('ul', {}, ...queueItems.map((j, idx) => h('li', {},
          h('span', { className: 'task-pos', textContent: `#${idx + 1}` }),
          h('div', {}, h('b', { textContent: j.accountName }), h('p', { className: 'meta', textContent: `${JOB_LABELS[j.status] ?? j.status} · percobaan #${j.attempt} · ${formatTaskTime(j.createdAtMs)}` })),
          j.status === 'paused'
            ? h('button', { type: 'button', textContent: 'Lanjut', onclick: () => { taskQueue.resume(j.id); pumpTaskQueue(); } })
            : h('button', { type: 'button', textContent: 'Jeda', onclick: () => { taskQueue.pause(j.id); abortTaskJob(j.id); renderTasks(); } }),
          h('button', { type: 'button', textContent: 'Batal', onclick: () => { taskQueue.cancel(j.id); abortTaskJob(j.id); renderTasks(); } })))),
      ] : []),
    );
  }

  const list = state.accounts.filter((a) => a.logged_in || a.tasks);
  const now = Date.now();
  const zone = taskZoneId();
  const groups = taskGroups(list, now, taskFilters).flatMap(([label, rows]) => [
    h('h3', { textContent: label }),
    h('ul', {}, ...rows.map(({ a, t, time, kind, stale, updatedAtMs }) => h('li', {},
      time && !t.paused ? h('span', { className: 'task-time', textContent: time }) : null, avatar(a),
      h('div', {},
        h('b', { textContent: t.title }),
        h('p', { textContent: [a.alias, kind === 'recurring' ? 'Berulang' : 'Sekali', t.paused ? 'Dijeda' : t.repeat].filter(Boolean).join(' · ') }),
        h('p', { className: `meta${stale ? ' task-stale' : ''}`, textContent: `Dibaca: ${formatTaskTime(updatedAtMs, zone)}${stale ? ' · data usang' : ''}` })),
      h('button', { textContent: 'Buka', ariaLabel: `Buka akun ${a.alias}`, onclick: () => { select(a.id, false); go('chat'); } })))),
  ]);
  const notes = list.map((a) => h('p', { className: 'meta', textContent: `${a.alias}: ${readingTasks.has(a.id) ? 'membaca…' : taskErrors[a.id]
    ?? (a.tasks ? `${a.tasks.items.length ? '' : 'tidak ada tugas, '}dibaca ${formatTaskTime(a.tasks.updated_at_ms, zone)}${isTaskStale(a.tasks.updated_at_ms, now) ? ' · usang' : ''}` : 'belum dibaca')}` }));
  $('tasks').replaceChildren(...(list.length ? [...(groups.length ? groups : [h('p', { className: 'blank', textContent: 'Tidak ada tugas yang cocok dengan filter.' })]), h('div', { className: 'task-notes' }, ...notes)] : [h('p', { className: 'blank', textContent: 'Belum ada akun yang login.' })]));
  $('refresh-tasks').disabled = !list.length;

  const historyItems = taskQueue.getHistory();
  const historyEl = $('task-history');
  if (historyEl) {
    historyEl.replaceChildren(
      h('div', { className: 'row task-section-head' },
        h('h3', { textContent: `Riwayat sinkronisasi (${historyItems.length})` }),
        historyItems.length ? h('button', { type: 'button', textContent: 'Bersihkan riwayat', onclick: () => { taskQueue.clearHistory(); renderTasks(); } }) : null),
      ...(historyItems.length ? [
        h('ul', {}, ...historyItems.map((item) => {
          const canRetry = (item.status === 'failed' || item.status === 'cancelled') && validIds.has(item.accountId) && !queueItems.some((q) => q.accountId === item.accountId);
          return h('li', {},
            h('div', {},
              h('b', { textContent: item.accountName }),
              h('p', { className: 'meta', textContent: `${JOB_LABELS[item.status] ?? item.status} · Dibuat ${formatTaskTime(item.createdAtMs)} · Mulai ${formatTaskTime(item.startedAtMs)} · Selesai ${formatTaskTime(item.finishedAtMs)}` }),
              item.error ? h('p', { className: `meta${item.status === 'failed' ? ' task-stale' : ''}`, textContent: item.error }) : null),
            canRetry ? h('button', { type: 'button', textContent: 'Ulangi', onclick: () => { taskQueue.retry(item.id, state.accounts.find((x) => x.id === item.accountId)?.alias); pumpTaskQueue(); } }) : null);
        })),
      ] : [h('p', { className: 'meta', textContent: 'Belum ada riwayat sinkronisasi.' })]),
    );
  }
}

async function refreshTasks(accounts) {
  taskQueue.enqueueAll(accounts);
  renderTasks();
  await pumpTaskQueue();
}

const tasksUi = { summary: () => taskQueue.summary() };

if ($('task-filter-status')) $('task-filter-status').onchange = (e) => { taskFilters.status = e.target.value; renderTasks(); };
if ($('task-filter-kind')) $('task-filter-kind').onchange = (e) => { taskFilters.kind = e.target.value; renderTasks(); };
if ($('task-filter-account')) $('task-filter-account').onchange = (e) => { taskFilters.accountId = e.target.value; renderTasks(); };
$('refresh-tasks').onclick = () => refreshTasks(state.accounts.filter((a) => a.logged_in));
$('open-tasks').onclick = () => {
  go('tugas');
  refreshTasks(state.accounts.filter((a) => a.logged_in && Date.now() - (a.tasks?.updated_at_ms ?? 0) > STALE_MS));
};
