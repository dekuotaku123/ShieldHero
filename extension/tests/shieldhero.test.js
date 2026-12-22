// shared/shieldhero.js: config, managed settings, enforcement and the hello client.
'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const SH = require('../shared/shieldhero.js');
const Gateways = require('../shared/gateways.js');

function memoryStorage(initial = {}) {
  const data = JSON.parse(JSON.stringify(initial));
  return {
    data,
    async get(keys) { const out = {}; for (const k of [].concat(keys)) if (data[k] !== undefined) out[k] = JSON.parse(JSON.stringify(data[k])); return out; },
    async set(obj) { Object.assign(data, JSON.parse(JSON.stringify(obj))); }
  };
}

test('cleanConfig keeps only valid domains and keywords; only active:true turns protection on', () => {
  const c = SH.cleanConfig({ active: 'yes', custom: ['https://www.Example.com/x', 'nodot', '*.foo.org', 5], keywords: ['  Bonnie   Blue ', 'x', 7], scanPages: 1 });
  assert.deepEqual(c, { active: false, custom: ['www.example.com', 'foo.org'], keywords: ['bonnie blue'], scanPages: false, allowPaths: [] });
  assert.equal(SH.cleanConfig({ active: true }).active, true);
});

test('before any hello the state is active (fail closed); damaged state reads active', () => {
  assert.equal(SH.normalizeState(undefined).active, true);
  assert.equal(SH.normalizeState({ active: 'garbage' }).active, true);
  assert.equal(SH.normalizeState({ active: false }).active, false);
});

test('no gateway is forced; one the user turned on can\'t be turned off while managed', () => {
  assert.deepEqual(SH.FORCED_GATEWAYS, []);
  assert.deepEqual(SH.DEFAULT_SETTINGS.gateways, []);
  const ids = Gateways.BUILT_IN.map((g) => g.id);
  assert.ok(ids.includes('reddit'));
  const prev = SH.forceProtection({ gateways: ['reddit'] });
  assert.deepEqual(prev.gateways, ['reddit']);
  const off = SH.enforceStoredSettings({ ...prev, gateways: [] }, prev);
  assert.equal(off.changed, true);
  assert.deepEqual(off.settings.gateways, ['reddit']);
  const on = SH.enforceStoredSettings({ ...prev, gateways: ['reddit', 'tiktok'] }, prev);
  assert.equal(on.changed, false);
});

test('allowPaths: normalised, matched per subdomain and path segment, case-insensitive', () => {
  assert.equal(SH.normalizeAllowPath('https://www.Reddit.com/r/NoFap/'), 'reddit.com/r/nofap');
  assert.equal(SH.normalizeAllowPath('old.reddit.com/r/EarthPorn?x=1'), 'reddit.com/r/earthporn');
  assert.equal(SH.normalizeAllowPath('nodot'), null);
  const list = ['reddit.com/r/earthporn'];
  assert.equal(SH.allowedPath('https://old.reddit.com/r/EarthPorn/comments/x', list), true);
  assert.equal(SH.allowedPath('https://www.reddit.com/r/earthporn', list), true);
  assert.equal(SH.allowedPath('https://www.reddit.com/r/earthporn?sort=top', list), true);
  assert.equal(SH.allowedPath('https://www.reddit.com/r/earthpornx', list), false);
  assert.equal(SH.allowedPath('https://www.reddit.com/r/other', list), false);
  assert.equal(SH.allowedPath('https://notreddit.com/r/earthporn', list), false);
  assert.equal(SH.allowedPath('https://reddit.com.evil.example/r/earthporn', list), false);
  const c = SH.cleanConfig({ active: true, allowPaths: ['Reddit.com/r/EarthPorn/', 5, 'bad'] });
  assert.deepEqual(c.allowPaths, ['reddit.com/r/earthporn']);
  assert.notEqual(SH.stateKey({ active: true }), SH.stateKey({ active: true, allowPaths: ['reddit.com/r/x'] }));
  assert.deepEqual(SH.effectiveSettings({}, { active: true, allowPaths: ['reddit.com/r/x'] }).shieldheroAllowPaths, ['reddit.com/r/x']);
  assert.deepEqual(SH.effectiveSettings({}, { active: false, allowPaths: ['reddit.com/r/x'] }).shieldheroAllowPaths, []);
});

