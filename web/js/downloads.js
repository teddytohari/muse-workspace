// --- Manajer Unduhan ---

const DOWNLOAD_HISTORY_KEY = 'mw-downloads';
const DOWNLOAD_HISTORY_LIMIT = 50;
const DOWNLOAD_LABELS = {
  queued: 'Antre',
  downloading: 'Mengunduh',
  completed: 'Selesai',
  failed: 'Gagal',
  cancelled: 'Dibatalkan',
};

function dlProgressPercent(downloaded, total) {
  if (!Number.isFinite(total) || total < 0) return null;
  if (total === 0) return downloaded === 0 ? 100 : null;
  return Math.max(0, Math.min(100, Math.floor((Math.max(0, downloaded) / total) * 100)));
}

function dlFormatBytes(bytes) {
  if (!Number.isFinite(bytes) || bytes < 0) return '—';
  if (bytes < 1024) return `${bytes} B`;
  const units = ['KB', 'MB', 'GB'];
  let val = bytes / 1024;
  let i = 0;
  while (val >= 1024 && i < units.length - 1) { val /= 1024; i++; }
  return `${val >= 10 ? val.toFixed(0) : val.toFixed(1)} ${units[i]}`;
}

function dlSpeedAndEta(downloaded, total, elapsedMs) {
  if (!Number.isFinite(elapsedMs) || elapsedMs < 250 || downloaded <= 0) return { speed: 0, eta: null };
  const speed = Math.floor((downloaded * 1000) / elapsedMs);
  if (speed <= 0 || !Number.isFinite(total) || total <= downloaded) return { speed, eta: null };
  return { speed, eta: Math.ceil((total - downloaded) / speed) };
}

function dlFormatEta(seconds) {
  if (!Number.isFinite(seconds) || seconds < 0) return '';
  if (seconds < 60) return `${seconds} dtk`;
  const mins = Math.floor(seconds / 60);
  const rem = seconds % 60;
  return rem === 0 ? `${mins} mnt` : `${mins} mnt ${rem} dtk`;
}

function dlFormatTime(ms) {
  if (!Number.isFinite(ms) || ms <= 0) return '';
  return new Date(ms).toISOString().slice(0, 16).replace('T', ' ') + ' UTC';
}

