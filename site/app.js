// ShieldHero website: fills the Android download card from downloads.json (written when the site is published, from
// the actual release file: version, size, date and SHA-256) and lists recent releases.
// No analytics, no cookies, no third-party requests.
(function () {
  'use strict';
  const $ = (s, el) => (el || document).querySelector(s);
  const $$ = (s, el) => Array.from((el || document).querySelectorAll(s));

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

  function setPrimary(info) {
    const btn = $('#primaryDownload');
    if (!btn || !info) return;
    $('#primaryMeta').textContent = 'Version ' + info.version + (info.size ? ' · ' + size(info.size) : '') + ' · APK';
    if (info.file) { btn.href = info.file; btn.setAttribute('download', info.name || ''); }
  }

  function releases(list) {
    const box = $('#changelog');
    list = (list || []).filter((r) => r.platform === 'android');   // only the Android app is offered for now
    if (!box || !list.length) return;
    box.innerHTML = '';
    list.forEach((r) => {
      const row = document.createElement('div');
      row.className = 'release';
      const left = document.createElement('div');
      left.innerHTML = '<span class="pill green"></span>';
      left.firstChild.textContent = 'Android ' + r.version;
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

  setupCopy();
  const year = $('#year'); if (year) year.textContent = new Date().getFullYear();

  fetch('downloads.json', { cache: 'no-cache' })
    .then((r) => (r.ok ? r.json() : Promise.reject(new Error('HTTP ' + r.status))))
    .then((data) => {
      if (data.android) { fill('android', data.android); setPrimary(data.android); }
      if (data.installer) {   // shown only once an installer has been released
        fill('installer', data.installer);
        $$('[data-dl="installer"], .installer-only').forEach((el) => { el.hidden = false; });
      }
      releases(data.releases);
    })
    .catch(() => { /* keep the static text; the links still go to the latest file */ });
})();