test('allowPaths are name only: the adult-site list and Reddit over18 still block there', () => {
  const list = ['reddit.com/r/earthporn'];
  const url = 'https://www.reddit.com/r/earthporn/comments/1';
  for (const r of ['managed_keyword', 'managed_page', 'custom_keyword', 'smart_filter', 'instant_keyword_match',
    'page_text_scan', 'metadata_scan', 'ai_text_scan', 'search_query', 'custom_blocklist']) {
    assert.equal(SH.allowPathSkips(r, url, list), true, r);
  }
  for (const r of ['reddit_nsfw', 'default_blocklist', 'instant_host_match']) {
    assert.equal(SH.allowPathSkips(r, url, list), false, r + ' still blocks');
  }
  assert.equal(SH.allowPathSkips('managed_page', 'https://www.reddit.com/r/other', list), false);
});

test('hello client: allowPaths are filtered and stored', async () => {
  const storage = memoryStorage();
  const client = SH.createHelloClient({ storage, version: '2',
    fetch: async () => ({ ok: true, json: async () => ({ active: true, allowPaths: ['reddit.com/r/earthporn', 'pornhub.com'] }) }),
    filterAllowPaths: async (list) => list.filter((p) => !p.startsWith('pornhub.com')) });
  await client.hello('x');
  assert.deepEqual(storage.data.shieldhero_state.allowPaths, ['reddit.com/r/earthporn']);
});

test('effectiveSettings: active forces every protection on and merges managed sites', () => {
  const stored = { enabled: false, aiImageBlocker: false, aiStrictness: 'relaxed', aiTextBlocker: false, pageTextScan: false,
    safeSearchEnabled: false, unsafeSearchEnabled: false, facebookReelsEnabled: false, instagramReelsEnabled: false,
    lockExtensionsPage: false, dnsFilterEnabled: true, trustedImageDomains: ['x.com'], customPatterns: ['mine.com'],
    aiImageModel: 'n017', blockedPageType: 'custom', gateways: [], gatewayPauseSeconds: 5 };
  const s = SH.effectiveSettings(stored, { active: true, custom: ['managed.com'], keywords: ['nude'], scanPages: true });
  for (const k of ['enabled', 'aiImageBlocker', 'aiTextBlocker', 'pageTextScan', 'safeSearchEnabled', 'unsafeSearchEnabled',
    'facebookReelsEnabled', 'instagramReelsEnabled', 'lockExtensionsPage', 'useSmartBlocking', 'aiImageScanAllSites']) {
    assert.equal(s[k], true, k);
  }
  assert.equal(s.aiStrictness, 'balanced');
  assert.equal(s.aiTextStrictness, 'balanced');
  assert.equal(s.dnsFilterEnabled, false);
  assert.equal(s.aiImageModel, 'nsfwjs');
  assert.equal(s.blockedPageType, 'default');
  assert.deepEqual(s.trustedImageDomains, []);
  assert.deepEqual(s.customPatterns, ['mine.com', 'managed.com']);
  assert.deepEqual(s.shieldheroKeywords, ['nude']);
  assert.equal(s.shieldheroScanPages, true);
  assert.ok(SH.FORCED_GATEWAYS.every((g) => s.gateways.includes(g)));
  assert.equal(s.gatewayPauseSeconds, 10);
});

test('effectiveSettings: strict stays strict', () => {
  const s = SH.effectiveSettings({ aiStrictness: 'strict' }, { active: true });
  assert.equal(s.aiStrictness, 'strict');
});

test('effectiveSettings: inactive turns everything off', () => {
  const s = SH.effectiveSettings({ enabled: true, customPatterns: ['a.com'] }, { active: false, custom: ['b.com'] });
  assert.equal(s.enabled, false);
  assert.equal(s.shieldheroActive, false);
  assert.deepEqual(s.shieldheroKeywords, []);
});

test('enforceStoredSettings rejects weakening and allows adding', () => {
  const prev = SH.forceProtection({ customPatterns: ['a.com', 'b.com'], customKeywordList: ['word'], aiStrictness: 'strict', searchImagesBlurred: true });
  // Weakening write: removal, switches off, lower strictness, sticky extra off.
  const r = SH.enforceStoredSettings({ ...prev, enabled: false, aiImageBlocker: false, customPatterns: ['a.com'],
    customKeywordList: [], aiStrictness: 'relaxed', searchImagesBlurred: false, trustedImageDomains: ['site.com'] }, prev);
  assert.equal(r.changed, true);
  assert.equal(r.settings.enabled, true);
  assert.equal(r.settings.aiImageBlocker, true);
  assert.deepEqual(r.settings.customPatterns, ['a.com', 'b.com']);
  assert.deepEqual(r.settings.customKeywordList, ['word']);
  assert.equal(r.settings.aiStrictness, 'strict');
  assert.equal(r.settings.searchImagesBlurred, true);
  assert.deepEqual(r.settings.trustedImageDomains, []);
  // Adding is fine and needs no correction.
  const add = SH.enforceStoredSettings({ ...prev, customPatterns: ['a.com', 'b.com', 'c.com'], customKeywordList: ['word', 'more'] }, prev);
  assert.equal(add.changed, false);
  // Key order doesn't count as a change.
  const reordered = Object.fromEntries(Object.entries(prev).reverse());
  assert.equal(SH.enforceStoredSettings(reordered, prev).changed, false);
});

