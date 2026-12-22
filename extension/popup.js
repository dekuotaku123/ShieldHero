// ShieldHero popup: whether protection is on, what has been blocked, and a
// quick way to block the site in front of you. Nothing here turns protection
// off: that lives in the ShieldHero app, behind its typed challenge.
'use strict';
(() => {
  const api = globalThis.browser ?? globalThis.chrome;
  const $ = (id) => document.getElementById(id);

  const SETTINGS_KEY = 'pblocker_settings';
  const STATS_KEY = 'pblocker_stats';
  const DAILY_KEY = 'pblocker_daily_stats';
  const STREAK_KEY = 'pblocker_streak_start';
  const RECENT_KEY = 'shieldhero_recent_adds'; // { "<entry>": addedAtMs }, for the settings page's undo

  const DAY = 24 * 60 * 60 * 1000;

  function formatCount(n) {
    n = Number(n) || 0;
    if (n >= 1e6) return (n / 1e6).toFixed(n >= 1e7 ? 0 : 1).replace(/\.0$/, '') + 'M';
    if (n >= 1e4) return (n / 1e3).toFixed(n >= 1e5 ? 0 : 1).replace(/\.0$/, '') + 'k';
    return n.toLocaleString();
  }

  function ago(ms) {
    const s = Math.max(0, Math.round((Date.now() - ms) / 1000));
    if (s < 10) return 'just now';
    if (s < 60) return `${s} s ago`;
    const m = Math.round(s / 60);
    if (m < 60) return `${m} min ago`;
    const h = Math.round(m / 60);
    if (h < 24) return `${h} h ago`;
    return new Date(ms).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' });
  }

  // { active, managed, lastHello, version } from the background, or null when
  // nothing answers in time.
  function getState() {
    return new Promise((resolve) => {
      const timer = setTimeout(() => resolve(null), 1500);
      try {
        Promise.resolve(api.runtime.sendMessage({ type: 'shieldhero:getState' }))
          .then((r) => { clearTimeout(timer); resolve(r && typeof r === 'object' ? r : null); })
          .catch(() => { clearTimeout(timer); resolve(null); });
      } catch (_) {
        clearTimeout(timer);
        resolve(null);
      }
    });
  }

  function renderState(state) {
    const hero = $('hero');
    hero.classList.remove('wait');
    // No answer: the engine blocks anyway, so say so.
    const off = !!state && state.active === false;
    hero.classList.toggle('off', off);
    if (off) {
      $('state-title').textContent = 'Off';
      $('state-text').textContent = 'Turned off in ShieldHero. Turn it back on in the ShieldHero app.';
    } else {
      $('state-title').textContent = 'Protected';
      $('state-text').textContent = 'Adult sites, searches and images are blocked in this browser.';
    }
    const last = state && Number(state.lastHello);
    $('state-reached').textContent = last > 0
      ? `ShieldHero last reached ${ago(last)}`
      : (state ? 'Waiting to reach ShieldHero…' : '');
    if (state && typeof state.version === 'string' && state.version) {
      $('version').textContent = 'v' + state.version;
    }
  }

  async function renderStats() {
    let store = {};
    try { store = await api.storage.local.get([STATS_KEY, DAILY_KEY, STREAK_KEY]); } catch (_) {}
    const stats = store[STATS_KEY] || {};
    const daily = store[DAILY_KEY] || {};
    const today = daily.date === new Date().toDateString() ? daily.blockedToday : 0;
    $('today').textContent = formatCount(today);
    $('total').textContent = formatCount(stats.blockedCount);
    const start = store[STREAK_KEY];
    $('days').textContent = typeof start === 'number' && start > 0
      ? formatCount(Math.max(0, Math.floor((Date.now() - start) / DAY)))
      : '–';
  }

  // --- Block this site -------------------------------------------------------

  let currentTab = null;
  let currentHost = '';

  function hostOf(url) {
    try {
      const u = new URL(url);
      if (u.protocol !== 'http:' && u.protocol !== 'https:') return '';
      const validate = globalThis.DomainValidate && globalThis.DomainValidate.validateDomain;
      const host = validate ? validate(u.hostname) : u.hostname.replace(/^www\./, '').toLowerCase();
      return host && host.includes('.') ? host : '';
    } catch (_) {
      return '';
    }
  }

  async function prepareBlockButton() {
    const button = $('block-site');
    try {
      const [tab] = await api.tabs.query({ active: true, currentWindow: true });
      currentTab = tab || null;
      currentHost = tab && tab.url ? hostOf(tab.url) : '';
    } catch (_) {
      currentHost = '';
    }
    if (currentHost) {
      button.textContent = `Block ${currentHost}`;
      button.disabled = false;
    } else {
      button.textContent = 'Block this site';
      button.disabled = true;
      $('block-msg').textContent = 'Open a website to block it from here.';
    }
  }

  async function rememberAdded(entry) {
    try {
      const got = await api.storage.local.get(RECENT_KEY);
      const recent = { ...(got[RECENT_KEY] || {}) };
      recent[entry] = Date.now();
      await api.storage.local.set({ [RECENT_KEY]: recent });
    } catch (_) {}
  }

  // The background's own quick block first (it also checks the safe list);
  // writing the setting directly only if it does not answer.
  async function blockHost(host) {
    try {
      const reply = await api.runtime.sendMessage({ type: 'quick_block_site', host });
      if (reply && typeof reply === 'object') return reply;
    } catch (_) {}
    const got = await api.storage.local.get(SETTINGS_KEY);
    const settings = got[SETTINGS_KEY] || {};
    const patterns = Array.isArray(settings.customPatterns) ? settings.customPatterns.slice() : [];
    if (patterns.includes(host)) return { ok: true, host, already: true };
    patterns.push(host);
    await api.storage.local.set({ [SETTINGS_KEY]: { ...settings, customPatterns: patterns } });
    return { ok: true, host };
  }

  $('block-site').addEventListener('click', async () => {
    if (!currentHost) return;
    const button = $('block-site');
    const msg = $('block-msg');
    button.disabled = true;
    try {
      const reply = await blockHost(currentHost);
      if (reply.ok && reply.already) {
        msg.textContent = `${currentHost} is already blocked.`;
      } else if (reply.ok) {
        await rememberAdded(currentHost);
        msg.textContent = `Blocked ${currentHost}.`;
        button.textContent = 'Blocked';
        if (currentTab && typeof currentTab.id === 'number') {
          setTimeout(() => { try { api.tabs.reload(currentTab.id); } catch (_) {} }, 400);
        }
        return;
      } else if (reply.reason === 'whitelisted') {
        msg.textContent = 'This site is on the safe list, so it can’t be blocked here.';
      } else {
        msg.textContent = 'That address can’t be blocked.';
      }
    } catch (_) {
      msg.textContent = 'Something went wrong. Try again from Settings.';
    }
    button.disabled = false;
  });

  // Links open in a tab and close the popup.
  document.querySelectorAll('a.btn[href]').forEach((a) => {
    a.addEventListener('click', (e) => {
      e.preventDefault();
      const url = api.runtime.getURL(a.getAttribute('href'));
      Promise.resolve(api.tabs.create({ url })).finally(() => window.close());
    });
  });

  try { $('version').textContent = 'v' + api.runtime.getManifest().version; } catch (_) {}
  renderStats();
  prepareBlockButton();
  getState().then(renderState);
  try {
    api.storage.onChanged.addListener((changes, area) => {
      if (area === 'local' && (changes[STATS_KEY] || changes[DAILY_KEY])) renderStats();
    });
  } catch (_) {}
})();
