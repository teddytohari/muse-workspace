// --- Pusat Diagnostik ---

function diagRedact(raw) {
  return String(raw || '')
    .replace(/https?:\/\/\S+/gi, '[url-disamarkan]')
    .replace(/\bBearer\s+[A-Za-z0-9._\-+/=]+/gi, 'Bearer [disamarkan]')
    .replace(/\b(cookie|set-cookie|token|access_token|refresh_token|session|sessionid|authorization|password|passphrase|sandi|secret|api[-_]?key|private[-_]?key|preshared[-_]?key|x-api-key)\s*[:=]\s*(?:"[^"]*"|'[^']*'|[^\s,;]+)/gi, '$1=[disamarkan]')
    .replace(/[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}/g, '[email-disamarkan]')
    .replace(/\b(?:\d{1,3}\.){3}\d{1,3}\b/g, '[ip-disamarkan]')
    .replace(/\b[A-Za-z0-9_\-=.+/]{40,}\b/g, '[disamarkan]');
}

function diagFormatTime(ms) {
  if (!Number.isFinite(ms) || ms <= 0) return '—';
  return new Date(ms).toISOString().slice(0, 19).replace('T', ' ') + ' UTC';
}

function buildWindowsDiagnosticCategories(data, dlSummary, online, jsHeap, taskSummary) {
  const appRows = [
    ['Versi aplikasi', data.app_version || 'tidak diketahui'],
    ['Platform', `${data.os || '?'} / ${data.arch || '?'}`],
    ['Status layanan lokal', 'Terhubung'],
  ];
  const acc = data.accounts || {};
  const accRows = [
    ['Jumlah akun', String(acc.total ?? 0)],
    ['Masuk (logged in)', String(acc.logged_in ?? 0)],
    ['Perlu masuk', String(acc.needs_login ?? 0)],
    ['Belum diketahui', String(acc.unknown ?? 0)],
    ['Grup / Skills / Prompt', `${acc.groups ?? 0} / ${acc.skills ?? 0} / ${acc.prompts ?? 0}`],
    ['Perangkat terhubung', String(acc.devices ?? 0)],
    ['Privasi', 'Cookie dan token sesi tidak dibaca atau ditampilkan'],
  ];
  const resRows = [
    ['Heap JS browser', jsHeap ? `${dlFormatBytes(jsHeap.used)} / ${dlFormatBytes(jsHeap.limit)}` : 'Tidak tersedia di browser ini'],
    ['RAM perangkat / WebView2 aktif', 'Tidak diekspos oleh host saat ini'],
  ];
  const net = data.network || {};
  const netRows = [
    ['Konektivitas browser', online ? 'Terhubung' : 'Luring (offline)'],
    ['VPN global aktif', net.vpn_enabled ? 'Ya' : 'Tidak'],
    ['Jenis jaringan', net.kind === 'wireguard' ? 'WireGuard' : 'Proxy'],
    ['Konfigurasi tersimpan', net.configured ? 'Ya' : 'Tidak'],
    ['Komponen VPN terpasang', net.installed ? 'Ya' : 'Tidak'],
    ['Override VPN per akun', String(net.account_vpn_overrides ?? 0)],
    ['Privasi jaringan', 'Alamat IP, proxy, dan endpoint tidak disertakan'],
  ];
  const dlRows = [
    ['Unduhan aktif', String(dlSummary.active)],
    ['Selesai', String(dlSummary.completed)],
    ['Gagal', String(dlSummary.failed)],
    ['Dibatalkan', String(dlSummary.cancelled)],
    ['File sementara lokal', 'Dikelola langsung oleh browser'],
  ];
  const tHost = data.tasks || {};
  const tSync = taskSummary || { active: 0, queued: 0, paused: 0, failed: 0 };
  const tRows = [
    ['Tugas terjadwal aktif', String(tHost.scheduled_active ?? 0)],
    ['Tugas terjadwal dijeda', String(tHost.scheduled_paused ?? 0)],
    ['Akun dengan cache tugas', String(tHost.accounts_with_tasks ?? 0)],
    ['Akun tugas usang / belum dibaca', String(tHost.accounts_stale ?? 0)],
    ['Sinkronisasi berjalan', String(tSync.active ?? 0)],
    ['Sinkronisasi antre', String(tSync.queued ?? 0)],
    ['Sinkronisasi dijeda', String(tSync.paused ?? 0)],
    ['Sinkronisasi gagal (riwayat)', String(tSync.failed ?? 0)],
    ['Privasi tugas', 'Judul tugas, prompt, dan pesan tidak disertakan'],
  ];
  return [
    {
      title: 'Aplikasi & Host',
      level: 'ok',
      label: 'Sehat',
      summary: `v${data.app_version || '?'} · ${data.os || '?'}/${data.arch || '?'}`,
      rows: appRows,
    },
    {
      title: 'Akun & Sesi',
      level: (acc.needs_login ?? 0) > 0 ? 'warn' : 'ok',
      label: (acc.needs_login ?? 0) > 0 ? 'Perhatian' : 'Sehat',
      summary: `${acc.total ?? 0} akun · ${acc.logged_in ?? 0} aktif`,
      rows: accRows,
    },
    {
      title: 'Resource',
      level: 'info',
      label: jsHeap ? 'Info' : 'Tidak tersedia',
      summary: jsHeap ? `Heap JS ${dlFormatBytes(jsHeap.used)}` : 'Pengukuran OS belum tersedia',
      rows: resRows,
    },
    {
      title: 'Jaringan & VPN',
      level: !online || (net.vpn_enabled && !net.installed) ? 'warn' : 'ok',
      label: !online || (net.vpn_enabled && !net.installed) ? 'Perhatian' : 'Sehat',
      summary: `${online ? 'Terhubung' : 'Luring'} · VPN ${net.vpn_enabled ? 'aktif' : 'mati'}`,
      rows: netRows,
    },
    {
      title: 'Unduhan',
      level: dlSummary.failed > 0 ? 'warn' : 'ok',
      label: dlSummary.failed > 0 ? 'Perhatian' : 'Sehat',
      summary: `${dlSummary.active} aktif · ${dlSummary.completed} selesai · ${dlSummary.failed} gagal`,
      rows: dlRows,
    },
    {
      title: 'Tugas & Penjadwal',
      level: (tSync.failed ?? 0) > 0 ? 'warn' : 'ok',
      label: (tSync.failed ?? 0) > 0 ? 'Perhatian' : 'Sehat',
      summary: `${tHost.scheduled_active ?? 0} aktif · ${(tSync.queued ?? 0) + (tSync.active ?? 0)} antre · ${tSync.failed ?? 0} gagal`,
      rows: tRows,
    },
  ];
}

function formatWindowsDiagnosticReport(categories, timestampMs) {
  const overall = categories.some((c) => c.level === 'warn') ? 'Perhatian' : 'Sehat';
  const lines = [
    'Laporan Diagnostik Muse Workspace (Windows/Web)',
    `Waktu laporan: ${diagFormatTime(timestampMs)}`,
    `Status keseluruhan: ${overall}`,
    'Catatan: Tanpa cookie, token, API key, kata sandi, IP, URL, atau isi pesan.',
  ];
  for (const cat of categories) {
    lines.push('', `[${cat.title}] — ${cat.label}`);
    for (const [k, v] of cat.rows) lines.push(`- ${k}: ${v}`);
  }
  return diagRedact(lines.join('\n') + '\n');
}

const diagnosticsUi = (() => {
  let lastData = null;
  let lastCategories = [];
  const downloadSummary = () => {
    try {
      const list = typeof downloads?.summary === 'function' ? downloads.summary() : null;
      if (list) return list;
      const raw = JSON.parse(localStorage.getItem('mw-downloads') || '[]');
      const items = Array.isArray(raw) ? raw : [];
      return {
        active: 0,
        completed: items.filter((x) => x.status === 'completed').length,
        failed: items.filter((x) => x.status === 'failed').length,
        cancelled: items.filter((x) => x.status === 'cancelled').length,
      };
    } catch (_) {
      return { active: 0, completed: 0, failed: 0, cancelled: 0 };
    }
  };
  const render = (data, errText) => {
    const box = $('diagnostics-body');
    const summaryEl = $('diagnostics-summary');
    const copyBtn = $('diagnostics-copy');
    if (!box) return;
    if (errText) {
      if (summaryEl) summaryEl.textContent = errText;
      if (copyBtn) copyBtn.disabled = true;
      box.replaceChildren();
      return;
    }
    const mem = globalThis.performance?.memory;
    const jsHeap = mem && Number.isFinite(mem.usedJSHeapSize) && Number.isFinite(mem.jsHeapSizeLimit)
      ? { used: mem.usedJSHeapSize, limit: mem.jsHeapSizeLimit }
      : null;
    const taskSummary = (() => {
      try {
        if (typeof tasksUi?.summary === 'function') return tasksUi.summary();
      } catch (_) {}
      return { active: 0, queued: 0, paused: 0, completed: 0, failed: 0, cancelled: 0 };
    })();
    const cats = buildWindowsDiagnosticCategories(data, downloadSummary(), navigator.onLine !== false, jsHeap, taskSummary);
    lastData = data;
    lastCategories = cats;
    const overall = cats.some((c) => c.level === 'warn') ? 'Perhatian' : 'Sehat';
    if (summaryEl) summaryEl.textContent = `Status: ${overall} · ${diagFormatTime(data.timestamp_ms)}`;
    if (copyBtn) copyBtn.disabled = false;
    box.replaceChildren(...cats.map((cat) => h('details', { className: 'diag-cat' },
      h('summary', {},
        h('b', { textContent: cat.title }),
        h('span', { className: 'meta', textContent: cat.summary }),
        h('span', { className: `diag-level ${cat.level}`, textContent: cat.label })),
      h('dl', { className: 'diag-rows' },
        ...cat.rows.flatMap(([k, v]) => [h('dt', { textContent: k }), h('dd', { textContent: v })])))));
  };
  const refresh = async () => {
    const summaryEl = $('diagnostics-summary');
    if (summaryEl) summaryEl.textContent = 'Memuat diagnostik…';
    try {
      const data = await api('GET', '/diagnostics');
      render(data, '');
    } catch (_) {
      render(null, 'Gagal memuat data diagnostik dari host.');
    }
  };
  if ($('diagnostics-refresh')) $('diagnostics-refresh').onclick = refresh;
  document.querySelector('[data-tab="pengaturan"]')?.addEventListener('click', refresh);
  if ($('diagnostics-copy')) $('diagnostics-copy').onclick = async () => {
    if (!lastData) return;
    const report = formatWindowsDiagnosticReport(lastCategories, lastData.timestamp_ms);
    const ok = await navigator.clipboard?.writeText(report).then(() => true, () => false);
    toast(ok ? 'Laporan diagnostik disalin.' : 'Gagal menyalin laporan diagnostik.');
  };
  return { refresh };
})();
