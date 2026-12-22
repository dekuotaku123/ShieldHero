// background.js in a vm with a fake chrome: check-in, managed mode, refusals,
// enforcement and blocking decisions. No real network: any non-local fetch
// is refused and recorded, and the test fails if one happens.
'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const { loadBackground, tick, EXT_ORIGIN } = require('./helpers/fake-chrome.js');

const CONTENT = { tab: { id: 7, url: 'https://example.com/' }, url: 'https://example.com/' };
let answer = null;          // the service's reply; null = unreachable
let bg;

test.before(async () => {
  bg = loadBackground({
    service: () => {
      if (!answer) throw new TypeError('connection refused');
      return answer;
    }
  });
  await bg.ready();
});

const blocked = async (url) => (await bg.send({ type: 'should_block_url', url }, CONTENT)).blocked;
const stored = (k) => bg.store[k];

test('wake: hello alarm every 30 s and a hello to the local service', async () => {
  assert.equal(bg.alarms['shieldhero-hello'].periodInMinutes, 0.5);
  const hellos = bg.net.calls.filter((c) => c.url === 'http://127.0.0.1:47613/ext/hello');
  assert.ok(hellos.length >= 1);
  assert.equal(hellos[0].init.method, 'POST');
  assert.equal(hellos[0].init.credentials, 'omit');
  const body = JSON.parse(hellos[0].init.body);
  assert.equal(body.version, '2.0.0');
  assert.match(body.ua, /Chrome/);
});

test('before any answer: protection is on (default active)', async () => {
  const state = await bg.send({ type: 'shieldhero:getState' });
  assert.equal(state.active, true);
  assert.equal(state.managed, true);
  assert.equal(state.version, '2.0.0');
  assert.equal(await blocked('https://www.pornhub.com/'), true);
  assert.equal(await blocked('https://en.wikipedia.org/wiki/Main_Page'), false);
});

test('active answer: managed sites and keywords block; others pass', async () => {
  answer = { active: true, custom: ['my-blocked-site.example'], keywords: ['bonnie blue', 'porn'], scanPages: true };
  const state = await bg.send({ type: 'shieldhero:refresh' });
  await bg.settle();
  assert.equal(state.active, true);
  assert.deepEqual(state.custom, ['my-blocked-site.example']);
  assert.deepEqual(state.keywords, ['bonnie blue', 'porn']);
  assert.ok(state.lastHello > 0);
  assert.equal(stored('shieldhero_state').active, true);

  assert.equal(await blocked('https://www.pornhub.com/view_video.php?viewkey=1'), true, 'known porn domain');
  assert.equal(await blocked('https://cdn.xvideos.com/x.jpg'), true, 'subdomain of a listed domain');
  assert.equal(await blocked('https://my-blocked-site.example/page'), true, 'managed site');
  assert.equal(await blocked('https://www.google.com/search?q=bonnie+blue'), true, 'managed keyword in the URL');
  assert.equal(await blocked('https://porn-videos-example.com/'), true, 'adult keyword in the host');
  assert.equal(await blocked('https://www-pornhub-com.translate.goog/?_x_tr_sl=auto&_x_tr_tl=en'), true, 'Google Translate proxy');
  assert.equal(await blocked('https://web.archive.org/web/2024/https://www.pornhub.com/'), true, 'Wayback proxy');
  assert.equal(await blocked('https://en.wikipedia.org/wiki/Essex'), false, 'wikipedia');
  assert.equal(await blocked('https://www.google.com/search?q=weather'), false);
  assert.equal(await blocked('http://127.0.0.1:47613/porn'), false, 'the service itself');

  const rules = bg.dynamicRules();
  const ids = rules.map((r) => r.id);
  assert.ok(ids.includes(10001), 'SafeSearch rules');
  const site = rules.find((r) => r.id === 20000);
  assert.deepEqual(site.condition.requestDomains, ['my-blocked-site.example']);
  assert.equal(site.action.redirect.extensionPath, '/blocked.html?reason=custom_blocklist');
  const kw = rules.find((r) => r.id === 30000);
  assert.ok(new RegExp(kw.condition.regexFilter, 'i').test('https://www.google.com/search?q=bonnie%20blue'));
  assert.ok(!new RegExp(kw.condition.regexFilter, 'i').test('https://en.wikipedia.org/wiki/Bonnie_Tyler'));
  assert.deepEqual(bg.enabledRulesets(), ['blocklist']);
});

