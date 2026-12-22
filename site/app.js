// ShieldHero website: fills the download cards from downloads.json (written when the site is published, from the
// actual release files: version, size, date and SHA-256), picks the visitor's platform, runs the tabs.
// No analytics, no cookies, no third-party requests.
(function () {
  'use strict';
  const $ = (s, el) => (el || document).querySelector(s);
  const $$ = (s, el) => Array.from((el || document).querySelectorAll(s));

  const NAMES = { windows: 'Windows', android: 'Android', linux: 'Linux' };

  function detect() {
    const ua = navigator.userAgent || '';
    if (/Android/i.test(ua)) return 'android';
    if (/Windows/i.test(ua)) return 'windows';
    if (/Linux|X11|CrOS/i.test(ua)) return 'linux';
    return 'windows';
  }

  function size(bytes) {
    if (!bytes) return '';
    return bytes >= 1048576 ? (bytes / 1048576).toFixed(1) + ' MB' : Math.round(bytes / 1024) + ' KB';
  }

  function date(iso) {
    if (!iso) return '';
    const d = new Date(iso);
    return isNaN(d) ? iso : d.toLocaleDateString(undefined, { day: 'numeric', month: 'long', year: 'numeric' });
  }

  function toast(msg) {
    let t = $('.toast');
    if (!t) { t = document.createElement('div'); t.className = 'toast'; t.setAttribute('role', 'status'); document.body.appendChild(t); }
    t.textContent = msg;
    t.classList.add('show');
    clearTimeout(toast.timer);
    toast.timer = setTimeout(() => t.classList.remove('show'), 1800);
  }

  // ---- tabs ----
  function selectTab(name, focus) {
    $$('.tabs [role="tab"]').forEach((b) => {
      const on = b.dataset.tab === name;
      b.setAttribute('aria-selected', on ? 'true' : 'false');
      b.tabIndex = on ? 0 : -1;
      if (on && focus) b.focus();
    });
    $$('.tabpanel').forEach((p) => p.classList.toggle('active', p.id === 'panel-' + name));
    $$('[data-perm]').forEach((t) => { t.hidden = t.dataset.perm !== name; });
  }

  function setupTabs() {
    $$('.tabs').forEach((list) => {
      const tabs = $$('[role="tab"]', list);
      tabs.forEach((b, i) => {
        b.addEventListener('click', () => selectTab(b.dataset.tab));
        b.addEventListener('keydown', (e) => {
          if (e.key !== 'ArrowRight' && e.key !== 'ArrowLeft') return;
          const next = tabs[(i + (e.key === 'ArrowRight' ? 1 : tabs.length - 1)) % tabs.length];
          selectTab(next.dataset.tab, false);
          next.focus();
        });
      });
    });
    $$('[data-goto]').forEach((a) => a.addEventListener('click', () => selectTab(a.dataset.goto)));
  }

  // ---- downloads ----
  function fill(platform, info) {
    $$('[data-dl="' + platform + '"]').forEach((card) => {
      const set = (sel, text) => { const el = $(sel, card); if (el && text) el.textContent = text; };
      set('.v-version', info.version);
      set('.v-size', size(info.size));
      set('.v-date', date(info.date));
      set('.v-file', info.name);
      const hash = $('.v-hash', card);
      if (hash && info.sha256) hash.textContent = info.sha256;
      const a = $('a.v-link', card);
      if (a && info.file) { a.href = info.file; a.setAttribute('download', info.name || ''); }
    });
  }

  function setPrimary(platform, data) {
    const btn = $('#primaryDownload');
    if (!btn) return;
    const info = data && data[platform];
    $('#primaryLabel').textContent = 'Download for ' + NAMES[platform];
    $('#primaryMeta').textContent = info ? ('Version ' + info.version + (info.size ? ' · ' + size(info.size) : '')) : 'Free · no account';
    btn.href = info && info.file ? info.file : '#download';
    if (info && info.file) btn.setAttribute('download', info.name || ''); else btn.removeAttribute('download');
    btn.dataset.goto = platform;
    $$('.hero .alt [data-goto]').forEach((a) => { a.hidden = a.dataset.goto === platform; });
  }

  function releases(list) {
    const box = $('#changelog');
    if (!box || !list || !list.length) return;
    box.innerHTML = '';
    list.forEach((r) => {
      const row = document.createElement('div');
      row.className = 'release';
      const left = document.createElement('div');
      left.innerHTML = '<span class="pill ' + (r.platform === 'windows' ? 'blue' : r.platform === 'linux' ? 'yellow' : 'green') + '"></span>';
      left.firstChild.textContent = NAMES[r.platform] + ' ' + r.version;
      const right = document.createElement('div');
      const h = document.createElement('b');
      h.textContent = r.title;
      const d = document.createElement('div');
      d.className = 'muted';
      d.textContent = date(r.date);
      right.append(h, d);
      row.append(left, right);
      box.appendChild(row);
    });
  }

  function setupCopy() {
    document.addEventListener('click', (e) => {
      const b = e.target.closest('.copy');
      if (!b) return;
      const text = $(b.dataset.copy ? b.dataset.copy : '.v-hash', b.closest('[data-dl]') || document);
      const value = b.dataset.text || (text && text.textContent.trim());
      if (!value || value === '…') return;
      (navigator.clipboard ? navigator.clipboard.writeText(value) : Promise.reject()).then(
        () => toast('Copied'),
        () => toast('Select and copy it by hand'));
    });
  }

  const platform = detect();
  setupTabs();
  setupCopy();
  selectTab(platform);
  setPrimary(platform, null);
  const year = $('#year'); if (year) year.textContent = new Date().getFullYear();

  fetch('downloads.json', { cache: 'no-cache' })
    .then((r) => (r.ok ? r.json() : Promise.reject(new Error('HTTP ' + r.status))))
    .then((data) => {
      ['android', 'windows', 'linux'].forEach((p) => { if (data[p]) fill(p, data[p]); });
      setPrimary(platform, data);
      releases(data.releases);
    })
    .catch(() => { /* keep the static text; the links still go to the latest files */ });
})();
