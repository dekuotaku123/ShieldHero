// ShieldHero settings.
//
// What is here only ever adds protection: blocked sites, blocked words, and
// extra layers that can be turned on but not off. Turning protection off, or
// loosening it, lives in the ShieldHero app behind its typed challenge.
//
// Sites and words that come from ShieldHero on this computer show as managed,
// with no way to remove them. A site or word added here can be taken back
// only for a few minutes after it was added, to fix a typo.
'use strict';
(() => {
  const api = globalThis.browser ?? globalThis.chrome;
  const $ = (id) => document.getElementById(id);

  const SETTINGS_KEY = 'pblocker_settings';
  const RECENT_KEY = 'shieldhero_recent_adds'; // { "<entry>": addedAtMs }
  const UNDO_MS = 10 * 60 * 1000;

  // The engine's defaults for the fields this page reads (background.js).
  const DEFAULTS = {
    customPatterns: [],
    customKeywordList: [],
    pageTextScan: true,
    safeSearchEnabled: true,
    unsafeSearchEnabled: true,
    facebookReelsEnabled: false,
    instagramReelsEnabled: false,
    aiImageBlocker: false,
    aiImageModelChosen: false,
    aiStrictness: 'balanced',
    aiTextBlocker: false,
    aiTextStrictness: 'balanced',
    gateways: [],
    searchSummaryEnabled: true,
    quickBlockButtons: true
  };
  const LEVELS = ['relaxed', 'balanced', 'strict'];
  const LEVEL_NAMES = { relaxed: 'Relaxed', balanced: 'Balanced', strict: 'Strict' };

  let settings = { ...DEFAULTS };
  let managed = { sites: new Set(), words: new Set() };
  let recent = {};

  // --- Storage ---------------------------------------------------------------

  async function readSettings() {
    try {
      const got = await api.storage.local.get([SETTINGS_KEY, RECENT_KEY]);
      settings = { ...DEFAULTS, ...(got[SETTINGS_KEY] || {}) };
      recent = (got[RECENT_KEY] && typeof got[RECENT_KEY] === 'object') ? got[RECENT_KEY] : {};
    } catch (_) {
      settings = { ...DEFAULTS };
      recent = {};
    }
  }

  // Read-modify-write against what is stored now, so a change made elsewhere
  // in the meantime is not lost.
  async function updateSettings(change) {
    const got = await api.storage.local.get(SETTINGS_KEY);
    const current = { ...DEFAULTS, ...(got[SETTINGS_KEY] || {}) };
    const next = change(current) || current;
    await api.storage.local.set({ [SETTINGS_KEY]: next });
    settings = next;
    return next;
  }

  async function setRecent(entry, value) {
    const got = await api.storage.local.get(RECENT_KEY);
    const next = { ...(got[RECENT_KEY] || {}) };
    if (value) next[entry] = value; else delete next[entry];
    // Forget anything past its undo window.
    for (const [k, t] of Object.entries(next)) {
      if (!(Number(t) > Date.now() - UNDO_MS)) delete next[k];
    }
    await api.storage.local.set({ [RECENT_KEY]: next });
    recent = next;
  }

  // --- ShieldHero state and managed lists ------------------------------------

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

  function listOf(...candidates) {
    const out = [];
    for (const c of candidates) {
      if (Array.isArray(c)) for (const v of c) if (typeof v === 'string' && v.trim()) out.push(v.trim().toLowerCase());
    }
    return out;
  }

  // The sites and words ShieldHero on this computer sends. Read from the state
  // answer when it carries them, and from the config the engine keeps.
  async function readManaged(state) {
    const sites = new Set();
    const words = new Set();
    const take = (obj) => {
      if (!obj || typeof obj !== 'object') return;
      listOf(obj.managedSites, obj.sites, obj.domains, obj.custom).forEach((s) => sites.add(normalizeSite(s) || s));
      listOf(obj.managedWords, obj.words, obj.keywords).forEach((w) => words.add(w));
    };
    take(state);
    if (state && state.config) take(state.config);
    try {
      const got = await api.storage.local.get(['shieldhero_managed', 'shieldhero_config', 'config']);
      take(got.shieldhero_managed);
      take(got.shieldhero_config);
      take(got.config);
    } catch (_) {}
    managed = { sites, words };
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

  function renderState(state) {
    const hero = $('hero');
    hero.classList.remove('wait');
    const off = !!state && state.active === false;
    hero.classList.toggle('off', off);
    $('state-title').textContent = off ? 'Off' : 'Protected';
    $('state-text').textContent = off
      ? 'Turned off in ShieldHero. Turn it back on in the ShieldHero app.'
      : 'Adult sites, searches and images are blocked in this browser.';
    const last = state && Number(state.lastHello);
    $('state-reached').textContent = last > 0
      ? `ShieldHero last reached ${ago(last)}`
      : (state ? 'Waiting to reach ShieldHero…' : '');
    if (state && typeof state.version === 'string' && state.version) $('version').textContent = 'v' + state.version;
  }

  // --- Entries ---------------------------------------------------------------

  function normalizeSite(raw) {
    const text = String(raw || '').trim().toLowerCase();
    if (!text) return null;
    const DV = globalThis.DomainValidate;
    if (DV && DV.parseSiteEntry) {
      const site = DV.parseSiteEntry(text);
      if (!site || !site.host) return null;
      const host = DV.validateDomain ? DV.validateDomain(site.host) : site.host;
      if (!host || host.indexOf('.') === -1) return null;
      return site.wholeSite ? host : host + site.path.replace(/\/\*?$/, '');
    }
    const stripped = text.replace(/^[a-z][a-z0-9+.-]*:\/\//, '').replace(/^\*\./, '').replace(/^www\./, '');
    const slash = stripped.indexOf('/');
    const host = slash >= 0 ? stripped.slice(0, slash) : stripped;
    if (!/^[a-z0-9-]+(\.[a-z0-9-]+)+$/.test(host)) return null;
    const path = slash >= 0 ? stripped.slice(slash).replace(/\/\*?$/, '') : '';
    return host + path;
  }

  function normalizeWord(raw) {
    const text = String(raw || '').trim().toLowerCase().split(/\s+/).join(' ');
    if (text.length < 2 || text.length > 100) return null;
    if (text.charAt(0) === '#' || text.charAt(0) === '!') return null;
    return text;
  }

  // Comments and blank lines in the stored lists are not entries.
  function liveEntries(list) {
    return (Array.isArray(list) ? list : [])
      .map((e) => String(e == null ? '' : e).trim())
      .filter((e) => e && e.charAt(0) !== '#' && e.charAt(0) !== '!');
  }

  function canUndo(entry) {
    const t = Number(recent[entry]);
    return t > Date.now() - UNDO_MS;
  }

  function entryRow(text, kind, onUndo) {
    const row = document.createElement('div');
    row.className = 'entry';
    const name = document.createElement('b');
    name.textContent = text;
    name.title = text;
    row.append(name);
    const chip = document.createElement('span');
    chip.className = 'sh-chip ' + (kind === 'managed' ? 'managed' : 'yours');
    chip.textContent = kind === 'managed' ? 'Managed by ShieldHero' : 'Added here';
    row.append(chip);
    if (onUndo) {
      const undo = document.createElement('button');
      undo.type = 'button';
      undo.className = 'btn';
      undo.textContent = 'Undo';
      undo.title = 'Just added by mistake? You can take it back for a few minutes.';
      undo.addEventListener('click', onUndo);
      row.append(undo);
    }
    return row;
  }

  function renderList({ listEl, countEl, own, managedSet, field, noun }) {
    listEl.replaceChildren();
    const managedList = [...managedSet].sort();
    const ownList = own.filter((e) => !managedSet.has(e.toLowerCase()));
    for (const e of managedList) listEl.append(entryRow(e, 'managed'));
    for (const e of ownList.slice().reverse()) {
      const undo = canUndo(e) ? async () => {
        await updateSettings((s) => ({ ...s, [field]: (Array.isArray(s[field]) ? s[field] : []).filter((x) => x !== e) }));
        await setRecent(e, null);
        render();
      } : null;
      listEl.append(entryRow(e, 'own', undo));
    }
    const total = managedList.length + ownList.length;
    if (!total) {
      const empty = document.createElement('div');
      empty.className = 'empty';
      empty.textContent = `No ${noun}s of your own yet. The built-in adult-site list always applies.`;
      listEl.append(empty);
    }
    countEl.textContent = total
      ? `${total} ${noun}${total === 1 ? '' : 's'}` + (managedList.length ? ` · ${managedList.length} from ShieldHero` : '')
      : '';
  }

  function renderLists() {
    renderList({
      listEl: $('site-list'), countEl: $('site-count'),
      own: liveEntries(settings.customPatterns), managedSet: managed.sites,
      field: 'customPatterns', noun: 'site'
    });
    renderList({
      listEl: $('word-list'), countEl: $('word-count'),
      own: liveEntries(settings.customKeywordList), managedSet: managed.words,
      field: 'customKeywordList', noun: 'word'
    });
  }

  function say(el, text, isError) {
    el.textContent = text;
    el.classList.toggle('err', !!isError);
  }

  async function addEntry({ input, msg, normalize, field, managedSet, invalid }) {
    const entry = normalize(input.value);
    if (!entry) { say(msg, invalid, true); return; }
    if (managedSet.has(entry)) { say(msg, `${entry} is already blocked by ShieldHero.`, false); input.value = ''; return; }
    let added = false;
    await updateSettings((s) => {
      const list = Array.isArray(s[field]) ? s[field].slice() : [];
      if (list.some((x) => String(x).trim().toLowerCase() === entry)) return s;
      list.push(entry);
      added = true;
      return { ...s, [field]: list };
    });
    if (added) {
      await setRecent(entry, Date.now());
      say(msg, `Blocked ${entry}.`, false);
    } else {
      say(msg, `${entry} is already on your list.`, false);
    }
    input.value = '';
    render();
  }

  $('site-form').addEventListener('submit', (e) => {
    e.preventDefault();
    addEntry({
      input: $('site-input'), msg: $('site-msg'), normalize: normalizeSite,
      field: 'customPatterns', managedSet: managed.sites,
      invalid: 'That doesn’t look like a site. Try something like example.com.'
    }).catch(() => say($('site-msg'), 'Couldn’t save that. Try again.', true));
  });
  $('word-form').addEventListener('submit', (e) => {
    e.preventDefault();
    addEntry({
      input: $('word-input'), msg: $('word-msg'), normalize: normalizeWord,
      field: 'customKeywordList', managedSet: managed.words,
      invalid: 'Type a word or phrase of at least two letters.'
    }).catch(() => say($('word-msg'), 'Couldn’t save that. Try again.', true));
  });

  // --- One-way switches ------------------------------------------------------

  function switchEl(checked, locked, onTurnOn, label) {
    const wrap = document.createElement('label');
    wrap.className = 'switch';
    const input = document.createElement('input');
    input.type = 'checkbox';
    input.className = 'switch-input';
    input.setAttribute('role', 'switch');
    input.setAttribute('aria-label', label);
    input.checked = checked;
    input.disabled = locked;
    if (locked) input.style.cursor = 'default';
    const track = document.createElement('span');
    track.className = 'switch-track';
    if (locked) track.style.opacity = '1';
    const thumb = document.createElement('span');
    thumb.className = 'switch-thumb';
    track.append(thumb);
    wrap.append(input, track);
    input.addEventListener('change', async () => {
      if (!input.checked) { input.checked = checked; return; }
      input.disabled = true;
      try { await onTurnOn(); } catch (_) { input.checked = false; input.disabled = false; return; }
      render();
    });
    return wrap;
  }

  function toggleRow({ name, desc, on, oneWay = true, onChange, extra }) {
    const row = document.createElement('div');
    row.className = 'toggle';
    const text = document.createElement('div');
    text.className = 'text';
    const n = document.createElement('div');
    n.className = 'name';
    n.textContent = name;
    const d = document.createElement('div');
    d.className = 'desc';
    d.textContent = desc;
    text.append(n, d);
    if (extra) text.append(extra);
    row.append(text);
    if (oneWay && on) {
      const locked = document.createElement('span');
      locked.className = 'locked';
      locked.textContent = 'On';
      row.append(locked, switchEl(true, true, () => {}, name));
    } else if (oneWay) {
      row.append(switchEl(false, false, () => onChange(true), name));
    } else {
      // Two-way, for what only changes how a page looks.
      const wrap = switchEl(on, false, () => onChange(true), name);
      const input = wrap.querySelector('input');
      input.replaceWith(input.cloneNode(true));
      const fresh = wrap.querySelector('input');
      fresh.checked = on;
      fresh.addEventListener('change', async () => {
        fresh.disabled = true;
        try { await onChange(fresh.checked); } catch (_) { fresh.checked = on; }
        render();
      });
      row.append(wrap);
    }
    return row;
  }

  // Strictness can go up, never down.
  function levelPicker(field) {
    const box = document.createElement('div');
    box.className = 'levels';
    box.style.marginTop = '10px';
    const current = LEVELS.includes(settings[field]) ? settings[field] : 'balanced';
    const at = LEVELS.indexOf(current);
    LEVELS.forEach((lvl, i) => {
      const b = document.createElement('button');
      b.type = 'button';
      b.className = 'btn';
      b.textContent = LEVEL_NAMES[lvl];
      if (i === at) { b.style.background = 'var(--yellow)'; b.setAttribute('aria-pressed', 'true'); }
      if (i < at) { b.disabled = true; b.title = 'Strictness can only be raised here.'; }
      if (i > at) {
        b.addEventListener('click', async () => {
          await updateSettings((s) => ({ ...s, [field]: lvl }));
          render();
        });
      }
      box.append(b);
    });
    return box;
  }

  const set = (patch) => updateSettings((s) => ({ ...s, ...patch }));

  function renderExtra() {
    const list = $('extra-list');
    list.replaceChildren(
      toggleRow({
        name: 'SafeSearch everywhere',
        desc: 'Google, Bing, DuckDuckGo and YouTube searches run with SafeSearch on.',
        on: settings.safeSearchEnabled !== false,
        onChange: () => set({ safeSearchEnabled: true })
      }),
      toggleRow({
        name: 'Block search engines without SafeSearch',
        desc: 'Search engines that SafeSearch can’t reach are blocked.',
        on: settings.unsafeSearchEnabled !== false,
        onChange: () => set({ unsafeSearchEnabled: true })
      }),
      toggleRow({
        name: 'Read page text',
        desc: 'A page whose title or words are explicit is closed as soon as it is read.',
        on: settings.pageTextScan !== false,
        onChange: () => set({ pageTextScan: true })
      }),
      toggleRow({
        name: 'AI image blocker',
        desc: 'Hides explicit pictures on any site, judged on this computer. Turned on here, it uses the model built into the extension, so nothing is downloaded.',
        on: settings.aiImageBlocker === true,
        onChange: () => set(settings.aiImageModelChosen
          ? { aiImageBlocker: true }
          : { aiImageBlocker: true, aiImageModel: 'nsfwjs', aiImageModelChosen: true }),
        extra: settings.aiImageBlocker === true ? levelPicker('aiStrictness') : null
      }),
      toggleRow({
        name: 'AI text blocker',
        desc: 'An on-device model reads pages and blocks the ones that are adult. Nothing is sent anywhere.',
        on: settings.aiTextBlocker === true,
        onChange: () => set({ aiTextBlocker: true }),
        extra: settings.aiTextBlocker === true ? levelPicker('aiTextStrictness') : null
      }),
      toggleRow({
        name: 'Block Facebook Reels',
        desc: 'Reels on Facebook are blocked.',
        on: settings.facebookReelsEnabled === true,
        onChange: () => set({ facebookReelsEnabled: true })
      }),
      toggleRow({
        name: 'Block Instagram Reels',
        desc: 'Reels on Instagram are blocked.',
        on: settings.instagramReelsEnabled === true,
        onChange: () => set({ instagramReelsEnabled: true })
      })
    );
  }

  function renderGateways() {
    const list = $('gateway-list');
    const G = globalThis.Gateways;
    const builtIn = G && Array.isArray(G.BUILT_IN) ? G.BUILT_IN : [];
    const on = new Set(Array.isArray(settings.gateways) ? settings.gateways : []);
    if (!builtIn.length) {
      list.textContent = 'Not available in this build.';
      return;
    }
    list.replaceChildren(...builtIn.map((g) => toggleRow({
      name: g.name,
      desc: g.where,
      on: on.has(g.id),
      onChange: () => updateSettings((s) => {
        const ids = new Set(Array.isArray(s.gateways) ? s.gateways : []);
        ids.add(g.id);
        return { ...s, gateways: [...ids] };
      })
    })));
  }

  function renderSearch() {
    $('search-list').replaceChildren(
      toggleRow({
        name: 'Count hidden results',
        desc: 'A line on search pages says how many results were hidden.',
        on: settings.searchSummaryEnabled !== false,
        oneWay: false,
        onChange: (v) => set({ searchSummaryEnabled: !!v })
      }),
      toggleRow({
        name: 'Block buttons in search results',
        desc: 'A Block button beside each result’s address, to block that site in one click.',
        on: settings.quickBlockButtons !== false,
        oneWay: false,
        onChange: (v) => set({ quickBlockButtons: !!v })
      })
    );
  }

  function render() {
    renderLists();
    renderExtra();
    renderGateways();
    renderSearch();
  }

  // --- Start -----------------------------------------------------------------

  async function start() {
    try {
      const v = api.runtime.getManifest().version;
      $('version').textContent = 'v' + v;
      $('about-version').textContent = 'v' + v;
    } catch (_) {}
    await readSettings();
    await readManaged(null);
    render();
    const state = await getState();
    renderState(state);
    if (state) { await readManaged(state); renderLists(); }

    try {
      api.storage.onChanged.addListener(async (changes, area) => {
        if (area !== 'local') return;
        if (changes[SETTINGS_KEY] || changes[RECENT_KEY]) { await readSettings(); render(); }
        if (changes.shieldhero_managed || changes.shieldhero_config || changes.config) {
          await readManaged(state); renderLists();
        }
      });
    } catch (_) {}
    // Undo buttons expire; the state line ages.
    setInterval(() => {
      renderLists();
      getState().then(renderState);
    }, 30000);
  }

  start().catch((e) => console.warn('ShieldHero settings failed to load', e));
})();