test('allowPaths: name only, never past the adult-site list', async () => {
  answer = { active: true, custom: ['my-blocked-site.example'], keywords: ['bonnie blue', 'porn', 'earthporn'], scanPages: true,
    allowPaths: ['reddit.com/r/earthporn', 'reddit.com/r/nofap', 'pornhub.com', 'www.xvideos.com/tags', 'google.com/search'] };
  const state = await bg.send({ type: 'shieldhero:refresh' });
  await bg.settle();
  // Entries on the adult-site list, and search engines, are dropped.
  assert.deepEqual(state.allowPaths, ['reddit.com/r/earthporn', 'reddit.com/r/nofap']);
  assert.deepEqual(bg.store.shieldhero_state.allowPaths, ['reddit.com/r/earthporn', 'reddit.com/r/nofap']);

  assert.equal(await blocked('https://old.reddit.com/r/EarthPorn/comments/x'), false, 'allowed sub, managed keyword earthporn');
  assert.equal(await blocked('https://old.reddit.com/r/EarthPorn/comments/x/porn_landscapes'), false, 'allowed sub, keyword porn');
  assert.equal(await blocked('https://www.reddit.com/r/earthpornx/comments/x/porn'), true, 'not the allowed sub');
  assert.equal(await blocked('https://www.reddit.com/r/other/comments/x/porn'), true, 'other sub with porn');
  assert.equal(await blocked('https://www.pornhub.com/'), true, 'pornhub stays blocked');
  assert.equal(await blocked('https://www.xvideos.com/tags/x'), true, 'blocklisted host stays blocked');

  const rules = bg.dynamicRules();
  const allow = rules.filter((r) => r.action.type === 'allow');
  assert.equal(allow.length, 2);
  assert.equal(allow[0].priority, 6);
  assert.deepEqual(allow[0].condition.resourceTypes, ['main_frame', 'sub_frame']);
  const re = new RegExp(allow[0].condition.regexFilter, 'i');
  assert.ok(re.test('https://old.reddit.com/r/EarthPorn/comments/x'));
  assert.ok(re.test('https://www.reddit.com/r/earthporn'));
  assert.ok(!re.test('https://www.reddit.com/r/earthpornx'));
  assert.ok(!re.test('https://evilreddit.com/r/earthporn'));
  // Below the bundled adult-site ruleset (priority 10), above the managed rules (5).
  assert.ok(rules.filter((r) => r.action.type !== 'allow').every((r) => r.priority < 6));
});

test('check_blocklist_hosts answers from the bundled list', async () => {
  const r = await bg.send({ type: 'check_blocklist_hosts', hosts: ['pornhub.com', 'wikipedia.org'] }, CONTENT);
  assert.deepEqual(r.blockedHosts, ['pornhub.com']);
});

test('weakening messages are refused while active; adding a site is allowed', async () => {
  for (const type of ['pact_enqueue', 'pact_apply_now', 'run_end', 'subscription_remove', 'subscription_toggle', 'ai_clear_model_weights', 'boost_storm_start', 'boost_reconcile']) {
    const r = await bg.send({ type, change: { kind: 'disable' } });
    assert.equal(r.ok, false, type);
    assert.equal(r.error, 'managed-by-shieldhero', type);
  }
  const add = await bg.send({ type: 'quick_block_site', host: 'added-by-user.example' });
  assert.equal(add.ok, true);
  await bg.settle();
  assert.ok(stored('pblocker_settings').customPatterns.includes('added-by-user.example'));
  assert.equal(await blocked('https://added-by-user.example/'), true);
  const ach = await bg.send({ type: 'achievements_refresh' });
  assert.equal(ach.ok, true);
});

test('settings writes that weaken protection are put back', async () => {
  const before = stored('pblocker_settings');
  await bg.chrome.storage.local.set({ pblocker_settings: { ...before, enabled: false, aiImageBlocker: false, aiTextBlocker: false,
    safeSearchEnabled: false, pageTextScan: false, aiStrictness: 'relaxed', lockExtensionsPage: false,
    customPatterns: [], trustedImageDomains: ['adult.example'], customKeywordList: ['my word'] } });
  await bg.settle();
  const s = stored('pblocker_settings');
  assert.equal(s.enabled, true);
  assert.equal(s.aiImageBlocker, true);
  assert.equal(s.aiTextBlocker, true);
  assert.equal(s.safeSearchEnabled, true);
  assert.equal(s.pageTextScan, true);
  assert.equal(s.lockExtensionsPage, true);
  assert.equal(s.aiStrictness, 'balanced');
  assert.deepEqual(s.trustedImageDomains, []);
  assert.ok(s.customPatterns.includes('added-by-user.example'), 'removed entry restored');
  assert.deepEqual(s.customKeywordList, ['my word'], 'added word kept');
});