test('enforceFocus keeps a running focus and its schedules', () => {
  const now = 1000000;
  const prev = { lists: [{ id: 'l1', sites: ['youtube.com'] }], session: { list: 'l1', start: now - 10, until: now + 60000 },
    schedules: [{ id: 's1', list: 'l1', days: [1], from: 0, to: 60 }] };
  const ended = SH.enforceFocus({ lists: prev.lists, session: null, schedules: [] }, prev, now);
  assert.deepEqual(ended.session, prev.session);
  assert.equal(ended.schedules.length, 1);
  const skipped = SH.enforceFocus({ ...prev, schedules: [{ ...prev.schedules[0], skip: '2026-12-22' }] }, prev, now);
  assert.equal(skipped.schedules[0].skip, undefined);
  assert.equal(SH.enforceFocus({ ...prev, session: { ...prev.session, until: now + 120000 } }, prev, now), null);
  // A focus that's over may go.
  assert.equal(SH.enforceFocus({ ...prev, session: null }, { ...prev, session: { ...prev.session, until: now - 1 } }, now), null);
});

test('weakening messages are recognised', () => {
  for (const type of ['pact_enqueue', 'pact_apply_now', 'pact_whatever', 'run_end', 'subscription_remove', 'subscription_toggle', 'ai_clear_model_weights']) {
    assert.equal(SH.isWeakeningMessage({ type }), true, type);
  }
  for (const type of ['quick_block_site', 'shieldhero:getState', 'website_blocked', 'achievements_refresh']) {
    assert.equal(SH.isWeakeningMessage({ type }), false, type);
  }
});

test('managed keywords match whole words in addresses, never the service', () => {
  const re = SH.keywordRegex(['porn', 'bonnie blue', 'sex video']);
  assert.equal(SH.urlHasKeyword('https://www.google.com/search?q=bonnie+blue', re), true);
  assert.equal(SH.urlHasKeyword('https://example.com/watch/sex%20video', re), true);
  assert.equal(SH.urlHasKeyword('https://x.com/porn-stuff', re), true);
  assert.equal(SH.urlHasKeyword('https://www.pornhub.com/', re), false); // not a whole word (the blocklist catches it)
  assert.equal(SH.urlHasKeyword('https://en.wikipedia.org/wiki/Essex', re), false);
  assert.equal(SH.urlHasKeyword('http://127.0.0.1:47613/porn', re), false);
  assert.equal(SH.keywordRegex([]), null);
});

test('page score: title/meta weigh more; body alone needs three different keywords', () => {
  const re = SH.keywordRegex(['porn', 'nude', 'xxx', 'hentai']);
  assert.ok(SH.scorePage({ title: 'free porn videos', meta: 'nude xxx', body: '' }, re) >= SH.PAGE_THRESHOLD);
  assert.equal(SH.scorePage({ title: 'Art history', meta: '', body: 'A nude statue. Another nude painting.' }, re), 0);
  assert.ok(SH.scorePage({ title: '', meta: '', body: 'porn nude xxx hentai' }, re) >= SH.PAGE_THRESHOLD);
});

test('protectStore hides the allow-list and the temporary off while managed', () => {
  const res = { pblocker_settings: { enabled: false }, pblocker_whitelist: [{ domain: 'x.com' }], pblocker_temp_disable_until: Date.now() + 1e6, pblocker_remote_whitelist_v1: ['y.com'] };
  const on = SH.protectStore(res, { active: true }, null);
  assert.equal(on.pblocker_settings.enabled, true);
  assert.deepEqual(on.pblocker_whitelist, []);
  assert.deepEqual(on.pblocker_remote_whitelist_v1, []);
  assert.equal(on.pblocker_temp_disable_until, undefined);
  const off = SH.protectStore(res, { active: false }, ['pblocker_settings', 'pblocker_whitelist']);
  assert.equal(off.pblocker_settings.enabled, false);
});