const downloads = (() => {
  const controllers = new Map();
  let items = [];
  const load = () => {
    try {
      const raw = JSON.parse(localStorage.getItem(DOWNLOAD_HISTORY_KEY) || '[]');
      if (!Array.isArray(raw)) return [];
      return raw
        .filter((r) => r && ['completed', 'failed', 'cancelled'].includes(r.status) && typeof r.id === 'string')
        .slice(0, DOWNLOAD_HISTORY_LIMIT);
    } catch (_) {
      return [];
    }
  };
  const save = () => {
    try {
      const terminal = items.filter((r) => ['completed', 'failed', 'cancelled'].includes(r.status))
        .slice(0, DOWNLOAD_HISTORY_LIMIT);
      localStorage.setItem(DOWNLOAD_HISTORY_KEY, JSON.stringify(terminal.map((r) => ({
        id: r.id,
        fileName: r.fileName,
        bytesDownloaded: r.bytesDownloaded,
        totalBytes: r.totalBytes,
        status: r.status,
        createdAtMs: r.createdAtMs,
        updatedAtMs: r.updatedAtMs,
        error: r.error || '',
      }))));
    } catch (_) {}
  };
  const isTerminal = (s) => ['completed', 'failed', 'cancelled'].includes(s);
  const sort = () => {
    items.sort((a, b) => {
      const aa = isTerminal(a.status) ? 0 : 1;
      const bb = isTerminal(b.status) ? 0 : 1;
      return bb - aa || (b.updatedAtMs - a.updatedAtMs);
    });
  };
  const prune = () => {
    const active = items.filter((r) => !isTerminal(r.status));
    const terminal = items.filter((r) => isTerminal(r.status)).slice(0, DOWNLOAD_HISTORY_LIMIT);
    items = [...active, ...terminal];
  };
  const progressLine = (r) => {
    const parts = [];
    const pct = dlProgressPercent(r.bytesDownloaded, r.totalBytes);
    if (r.totalBytes >= 0) {
      parts.push(`${dlFormatBytes(r.bytesDownloaded)} / ${dlFormatBytes(r.totalBytes)}`);
      if (pct !== null) parts.push(`${pct}%`);
    } else if (r.bytesDownloaded > 0) {
      parts.push(dlFormatBytes(r.bytesDownloaded));
    }
    if (r.status === 'downloading' && r.speed > 0) {
      parts.push(`${dlFormatBytes(r.speed)}/dtk`);
      const eta = dlFormatEta(r.eta);
      if (eta) parts.push(`sisa ${eta}`);
    }
    return parts.join(' · ') || DOWNLOAD_LABELS[r.status] || r.status;
  };
  const render = () => {
    const list = $('downloads-list');
    if (!list) return;
    const clearBtn = $('downloads-clear');
    if (clearBtn) clearBtn.hidden = !items.some((r) => isTerminal(r.status));
    if (!items.length) {
      list.replaceChildren(h('li', { className: 'blank', textContent: 'Belum ada riwayat unduhan.' }));
      return;
    }
    list.replaceChildren(...items.map((r) => {
      const active = !isTerminal(r.status);
      const pct = dlProgressPercent(r.bytesDownloaded, r.totalBytes);
      const detail = active
        ? progressLine(r)
        : [r.bytesDownloaded > 0 || r.totalBytes === 0 ? dlFormatBytes(r.bytesDownloaded) : '', dlFormatTime(r.updatedAtMs)].filter(Boolean).join(' · ');
      return h('li', { className: 'dl-item' },
        h('div', { className: 'dl-head' },
          h('b', { textContent: r.fileName }),
          h('span', { className: `dl-status ${r.status}`, textContent: DOWNLOAD_LABELS[r.status] || r.status })),
        detail ? h('p', { className: 'meta', textContent: detail }) : null,
        active && pct !== null ? h('progress', { max: 100, value: pct }) : null,
        r.error ? h('p', { className: 'error', textContent: r.error }) : null,
        r.status === 'completed' ? h('p', { className: 'meta', textContent: 'Tersimpan melalui unduhan browser.' }) : null,
        h('div', { className: 'row' },
          active
            ? h('button', { type: 'button', textContent: 'Batal', onclick: () => api.cancel(r.id) })
            : h('button', { type: 'button', textContent: 'Hapus', onclick: () => api.remove(r.id) })));
    }));
  };
  const api = {
    start(fileName, totalBytes = -1) {
      const id = `dl-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`;
      const now = Date.now();
      const ctrl = new AbortController();
      controllers.set(id, ctrl);
      items.unshift({
        id,
        fileName: fileName || 'Unduhan Muse',
        bytesDownloaded: 0,
        totalBytes,
        speed: 0,
        eta: null,
        status: 'queued',
        createdAtMs: now,
        updatedAtMs: now,
        error: '',
      });
      sort();
      render();
      return { id, signal: ctrl.signal };
    },
    progress(id, downloaded, total = -1) {
      const r = items.find((x) => x.id === id);
      if (!r || isTerminal(r.status)) return;
      const now = Date.now();
      const resolvedTotal = total >= 0 ? total : r.totalBytes;
      const { speed, eta } = dlSpeedAndEta(downloaded, resolvedTotal, now - r.createdAtMs);
      Object.assign(r, { status: 'downloading', bytesDownloaded: Math.max(0, downloaded), totalBytes: resolvedTotal, speed, eta, updatedAtMs: now });
      render();
    },
    complete(id, bytes, fileName) {
      const r = items.find((x) => x.id === id);
      if (!r || isTerminal(r.status)) return false;
      const size = Math.max(0, Number.isFinite(bytes) ? bytes : r.bytesDownloaded);
      Object.assign(r, {
        fileName: fileName || r.fileName,
        bytesDownloaded: size,
        totalBytes: size,
        speed: 0,
        eta: 0,
        status: 'completed',
        updatedAtMs: Date.now(),
        error: '',
      });
      controllers.delete(id);
      sort();
      prune();
      save();
      render();
      return true;
    },
    recordCompleted(fileName, bytes) {
      const id = `dl-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`;
      const now = Date.now();
      const size = Math.max(0, Number.isFinite(bytes) ? bytes : 0);
      items.unshift({ id, fileName: fileName || 'Unduhan Muse', bytesDownloaded: size, totalBytes: size, speed: 0, eta: 0, status: 'completed', createdAtMs: now, updatedAtMs: now, error: '' });
      sort();
      prune();
      save();
      render();
    },
    fail(id, errorText) {
      const r = items.find((x) => x.id === id);
      if (!r || isTerminal(r.status)) return false;
      Object.assign(r, { status: 'failed', speed: 0, eta: null, updatedAtMs: Date.now(), error: errorText || 'Unduhan gagal.' });
      controllers.delete(id);
      sort();
      prune();
      save();
      render();
      return true;
    },
    cancel(id) {
      const r = items.find((x) => x.id === id);
      if (!r || isTerminal(r.status)) return false;
      Object.assign(r, { status: 'cancelled', speed: 0, eta: null, updatedAtMs: Date.now(), error: '' });
      const ctrl = controllers.get(id);
      controllers.delete(id);
      ctrl?.abort();
      sort();
      prune();
      save();
      render();
      return true;
    },
    remove(id) {
      const r = items.find((x) => x.id === id);
      if (!r || !isTerminal(r.status)) return;
      items = items.filter((x) => x.id !== id);
      save();
      render();
    },
    clear() {
      items = items.filter((x) => !isTerminal(x.status));
      save();
      render();
    },
    summary() {
      return {
        active: items.filter((r) => !isTerminal(r.status)).length,
        completed: items.filter((r) => r.status === 'completed').length,
        failed: items.filter((r) => r.status === 'failed').length,
        cancelled: items.filter((r) => r.status === 'cancelled').length,
      };
    },
    render,
  };
  items = load();
  sort();
  if ($('downloads-clear')) $('downloads-clear').onclick = () => api.clear();
  render();
  return api;
})();