test('allow-list, temporary off and extensions-page openings are removed', async () => {
  await bg.chrome.storage.local.set({
    pblocker_whitelist: [{ domain: 'pornhub.com', type: 'permanent' }],
    pblocker_temp_disable_until: Date.now() + 3600000,
    pblocker_extensions_page_open: { until: Date.now() + 600000, reason: 'unlock' }
  });
  await bg.settle();
  assert.deepEqual(stored('pblocker_whitelist'), []);
  assert.equal(stored('pblocker_temp_disable_until'), undefined);
  assert.equal(stored('pblocker_extensions_page_open'), undefined);
  assert.equal(await blocked('https://www.pornhub.com/'), true);
});

test('a write of the managed state by a page is put back', async () => {
  await bg.chrome.storage.local.set({ shieldhero_state: { active: false, custom: [], keywords: [], scanPages: false } });
  await bg.settle();
  assert.equal(stored('shieldhero_state').active, true);
});

test('the extensions page is locked while active', async () => {
  bg.tabUpdates.length = 0;
  for (const fn of bg.chrome.tabs.onUpdated.fns) fn(3, { url: 'chrome://extensions/' }, { id: 3, url: 'chrome://extensions/' });
  await bg.settle();
  assert.ok(bg.tabUpdates.some((u) => u.id === 3 && u.url === EXT_ORIGIN + 'blocked.html?reason=extensions_page'));
});

test('service unreachable: the last config stays in force', async () => {
  answer = null;
  const state = await bg.send({ type: 'shieldhero:refresh' });
  await bg.settle();
  assert.equal(state.active, true);
  assert.deepEqual(state.custom, ['my-blocked-site.example']);
  assert.equal(await blocked('https://my-blocked-site.example/'), true);
});

test('inactive answer: all blocking stops and nothing is enforced', async () => {
  answer = { active: false, custom: [], keywords: [], scanPages: false };
  const state = await bg.send({ type: 'shieldhero:refresh' });
  await bg.settle();
  assert.equal(state.active, false);
  assert.equal(await blocked('https://www.pornhub.com/'), false);
  assert.equal(await blocked('https://www.google.com/search?q=bonnie+blue'), false);
  assert.deepEqual(bg.dynamicRules(), []);
  assert.deepEqual(bg.enabledRulesets(), []);
  const r = await bg.send({ type: 'check_blocklist_hosts', hosts: ['pornhub.com'] }, CONTENT);
  assert.deepEqual(r.blockedHosts, []);
  // Writes stay as written.
  await bg.chrome.storage.local.set({ pblocker_settings: { ...stored('pblocker_settings'), aiImageBlocker: false } });
  await bg.settle();
  assert.equal(stored('pblocker_settings').aiImageBlocker, false);
  bg.tabUpdates.length = 0;
  for (const fn of bg.chrome.tabs.onUpdated.fns) fn(4, { url: 'chrome://extensions/' }, { id: 4, url: 'chrome://extensions/' });
  await bg.settle();
  assert.equal(bg.tabUpdates.length, 0);
});

test('back to active: protection and enforcement return', async () => {
  answer = { active: true, custom: [], keywords: [], scanPages: true };
  await bg.send({ type: 'shieldhero:refresh' });
  await bg.settle();
  assert.equal(await blocked('https://www.pornhub.com/'), true);
  assert.equal(stored('pblocker_settings').aiImageBlocker, true);
  assert.deepEqual(bg.enabledRulesets(), ['blocklist']);
});

test('no tab was opened and nothing left the computer', () => {
  assert.deepEqual(bg.net.foreign, []);
  for (const c of bg.net.calls) {
    assert.ok(c.url.startsWith(EXT_ORIGIN) || c.url === 'http://127.0.0.1:47613/ext/hello', c.url);
  }
});