test('protectApi wraps storage reads and reports managed-state changes as settings changes', async () => {
  const listeners = [];
  const data = { pblocker_settings: { enabled: false }, shieldhero_state: { active: true, custom: ['m.com'], keywords: [], scanPages: true } };
  const raw = {
    runtime: { id: 'x' },
    storage: {
      local: { get: async (keys) => { const o = {}; for (const k of keys) if (data[k] !== undefined) o[k] = data[k]; return o; }, set: async () => {} },
      onChanged: { addListener: (fn) => listeners.push(fn), removeListener() {}, hasListener: () => true }
    }
  };
  const api = SH.protectApi(raw);
  const got = await api.storage.local.get(['pblocker_settings']);
  assert.equal(got.pblocker_settings.enabled, true);
  assert.ok(got.pblocker_settings.customPatterns.includes('m.com'));
  assert.equal(got.shieldhero_state, undefined);
  const seen = [];
  api.storage.onChanged.addListener((changes) => seen.push(Object.keys(changes).sort()));
  listeners[0]({ shieldhero_state: { newValue: { active: false } } }, 'local');
  assert.deepEqual(seen[0], ['pblocker_settings', 'pblocker_whitelist', 'shieldhero_state']);
});

test('hello client: request shape, active true/false, stored config', async () => {
  let answer = { active: true, custom: ['managed.com'], keywords: ['porn'], scanPages: true };
  const calls = [];
  const storage = memoryStorage();
  const states = [];
  const client = SH.createHelloClient({
    fetch: async (url, init) => { calls.push({ url, init }); return { ok: true, status: 200, json: async () => answer }; },
    storage, version: '2.0.0', ua: 'UA', onState: (s) => states.push(s.active)
  });
  assert.equal(client.getState().active, true, 'default before any hello');
  const r = await client.hello('test');
  assert.equal(r.ok, true);
  assert.equal(calls[0].url, 'http://127.0.0.1:47613/ext/hello');
  assert.equal(calls[0].init.method, 'POST');
  assert.equal(calls[0].init.credentials, 'omit');
  assert.deepEqual(JSON.parse(calls[0].init.body), { version: '2.0.0', ua: 'UA' });
  assert.ok(calls[0].init.signal, 'has an abort signal');
  assert.deepEqual(storage.data.shieldhero_state.custom, ['managed.com']);
  assert.equal(storage.data.shieldhero_last_hello.ok, true);
  answer = { active: false, custom: [], keywords: [], scanPages: false };
  await client.hello('test');
  assert.equal(client.getState().active, false);
  assert.equal(storage.data.shieldhero_state.active, false);
  assert.deepEqual(states, [true, false]);
});

test('hello client: unreachable keeps the last config; first-run default is active', async () => {
  const storage = memoryStorage({ shieldhero_state: { active: true, custom: ['kept.com'], keywords: ['k'], scanPages: true, configTime: 5 } });
  const client = SH.createHelloClient({ fetch: async () => { throw new TypeError('refused'); }, storage, version: '2.0.0' });
  const r = await client.hello('test');
  assert.equal(r.ok, false);
  assert.deepEqual(client.getState().custom, ['kept.com']);
  assert.equal(storage.data.shieldhero_state.custom[0], 'kept.com');
  assert.equal(storage.data.shieldhero_last_hello.ok, false);
  const fresh = SH.createHelloClient({ fetch: async () => ({ ok: false, status: 500 }), storage: memoryStorage(), version: '2.0.0' });
  await fresh.hello('test');
  assert.equal(fresh.getState().active, true);
});

test('hello client: 5 s timeout by default, aborts a hung request', async () => {
  assert.equal(SH.HELLO_TIMEOUT_MS, 5000);
  const client = SH.createHelloClient({
    timeoutMs: 50, storage: memoryStorage(), version: '2.0.0',
    fetch: (url, init) => new Promise((_, reject) => init.signal.addEventListener('abort', () => reject(new Error('aborted'))))
  });
  const r = await client.hello('test');
  assert.equal(r.ok, false);
  assert.match(r.error, /abort/);
});

test('hello client: activity says hello only when the last one is older than 20 s', async () => {
  let now = 1000000;
  let count = 0;
  const client = SH.createHelloClient({ now: () => now, storage: memoryStorage(), version: '2',
    fetch: async () => { count++; return { ok: true, json: async () => ({ active: true }) }; } });
  await client.hello('first');
  now += 5000;
  assert.equal(client.helloIfStale(), null);
  now += 16000;
  await client.helloIfStale();
  assert.equal(count, 2);
  assert.equal(SH.HELLO_PERIOD_MINUTES, 0.5);
});

test('hello client: a write of the state by anyone else is put back', async () => {
  const client = SH.createHelloClient({ storage: memoryStorage(), version: '2',
    fetch: async () => ({ ok: true, json: async () => ({ active: true, custom: ['a.com'] }) }) });
  await client.hello('x');
  const fix = client.guard({ active: false });
  assert.equal(fix.active, true);
  assert.equal(client.guard(client.getState()), null);
});
