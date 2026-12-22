/* ShieldHero background service worker (based on BlockNSFW 2.0.15, MIT) */
const browserAPI = typeof browser !== 'undefined' ? browser : chrome;

// Shared engine modules. See shared/*.js. shared/shieldhero.js holds the
// managed mode: the ShieldHero service on this computer decides what is on.
const ENGINE_MODULES = [
  'shared/shieldhero.js', 'shared/hostname.js', 'shared/host-keywords.js', 'shared/validate-domain.js',
  'shared/keyword-pattern.js', 'shared/public-suffix.js', 'shared/domain-policy.js',
  'shared/ai-image-models.js', 'shared/extensions-lock.js', 'shared/site-access.js',
  'shared/gateways.js', 'shared/focus.js', 'shared/proxied-url.js'
];
if (typeof self !== 'undefined' && typeof self.importScripts === 'function') {
  for (const path of ENGINE_MODULES) {
    // One at a time, so a module that fails to load doesn't take the rest
    // with it. The helpers below fall back where they can.
    try {
      self.importScripts(path);
    } catch (error) {
      console.error('ShieldHero: could not load', path, error);
    }
  }
}

// --- ShieldHero check-in (shared/shieldhero.js) -------------------------------
// The hello to the ShieldHero service is also the heartbeat: the service
// closes any Chrome/Brave/Edge whose extension stops saying hello for about
// 150 s. It is sent every 30 s by an alarm, on install, on startup, whenever
// this worker wakes, and on browsing activity when the last one is older
// than 20 s. Its answer is kept in storage; when the service can't be
// reached the last answer stays in force (protection on before the first).
const SH = self.ShieldHero;
const EXTENSION_VERSION = browserAPI.runtime.getManifest().version;
const shieldhero = SH.createHelloClient({
  fetch: (url, init) => fetch(url, init),
  storage: browserAPI.storage.local,
  version: EXTENSION_VERSION,
  ua: (typeof navigator !== 'undefined' && navigator.userAgent) || '',
  onState: (next, previous) => onManagedStateChange(next, previous),
  filterAllowPaths: (list) => filterAllowPaths(list),
  onBuild: (build) => reloadIfOutdated(build)
});

// ShieldHero PC writes its build into the copy it installs (manifest "version_name": "2.0.0 build <id>"). After an
// app update the folder holds new files, but the browser keeps running the old ones until the extension is
// reloaded, so it reloads itself, at most once per build (no loop if this copy was loaded from another folder).
const RUNNING_BUILD = ((browserAPI.runtime.getManifest().version_name || '').match(/build (\w+)/) || [])[1] || '';
async function reloadIfOutdated(build) {
  if (!/^\w{6,64}$/.test(build) || build === RUNNING_BUILD) return;
  const got = await browserAPI.storage.local.get('shieldhero_reloaded_for');
  if (got && got.shieldhero_reloaded_for === build) return;
  await browserAPI.storage.local.set({ shieldhero_reloaded_for: build });
  browserAPI.runtime.reload();
}

// Search engines: an allowed path there would also lift SafeSearch.
const SEARCH_ENGINE_HOST_RE = /(^|\.)(google|bing|duckduckgo|yahoo|yandex|ya|ecosia|qwant|aol|presearch|startpage|baidu|naver)\.[a-z.]+$|(^|\.)search\.brave\.com$/;

// Allowed paths from the service, minus any that must never be allowed: a
// host on the adult-site list or with an adult word in its name, or a
// search engine (defence in depth: the service already sends clean ones).
async function filterAllowPaths(list) {
  if (!isReady) await initReady;
  return (Array.isArray(list) ? list : []).filter((entry) => {
    const host = String(entry).split('/')[0];
    if (!host || SEARCH_ENGINE_HOST_RE.test(host)) return false;
    if (isUrlInDefaultBlocklist('https://' + host + '/')) return false;
    if (hostnameMatchesAdultKeywords(host)) return false;
    return true;
  });
}

// The managed state as last answered (or stored).
function managedState() {
  return shieldhero.load();
}

function ensureHelloAlarm() {
  if (!browserAPI.alarms) return Promise.resolve();
  // Re-creating an alarm resets its timer, so only create it when missing.
  const create = () => browserAPI.alarms.create(SH.HELLO_ALARM, {
    periodInMinutes: SH.HELLO_PERIOD_MINUTES,
    delayInMinutes: SH.HELLO_PERIOD_MINUTES
  });
  return Promise.resolve(browserAPI.alarms.get(SH.HELLO_ALARM))
    .then((alarm) => { if (!alarm) return create(); })
    .catch(() => create());
}

function sayHello(reason) {
  return shieldhero.hello(reason).catch((e) => console.warn('ShieldHero: hello failed', e));
}

function helloIfStale() {
  try {
    const p = shieldhero.helloIfStale();
    if (p && typeof p.catch === 'function') p.catch(() => {});
  } catch (_) {}
}

// Registered first and at the top level, so the alarm wakes the worker.
if (browserAPI.alarms && browserAPI.alarms.onAlarm) {
  browserAPI.alarms.onAlarm.addListener((alarm) => {
    if (alarm && alarm.name === SH.HELLO_ALARM) sayHello('alarm');
  });
}
browserAPI.runtime.onInstalled.addListener(() => { ensureHelloAlarm(); sayHello('installed'); });
if (browserAPI.runtime.onStartup) {
  browserAPI.runtime.onStartup.addListener(() => { ensureHelloAlarm(); sayHello('startup'); });
}
// Browsing activity.
try {
  browserAPI.tabs.onUpdated.addListener(() => helloIfStale());
  browserAPI.tabs.onActivated.addListener(() => helloIfStale());
} catch (_) {}
// The worker just woke.
ensureHelloAlarm();
sayHello('wake');

// --- AI Image Blocker: TF.js + NSFW.js-compatible runtime in the background --
// The background context owns the model so host-page CSP never applies to the
// classifier runtime. How the runtime gets loaded differs per browser
// (importScripts in Chrome's service worker, <script> tags in Firefox's event
// page) — see preloadAiRuntime() / loadAiRuntimeViaDom() below.
// One entry per model id (see shared/ai-image-models.js). Both models can be
// resident at once, so switching the setting back and forth does not re-pay
// either load. Failure state is per model too: vit384's first load needs the
// network, so it can fail in ways the bundled MobileNet never will, and a
// vit384 outage must not put the fallback model into cooldown.
//   modelId -> { model, promise, failed, lastError, lastFailureAt }
const _aiModels = new Map();
// The TF.js backend the model actually ended up on ('webgl' | 'cpu'), reported
// back to the content script so the ready log names something real.
let _aiModelBackend = 'unknown';
let _aiRuntimeLoaded = false;
let _aiRuntimeLoadError = '';
// Firefox-only (<script>-tag) loading state; see loadAiRuntimeViaDom().
let _aiRuntimeDomPromise = null;
const _aiRuntimeScriptsLoaded = new Set();
const AI_MODEL_RETRY_COOLDOWN_MS = 5000;

function aiModelState(modelId) {
  const id = self.AiImageModels.normalizeModelId(modelId);
  let entry = _aiModels.get(id);
  if (!entry) {
    entry = { model: null, promise: null, failed: false, lastError: '', lastFailureAt: 0 };
    _aiModels.set(id, entry);
  }
  return entry;
}

function getAiModelErrorMessage(error) {
  return String(error && error.message || error || 'unknown error');
}

function getAiModelRetryAfterMs(now = Date.now(), modelId) {
  const state = aiModelState(modelId);
  if (!state.failed || !state.lastFailureAt) return 0;
  const remaining = AI_MODEL_RETRY_COOLDOWN_MS - (now - state.lastFailureAt);
  return remaining > 0 ? remaining : 0;
}

function syncAiRuntimeStateFromGlobals() {
  if (typeof self === 'undefined') return;
  if (typeof self.tf !== 'undefined' && typeof self.nsfwjs !== 'undefined') {
    _aiRuntimeLoaded = true;
    _aiRuntimeLoadError = '';
  }
}

// Order matters: nsfwjs.runtime.js expects `tf` to already exist.
const AI_RUNTIME_SCRIPTS = ['vendor/tfjs/tf.es2017.js', 'vendor/nsfwjs/nsfwjs.runtime.js'];

// Chrome: the MV3 service worker may only call importScripts() during its
// initial synchronous evaluation, so the runtime has to be pulled in eagerly
// at startup — it cannot be deferred to the first classify request.
function preloadAiRuntime() {
  if (typeof self === 'undefined' || typeof self.importScripts !== 'function') {
    return;
  }
  // Chrome 109+ classifies in the offscreen document, which is where the WebGL
  // context is and where the classify handler already prefers to go. The worker
  // never needs the runtime there, so importing it is 4.31 MB of TF.js pulled
  // into the worker synchronously on EVERY service-worker start — and the AI
  // image blocker is opt-in and off by default, so almost nobody who paid that
  // was using it. The comment on loadAiRuntimeViaDom() below spells out exactly
  // this cost as the reason Firefox loads lazily; Chrome simply never got the
  // same treatment.
  //
  // Older Chrome has no chrome.offscreen and genuinely needs the worker
  // fallback, and importScripts() may only run during initial synchronous
  // evaluation — so the decision has to be made here, and offscreenAvailable()
  // is synchronous.
  if (offscreenAvailable()) {
    return;
  }
  try {
    self.importScripts(...AI_RUNTIME_SCRIPTS);
    syncAiRuntimeStateFromGlobals();
    if (!_aiRuntimeLoaded) {
      if (typeof self.tf === 'undefined') {
        _aiRuntimeLoadError = 'failed to preload AI runtime: tfjs not available after preload';
      } else if (typeof self.nsfwjs === 'undefined') {
        _aiRuntimeLoadError = 'failed to preload AI runtime: nsfwjs not available after preload';
      }
    }
  } catch (err) {
    _aiRuntimeLoaded = false;
    _aiRuntimeLoadError = `failed to import AI runtime: ${getAiModelErrorMessage(err)}`;
  }
}

preloadAiRuntime();

// Firefox: there is no MV3 service worker. `background.scripts` runs in an
// event *page*, where importScripts() does not exist — so preloadAiRuntime()
// above is a no-op there and every classify/ping request used to fail with
// "AI runtime was not preloaded", which is why the AI image blocker never
// worked on Firefox. An event page does have a DOM, so load the runtime with
// <script> tags instead. Lazily, on first use: Firefox suspends idle event
// pages, and parsing the 4.5 MB TF.js bundle on every background wake-up
// would be a heavy cost for the majority of users who leave the AI blocker
// off (it is opt-in beta).
function canLoadAiRuntimeViaDom() {
  return typeof document !== 'undefined' &&
    typeof document.createElement === 'function' &&
    !!(document.head || document.documentElement);
}

function loadAiRuntimeScriptTag(path) {
  return new Promise((resolve, reject) => {
    const el = document.createElement('script');
    // An extension-origin URL, so the extension CSP's script-src 'self' covers
    // it — no CSP relaxation needed.
    el.src = browserAPI.runtime.getURL(path);
    el.async = false;
    el.onload = () => resolve();
    el.onerror = () => reject(new Error(`failed to load ${path}`));
    (document.head || document.documentElement).appendChild(el);
  });
}

async function loadAiRuntimeViaDom() {
  // Track what already executed so a retry after a partial failure never
  // re-evaluates the multi-megabyte TF.js bundle.
  for (const path of AI_RUNTIME_SCRIPTS) {
    if (_aiRuntimeScriptsLoaded.has(path)) continue;
    await loadAiRuntimeScriptTag(path);
    _aiRuntimeScriptsLoaded.add(path);
  }
  syncAiRuntimeStateFromGlobals();
  if (_aiRuntimeLoaded) return;
  const missing = (typeof self !== 'undefined' && typeof self.tf === 'undefined')
    ? 'tfjs'
    : 'nsfwjs';
  throw new Error(`failed to load AI runtime: ${missing} not available after load`);
}

async function ensureAiRuntimeLoaded() {
  syncAiRuntimeStateFromGlobals();
  if (_aiRuntimeLoaded) return;
  if (canLoadAiRuntimeViaDom()) {
    if (!_aiRuntimeDomPromise) {
      _aiRuntimeDomPromise = loadAiRuntimeViaDom()
        .catch((err) => {
          _aiRuntimeLoadError = getAiModelErrorMessage(err);
          throw err;
        })
        // Drop the in-flight promise either way so a later ping can retry;
        // a success is already short-circuited by _aiRuntimeLoaded above.
        .finally(() => { _aiRuntimeDomPromise = null; });
    }
    await _aiRuntimeDomPromise;
    return;
  }
  if (_aiRuntimeLoadError) {
    throw new Error(_aiRuntimeLoadError);
  }
  // Neither mechanism is available: no importScripts (not a worker) and no DOM
  // (not a page). Nothing left to try — say so rather than reporting a
  // misleading model error.
  throw new Error('AI runtime unavailable: no importScripts and no DOM to load it with');
}

// Only the bundled NSFW.js model ships with ShieldHero (no downloads), so a
// model is always a local file read.
async function loadAiModel(options = {}) {
  const forceRetry = options && options.forceRetry === true;
  const descriptor = self.AiImageModels.resolveModel(options && options.model);
  const state = aiModelState(descriptor.id);
  if (state.model) return state.model;
  if (state.promise) return state.promise;
  const retryAfterMs = getAiModelRetryAfterMs(Date.now(), descriptor.id);
  if (state.failed && !forceRetry && retryAfterMs > 0) {
    const suffix = state.lastError ? `: ${state.lastError}` : '';
    throw new Error(`AI model cooling down after failure${suffix}`);
  }
  state.promise = (async () => {
    try {
      await ensureAiRuntimeLoaded();
      const tfLike = self.tf || null;
      if (tfLike && typeof tfLike.setBackend === 'function') {
        let backendSet = false;
        for (const backend of ['webgl', 'cpu']) {
          try {
            await tfLike.setBackend(backend);
            backendSet = true;
            break;
          } catch (_) {}
        }
        if (!backendSet && typeof tfLike.ready === 'function') {
          try { await tfLike.ready(); } catch (_) {}
        }
      }
      if (tfLike && typeof tfLike.ready === 'function') {
        try { await tfLike.ready(); } catch (_) {}
      }
      // MobileNetV2 is a layers model; nsfwjs.runtime.js (the CSP-safe build
      // used here) only supports layers models, so load without options.
      state.model = await self.nsfwjs.load(browserAPI.runtime.getURL(descriptor.modelPath));
      state.failed = false;
      state.lastError = '';
      state.lastFailureAt = 0;
      _aiModelBackend = (tfLike && typeof tfLike.getBackend === 'function' &&
        tfLike.getBackend()) || 'unknown';
      console.log('[ShieldHero] AI image model loaded:', descriptor.id, 'backend:', _aiModelBackend);
      return state.model;
    } catch (err) {
      state.model = null;
      state.failed = true;
      state.lastError = getAiModelErrorMessage(err);
      state.lastFailureAt = Date.now();
      console.warn('[ShieldHero] Failed to load the image model in the worker:', descriptor.id, state.lastError);
      throw new Error(state.lastError);
    } finally {
      state.promise = null;
    }
  })();
  return state.promise;
}

async function classifyImageBytes(blobOrArrayBuffer, modelId) {
  const descriptor = self.AiImageModels.resolveModel(modelId);
  const model = await loadAiModel({ model: descriptor.id });
  const bitmapOptions = self.AiImageModels.decodeOptions(descriptor);
  const decode = (source) => (bitmapOptions
    ? createImageBitmap(source, bitmapOptions)
    : createImageBitmap(source));
  const source = (blobOrArrayBuffer instanceof ArrayBuffer || ArrayBuffer.isView(blobOrArrayBuffer))
    ? new Blob([blobOrArrayBuffer])
    : blobOrArrayBuffer;
  let bitmap;
  try {
    bitmap = await decode(source);
  } catch (_) {
    bitmap = await createImageBitmap(source);
  }
  try {
    const predictions = await model.classify(bitmap);
    const scores = {};
    for (const p of predictions) scores[p.className] = p.probability;
    return scores;
  } finally {
    try { bitmap.close(); } catch (_) {}
  }
}

// ============================================
// OFFSCREEN DOCUMENT (fast path: WebGL on GPU)
// ============================================
// The MV3 service worker has no WebGL and is killed on idle, so running TF.js
// there means CPU inference + repeated model reloads (slow). Chrome 109+ offers
// an offscreen document: a persistent DOM context WITH a WebGL context. We run
// the model there and relay classify/ping requests to it. When chrome.offscreen
// is unavailable (older Chrome, Firefox) we fall back to the in-SW path below.
const OFFSCREEN_URL = 'offscreen.html';
let _offscreenCreating = null;

function offscreenAvailable() {
  return typeof chrome !== 'undefined' && !!(chrome.offscreen && chrome.offscreen.createDocument);
}

async function hasOffscreenDocument() {
  try {
    if (chrome.runtime && typeof chrome.runtime.getContexts === 'function') {
      const ctxs = await chrome.runtime.getContexts({ contextTypes: ['OFFSCREEN_DOCUMENT'] });
      return Array.isArray(ctxs) && ctxs.length > 0;
    }
  } catch (_) {}
  return false;
}

async function ensureOffscreenDocument() {
  if (!offscreenAvailable()) return false;
  if (await hasOffscreenDocument()) return true;
  if (_offscreenCreating) { try { await _offscreenCreating; } catch (_) {} return true; }
  _offscreenCreating = chrome.offscreen.createDocument({
    url: OFFSCREEN_URL,
    reasons: ['BLOBS'],
    justification: 'Run the on-device NSFW image classifier (TensorFlow.js + WebGL) off the main thread for speed.'
  });
  try {
    await _offscreenCreating;
  } catch (err) {
    // A concurrent create (race) is fine — the document now exists. Re-throw
    // anything else.
    if (!String(err && err.message || err).toLowerCase().includes('single offscreen')) {
      _offscreenCreating = null;
      throw err;
    }
  }
  _offscreenCreating = null;
  touchOffscreenDocument();
  return true;
}

// The offscreen document persists for the browser session once created, holding
// a live WebGL context and — by design, see offscreen.js — every model that has
// been initialised, so switching model in settings leaves both resident. That
// persistence is right while the feature is in use; nothing was releasing it
// when it stopped being used. Firefox reclaims the equivalent automatically by
// suspending its event page, so this is a Chromium-only leak.
const OFFSCREEN_IDLE_MS = 5 * 60 * 1000;
let _offscreenIdleTimer = null;

function touchOffscreenDocument() {
  if (!offscreenAvailable()) return;
  clearTimeout(_offscreenIdleTimer);
  _offscreenIdleTimer = setTimeout(closeOffscreenDocument, OFFSCREEN_IDLE_MS);
}

async function closeOffscreenDocument() {
  clearTimeout(_offscreenIdleTimer);
  _offscreenIdleTimer = null;
  if (!offscreenAvailable() || typeof chrome.offscreen.closeDocument !== 'function') return;
  // Deliberately does NOT gate on hasOffscreenDocument(): that reads
  // chrome.runtime.getContexts, which is Chrome 116+, so on 109-115 it always
  // reports false and the document would never be released — the exact leak
  // this function exists to close. Just close it and treat "there wasn't one"
  // as success; a cosmetic teardown must never break classification.
  try {
    await chrome.offscreen.closeDocument();
  } catch (_) {
    // No document, or a concurrent close won. Nothing to release either way.
  }
  _offscreenCreating = null;
}

function sendToOffscreen(payload, timeoutMs) {
  return new Promise((resolve, reject) => {
    let settled = false;
    const timer = setTimeout(() => {
      if (!settled) { settled = true; reject(new Error('offscreen timeout')); }
    }, timeoutMs || 20000);
    browserAPI.runtime.sendMessage({ target: 'offscreen-ai', ...payload }, (res) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      const lastErr = browserAPI.runtime.lastError;
      if (lastErr) return reject(new Error(lastErr.message || String(lastErr)));
      resolve(res);
    });
  });
}

// The bundled model is a local file read.
const MODEL_LOCAL_TIMEOUT_MS = 30000;

async function classifyWithFallback(blob, modelId) {
  const descriptor = self.AiImageModels.resolveModel(modelId);
  const scores = await classifyImageBytes(blob, descriptor.id);
  return { scores, model: descriptor.id };
}

function pingTimeoutFor() {
  return MODEL_LOCAL_TIMEOUT_MS;
}

function classifyTimeoutFor() {
  return MODEL_LOCAL_TIMEOUT_MS;
}

// Storage keys
const SETTINGS_KEY = 'pblocker_settings';
const BLOCKED_STATS_KEY = 'pblocker_stats';
const DAILY_STATS_KEY = 'pblocker_daily_stats';
const WHITELIST_KEY = 'pblocker_whitelist';
const AUDIT_BLOCKED_KEY = 'pblocker_audit_blocked';
const AUDIT_DISABLED_KEY = 'pblocker_audit_disabled';
const AUDIT_MAX_ENTRIES = 1000; // Maximum entries per audit log type
const AUDIT_RETENTION_DAYS = 30;
const STREAK_START_KEY = 'pblocker_streak_start';
const LONGEST_STREAK_KEY = 'pblocker_longest_streak';
const TOP_DOMAINS_KEY = 'pblocker_top_domains';
const DAILY_HISTORY_KEY = 'pblocker_daily_history';

// A day as the person's own calendar has it, 'YYYY-MM-DD': the key the long
// record (shared/ledger.js) looks a day's blocks up by. An ISO date is the
// day in London, which put a morning in Manila under the day before.
function localDay(d) {
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

// Default settings: ShieldHero's managed values (shared/shieldhero.js).
const DEFAULT_SETTINGS = (typeof ShieldHero !== 'undefined')
  ? ShieldHero.DEFAULT_SETTINGS
  : { enabled: true, useSmartBlocking: true, customPatterns: [], customKeywordList: [], safeSearchEnabled: true };

const DEFAULT_STATS = {
  blockedCount: 0,
  websiteBlockedCount: 0,
  imageBlockedCount: 0,
  aiImageBlockedCount: 0,
  searchResultBlockedCount: 0,
  // Recorded but not yet surfaced anywhere. content.js has always reported
  // these three; the listener had no handler for them, so they counted for
  // nothing at all. Giving them their own fields keeps the breakdown honest
  // and means a future tile on the stats page is a UI change with history
  // already behind it, rather than a counter starting from zero.
  videoBlockedCount: 0,
  iframeBlockedCount: 0,
  socialPostBlockedCount: 0,
  lastBlocked: null,
  lastWebsiteBlocked: null,
};

let defaultBlocklist = [];
let compiledPatterns = [];
let defaultBlocklistSet = new Set();

// Resolves once the blocklist + compiled patterns are loaded. shouldBlock()
// awaits this so the very first request after a cold service-worker wake-up
// cannot leak through while defaultBlocklistSet is still empty.
let resolveReady;
let initReady = new Promise((resolve) => { resolveReady = resolve; });
let isReady = false;
function markReady() {
  if (!isReady) {
    isReady = true;
    resolveReady();
  }
}

// --- Namespaces that must never stand in for their children ----------------
//
// isUrlInDefaultBlocklist() blocks a host when the host OR ANY PARENT of it is
// listed. Right for `cdn.pornhub.com` matching `pornhub.com`; catastrophic
// when the parent is a namespace anyone can register under.
//
// This shipped: data/HOSTS.txt carried `www.blogspot.com`, and
// normalizeDomainForCache() strips `www.`, leaving `blogspot.com` — a public
// suffix — so the parent walk matched EVERY Blogger blog, Google's own
// included. `gob.mx`, listed bare, blocked every Mexican government site.
//
// The old defence was a hand-written list of 30 CDN parents, which held
// neither of those, because the set of namespaces is open-ended and a hand
// list cannot cover it. The Public Suffix List can, and it is intersected with
// the blocklist on every load so a bad entry arriving in a remote refresh is
// neutralised within the refresh interval rather than at the next release.
//
// Two curated lists remain, in shared/domain-policy.js: multi-tenant hosts the
// PSL does not name (b-cdn.net and friends), and the handful of public
// suffixes this project blocks wholesale on purpose (sex.hu).
const SHARED_CDN_PARENT_DOMAINS = (typeof DomainPolicy !== 'undefined')
  ? DomainPolicy.sharedHostParentSet()
  : new Set(['b-cdn.net', 'fastly.net', 'amazonaws.com', 'twimg.com',
             'fbcdn.net', 'cdninstagram.com', 'gstatic.com', 'ggpht.com']);

const INTENTIONAL_SUFFIX_BLOCKS = (typeof DomainPolicy !== 'undefined')
  ? DomainPolicy.blockedPublicSuffixSet()
  : new Set(['sex.hu', 'szex.hu']);

// Parsed data/public-suffixes.txt, and the small subset of it that actually
// appears in the current blocklist. Only the subset is consulted per request.
let publicSuffixList = null;
let blocklistPublicSuffixes = new Set();

async function loadPublicSuffixList() {
  if (publicSuffixList) return publicSuffixList;
  try {
    const res = await fetch(browserAPI.runtime.getURL('data/public-suffixes.txt'));
    publicSuffixList = self.PublicSuffix.parseList(await res.text());
  } catch (error) {
    // Fail closed on the SAFE side: with no list, nothing is treated as a
    // public suffix and parent matching behaves as it did before. The curated
    // lists above still apply.
    console.warn('ShieldHero: public suffix list unavailable', error);
    publicSuffixList = { exact: new Set(), wildcard: new Set(), exception: new Set() };
  }
  return publicSuffixList;
}

/**
 * Drop public-suffix entries from the effective blocklist. Runs after every
 * load or refresh, so the guard tracks the list rather than the release.
 *
 * They are REMOVED rather than merely skipped during the parent walk, because
 * `gob.mx` is in the list literally: an exact-match lookup for gob.mx hits
 * before the walk ever runs, so skipping parents alone still blocked the
 * Mexican government's own homepage. Removing the entry fixes both paths at
 * once and leaves isSharedCDNParent responsible only for the curated
 * multi-tenant hosts the PSL cannot name.
 *
 * The individually-listed children survive: the 15,316 explicit
 * `*.blogspot.com` adult blogs are separate entries and still block. Only the
 * namespace itself stops standing in for everything beneath it.
 */
async function applyPublicSuffixGuard() {
  const list = await loadPublicSuffixList();
  if (!self.PublicSuffix) return;
  const found = self.PublicSuffix.publicSuffixesAmong(defaultBlocklistSet, list);
  for (const intentional of INTENTIONAL_SUFFIX_BLOCKS) found.delete(intentional);
  blocklistPublicSuffixes = found;
  if (found.size === 0) return;
  for (const suffix of found) defaultBlocklistSet.delete(suffix);
  console.log(`ShieldHero: dropped ${found.size} public-suffix entr` +
    `${found.size === 1 ? 'y' : 'ies'} from the blocklist (each would have ` +
    `blocked an entire namespace):`, [...found].slice(0, 10).join(', '));
}

function isSharedCDNParent(domain) {
  return SHARED_CDN_PARENT_DOMAINS.has(domain);
}

// Performance optimization: Pattern and URL caching
let patternCache = new Map(); // Cache for compiled regex patterns
let urlCheckCache = new Map(); // Cache for URL blocking decisions
let keywordCheckCache = new Map(); // Cache for hostname keyword checks
const MAX_CACHE_SIZE = 1000; // Limit cache size to prevent memory bloat
let cacheVersion = 0; // Version to invalidate caches when patterns change

// The bundled blocklist (blocklist.json) is cached in storage.local in chunks
// so a worker wake doesn't re-parse 4 MB. There is no remote list: the cache
// is rebuilt from the bundled file whenever the extension version changes.
const BLOCKLIST_CACHE_META_KEY = 'pblocker_blocklist_meta_v2';
const BLOCKLIST_CACHE_CHUNK_PREFIX = 'pblocker_blocklist_chunk_v2_';
const BLOCKLIST_CACHE_CHUNK_SIZE = 5000;

let blocklistMeta = null;

// Cache management functions
function clearAllCaches() {
  patternCache.clear();
  urlCheckCache.clear();
  keywordCheckCache.clear();
  cacheVersion++;
}

function limitCacheSize(cache, maxSize) {
  if (cache.size > maxSize) {
    const keysToDelete = Array.from(cache.keys()).slice(0, cache.size - maxSize);
    keysToDelete.forEach(key => cache.delete(key));
  }
}

function addToCache(cache, key, value) {
  cache.set(key, value);
  limitCacheSize(cache, MAX_CACHE_SIZE);
}

function normalizeDomainForCache(domain) {
  // Remove www. prefix and normalize for consistent caching
  return (domain || '').trim().toLowerCase().replace(/^www\./, '');
}

// Accept ASCII labels, including ACE-encoded punycode labels that begin with
// "xn--". Each label must be 1-63 chars, alphanumeric or hyphen, may not start
// or end with a hyphen. The TLD may also be a punycode TLD ("xn--...").
//
// Hoisted: this was constructed inside isLikelyDomain, which runs once per
// domain — 204,222 RegExp constructions per blocklist load, and a load happens
// on every background wake.
const DOMAIN_LABEL_PATTERN = '(?!-)(?:xn--[a-z0-9-]{2,61}|[a-z0-9-]{1,63})(?<!-)';
const LIKELY_DOMAIN_RE = new RegExp(
  `^(?:${DOMAIN_LABEL_PATTERN}\\.)+${DOMAIN_LABEL_PATTERN}$`, 'i'
);

function isLikelyDomain(candidate) {
  if (!candidate) return false;
  if (candidate.length > 253) return false;
  return LIKELY_DOMAIN_RE.test(candidate);
}


function chunkArray(items, chunkSize) {
  const chunks = [];
  if (!Array.isArray(items) || chunkSize <= 0) return chunks;
  for (let i = 0; i < items.length; i += chunkSize) {
    chunks.push(items.slice(i, i + chunkSize));
  }
  return chunks;
}

async function loadBlocklistMeta() {
  try {
    const { [BLOCKLIST_CACHE_META_KEY]: meta } = await browserAPI.storage.local.get(BLOCKLIST_CACHE_META_KEY);
    blocklistMeta = meta || null;
    return blocklistMeta;
  } catch (error) {
    console.warn('ShieldHero: failed to load blocklist metadata', error);
    blocklistMeta = null;
    return null;
  }
}

function blocklistChunkKey(meta, index) {
  const generation = meta && typeof meta.generation === 'string' ? meta.generation : '';
  return generation
    ? `${BLOCKLIST_CACHE_CHUNK_PREFIX}${generation}_${index}`
    : `${BLOCKLIST_CACHE_CHUNK_PREFIX}${index}`;
}

function blocklistChunkKeys(meta) {
  if (!meta || !Number.isInteger(meta.chunkCount) || meta.chunkCount <= 0) return [];
  return Array.from({ length: meta.chunkCount }, (_, index) => blocklistChunkKey(meta, index));
}

function createBlocklistGeneration() {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  return `${Date.now().toString(36)}-${Math.random().toString(36).slice(2)}`;
}

async function removeBlocklistGeneration(meta) {
  const keys = blocklistChunkKeys(meta);
  if (keys.length > 0) await browserAPI.storage.local.remove(keys);
}

async function storeBlocklistInCache(domains) {
  if (!Array.isArray(domains) || domains.length === 0) return null;

  const previousMeta = blocklistMeta || (await loadBlocklistMeta());
  const uniqueSet = new Set();
  for (let index = 0; index < domains.length; index++) {
    const normalized = normalizeDomainForCache(domains[index]);
    if (isLikelyDomain(normalized)) uniqueSet.add(normalized);
    // Keep a large refresh cooperative with Firefox rendering.
    if (index > 0 && index % 5000 === 0) {
      await new Promise(resolve => setTimeout(resolve, 0));
    }
  }
  const uniqueDomains = Array.from(uniqueSet);

  const chunks = chunkArray(uniqueDomains, BLOCKLIST_CACHE_CHUNK_SIZE);

  const meta = {
    updatedAt: Date.now(),
    chunkCount: chunks.length,
    version: (previousMeta?.version || 0) + 1,
    generation: createBlocklistGeneration(),
    source: 'bundled',
    extVersion: EXTENSION_VERSION,
    domainCount: uniqueDomains.length
  };

  // Avoid one multi-megabyte storage serialization task. Small batches let the
  // browser render between writes; metadata is committed last so readers never
  // observe a partially written generation as current.
  for (let start = 0; start < chunks.length; start += 8) {
    const dataToStore = {};
    for (let index = start; index < Math.min(chunks.length, start + 8); index++) {
      dataToStore[blocklistChunkKey(meta, index)] = chunks[index];
    }
    await browserAPI.storage.local.set(dataToStore);
    await new Promise(resolve => setTimeout(resolve, 0));
  }
  await browserAPI.storage.local.set({ [BLOCKLIST_CACHE_META_KEY]: meta });
  blocklistMeta = meta;

  // Metadata switches readers to the complete new generation atomically.
  // Cleanup is best-effort: stale data costs space, but must not invalidate an
  // otherwise successful refresh.
  if (previousMeta) {
    try {
      await removeBlocklistGeneration(previousMeta);
    } catch (error) {
      console.warn('ShieldHero: failed to remove stale blocklist generation', error);
    }
  }
  return meta;
}

async function loadBlocklistFromCache() {
  const meta = blocklistMeta || (await loadBlocklistMeta());
  if (!meta || !meta.chunkCount) {
    return [];
  }

  const chunkKeys = blocklistChunkKeys(meta);
  const storedChunks = await browserAPI.storage.local.get(chunkKeys);
  const domains = [];

  for (let index = 0; index < chunkKeys.length; index++) {
    const key = chunkKeys[index];
    const chunk = storedChunks[key];
    if (!Array.isArray(chunk)) return [];
    // storeBlocklistInCache() normalized and validated every entry before it was
    // written, and metadata is committed last so a partial generation is never
    // read as current. Re-normalizing and re-validating 204k strings on every
    // background wake was re-verifying our own output.
    for (let j = 0; j < chunk.length; j++) {
      domains.push(chunk[j]);
    }
  }

  return domains;
}


// Utility: compile wildcard pattern to regex (with caching)
function patternToRegex(pattern) {
  // Check cache first
  const cacheKey = `${pattern}_${cacheVersion}`;
  if (patternCache.has(cacheKey)) {
    return patternCache.get(cacheKey);
  }
  
  // Escape regex special chars except * and ?
  const escaped = pattern
    .replace(/[.+^${}()|\[\]\\]/g, '\\$&')
    .replace(/\*/g, '.*')
    .replace(/\?/g, '.');
  const regex = new RegExp('^' + escaped + '$', 'i');
  
  // Cache the compiled regex
  addToCache(patternCache, cacheKey, regex);
  return regex;
}

function buildHostPatterns(patterns) {
  const compiled = [];
  // Pre-allocate array size for better memory efficiency
  compiled.length = patterns.length;
  let validCount = 0;
  
  for (let i = 0; i < patterns.length; i++) {
    try {
      const p = patterns[i];
      let regex;

      // `/regex/` entries match the URL directly. `title/…/` entries need the
      // page title, which does not exist yet at navigation time, so they are
      // skipped here and enforced by the content script once the page loads.
      if (typeof KeywordPattern !== 'undefined' && KeywordPattern.compileListEntry) {
        const listEntry = KeywordPattern.compileListEntry(p);
        if (listEntry.kind === 'title') continue;
        if (listEntry.kind === 'url') {
          if (listEntry.regex) compiled[validCount++] = listEntry.regex;
          continue;
        }
      } else if (typeof p === 'string' && /^\s*(title\s*)?\/.*\/[a-z]*\s*$/i.test(p)) {
        // The helper is missing (an environment where neither importScripts nor
        // the manifest loaded it). Falling through to the glob path would escape
        // the slashes and produce a pattern that silently matches nothing — the
        // user would see no error and no blocking. Handle the entry directly
        // instead, and say so, rather than failing quietly.
        console.warn('ShieldHero: keyword-pattern helper unavailable; compiling pattern directly:', p);
        const trimmed = p.trim();
        if (/^title/i.test(trimmed)) continue; // title patterns are page-level
        const close = trimmed.lastIndexOf('/');
        const body = trimmed.slice(1, close);
        const flags = trimmed.slice(close + 1);
        try {
          compiled[validCount++] = new RegExp(body, flags.indexOf('i') === -1 ? flags + 'i' : flags);
        } catch (err) {
          console.warn('ShieldHero: invalid pattern skipped:', p, err);
        }
        continue;
      }

      // A site, with or without a path. What that covers is decided in one
      // place, shared/validate-domain.js, which the content script reads too:
      // the two used to compile entries a copy each, and a site blocked on one
      // and not the other.
      regex = self.DomainValidate.siteEntryRegex(p);

      if (regex) {
        compiled[validCount++] = regex;
      }
    } catch (e) {
      console.warn('ShieldHero: Invalid pattern:', patterns[i], e);
    }
  }
  
  // Trim array to actual size to save memory
  compiled.length = validCount;
  return compiled;
}

// Conservative list of adult keywords in host labels (avoid false positives like "essex").
// Match rule: whole-label or hyphen-separated only (see hostnameMatchesAdultKeywords).
// Host-only adult keyword list lives in shared/host-keywords.js so the
// service worker and the content script can share the same source of truth.
// Foreign-language hosts often use Latin transliterations (bokep/yadong/sikis/seks etc.)
// because non-Latin domains become unreadable punycode.
// We keep `ADULT_HOST_KEYWORDS` as an alias for any in-file references that
// pre-date the shared module.
const ADULT_HOST_KEYWORDS = (typeof HostBlockKeywords !== 'undefined' && HostBlockKeywords.ADULT_HOST_KEYWORDS)
  ? HostBlockKeywords.ADULT_HOST_KEYWORDS
  : [
      // Same fallback list lives in shared/host-keywords.js. Keep both in sync
      // only if a future build path can't import the shared module.
      'porn','porno','pornos','xxx','xvideos','xhamster','xnxx','redtube',
      'youporn','brazzers','chaturbate','bongacams','cam4','pornhub',
      'spankbang','tube8','youjizz','nudography','onlyfans','erome',
      'hentai','hentaihaven','rule34','seks','sikis','bokep','yadong',
      'pornoizle','tubeporn'
    ];

// Strict host matcher. The implementation lives in shared/host-keywords.js
// (matchesAdultKeywordHost) so background.js and content.js agree on the
// same whole-label / hyphen-bounded rules and the same keyword list. This
// wrapper adds a small per-hostname cache.
function hostnameMatchesAdultKeywords(hostname) {
  if (typeof keywordCheckCache !== 'undefined' && keywordCheckCache.has(hostname)) {
    return keywordCheckCache.get(hostname);
  }
  const result = (typeof HostBlockKeywords !== 'undefined' && HostBlockKeywords.matchesAdultKeywordHost)
    ? HostBlockKeywords.matchesAdultKeywordHost(hostname)
    : hostnameMatchesAdultKeywordsFallback(hostname);
  if (typeof keywordCheckCache !== 'undefined') {
    addToCache(keywordCheckCache, hostname, result);
  }
  return result;
}

// ASCII-only fallback for environments where the shared module is absent
// (e.g. when importScripts failed). Mirrors the strict matcher in
// shared/host-keywords.js.
function hostnameMatchesAdultKeywordsFallback(hostname) {
  if (!hostname) return false;
  const labels = String(hostname).split('.');
  for (const label of labels) {
    if (!label) continue;
    const lowerLabel = label.toLowerCase();
    for (const k of ADULT_HOST_KEYWORDS) {
      if (!k) continue;
      if (lowerLabel === k) return true;
      if (lowerLabel.endsWith('-' + k)) return true;
      if (lowerLabel.startsWith(k + '-')) return true;
    }
  }
  return false;
}

// The settings as stored (for read-modify-write). Decisions use
// getEffectiveSettings, which applies ShieldHero's managed state.
async function getSettings() {
  const { [SETTINGS_KEY]: settings } = await browserAPI.storage.local.get(SETTINGS_KEY);
  return { ...DEFAULT_SETTINGS, ...(settings || {}) };
}

// The settings the engine runs with: every protection on and the managed
// sites added while ShieldHero is on, nothing blocked while it is off.
async function getEffectiveSettings() {
  const [{ [SETTINGS_KEY]: settings }, state] = await Promise.all([
    browserAPI.storage.local.get(SETTINGS_KEY),
    managedState()
  ]);
  return SH.effectiveSettings(settings, state);
}

async function setSettings(newSettings) {
  await browserAPI.storage.local.set({ [SETTINGS_KEY]: newSettings });
}

// Whether an entry on the user's blocklist already blocks this host's whole
// site, read the way navigation reads it (shared/validate-domain.js). Path
// entries, /patterns/, title rules and notes don't.
function blocklistCoversHost(host, patterns) {
  return self.DomainValidate.blocksWholeSite(patterns, host);
}

/**
 * The "Block" button beside a search result (content.js): add the site the
 * user confirmed to their blocklist. Adding only ever tightens protection, so
 * no PIN or Pact is asked; a whitelisted site is refused rather than silently
 * left open, since the whitelist would override the new entry anyway.
 */
async function quickBlockSite(rawHost) {
  const validate = self.DomainValidate && self.DomainValidate.validateDomain;
  const host = validate ? validate(String(rawHost || '')) : null;
  if (!host || host.indexOf('.') === -1) return { ok: false, reason: 'invalid' };
  if (await isWhitelisted(`https://${host}/`)) return { ok: false, reason: 'whitelisted', host };
  const settings = await getSettings();
  const patterns = Array.isArray(settings.customPatterns) ? settings.customPatterns.slice() : [];
  if (blocklistCoversHost(host, patterns)) return { ok: true, host, already: true };
  patterns.push(host);
  await setSettings({ ...settings, customPatterns: patterns });
  return { ok: true, host };
}

/**
 * Persist any missing defaults, but ONLY when something is actually missing.
 *
 * This used to be an unconditional `setSettings(await getSettings())` on every
 * background start. storage.local.set fires storage.onChanged whether or not
 * the value changed, and that event has two expensive subscribers: this file
 * (rebuildCompiledPatterns + checkExtensionStateChange + updateDnrRules) and
 * every content script in every open tab (loadSettings + a full
 * processContent). Firefox and Chrome both suspend an idle MV3 background, so
 * every wake-up re-ran initialization here and forced a full page re-scan in
 * each open tab — the cost scaling with how many tabs the user had open.
 *
 * A wake must be observationally silent: starting up is not a settings change.
 */
async function ensureSettingsDefaults() {
  const { [SETTINGS_KEY]: stored } = await browserAPI.storage.local.get(SETTINGS_KEY);
  const merged = { ...DEFAULT_SETTINGS, ...(stored || {}) };
  if (!settingsEqual(stored, merged)) {
    await browserAPI.storage.local.set({ [SETTINGS_KEY]: merged });
  }
  return merged;
}

function settingsEqual(stored, merged) {
  if (!stored || typeof stored !== 'object') return false;
  const storedKeys = Object.keys(stored);
  const mergedKeys = Object.keys(merged);
  // A key present in defaults but absent from storage must still be written,
  // which is what makes this safe for profiles that predate a new setting.
  if (storedKeys.length !== mergedKeys.length) return false;
  for (const key of mergedKeys) {
    const a = stored[key];
    const b = merged[key];
    if (a === b) continue;
    // Arrays (customPatterns, trustedImageDomains) need a value comparison.
    if (JSON.stringify(a) !== JSON.stringify(b)) return false;
  }
  return true;
}

async function getWhitelist() {
  const { [WHITELIST_KEY]: whitelist } = await browserAPI.storage.local.get(WHITELIST_KEY);
  return whitelist || [];
}

// ============================================
// AUDIT LOGGING SYSTEM
// ============================================

// ============================================
// BLOCK EVENT BATCHING
// ============================================
//
// One blocked image used to cost roughly eleven storage/IPC round-trips:
// updateStats (2 reads + 1 write), logBlockedPage (a read of a 1000-entry
// array, a filter over it, a write, then updateTopDomains' read + sort + write
// and updateDailyHistory's read + write) and bumpTabBadge (a badge read and two
// writes). None of them awaited each other, so a page that blocked forty images
// issued hundreds of concurrent transactions — and, being unserialised
// read-modify-writes on shared keys, they also lost counts.
//
// Firefox's storage.local is IndexedDB-backed and commits each set as its own
// transaction against the same disk the page is loading from, which is why this
// read as whole-machine lag rather than one slow tab.
//
// Everything accumulates in memory and commits in a single write. Batching is
// also what makes the counters correct: one reader, one writer, no interleaving.
const BLOCK_FLUSH_MS = 1500;
const BADGE_FLUSH_MS = 250;
const PENDING_AUDIT_MAX = AUDIT_MAX_ENTRIES;

const pendingBlocks = {
  stats: Object.create(null),      // stat type -> count
  audit: [],                       // {url, timestamp, reason}
  domains: Object.create(null),    // hostname -> count
  days: Object.create(null),       // YYYY-MM-DD -> count
  lastWebsiteBlocked: null,
  lastBlockedAt: null
};
const pendingBadges = new Map();   // tabId -> delta
let blockFlushTimer = null;
let badgeFlushTimer = null;
// Serialised so two flushes can never interleave their read-modify-write.
let blockFlushChain = Promise.resolve();

function hasPendingBlocks() {
  return pendingBlocks.audit.length > 0 ||
    Object.keys(pendingBlocks.stats).length > 0 ||
    Object.keys(pendingBlocks.domains).length > 0 ||
    Object.keys(pendingBlocks.days).length > 0;
}

/**
 * Record one block. Cheap and synchronous: no storage, no IPC.
 */
function queueBlockEvent(type, { url = '', title = '', reason = '', tabId, count = 1 } = {}) {
  const n = Number.isFinite(count) && count > 0 ? Math.floor(count) : 1;
  pendingBlocks.stats[type] = (pendingBlocks.stats[type] || 0) + 1;
  pendingBlocks.lastBlockedAt = new Date().toISOString();

  if (type === 'website_blocked') {
    pendingBlocks.lastWebsiteBlocked = {
      url, title, reason, timestamp: pendingBlocks.lastBlockedAt
    };
  }

  if (url) {
    pendingBlocks.audit.push({ url, timestamp: Date.now(), reason: reason || type });
    // Bounded in memory as well as on disk, so a hostile page cannot grow this
    // between flushes. The tail is what the log keeps anyway.
    if (pendingBlocks.audit.length > PENDING_AUDIT_MAX) {
      pendingBlocks.audit.splice(0, pendingBlocks.audit.length - PENDING_AUDIT_MAX);
    }
    const domain = auditDomainFor(url);
    if (domain) pendingBlocks.domains[domain] = (pendingBlocks.domains[domain] || 0) + 1;
    const day = localDay(new Date());
    pendingBlocks.days[day] = (pendingBlocks.days[day] || 0) + 1;
  }

  if (typeof tabId === 'number' && tabId >= 0) {
    pendingBadges.set(tabId, (pendingBadges.get(tabId) || 0) + n);
    if (!badgeFlushTimer) badgeFlushTimer = setTimeout(flushBadges, BADGE_FLUSH_MS);
  }

  if (!blockFlushTimer) blockFlushTimer = setTimeout(flushBlockEvents, BLOCK_FLUSH_MS);
}

function auditDomainFor(url) {
  try {
    return new URL(url).hostname.replace(/^www\./, '');
  } catch (_) {
    return '';
  }
}

function flushBlockEvents() {
  if (blockFlushTimer) { clearTimeout(blockFlushTimer); blockFlushTimer = null; }
  blockFlushChain = blockFlushChain
    .then(commitPendingBlocks)
    .catch(error => console.error('ShieldHero: failed to flush block events', error));
  return blockFlushChain;
}

async function commitPendingBlocks() {
  if (!hasPendingBlocks()) return;

  // Take the buffer first: anything recorded while this awaits belongs to the
  // next flush, not this one, and must not be dropped by the reset below.
  const batch = {
    stats: pendingBlocks.stats,
    audit: pendingBlocks.audit,
    domains: pendingBlocks.domains,
    days: pendingBlocks.days,
    lastWebsiteBlocked: pendingBlocks.lastWebsiteBlocked,
    lastBlockedAt: pendingBlocks.lastBlockedAt
  };
  pendingBlocks.stats = Object.create(null);
  pendingBlocks.audit = [];
  pendingBlocks.domains = Object.create(null);
  pendingBlocks.days = Object.create(null);
  pendingBlocks.lastWebsiteBlocked = null;
  pendingBlocks.lastBlockedAt = null;

  const totalEvents = Object.values(batch.stats).reduce((sum, n) => sum + n, 0);

  // ONE read and ONE write for the whole batch, where there used to be five
  // read-modify-write pairs per blocked element.
  const store = await browserAPI.storage.local.get([
    BLOCKED_STATS_KEY, DAILY_STATS_KEY, AUDIT_BLOCKED_KEY, TOP_DOMAINS_KEY, DAILY_HISTORY_KEY
  ]);

  const stats = { ...DEFAULT_STATS, ...(store[BLOCKED_STATS_KEY] || {}) };
  stats.blockedCount = (stats.blockedCount || 0) + totalEvents;
  if (batch.lastBlockedAt) stats.lastBlocked = batch.lastBlockedAt;
  if (batch.lastWebsiteBlocked) stats.lastWebsiteBlocked = batch.lastWebsiteBlocked;
  for (const [type, n] of Object.entries(batch.stats)) {
    const field = STAT_FIELD_BY_TYPE[type];
    if (field) stats[field] = (stats[field] || 0) + n;
  }

  // toDateString(), not an ISO date: popup.js compares this field against
  // `new Date().toDateString()` and treats any mismatch as a new day, so an
  // ISO key here would make the popup read zero all day.
  const today = new Date().toDateString();
  const storedDaily = store[DAILY_STATS_KEY] || {};
  const daily = storedDaily.date === today
    ? { ...storedDaily }
    : {
        date: today, blockedToday: 0, websiteBlocked: 0, imageBlocked: 0,
        imageAiBlocked: 0, searchResultBlocked: 0,
        videoBlocked: 0, iframeBlocked: 0, socialPostBlocked: 0
      };
  daily.blockedToday = (daily.blockedToday || 0) + totalEvents;
  for (const [type, n] of Object.entries(batch.stats)) {
    const field = DAILY_FIELD_BY_TYPE[type];
    if (field) daily[field] = (daily[field] || 0) + n;
  }

  const cutoff = Date.now() - (AUDIT_RETENTION_DAYS * 24 * 60 * 60 * 1000);
  let auditLog = (store[AUDIT_BLOCKED_KEY] || []).concat(batch.audit)
    .filter(item => item && item.timestamp >= cutoff);
  if (auditLog.length > AUDIT_MAX_ENTRIES) auditLog = auditLog.slice(-AUDIT_MAX_ENTRIES);

  const domains = { ...(store[TOP_DOMAINS_KEY] || {}) };
  for (const [domain, n] of Object.entries(batch.domains)) {
    domains[domain] = (domains[domain] || 0) + n;
  }
  const topDomains = Object.fromEntries(
    Object.entries(domains).sort((a, b) => b[1] - a[1]).slice(0, 100)
  );

  const history = { ...(store[DAILY_HISTORY_KEY] || {}) };
  for (const [day, n] of Object.entries(batch.days)) {
    history[day] = (history[day] || 0) + n;
  }
  const historyCutoff = new Date();
  historyCutoff.setDate(historyCutoff.getDate() - 30);
  const historyCutoffKey = localDay(historyCutoff);
  for (const day of Object.keys(history)) {
    if (day < historyCutoffKey) delete history[day];
  }

  await browserAPI.storage.local.set({
    [BLOCKED_STATS_KEY]: stats,
    [DAILY_STATS_KEY]: daily,
    [AUDIT_BLOCKED_KEY]: auditLog,
    [TOP_DOMAINS_KEY]: topDomains,
    [DAILY_HISTORY_KEY]: history
  });
}

// Every block type content.js can report needs an entry in BOTH maps, or the
// event lands in the grand total with no line of its own. tests/message-
// contract.test.js asserts the two maps and the listener stay in step with
// what the content script actually sends.
const STAT_FIELD_BY_TYPE = {
  website_blocked: 'websiteBlockedCount',
  image_filtered: 'imageBlockedCount',
  image_ai_filtered: 'aiImageBlockedCount',
  search_result_filtered: 'searchResultBlockedCount',
  video_filtered: 'videoBlockedCount',
  iframe_filtered: 'iframeBlockedCount',
  social_post_filtered: 'socialPostBlockedCount'
};

const DAILY_FIELD_BY_TYPE = {
  website_blocked: 'websiteBlocked',
  image_filtered: 'imageBlocked',
  image_ai_filtered: 'imageAiBlocked',
  search_result_filtered: 'searchResultBlocked',
  video_filtered: 'videoBlocked',
  iframe_filtered: 'iframeBlocked',
  social_post_filtered: 'socialPostBlocked'
};

/**
 * Apply the accumulated badge deltas, one read and one write per tab rather
 * than three API calls per blocked element. bumpTabBadge still reads the badge
 * back rather than keeping its own tally, because the worker is torn down while
 * the badge text the browser is drawing survives.
 */
async function flushBadges() {
  badgeFlushTimer = null;
  const batch = new Map(pendingBadges);
  pendingBadges.clear();
  for (const [tabId, delta] of batch) {
    await bumpTabBadge(tabId, delta);
  }
}

// Commit before the browser tears the background down, so the tail of a session
// is not lost. Both Firefox event pages and Chrome service workers fire this.
try {
  browserAPI.runtime.onSuspend.addListener(() => {
    flushBadges();
    flushBlockEvents();
  });
} catch (_) {
  // Not implemented in this build; the timers still commit during normal use.
}

// Track extension state for disable event logging
let lastExtensionState = null;
let extensionDisabledTime = null;

// Log extension state change (enable/disable)
async function logExtensionStateChange(enabled, method = 'Manual toggle') {
  try {
    const { [AUDIT_DISABLED_KEY]: disabledLog } = await browserAPI.storage.local.get(AUDIT_DISABLED_KEY);
    let log = disabledLog || [];

    const timestamp = Date.now();

    if (!enabled) {
      extensionDisabledTime = timestamp;
      await handleStreakBreak();
    } else {
      await runResume().catch(() => {});
    }

    let duration = null;
    if (enabled && extensionDisabledTime) {
      duration = timestamp - extensionDisabledTime;
      extensionDisabledTime = null;
    }

    const entry = {
      enabled: enabled,
      timestamp: timestamp,
      method: method,
      duration: duration,
      endTimestamp: enabled && extensionDisabledTime ? timestamp : null
    };

    log.push(entry);

    const cutoffDate = Date.now() - (AUDIT_RETENTION_DAYS * 24 * 60 * 60 * 1000);
    log = log.filter(item => item.timestamp >= cutoffDate);

    if (log.length > AUDIT_MAX_ENTRIES) {
      log = log.slice(-AUDIT_MAX_ENTRIES);
    }

    await browserAPI.storage.local.set({ [AUDIT_DISABLED_KEY]: log });
  } catch (error) {
    console.error('ShieldHero: Failed to log extension state change', error);
  }
}

// The run ends (runEnd, at the end of this file).
async function handleStreakBreak() {
  try {
    await runEnd();
  } catch (error) {
    console.error('ShieldHero: Failed to handle streak break', error);
  }
}

async function initializeExtensionStateTracking() {
  const settings = await getEffectiveSettings();
  lastExtensionState = settings.enabled;

  if (settings.enabled) {
    const { [STREAK_START_KEY]: existing } = await browserAPI.storage.local.get(STREAK_START_KEY);
    if (!existing) {
      await browserAPI.storage.local.set({ [STREAK_START_KEY]: Date.now() });
    }
  }
}

// Check for extension state changes
async function checkExtensionStateChange(method = 'Manual toggle') {
  const settings = await getEffectiveSettings();
  const currentState = settings.enabled;

  if (lastExtensionState !== null && lastExtensionState !== currentState) {
    // State changed - log it
    await logExtensionStateChange(currentState, method);
  }

  lastExtensionState = currentState;
}

// ============================================
// END AUDIT LOGGING SYSTEM
// ============================================

async function cleanExpiredWhitelist() {
  const whitelist = await getWhitelist();
  const now = Date.now();
  const cleaned = whitelist.filter(item => 
    item.type === 'permanent' || (item.expiresAt && item.expiresAt > now)
  );
  
  if (cleaned.length !== whitelist.length) {
    await browserAPI.storage.local.set({ [WHITELIST_KEY]: cleaned });
  }
  
  return cleaned;
}

async function isWhitelisted(url) {
  try {
    // While ShieldHero is on there is no allow-list.
    if ((await managedState()).active) return false;
    const whitelist = await cleanExpiredWhitelist();
    if (whitelist.length === 0) return false;

    const urlObj = new URL(url);
    const hostname = urlObj.hostname.replace(/^www\./, '');
    const pathname = urlObj.pathname || '/';
    // Path scoping lives in shared/validate-domain.js. If that failed to load
    // (e.g. importScripts unavailable), fall back to allowing only whole-domain
    // entries so a path-scoped entry can never accidentally allow everything.
    const pathMatches = (self.DomainValidate && self.DomainValidate.whitelistPathMatches)
      ? self.DomainValidate.whitelistPathMatches
      : (_p, storedPath) => !storedPath;

    // Use for loop for better performance and early exit
    for (let i = 0; i < whitelist.length; i++) {
      const item = whitelist[i];
      const whitelistDomain = item.domain.replace(/^www\./, '');

      // Host must match first (exact, then subdomain).
      const hostOk = hostname === whitelistDomain || hostname.endsWith('.' + whitelistDomain);
      if (!hostOk) continue;

      // A whole-domain entry (no path) allows the whole host; a path-scoped
      // entry only allows matching paths. On a path miss keep scanning — another
      // entry for the same host may still match.
      if (pathMatches(pathname, item.path)) return true;
    }

    return false;
  } catch (error) {
    console.error('ShieldHero: Error checking whitelist', error);
    return false;
  }
}

async function loadDefaultBlocklist() {
  // The cache holds the bundled list of the version that wrote it. A new
  // version brings a new blocklist.json, so its cache is rebuilt.
  try {
    const meta = blocklistMeta || (await loadBlocklistMeta());
    if (meta && meta.extVersion === EXTENSION_VERSION) {
      const cachedDomains = await loadBlocklistFromCache();
      if (Array.isArray(cachedDomains) && cachedDomains.length > 0) {
        defaultBlocklist = cachedDomains;
        defaultBlocklistSet = new Set(defaultBlocklist);
        await applyPublicSuffixGuard();
        console.log(`ShieldHero: Loaded ${cachedDomains.length} domains from cached blocklist`);
        return;
      }
    }
  } catch (error) {
    console.warn('ShieldHero: failed to load cached blocklist', error);
  }

  try {
    const res = await fetch(browserAPI.runtime.getURL('blocklist.json'));
    const list = await res.json();
    defaultBlocklist = Array.isArray(list) ? list.map(normalizeDomainForCache).filter(isLikelyDomain) : [];
    defaultBlocklistSet = new Set(defaultBlocklist);
    await applyPublicSuffixGuard();
    console.log(`ShieldHero: Loaded ${defaultBlocklist.length} domains from packaged blocklist`);
    // Into the chunk cache, so the next wake is cheap.
    const meta = await storeBlocklistInCache(defaultBlocklist);
    if (meta) blocklistMeta = meta;
  } catch (e) {
    defaultBlocklist = [];
    defaultBlocklistSet = new Set();
    console.error('ShieldHero: failed to load packaged blocklist', e);
  }
}

/**
 * Strip comment lines and unescape the rest before a stored list reaches any
 * matcher. Mirrors content.js — both defer to shared/keyword-pattern.js so the
 * two sides cannot disagree about what counts as a comment.
 */
function liveListEntries(list) {
  if (!Array.isArray(list)) return [];
  if (typeof KeywordPattern !== 'undefined' && KeywordPattern.effectiveEntries) {
    return KeywordPattern.effectiveEntries(list);
  }
  return list
    .map((entry) => String(entry == null ? '' : entry).trim())
    .filter((entry) => entry && entry.charAt(0) !== '#' && entry.charAt(0) !== '!');
}

// ShieldHero's managed keywords as one regex, matched against addresses.
let managedKeywordRe = null;

async function rebuildCompiledPatterns() {
  // Clear caches when rebuilding patterns
  clearAllCaches();

  // Effective: the user's own entries plus ShieldHero's managed sites.
  const settings = await getEffectiveSettings();
  const patternSources = [];

  // liveListEntries drops the user's comment lines: a '# note' compiled into a
  // host pattern would block whatever domain the note happened to mention.
  const customPatterns = liveListEntries(settings.customPatterns);
  for (let i = 0; i < customPatterns.length; i++) {
    if (customPatterns[i]) patternSources.push(customPatterns[i]);
  }

  const uniquePatterns = [...new Set(patternSources)];
  compiledPatterns = buildHostPatterns(uniquePatterns);
  managedKeywordRe = settings.enabled ? SH.keywordRegex(settings.shieldheroKeywords) : null;

  console.log(
    `ShieldHero: Compiled ${compiledPatterns.length} URL patterns with ${defaultBlocklistSet.size} host entries`
  );
}

function urlMatchesCompiled(urlStr) {
  // Early exit optimization - use for loop instead of some() for better performance
  for (let i = 0; i < compiledPatterns.length; i++) {
    if (compiledPatterns[i].test(urlStr)) {
      return true;
    }
  }
  return false;
}

function isHttpUrl(urlStr) {
  return urlStr.startsWith('http://') || urlStr.startsWith('https://');
}


function isUrlInDefaultBlocklist(urlStr) {
  try {
    const { hostname } = new URL(urlStr);
    const normalized = normalizeDomainForCache(hostname);
    if (!normalized) return false;
    
    // Exact match (fastest)
    if (defaultBlocklistSet.has(normalized)) {
      return true;
    }
    
    // Parent-domain matching, skipping shared CDN parents
    const labels = normalized.split('.');
    for (let i = 1; i < labels.length - 1; i++) {
      const candidate = labels.slice(i).join('.');
      if (isSharedCDNParent(candidate)) continue;
      if (defaultBlocklistSet.has(candidate)) {
        return true;
      }
    }

  } catch (error) {
    // Ignore parsing errors and treat as not blocked
  }
  return false;
}

async function shouldBlock(urlStr) {
  if (!isHttpUrl(urlStr)) return false;

  // Cold-start safety: if the service worker just woke up and the blocklist
  // hasn't finished loading, wait for init to complete before deciding.
  // After the first ready-resolve this branch is a single boolean check.
  if (!isReady) {
    await initReady;
  }

  // AGGRESSIVE CACHING OPTIMIZATION: Check URL cache first (with cache version for invalidation)
  const cacheKey = `${urlStr}_${cacheVersion}`;
  const cachedResult = urlCheckCache.get(cacheKey);
  if (cachedResult !== undefined) {
    return cachedResult;
  }
  
  const u = new URL(urlStr);
  // never block extension pages
  if (u.protocol === 'moz-extension:' || u.protocol === 'chrome-extension:') {
    urlCheckCache.set(cacheKey, false);
    return false;
  }

  // The ShieldHero service itself is never blocked.
  if (urlStr.startsWith(SH.SERVICE + '/') || urlStr === SH.SERVICE) {
    urlCheckCache.set(cacheKey, false);
    return false;
  }

  // Check whitelist first - if whitelisted, never block (there is no
  // allow-list while ShieldHero is on; see isWhitelisted).
  if (await isWhitelisted(urlStr)) {
    urlCheckCache.set(cacheKey, false);
    return false;
  }

  const settings = await getEffectiveSettings();
  if (!settings.enabled) {
    urlCheckCache.set(cacheKey, false);
    return false;
  }

  let shouldBlockResult = false;

  const hostname = u.hostname.toLowerCase();
  if (isUrlInDefaultBlocklist(urlStr)) {
    shouldBlockResult = true;
  } else if (SH.allowedPath(urlStr, settings.shieldheroAllowPaths)) {
    // An allowed path (ShieldHero's allowPaths): the name alone doesn't block
    // it. The adult-site list above still does, and so do Reddit's NSFW flag
    // and the image checks in the page.
    shouldBlockResult = false;
  } else if (urlMatchesCompiled(urlStr)) {
    shouldBlockResult = true;
  } else if (settings.useSmartBlocking && hostnameMatchesAdultKeywords(hostname)) {
    shouldBlockResult = true;
  } else if (managedKeywordRe && SH.urlHasKeyword(urlStr, managedKeywordRe)) {
    shouldBlockResult = true;
  }

  // A site shown through Google Translate or the Wayback Machine is still that
  // site, and is checked as itself (shared/proxied-url.js).
  const proxiedTarget = self.ProxiedUrl ? self.ProxiedUrl.unwrap(urlStr) : null;
  if (!shouldBlockResult && proxiedTarget) {
    shouldBlockResult = await shouldBlock(proxiedTarget);
  }

  // A proxied site's own check made that choice for itself, and is cached
  // under its own address.
  if (!(proxiedTarget && !shouldBlockResult)) {
    urlCheckCache.set(cacheKey, shouldBlockResult);
    limitCacheSize(urlCheckCache, MAX_CACHE_SIZE);
  }
  return shouldBlockResult;
}

// Message listener for content script communications
// --- Toolbar badge: what this tab blocked -----------------------------------
// Ambient proof the extension is working even when nothing visible happens,
// which is the job the per-result card used to do on search pages.

const BADGE_CAP = 99;
const BADGE_CAP_TEXT = '99+';

/**
 * Read the badge back from the browser rather than keeping a per-tab tally in a
 * variable. Under MV3 the service worker is torn down after ~30s idle, which
 * would reset a Map while the badge text itself survives — the count would jump
 * from "12" to "1" on the next block. The badge is its own source of truth.
 */
// The display preference is read once and cached: bumpTabBadge is called for
// every blocked image on a scrolling page, and a storage round-trip per block
// would be a lot of churn for a setting that changes once in a blue moon.
let cachedBlockCountDisplay = null;

async function getBlockCountDisplay() {
  if (cachedBlockCountDisplay) return cachedBlockCountDisplay;
  try {
    const settings = await getSettings();
    cachedBlockCountDisplay = settings.blockCountDisplay === 'floating' ? 'floating' : 'badge';
  } catch (_) {
    cachedBlockCountDisplay = 'badge';
  }
  return cachedBlockCountDisplay;
}

async function bumpTabBadge(tabId, by) {
  if (typeof tabId !== 'number' || tabId < 0) return;
  // With the count in the page there must be nothing on the icon, or the same
  // blocks get reported twice in two places.
  if (await getBlockCountDisplay() !== 'badge') return;
  const increment = Number.isFinite(by) && by > 0 ? Math.floor(by) : 1;
  try {
    const current = await browserAPI.action.getBadgeText({ tabId });
    if (current === BADGE_CAP_TEXT) return; // already capped; stop counting
    const total = (parseInt(current, 10) || 0) + increment;
    await browserAPI.action.setBadgeText({
      tabId,
      text: total > BADGE_CAP ? BADGE_CAP_TEXT : String(total)
    });
    await browserAPI.action.setBadgeBackgroundColor({ tabId, color: '#0d3b31' });
  } catch (_) {
    // Badge support varies (and getBadgeText is unavailable on some Firefox
    // versions). Never let a cosmetic counter break the block that triggered it.
  }
}

/**
 * Wipe every tab's badge — used when the count moves into the page, so a number
 * left on the icon does not sit there permanently reporting a stale total.
 */
async function clearAllTabBadges() {
  try {
    const tabs = await browserAPI.tabs.query({});
    for (const tab of tabs) clearTabBadge(tab.id);
  } catch (_) {
    // tabs.query unavailable; the badges will clear on their next navigation.
  }
}

function clearTabBadge(tabId) {
  if (typeof tabId !== 'number' || tabId < 0) return;
  try {
    const result = browserAPI.action.setBadgeText({ tabId, text: '' });
    if (result && typeof result.catch === 'function') result.catch(() => {});
  } catch (_) {}
}

// A committed navigation starts a fresh count. Two signals, because neither is
// available everywhere: `changeInfo.url` catches history-driven navigation (how
// search engines switch verticals) but is withheld from Firefox without the
// "tabs" permission, which this extension does not request; `status === 'loading'`
// needs no permission but only fires on a real page load.
try {
  browserAPI.tabs.onUpdated.addListener((tabId, changeInfo) => {
    if (!changeInfo) return;
    if (typeof changeInfo.url === 'string' || changeInfo.status === 'loading') {
      clearTabBadge(tabId);
    }
  });
} catch (_) {
  // tabs.onUpdated unavailable in this build; the badge just accumulates.
}

// The page a block happened on: the content script reports it, but a message
// without one still has the sender's own URL.
function senderUrl(message, sender) {
  if (typeof message?.url === 'string' && message.url) return message.url;
  if (typeof sender?.url === 'string' && sender.url) return sender.url;
  return '';
}

// True for the extension's own pages (options, popup, audit). A content
// script's sender URL is the web page it runs in.
function isExtensionPageSender(sender) {
  try {
    const origin = browserAPI.runtime.getURL('');
    return typeof sender?.url === 'string' && sender.url.startsWith(origin);
  } catch (_) {
    return false;
  }
}

// The answer to { type: 'shieldhero:getState' } (and 'shieldhero:refresh').
async function shieldheroStateReply() {
  const state = await managedState();
  return {
    active: state.active,
    managed: true,
    lastHello: shieldhero.lastHello(),
    version: EXTENSION_VERSION,
    custom: state.custom.slice(),
    keywords: state.keywords.slice(),
    scanPages: state.scanPages,
    allowPaths: (state.allowPaths || []).slice(),
    configTime: state.configTime || 0
  };
}

function refuseManaged(sendResponse) {
  sendResponse({ ok: false, success: false, error: SH.MANAGED_ERROR, managed: true });
  return false;
}

browserAPI.runtime.onMessage.addListener((message, sender, sendResponse) => {
  // Anything without a string type is not ours.
  if (!message || typeof message.type !== 'string') return false;
  // Messages addressed to the offscreen document are handled there.
  if (message.target === 'offscreen-ai') return false;
  // A content script talking to us is browsing activity.
  if (sender && sender.tab) helloIfStale();

  // --- ShieldHero ---
  if (message.type === 'shieldhero:getState') {
    shieldheroStateReply().then(sendResponse, () => sendResponse({ active: true, managed: true, lastHello: 0, version: EXTENSION_VERSION }));
    return true;
  }
  if (message.type === 'shieldhero:refresh') {
    shieldhero.hello('page').then(() => shieldheroStateReply()).then(sendResponse,
      () => shieldheroStateReply().then(sendResponse));
    return true;
  }

  // Removed BlockNSFW features: the Pact, Storm Mode / Risk Hours, followed
  // lists and the update check. Their pages get a plain refusal.
  if (message.type.startsWith('pact_') || message.type.startsWith('boost_')) {
    return refuseManaged(sendResponse);
  }

  // The block notifications are the hot path — one message per blocked image
  // on a page that can hold hundreds. They only touch memory here; the storage
  // write happens once per batch. See queueBlockEvent.
  if (message.type === 'image_filtered') {
    queueBlockEvent('image_filtered', {
      url: senderUrl(message, sender),
      reason: 'Image filtered',
      tabId: sender?.tab?.id
    });
    sendResponse({ success: true });
  } else if (message.type === 'image_ai_filtered') {
    queueBlockEvent('image_ai_filtered', {
      url: senderUrl(message, sender),
      reason: 'AI image filtered',
      tabId: sender?.tab?.id
    });
    sendResponse({ success: true });
  } else if (message.type === 'website_blocked') {
    queueBlockEvent('website_blocked', {
      url: message.url,
      title: message.title,
      reason: message.reason || 'Pattern match',
      tabId: sender?.tab?.id
    });
    sendResponse({ success: true });
  } else if (message.type === 'search_result_filtered') {
    queueBlockEvent('search_result_filtered', {
      url: senderUrl(message, sender),
      reason: 'Search results filtered',
      tabId: sender?.tab?.id,
      count: typeof message.count === 'number' ? message.count : 1
    });
    sendResponse({ success: true });
  } else if (message.type === 'video_filtered') {
    queueBlockEvent('video_filtered', {
      url: senderUrl(message, sender),
      reason: 'Video filtered',
      tabId: sender?.tab?.id,
      count: typeof message.count === 'number' ? message.count : 1
    });
    sendResponse({ success: true });
  } else if (message.type === 'iframe_filtered') {
    queueBlockEvent('iframe_filtered', {
      url: senderUrl(message, sender),
      reason: 'Embedded frame filtered',
      tabId: sender?.tab?.id
    });
    sendResponse({ success: true });
  } else if (message.type === 'social_post_filtered') {
    queueBlockEvent('social_post_filtered', {
      url: senderUrl(message, sender),
      reason: 'Social posts filtered',
      tabId: sender?.tab?.id,
      count: typeof message.count === 'number' ? message.count : 1
    });
    sendResponse({ success: true });
  } else if (SH.isWeakeningMessage(message)) {
    // Weakening requests are refused while ShieldHero is on. While it is off
    // nothing is blocked anyway, and the features they belonged to are gone.
    managedState().then((state) => {
      sendResponse(state.active
        ? { ok: false, success: false, error: SH.MANAGED_ERROR, managed: true }
        : { ok: false, success: false, error: 'unavailable' });
    }, () => sendResponse({ ok: false, success: false, error: SH.MANAGED_ERROR, managed: true }));
    return true;
  } else if (message.type === 'subscription_list') {
    // Lists you follow are not part of ShieldHero (no downloads).
    sendResponse({ success: true, subscriptions: [] });
  } else if (message.type.startsWith('subscription_')) {
    sendResponse({ ok: false, success: false, error: 'unavailable' });
  } else if (message.type === 'check_blocklist_hosts' && Array.isArray(message.hosts)) {
    (async () => {
      try {
        if (!isReady) await initReady;
        const settings = await getEffectiveSettings();
        if (!settings.enabled) {
          sendResponse({ success: true, blockedHosts: [] });
          return;
        }
        const hosts = message.hosts.slice(0, 1000);
        const blockedHosts = [];
        for (const rawHost of hosts) {
          const host = normalizeDomainForCache(rawHost);
          if (!host) continue;
          if (isUrlInDefaultBlocklist(`https://${host}/`)) blockedHosts.push(host);
        }
        sendResponse({ success: true, blockedHosts });
      } catch (error) {
        sendResponse({ success: false, blockedHosts: [], error: error.message });
      }
    })();
    return true;
  } else if (message.type === 'get_update_info') {
    // No update check: ShieldHero is updated by the ShieldHero app.
    sendResponse({
      success: true,
      info: {
        current: EXTENSION_VERSION,
        latest: EXTENSION_VERSION,
        updateAvailable: false,
        notes: '',
        url: '',
        offer: null,
        checkedAt: Date.now()
      }
    });
  } else if (message.type === 'check_dns_filter') {
    // DNS-over-HTTPS filtering is not part of ShieldHero (no remote lookups).
    sendResponse({ blocked: false });
  } else if (message.type === 'quick_block_site' && typeof message.host === 'string') {
    // Adding a blocked site only ever tightens protection.
    (async () => {
      try {
        sendResponse(await quickBlockSite(message.host));
      } catch (error) {
        console.error('ShieldHero: quick_block_site failed', error);
        sendResponse({ ok: false, reason: 'error' });
      }
    })();
    return true;
  } else if (message.type === 'frame_top_page') {
    // A sub-frame asking which page it sits in (content.js getTopPageAddress).
    sendResponse({ url: (sender && sender.tab && typeof sender.tab.url === 'string') ? sender.tab.url : '' });
    return false;
  } else if (message.type === 'should_block_url' && typeof message.url === 'string') {
    (async () => {
      try {
        if (!isReady) await initReady;
        const blocked = await shouldBlock(message.url);
        sendResponse({ success: true, blocked });
      } catch (error) {
        console.error('ShieldHero: should_block_url failed', error);
        sendResponse({ success: false, blocked: false, error: error.message });
      }
    })();
    return true;
  } else if (message.type === 'refresh_remote_blocklist') {
    // There is no remote list; report the bundled one.
    sendResponse({ success: true, meta: blocklistMeta, count: defaultBlocklistSet.size });
  } else if (message.type === 'ai_classify_image' && (message.data || message.src)) {
    (async () => {
      const modelId = self.AiImageModels.resolveModel(message.model).id;
      // Fast path: classify in the offscreen document on WebGL (GPU). If it
      // fails for any reason, fall back to the service-worker path so images
      // still get judged (just slower).
      if (message.src && offscreenAvailable()) {
        try {
          await ensureOffscreenDocument();
          touchOffscreenDocument();
          const res = await sendToOffscreen({ op: 'classify', src: message.src, model: modelId },
            classifyTimeoutFor(modelId));
          if (!res || !res.success) throw new Error(res && res.error ? res.error : 'offscreen classify failed');
          sendResponse({ success: true, scores: res.scores, model: res.model || modelId });
          return;
        } catch (offErr) {
          console.warn('[ShieldHero] offscreen classify failed, falling back to the worker:',
            offErr && offErr.message || offErr);
        }
      }
      try {
        let blob;
        if (message.data) {
          const arr = message.data;
          blob = new Blob([arr instanceof ArrayBuffer ? arr : new Uint8Array(arr)],
            { type: message.mimeType || 'image/jpeg' });
        } else {
          // The page's own picture, fetched to be judged on this computer.
          const resp = await fetch(message.src, { credentials: 'omit', cache: 'force-cache' });
          if (!resp.ok) throw new Error(`HTTP ${resp.status}`);
          blob = await resp.blob();
        }
        const result = await classifyWithFallback(blob, modelId);
        sendResponse({ success: true, scores: result.scores, model: result.model });
      } catch (error) {
        console.warn('[ShieldHero] worker classify failed:', error && error.message || error);
        sendResponse({ success: false, error: error.message || String(error) });
      }
    })();
    return true;
  } else if (message.type === 'ai_ping_model') {
    (async () => {
      const modelId = self.AiImageModels.resolveModel(message.model).id;
      if (offscreenAvailable()) {
        try {
          await ensureOffscreenDocument();
          touchOffscreenDocument();
          const res = await sendToOffscreen({ op: 'ping', forceRetry: message.forceRetry === true, model: modelId },
            pingTimeoutFor(modelId));
          if (res && res.ready) {
            sendResponse({ ready: true, backend: res.backend, model: modelId, fellBackFrom: null, requestedError: '' });
            return;
          }
          throw new Error((res && res.error) || 'model not ready');
        } catch (offErr) {
          console.warn('[ShieldHero] offscreen model ping failed, falling back to the worker:',
            offErr && offErr.message || offErr);
        }
      }
      try {
        await loadAiModel({ forceRetry: message.forceRetry === true, model: modelId });
        sendResponse({ ready: true, backend: _aiModelBackend, model: modelId, fellBackFrom: null, requestedError: '' });
      } catch (error) {
        sendResponse({
          ready: false,
          error: error.message || String(error),
          retryAfterMs: getAiModelRetryAfterMs(Date.now(), modelId)
        });
      }
    })();
    return true;
  } else if (message.type === 'ai_model_status') {
    // Only the bundled model exists: always present, never downloaded.
    const descriptor = self.AiImageModels.resolveModel(message.model);
    sendResponse({ success: true, model: descriptor.id, cached: true, bundled: true, available: true });
  } else if (message.type === 'achievements_refresh' || message.type === 'run_resume') {
    // Achievements are not part of ShieldHero; the streak is kept by the
    // extension-state tracking below.
    sendResponse({ ok: true, result: null });
  }
  // Nothing matched (or a synchronous answer was already given).
  return false;
});

// ============================================
// SAFE SEARCH + YOUTUBE RESTRICTED MODE (DNR)
// ============================================
// Uses declarativeNetRequest dynamic rules to force family-safe parameters on
// major search engines and to set YouTube's documented Restricted Mode request
// header (https://support.google.com/a/answer/6214622). URL rewrites apply to
// main-frame navigations; header rules can also cover the engines' API calls.

const SAFE_SEARCH_RULE_IDS = [
  10001, 10002, 10003, 10004, 10005, 10006, 10007,
  // AOL Search (10008), Presearch (10009)
  10008, 10009,
  // DuckDuckGo non-JavaScript frontends (10011)
  10011,
  // Yandex Family-mode request cookie (10012)
  10012,
  // Set-Cookie injection for cookie-based engines
  10020, 10021, 10022,
  // Block direct access to safesearch settings pages on cookie-based engines
  10030, 10031, 10032,
  // API-endpoint rewrites for SPA engines that ignore URL params on the frontend
  10040, 10041, 10042, 10043
];
const YOUTUBE_RESTRICT_RULE_IDS = [10010];
// Network-level image/media block for the user's own blocked sites (see
// buildCustomImageBlockRules). One rule carries every eligible domain.
const CUSTOM_IMAGE_BLOCK_RULE_IDS = [10050];

// Whitelist allow rules. The static ruleset (rules/blocklist-rules.json) blocks
// sub-resources from every host on the curated list at priority 10; a user who
// has allowed a site must outrank that, or the page loads with its images and
// frames still blocked at the network layer and nothing in the UI explaining
// why. Allow also beats block at equal priority in DNR, but the higher number
// is set explicitly so the ordering survives someone changing the other.
//
// Dynamic, because it is user data: static rules ship in the package and
// cannot know what anyone allowed.
const WHITELIST_ALLOW_RULE_ID_START = 10100;
const WHITELIST_ALLOW_RULE_PRIORITY = 100;
// Chrome's dynamic-rule budget is 5,000 and the other features use a couple of
// dozen. A whitelist longer than this is not a real configuration, and the
// content script still honours every entry regardless.
const MAX_WHITELIST_ALLOW_RULES = 500;
// Dynamic-rule conditions have a bounded domain list; the curated blocklist
// (200k+ hosts) could never fit here, but a user's own list realistically will.
const CUSTOM_IMAGE_BLOCK_MAX_DOMAINS = 1000;
const ALL_DNR_RULE_IDS = [
  ...SAFE_SEARCH_RULE_IDS,
  ...YOUTUBE_RESTRICT_RULE_IDS,
  ...CUSTOM_IMAGE_BLOCK_RULE_IDS,
  // The whole allow range is always cleared, not just the ids currently in
  // use: removing a whitelist entry has to remove its rule, and the count
  // shrinks as well as grows.
  ...Array.from({ length: MAX_WHITELIST_ALLOW_RULES },
    (_, index) => WHITELIST_ALLOW_RULE_ID_START + index)
];

function buildSafeSearchRules() {
  const mkRedirect = (id, regexFilter, params) => ({
    id,
    priority: 1,
    action: {
      type: 'redirect',
      redirect: {
        transform: {
          queryTransform: {
            addOrReplaceParams: params.map(([key, value]) => ({ key, value }))
          }
        }
      }
    },
    condition: {
      regexFilter,
      resourceTypes: ['main_frame']
    }
  });

  // Unlike Google/Bing's SafeSearch VIPs, DuckDuckGo and Brave expose real,
  // browsable safe endpoints. Rewriting the host at the network layer gives us
  // the useful part of their documented DNS CNAME enforcement without needing
  // access to the browser's DNS resolver.
  const mkSafeHostRedirect = (id, regexFilter, host, params) => ({
    id,
    priority: 3,
    action: {
      type: 'redirect',
      redirect: {
        transform: {
          scheme: 'https',
          host,
          queryTransform: {
            addOrReplaceParams: params.map(([key, value]) => ({ key, value }))
          }
        }
      }
    },
    condition: {
      // Each caller's source regex deliberately excludes its target host so a
      // navigation cannot enter a redirect loop.
      regexFilter,
      resourceTypes: ['main_frame']
    }
  });

  // Cookie value used to force SafeSearch on engines whose toggle is cookie-backed.
  // Appended via Set-Cookie response header injection (see buildSafeSearchCookieRules).
  const mkSetCookie = (id, requestDomains, cookieValue) => ({
    id,
    priority: 1,
    action: {
      type: 'modifyHeaders',
      responseHeaders: [
        { header: 'set-cookie', operation: 'append', value: cookieValue }
      ]
    },
    condition: {
      requestDomains,
      resourceTypes: ['main_frame', 'sub_frame', 'xmlhttprequest']
    }
  });

  // Add a provider preference to the outgoing Cookie header without replacing
  // unrelated login/session cookies. This is stronger than response-side
  // Set-Cookie injection: the very first search request already sees it.
  const mkAppendRequestCookie = (id, requestDomains, regexFilter, cookieValue) => ({
    id,
    priority: 3,
    action: {
      type: 'modifyHeaders',
      requestHeaders: [
        { header: 'cookie', operation: 'append', value: cookieValue }
      ]
    },
    condition: {
      requestDomains,
      regexFilter,
      resourceTypes: ['main_frame', 'sub_frame', 'xmlhttprequest']
    }
  });

  // Block direct navigation to settings pages where the user could disable SafeSearch.
  // Sends them back to the engine root so they cannot flip the toggle off.
  const mkBlockSettings = (id, regexFilter, redirectUrl) => ({
    id,
    priority: 2,
    action: {
      type: 'redirect',
      redirect: { url: redirectUrl }
    },
    condition: {
      regexFilter,
      resourceTypes: ['main_frame']
    }
  });

  return [
    // Google (all TLDs: .com, .co.uk, .com.ph, etc.)
    mkRedirect(10001, '^https?://(www\\.)?google\\.[a-z.]+/search\\?', [['safe', 'active']]),
    // Bing web, image, video and news verticals
    mkRedirect(10002, '^https?://(www\\.)?bing\\.com/(search|images/search|videos/search|news/search)\\?', [['adlt', 'strict']]),
    // DuckDuckGo's dedicated safe host is stronger than its kp preference:
    // it is always strict and removes the control that can turn filtering off.
    mkSafeHostRedirect(10003, String.raw`^https?://(www\.)?duckduckgo\.com/`,
      'safe.duckduckgo.com', [['kp', '1']]),
    // Keep the non-JavaScript variants on their intended layouts while
    // replacing any explicit kp=-1/kp=-2 override before the request is sent.
    mkRedirect(10011, String.raw`^https?://(html|lite)\.duckduckgo\.com/(html|lite)?/?\?`, [['kp', '1']]),
    // Yahoo (including AOL portal traffic routed through Yahoo's /yhs/search)
    mkRedirect(10004, String.raw`^https?://([a-z0-9.-]+\.)?search\.yahoo\.com/(search|yhs/search)`, [['vm', 'r']]),
    // Brave also exposes a browsable, locked safe endpoint. Its documented
    // forcesafe.search.brave.com DNS target resolves/redirects to this host.
    mkSafeHostRedirect(10005, String.raw`^https?://search\.brave\.com/`,
      'safe.search.brave.com', [['safesearch', 'strict']]),
    // Ecosia web, image, video and news verticals. Its published strict DNS
    // target is DNS-only, so a visible host redirect would break search.
    mkRedirect(10006, '^https?://(www\\.)?ecosia\\.org/(search|images|videos|news)\\?', [['safesearch', 'strict']]),
    // Qwant page URLs — `www.qwant.com` uses `s=2` for strict mode in the UI
    mkRedirect(10007, String.raw`^https?://(www\.)?qwant\.com/(\?|search\?|images\?|videos\?|news\?)(.*&)?q=`, [['s', '2']]),
    // AOL Search — Yahoo backend uses `vm=r` for strict mode
    mkRedirect(10008, String.raw`^https?://search\.aol\.(com|co\.uk|co\.[a-z]+)/aol/search\?`, [['vm', 'r']]),
    // Presearch — supplements the cookie-based enforcement below
    mkRedirect(10009, String.raw`^https?://(www\.)?presearch\.com/(search|images|videos|news)\?`, [['safe', 'true']]),

    // Yandex stores its documented Family mode in the composite `yp` cookie as
    // `<expiry>.sp.family:2`. Append it after any existing preference so the
    // server uses Family mode on the first web/image/video request. The rule is
    // rebuilt on browser startup, keeping the internal one-year expiry fresh.
    // requestDomains alone names the domains. Spelled out in the regex as
    // well, they took it past the 2KB Chrome allows a compiled regex, and
    // Chrome refused every rule sent with it. The regex keeps it to the bare
    // host or www, since requestDomains would match mail.yandex.ru too.
    mkAppendRequestCookie(10012, [
      'yandex.com', 'yandex.ru', 'yandex.ua', 'yandex.by', 'yandex.kz',
      'yandex.com.am', 'yandex.com.tr', 'yandex.com.ge', 'yandex.uz',
      'yandex.az', 'yandex.tj', 'yandex.ee', 'yandex.tm', 'yandex.fr',
      'yandex.md', 'yandex.eu', 'yandex.co.il', 'yandex.lv', 'yandex.lt',
      'ya.ru'
    ], String.raw`^https?://(www\.)?(yandex|ya)\.[a-z.]+/(search|images|video|tune/search)(/|\?|$)`,
    `yp=${Math.floor(Date.now() / 1000) + 31536000}.sp.family%3A2`),

    // ---- Cookie-based enforcement (response Set-Cookie injection) ----
    // Presearch SafeSearch is stored in `use_safe_search` cookie (SearXNG ref).
    mkSetCookie(10020, ['presearch.com', 'www.presearch.com'],
      'use_safe_search=true; Path=/; Max-Age=31536000; Secure; SameSite=Lax'),
    // Qwant stores SafeSearch preference in cookies; force strict (=2).
    mkSetCookie(10021, ['qwant.com', 'www.qwant.com'],
      'safesearch=2; Path=/; Max-Age=31536000; Secure; SameSite=Lax'),
    // AOL portal / Yahoo backend keep SafeSearch in `vm` cookie.
    mkSetCookie(10022, ['search.aol.com', 'search.aol.co.uk', 'search.yahoo.com'],
      'vm=r; Path=/; Max-Age=31536000; Secure; SameSite=Lax'),

    // ---- Lock down settings/preferences pages so the toggle cannot be disabled ----
    mkBlockSettings(10030, String.raw`^https?://search\.aol\.[a-z.]+/aol/settings`,
      'https://search.aol.com/aol/webhome'),
    mkBlockSettings(10031, String.raw`^https?://(www\.)?presearch\.com/(settings|account/settings)`,
      'https://presearch.com/'),
    mkBlockSettings(10032, String.raw`^https?://(www\.)?qwant\.com/settings`,
      'https://www.qwant.com/'),

    // ---- API-endpoint SafeSearch enforcement ----
    // Qwant's www frontend is an SPA — the URL bar param is mostly UI state.
    // Real backend filter switch is `safesearch=2` on api.qwant.com/v*/search/*
    // calls, while page URLs (including lite.qwant.com) use `s=2`.
    {
      id: 10040,
      priority: 2,
      action: {
        type: 'redirect',
        redirect: {
          transform: {
            queryTransform: { addOrReplaceParams: [{ key: 'safesearch', value: '2' }] }
          }
        }
      },
      condition: {
        regexFilter: String.raw`^https?://api\.qwant\.com/v\d+/search/`,
        resourceTypes: ['xmlhttprequest', 'sub_frame', 'main_frame']
      }
    },
    {
      id: 10041,
      priority: 2,
      action: {
        type: 'redirect',
        redirect: {
          transform: {
            queryTransform: { addOrReplaceParams: [{ key: 's', value: '2' }] }
          }
        }
      },
      condition: {
        regexFilter: String.raw`^https?://lite\.qwant\.com/`,
        resourceTypes: ['main_frame', 'sub_frame', 'xmlhttprequest']
      }
    },
    // Presearch SPA also fetches /api/* — pin safe=true there too.
    {
      id: 10042,
      priority: 2,
      action: {
        type: 'redirect',
        redirect: {
          transform: {
            queryTransform: { addOrReplaceParams: [{ key: 'safe', value: 'true' }] }
          }
        }
      },
      condition: {
        regexFilter: String.raw`^https?://(www\.)?presearch\.com/(api|results)`,
        resourceTypes: ['xmlhttprequest', 'sub_frame', 'main_frame']
      }
    },
    // AOL Search API/XHR endpoints — Yahoo backend uses vm=r
    {
      id: 10043,
      priority: 2,
      action: {
        type: 'redirect',
        redirect: {
          transform: {
            queryTransform: { addOrReplaceParams: [{ key: 'vm', value: 'r' }] }
          }
        }
      },
      condition: {
        regexFilter: String.raw`^https?://search\.aol\.[a-z.]+/aol/(search|api)`,
        resourceTypes: ['xmlhttprequest', 'sub_frame', 'main_frame']
      }
    }
  ];
}

// Reduce the user's customPatterns to hostnames usable as a DNR
// `requestDomains` condition. requestDomains already matches subdomains, so
// `*.example.com` and `example.com` collapse to the same entry.
//
// Deliberately skipped:
//   - path-scoped patterns (`example.com/gallery`) — a host-wide image block
//     would be broader than the user asked for; content.js still handles them.
//   - patterns with an embedded wildcard (`ex*.com`) — no requestDomains
//     equivalent.
//   - whitelisted domains — an active allow entry outranks the pattern.
function customPatternsToImageBlockDomains(patterns, whitelistedDomains = []) {
  if (!Array.isArray(patterns) || patterns.length === 0) return [];

  // A leading dot is stripped along with a trailing one: ".xyz" is the same
  // entry as "xyz", and left alone it reached requestDomains as the literal
  // ".xyz" — not a domain, and enough to invalidate the single rule every other
  // blocked host shares.
  const clean = (value) => String(value || '').trim().toLowerCase().replace(/^\.+/, '').replace(/\.+$/, '');
  const excluded = new Set(whitelistedDomains.map(clean).filter(Boolean));
  const domains = new Set();

  for (const raw of patterns) {
    // A whole site only, read the way navigation reads it ("www." and "/"
    // change nothing). A path has no requestDomains form, and a host-wide
    // image block would be broader than the entry.
    const site = self.DomainValidate.parseSiteEntry(raw);
    if (!site || !site.wholeSite) continue;

    const host = site.host;
    if (host.includes('*')) continue;
    // A whole-TLD entry is deliberately excluded here. requestDomains takes
    // domains, not suffixes, and a rule blocking every image request under a
    // TLD is far broader than a network-level rule should be. The content
    // script still hides those images page-side, which is where the user can
    // see what happened.
    if (!host.includes('.') || !/^[a-z0-9.-]+$/.test(host)) continue;
    if (excluded.has(host)) continue;

    domains.add(host);
    if (domains.size >= CUSTOM_IMAGE_BLOCK_MAX_DOMAINS) break;
  }

  return [...domains];
}

// Blocking a site should also stop its images from surfacing elsewhere —
// hotlinked into forums, embedded in feeds, or opened full-size from an image
// search result. content.js hides the search thumbnails (which are served by
// the engine's own CDN, so DNR can't see them); this stops every request that
// does reach the blocked host. See issue #23.
function buildCustomImageBlockRules(requestDomains) {
  if (!Array.isArray(requestDomains) || requestDomains.length === 0) return [];

  return [{
    id: CUSTOM_IMAGE_BLOCK_RULE_IDS[0],
    priority: 2,
    action: { type: 'block' },
    condition: {
      requestDomains,
      // Sub-resources only — navigation still routes through the blocked page
      // so the user gets the usual explanation instead of a browser error.
      resourceTypes: ['image', 'media']
    }
  }];
}

/**
 * Allow rules for the user's whitelist, outranking the static block ruleset.
 *
 * Host-scoped only. A path-scoped entry (`reddit.com/r/NoFap`) deliberately
 * gets NO network-level allow: DNR matches requests, and the images and frames
 * a page pulls in carry no trace of which page asked for them, so an allow
 * keyed on the path would either miss every sub-resource or open the whole
 * host. The content script continues to honour path scope, which is where the
 * distinction can actually be observed.
 */
function buildWhitelistAllowRules(domains) {
  const hosts = [];
  const seen = new Set();
  for (const raw of domains) {
    const host = String(raw || '').trim().toLowerCase()
      .replace(/^\.+/, '').replace(/\.+$/, '').replace(/^www\./, '');
    if (!host || host.includes('/') || host.includes('*')) continue;
    if (!/^[a-z0-9.-]+$/.test(host) || !host.includes('.')) continue;
    if (seen.has(host)) continue;
    seen.add(host);
    hosts.push(host);
    if (hosts.length >= MAX_WHITELIST_ALLOW_RULES) break;
  }
  if (hosts.length === 0) return [];

  // One host per rule. Unlike the packed block rules this list is short, and
  // one-per-rule keeps a later "which rule allowed this?" question answerable.
  return hosts.map((host, index) => ({
    id: WHITELIST_ALLOW_RULE_ID_START + index,
    priority: WHITELIST_ALLOW_RULE_PRIORITY,
    action: { type: 'allow' },
    condition: {
      requestDomains: [host],
      resourceTypes: [
        'main_frame', 'sub_frame', 'image', 'media', 'object', 'script',
        'xmlhttprequest', 'font'
      ]
    }
  }));
}

async function getActiveWhitelistDomains() {
  try {
    // While ShieldHero is on there is no allow-list.
    if ((await managedState()).active) return [];
    const { [WHITELIST_KEY]: whitelist } = await browserAPI.storage.local.get(WHITELIST_KEY);
    if (!Array.isArray(whitelist)) return [];
    const now = Date.now();
    return whitelist
      .filter(item => item && item.domain && !(item.type === 'temporary' && item.expiresAt && item.expiresAt <= now))
      .map(item => item.domain);
  } catch (_) {
    return [];
  }
}

/**
 * Replace the dynamic rules with these, without the ones the browser refuses.
 *
 * updateDynamicRules takes a batch whole or not at all, so a single bad rule
 * used to leave Chrome with no SafeSearch rules and no whitelist allow rules.
 * When a batch is refused it is split in half, and each half again, until what
 * is refused is one rule; that one is left out. Each part swaps its own ids in
 * one call, so a rule already in place is never missing in between.
 *
 * @returns {Promise<number[]>} ids of the rules left out
 */
async function applyDynamicRules(addRules) {
  const dnr = browserAPI.declarativeNetRequest;
  // Every dynamic rule is ours, so every id in place is replaced.
  let existing = [];
  try {
    existing = (await dnr.getDynamicRules()).map(rule => rule.id);
  } catch (_) {}
  const allIds = [...new Set([...ALL_DNR_RULE_IDS, ...existing])];
  try {
    await dnr.updateDynamicRules({ removeRuleIds: allIds, addRules });
    return [];
  } catch (error) {
    if (addRules.length === 0) throw error;
    console.warn('ShieldHero: the browser refused the dynamic rules; looking for the one at fault', error);
  }

  const wanted = new Set(addRules.map(rule => rule.id));
  await dnr.updateDynamicRules({ removeRuleIds: allIds.filter(id => !wanted.has(id)) });

  const refused = [];
  const place = async (rules) => {
    const removeRuleIds = rules.map(rule => rule.id);
    try {
      await dnr.updateDynamicRules({ removeRuleIds, addRules: rules });
    } catch (error) {
      if (rules.length > 1) {
        const half = Math.ceil(rules.length / 2);
        await place(rules.slice(0, half));
        await place(rules.slice(half));
        return;
      }
      // An older rule under this id goes too. If even that fails the trouble
      // is not this rule, and the caller reports it.
      await dnr.updateDynamicRules({ removeRuleIds });
      refused.push(rules[0].id);
      console.error(`ShieldHero: dynamic rule ${rules[0].id} was refused and left out`, error);
    }
  };
  await place(addRules);
  return refused;
}

// --- ShieldHero's managed sites and keywords at the network layer -----------
// The same rules the ShieldHero PC and Linux extensions use: a managed site,
// or an address carrying a managed keyword (whole words; a phrase's spaces
// match any run of separators, "%20" included), goes to the blocked page
// before it loads, and is refused inside frames.
const MANAGED_DOMAIN_RULE_BASE = 20000;
const MANAGED_KEYWORD_RULE_BASE = 30000;
const MANAGED_DOMAINS_PER_RULE = 1000;
const MANAGED_MAX_REGEX_CHUNKS = 200;   // two rules each; Chromium allows 1000 regex rules
const MANAGED_RULE_PRIORITY = 5;
const RE_LEFT = '(?:[^a-z0-9]|%[0-9a-f]{2})';
const RE_RIGHT = '(?:[^a-z0-9]|$)';
const RE_GAP = '(?:[^a-z0-9]|%[0-9a-f]{2})+';

function escapeRuleRe(text) {
  return text.replace(/[.*+?^${}()|[\]\\\/]/g, '\\$&');
}

function urlKeywordPattern(keyword) {
  return keyword.split(' ').map(escapeRuleRe).join(RE_GAP);
}

async function regexSupported(regex) {
  const dnr = browserAPI.declarativeNetRequest;
  if (!dnr || typeof dnr.isRegexSupported !== 'function') return regex.length < 300;
  try {
    const r = await dnr.isRegexSupported({ regex, isCaseSensitive: false });
    return !!(r && r.isSupported);
  } catch (_) {
    return false;
  }
}

// Keywords grouped into as few RE2 regexes as fit Chrome's size limit.
async function managedKeywordRegexes(keywords) {
  const out = [];
  let cur = [];
  const make = (ks) => RE_LEFT + '(?:' + ks.map(urlKeywordPattern).join('|') + ')' + RE_RIGHT;
  for (const k of keywords) {
    if (out.length >= MANAGED_MAX_REGEX_CHUNKS) break;
    const trial = cur.concat([k]);
    if (await regexSupported(make(trial))) {
      cur = trial;
      continue;
    }
    if (cur.length) out.push(make(cur));
    cur = (await regexSupported(make([k]))) ? [k] : []; // unsupported alone: the in-page check only
  }
  if (cur.length && out.length < MANAGED_MAX_REGEX_CHUNKS) out.push(make(cur));
  return out;
}

// Allowed paths outrank the managed site and keyword rules (priority 5) but
// not the bundled adult-site ruleset (priority 10). Pages and frames only:
// images and media on them are judged as everywhere else.
const MANAGED_ALLOW_RULE_BASE = 40000;
const MANAGED_ALLOW_PRIORITY = 6;
const MANAGED_MAX_ALLOW_RULES = 1000;

function allowPathRegex(entry) {
  const slash = entry.indexOf('/');
  const host = slash < 0 ? entry : entry.slice(0, slash);
  const path = slash < 0 ? '' : entry.slice(slash);
  return '^https?://([^/?#@]*\\.)?' + escapeRuleRe(host) + '(:[0-9]+)?' + escapeRuleRe(path) + '([/?#]|$)';
}

async function buildManagedRules(state) {
  if (!state || !state.active) return [];
  const rules = [];
  let allowId = MANAGED_ALLOW_RULE_BASE;
  for (const entry of (state.allowPaths || []).slice(0, MANAGED_MAX_ALLOW_RULES)) {
    const regexFilter = allowPathRegex(entry);
    if (!(await regexSupported(regexFilter))) continue;
    rules.push({
      id: allowId++, priority: MANAGED_ALLOW_PRIORITY,
      action: { type: 'allow' },
      condition: { regexFilter, isUrlFilterCaseSensitive: false, resourceTypes: ['main_frame', 'sub_frame'] }
    });
  }
  let id = MANAGED_DOMAIN_RULE_BASE;
  const domains = state.custom.filter(d => /^[a-z0-9.-]+$/.test(d));
  for (let i = 0; i < domains.length; i += MANAGED_DOMAINS_PER_RULE) {
    const requestDomains = domains.slice(i, i + MANAGED_DOMAINS_PER_RULE);
    rules.push({
      id: id++, priority: MANAGED_RULE_PRIORITY,
      action: { type: 'redirect', redirect: { extensionPath: '/blocked.html?reason=custom_blocklist' } },
      condition: { requestDomains, resourceTypes: ['main_frame'] }
    });
    rules.push({
      id: id++, priority: MANAGED_RULE_PRIORITY,
      action: { type: 'block' },
      condition: { requestDomains, resourceTypes: ['sub_frame'] }
    });
  }
  id = MANAGED_KEYWORD_RULE_BASE;
  for (const regexFilter of await managedKeywordRegexes(state.keywords)) {
    rules.push({
      id: id++, priority: MANAGED_RULE_PRIORITY,
      action: { type: 'redirect', redirect: { extensionPath: '/blocked.html?reason=managed_keyword' } },
      condition: { regexFilter, isUrlFilterCaseSensitive: false, resourceTypes: ['main_frame'],
        excludedRequestDomains: ['127.0.0.1'] }
    });
    rules.push({
      id: id++, priority: MANAGED_RULE_PRIORITY,
      action: { type: 'block' },
      condition: { regexFilter, isUrlFilterCaseSensitive: false, resourceTypes: ['sub_frame'],
        excludedRequestDomains: ['127.0.0.1'] }
    });
  }
  return rules;
}

// One at a time: a settings change during an update waits its turn, so a
// batch being placed in parts can't mix with a newer one.
let dnrUpdateQueue = Promise.resolve();
function updateDnrRules() {
  dnrUpdateQueue = dnrUpdateQueue.then(rebuildDnrRules);
  return dnrUpdateQueue;
}

// Never rejects, so the queue above always moves on.
async function rebuildDnrRules() {
  try {
    if (!browserAPI.declarativeNetRequest || typeof browserAPI.declarativeNetRequest.updateDynamicRules !== 'function') {
      console.warn('ShieldHero: declarativeNetRequest API not available; skipping dynamic rules');
      return;
    }

    const settings = await getEffectiveSettings();
    const state = await managedState();
    const addRules = [];
    // Nothing at all while ShieldHero is off.
    if (settings.enabled) {
      if (settings.safeSearchEnabled) addRules.push(...buildSafeSearchRules());
      // Empty while ShieldHero is on (no allow-list).
      addRules.push(...buildWhitelistAllowRules(await getActiveWhitelistDomains()));
      const imageBlockDomains = customPatternsToImageBlockDomains(
        liveListEntries(settings.customPatterns),
        await getActiveWhitelistDomains()
      );
      addRules.push(...buildCustomImageBlockRules(imageBlockDomains));
      addRules.push(...await buildManagedRules(state));
    }

    const refused = await applyDynamicRules(addRules);

    console.log(`ShieldHero: Dynamic rules updated (${addRules.length - refused.length} active)`);
  } catch (error) {
    console.error('ShieldHero: failed to update dynamic rules', error);
  }
}

// storage.session is memory-only and never written to disk, which is what
// makes it the right home for the blocked page's detail (see stashBlockedDetail
// in content.js) and for the AI image verdict cache. Both live in content
// scripts, and Chrome defaults session storage to TRUSTED_CONTEXTS — so those
// writes were rejected and silently swallowed. The verdict cache in particular
// has therefore never persisted across page loads on Chrome, despite the code
// being written to make it.
try {
  if (browserAPI.storage.session &&
      typeof browserAPI.storage.session.setAccessLevel === 'function') {
    const result = browserAPI.storage.session.setAccessLevel({
      accessLevel: 'TRUSTED_AND_UNTRUSTED_CONTEXTS'
    });
    if (result && typeof result.catch === 'function') {
      result.catch(error => console.warn('ShieldHero: session access level', error));
    }
  }
} catch (error) {
  // Firefox below 126 has storage.session without setAccessLevel; content
  // scripts can reach it there anyway. Callers fall back regardless.
  console.warn('ShieldHero: could not widen session storage access', error);
}

// Init. Firefox can run the background script and dispatch onInstalled at the
// same time for a temporary/fresh install. Share one initialization promise so
// the 4 MB blocklist is parsed and indexed once.
let backgroundInitializationPromise = null;

function initializeBackground() {
  if (backgroundInitializationPromise) return backgroundInitializationPromise;
  backgroundInitializationPromise = (async () => {
    await ensureSettingsDefaults();
    await managedState();
    await loadDefaultBlocklist();
    await rebuildCompiledPatterns();
    await initializeExtensionStateTracking();
    await updateDnrRules();
    console.log('ShieldHero: Background initialized');
  })().finally(markReady);
  return backgroundInitializationPromise;
}

// Install and update open no tabs: no onboarding, release or what's-new
// pages. ShieldHero is installed and configured by the ShieldHero app.
browserAPI.runtime.onInstalled.addListener(async () => {
  try {
    await initializeBackground();
    console.log('ShieldHero: extension installed/updated');
  } catch (error) {
    console.error('ShieldHero: installation initialization failed', error);
  }
});

// When service worker starts
(async function init() {
  try {
    await initializeBackground();
  } catch (error) {
    console.error('ShieldHero: service worker initialization failed', error);
  }
})();

// React to settings changes
browserAPI.storage.onChanged.addListener(async (changes, area) => {
  if (area !== 'local') return;
  if (changes[SETTINGS_KEY]) {
    // Drop the cached badge/pill preference so the next block reads the new one.
    const previousDisplay = cachedBlockCountDisplay;
    cachedBlockCountDisplay = null;
    if (previousDisplay === 'badge' && await getBlockCountDisplay() === 'floating') {
      await clearAllTabBadges();
    }
    await rebuildCompiledPatterns();
    // Check if enabled state changed
    await checkExtensionStateChange();
    // Re-apply safe-search rules and the custom-site image block if the
    // relevant toggles or the user's blocked-site list changed
    await updateDnrRules();
    // Turning the AI image blocker off should release the offscreen document's
    // WebGL context and resident models now, not in five minutes.
    try {
      const settings = await getEffectiveSettings();
      if (!settings.enabled || settings.aiImageBlocker !== true) await closeOffscreenDocument();
    } catch (_) {}
    console.log('ShieldHero: Settings updated - patterns rebuilt');
  }
  // Clear URL caches when whitelist changes (patterns don't need rebuilding)
  if (changes[WHITELIST_KEY]) {
    urlCheckCache.clear();
    cacheVersion++;
    // A new allow entry must lift the image block for that domain
    await updateDnrRules();
  }
});

// ============================================
// THE EXTENSIONS PAGE LOCK (shared/extensions-lock.js)
// ============================================
// The browser's extensions page is where an extension can be turned off. While
// ShieldHero is on, a tab arriving on it (chrome://, edge://, brave://
// extensions) is sent to the blocked page instead. There is no PIN and no
// opening: turning ShieldHero off on this computer unlocks it.
//
// Seeing that a tab is on the page takes the "tabs" permission. The address is
// only compared against the extensions page; nothing keeps or sends it.

const EXT_LOCK_PAGE = 'blocked.html?reason=extensions_page';
const extLockSending = new Set();

async function extLockLocked() {
  if (!self.ExtensionsLock) return false;
  const settings = await getEffectiveSettings();
  return !!(settings.shieldheroActive && settings.lockExtensionsPage);
}

async function extLockSend(tabId) {
  if (typeof tabId !== 'number' || extLockSending.has(tabId)) return;
  extLockSending.add(tabId);
  try {
    await browserAPI.tabs.update(tabId, { url: browserAPI.runtime.getURL(EXT_LOCK_PAGE) });
  } catch (error) {
    console.warn('ShieldHero: a tab could not be sent away from the extensions page', error);
  } finally {
    extLockSending.delete(tabId);
  }
}

async function extLockVisit(tabId, url) {
  if (!self.ExtensionsLock || !self.ExtensionsLock.isExtensionsPage(url)) return;
  if (await extLockLocked()) await extLockSend(tabId);
}

// Every tab already on the page: on each wake, and when ShieldHero turns on.
async function extLockSweep() {
  if (!self.ExtensionsLock || !(await extLockLocked())) return;
  let tabs = [];
  try {
    tabs = await browserAPI.tabs.query({});
  } catch (_) {}
  for (const tab of tabs) {
    if (tab && self.ExtensionsLock.isExtensionsPage(tab.url || tab.pendingUrl)) await extLockSend(tab.id);
  }
}

try {
  browserAPI.tabs.onUpdated.addListener((tabId, changeInfo, tab) => {
    if (!self.ExtensionsLock || !changeInfo) return;
    let url = '';
    if (typeof changeInfo.url === 'string') url = changeInfo.url;
    else if (changeInfo.status === 'loading' && tab) url = tab.url || tab.pendingUrl || '';
    if (!url || !self.ExtensionsLock.isExtensionsPage(url)) return;
    extLockVisit(tabId, url).catch(e => console.warn('ShieldHero: extensions page check failed', e));
  });
} catch (_) {
  // tabs.onUpdated unavailable in this build.
}

extLockSweep().catch(e => console.warn('ShieldHero: extensions page sweep failed', e));

// ============================================
// SITE ACCESS (shared/site-access.js)
// ============================================
// Site access switched to "When you click the extension" from the toolbar
// menu stops the content script and the static rules, so nothing is blocked.
// The tabs permission still shows every tab's address, so while access is
// withheld the background judges each page itself: with protection locked
// every page waits on the blocked page (reason=site_access) until access is given back; otherwise
// listed sites go to the blocked page. While access is there, the tab
// listener returns at once.

// null until checked on this wake.
let siteAccessGranted = null;
// Tabs being sent somewhere, and the last address each was sent away from:
// one navigation fires several updates, and a block must count once.
const siteAccessSending = new Set();
const siteAccessRecent = new Map();

async function siteAccessCheck() {
  siteAccessGranted = self.SiteAccess ? await self.SiteAccess.contains(browserAPI.permissions) : true;
  return siteAccessGranted;
}

async function siteAccessMode() {
  const SA = self.SiteAccess;
  if (!SA) return 'off';
  // Asked again whenever it isn't known to be there: access given back must
  // let the very next page through, even before permissions.onAdded lands.
  if (siteAccessGranted !== true) await siteAccessCheck();
  if (siteAccessGranted) return 'off';
  // While ShieldHero is on, protection counts as locked: every page waits on
  // the blocked page (reason=site_access) until site access is given back.
  const settings = await getEffectiveSettings();
  return SA.mode({
    granted: false,
    enabled: settings.enabled !== false,
    locked: settings.shieldheroActive === true
  });
}

async function siteAccessStash(key, value) {
  const area = browserAPI.storage && browserAPI.storage.session;
  if (!area || typeof area.set !== 'function') return null;
  try {
    await area.set({ [key]: { ...value, ts: Date.now() } });
    return key;
  } catch (_) {
    return null;
  }
}

async function siteAccessHold(tabId, url) {
  const SA = self.SiteAccess;
  const key = await siteAccessStash(SA.newHoldKey(), { url });
  await browserAPI.tabs.update(tabId, { url: browserAPI.runtime.getURL(SA.holdPath(key, url)) });
}

// Which reason the blocked page names, as the content script would have.
function siteAccessReason(url) {
  try {
    if (isUrlInDefaultBlocklist(url)) return 'default_blocklist';
    if (urlMatchesCompiled(url)) return 'custom_blocklist';
    if (hostnameMatchesAdultKeywords(new URL(url).hostname.toLowerCase())) return 'smart_filter';
  } catch (_) {}
  return 'default_blocklist';
}

// The blocked page, reached the way content.js reaches it: the address in
// session storage under a random key, never in the URL.
async function siteAccessBlock(tabId, url) {
  const reason = siteAccessReason(url);
  const key = await siteAccessStash(`pblocker_block_detail_${self.SiteAccess.newHoldKey().slice(self.SiteAccess.HOLD_PREFIX.length)}`,
    { url, reason, matched: [], score: null, rule: null });
  const page = key
    ? `blocked.html?k=${encodeURIComponent(key)}`
    : `blocked.html?url=${encodeURIComponent(url)}&reason=${encodeURIComponent(reason)}`;
  queueBlockEvent('website_blocked', {
    url,
    reason: reason === 'custom_blocklist' ? 'Blocked by custom blocklist'
      : reason === 'smart_filter' ? 'Blocked by smart keyword filter' : 'Blocked by built-in blocklist',
    tabId
  });
  await browserAPI.tabs.update(tabId, { url: browserAPI.runtime.getURL(page) });
}

function siteAccessVisit(tabId, url) {
  if (typeof tabId !== 'number' || siteAccessSending.has(tabId)) return Promise.resolve();
  if (siteAccessRecent.get(tabId) === url) return Promise.resolve();
  siteAccessSending.add(tabId);
  return (async () => {
    const mode = await siteAccessMode();
    if (mode === 'off') return;
    if (mode === 'hold') {
      await siteAccessHold(tabId, url);
    } else if (await shouldBlock(url)) {
      await siteAccessBlock(tabId, url);
    } else {
      return;
    }
    siteAccessRecent.set(tabId, url);
    setTimeout(() => { if (siteAccessRecent.get(tabId) === url) siteAccessRecent.delete(tabId); }, 3000);
  })().finally(() => siteAccessSending.delete(tabId));
}

// Every open page, when access goes or protection locks while it is gone.
async function siteAccessSweep() {
  if ((await siteAccessMode()) === 'off') return;
  let tabs = [];
  try {
    tabs = await browserAPI.tabs.query({});
  } catch (_) {}
  for (const tab of tabs) {
    const url = tab && (tab.url || tab.pendingUrl);
    if (self.SiteAccess.isWebUrl(url)) await siteAccessVisit(tab.id, url).catch(() => {});
  }
}

try {
  browserAPI.tabs.onUpdated.addListener((tabId, changeInfo, tab) => {
    if (!self.SiteAccess || siteAccessGranted === true || !changeInfo) return;
    let url = '';
    if (typeof changeInfo.url === 'string') url = changeInfo.url;
    else if (changeInfo.status === 'loading' && tab) url = tab.url || tab.pendingUrl || '';
    if (!self.SiteAccess.isWebUrl(url)) return;
    siteAccessVisit(tabId, url).catch(e => console.warn('ShieldHero: site access check failed', e));
  });
} catch (_) {
  // tabs.onUpdated unavailable in this build.
}

if (browserAPI.permissions && browserAPI.permissions.onRemoved) {
  browserAPI.permissions.onRemoved.addListener(() => {
    siteAccessCheck()
      .then(granted => { if (!granted) return siteAccessSweep(); })
      .catch(e => console.warn('ShieldHero: site access sweep failed', e));
  });
}
if (browserAPI.permissions && browserAPI.permissions.onAdded) {
  browserAPI.permissions.onAdded.addListener(() => { siteAccessCheck().catch(() => {}); });
}

browserAPI.storage.onChanged.addListener((changes, area) => {
  if (area !== 'local' || siteAccessGranted !== false || !self.ExtensionsLock) return;
  // Protection turned back on.
  if (self.ExtensionsLock.keys().some(key => key in changes)) {
    siteAccessSweep().catch(e => console.warn('ShieldHero: site access sweep failed', e));
  }
});

siteAccessCheck()
  .then(granted => { if (!granted) return siteAccessSweep(); })
  .catch(e => console.warn('ShieldHero: site access check failed', e));

// --- Focus: the sites someone picked, held for a while (shared/focus.js) ------

let focusState = null;
const focusRecent = new Map();

async function focusRead() {
  if (focusState) return focusState;
  const store = await browserAPI.storage.local.get(self.Focus.KEY);
  focusState = self.Focus.normalize(store[self.Focus.KEY]);
  return focusState;
}

async function focusVisit(tabId, url) {
  const F = self.Focus;
  if (!F || typeof tabId !== 'number') return;
  const host = F.hostOf(url);
  if (!host) return;
  // Nothing is held while ShieldHero is off.
  if (!(await managedState()).active) return;
  const state = await focusRead();
  const hold = F.holding(state, host, Date.now());
  if (!hold) return;
  if (focusRecent.get(tabId) === url) return;
  focusRecent.set(tabId, url);
  setTimeout(() => { if (focusRecent.get(tabId) === url) focusRecent.delete(tabId); }, 3000);
  const key = await siteAccessStash(`pblocker_focus_held_${Date.now().toString(36)}${Math.random().toString(36).slice(2, 8)}`,
    { url, site: hold.site, id: hold.id });
  const page = key ? `focus-held.html?k=${encodeURIComponent(key)}` : `focus-held.html?s=${encodeURIComponent(hold.site)}`;
  await browserAPI.tabs.update(tabId, { url: browserAPI.runtime.getURL(page) });
}

// Every open tab, when a focus starts.
async function focusSweep() {
  let tabs = [];
  try {
    tabs = await browserAPI.tabs.query({});
  } catch (_) {}
  for (const tab of tabs) {
    const url = tab && (tab.url || tab.pendingUrl);
    if (url) await focusVisit(tab.id, url).catch(() => {});
  }
}

if (self.Focus) {
  try {
    browserAPI.tabs.onUpdated.addListener((tabId, changeInfo, tab) => {
      if (!changeInfo) return;
      let url = '';
      if (typeof changeInfo.url === 'string') url = changeInfo.url;
      else if (changeInfo.status === 'loading' && tab) url = tab.url || tab.pendingUrl || '';
      if (!url) return;
      focusVisit(tabId, url).catch(e => console.warn('ShieldHero: focus check failed', e));
    });
  } catch (_) {
    // tabs.onUpdated unavailable in this build.
  }
  browserAPI.storage.onChanged.addListener((changes, area) => {
    if (area !== 'local' || !changes[self.Focus.KEY]) return;
    focusState = self.Focus.normalize(changes[self.Focus.KEY].newValue);
    focusSweep().catch(e => console.warn('ShieldHero: focus sweep failed', e));
  });
}

// A schedule starting while the browser is open: every open tab is looked at
// again on the minute it begins. The alarm is set for the next start only.
const FOCUS_ALARM = 'pblocker-focus';

async function focusArm() {
  if (!browserAPI.alarms || !self.Focus) return;
  const state = await focusRead();
  const next = self.Focus.nextStart(state, Date.now());
  await browserAPI.alarms.clear(FOCUS_ALARM);
  if (next) browserAPI.alarms.create(FOCUS_ALARM, { when: next });
}

if (browserAPI.alarms && browserAPI.alarms.onAlarm && self.Focus) {
  browserAPI.alarms.onAlarm.addListener((alarm) => {
    if (!alarm || alarm.name !== FOCUS_ALARM) return;
    focusSweep().catch(() => {});
    focusArm().catch(() => {});
  });
  browserAPI.storage.onChanged.addListener((changes, area) => {
    if (area === 'local' && changes[self.Focus.KEY]) focusArm().catch(() => {});
  });
  focusArm().catch(() => {});
}

// --- The streak (shown on the stats page) -------------------------------------
// Protection turned off ends the run; turned back on starts a new one.
async function runEnd() {
  const store = await browserAPI.storage.local.get([STREAK_START_KEY, LONGEST_STREAK_KEY]);
  const start = store[STREAK_START_KEY];
  if (start) {
    const currentStreak = Math.floor((Date.now() - start) / (24 * 60 * 60 * 1000));
    if (!store[LONGEST_STREAK_KEY] || currentStreak > store[LONGEST_STREAK_KEY]) {
      await browserAPI.storage.local.set({ [LONGEST_STREAK_KEY]: currentStreak });
    }
    await browserAPI.storage.local.remove(STREAK_START_KEY);
  }
}

async function runResume() {
  const store = await browserAPI.storage.local.get(STREAK_START_KEY);
  if (!store[STREAK_START_KEY]) await browserAPI.storage.local.set({ [STREAK_START_KEY]: Date.now() });
}

// ============================================
// SHIELDHERO MANAGED MODE
// ============================================
// The ShieldHero service's answer turns everything on or off. While it is on,
// whatever the extension's own pages write is checked here and anything that
// would weaken protection is put back: protection switches off, entries taken
// off the blocked sites or words, the allow-list, a temporary off, an opening
// of the extensions page, a focus ended early.

const STATIC_RULESET_ID = 'blocklist';

async function setStaticRuleset(on) {
  const dnr = browserAPI.declarativeNetRequest;
  if (!dnr || typeof dnr.updateEnabledRulesets !== 'function') return;
  try {
    const enabled = typeof dnr.getEnabledRulesets === 'function' ? await dnr.getEnabledRulesets() : null;
    const isOn = Array.isArray(enabled) ? enabled.includes(STATIC_RULESET_ID) : !on;
    if (on && !isOn) await dnr.updateEnabledRulesets({ enableRulesetIds: [STATIC_RULESET_ID] });
    if (!on && isOn) await dnr.updateEnabledRulesets({ disableRulesetIds: [STATIC_RULESET_ID] });
  } catch (error) {
    console.warn('ShieldHero: could not switch the bundled ruleset', error);
  }
}

// Put back anything stored that weakens protection. Run when ShieldHero turns
// on and on every wake while it is on.
async function enforceManagedStorage() {
  const state = await managedState();
  if (!state.active) return;
  const store = await browserAPI.storage.local.get([
    SETTINGS_KEY, WHITELIST_KEY, SH.TEMP_DISABLE_KEY, SH.EXT_PAGE_OPEN_KEY
  ]);
  const writes = {};
  const enforced = SH.enforceStoredSettings(store[SETTINGS_KEY], store[SETTINGS_KEY]);
  if (enforced.changed) writes[SETTINGS_KEY] = enforced.settings;
  if (Array.isArray(store[WHITELIST_KEY]) && store[WHITELIST_KEY].length) writes[WHITELIST_KEY] = [];
  if (Object.keys(writes).length) await browserAPI.storage.local.set(writes);
  const removals = [SH.TEMP_DISABLE_KEY, SH.EXT_PAGE_OPEN_KEY].filter((k) => store[k] !== undefined);
  if (removals.length) await browserAPI.storage.local.remove(removals);
}

// A write made while ShieldHero is on, checked as it lands.
async function enforceManagedChange(changes) {
  const state = await managedState();
  if (!state.active) return;
  const writes = {};
  const removals = [];
  if (changes[SETTINGS_KEY]) {
    const { newValue, oldValue } = changes[SETTINGS_KEY];
    const enforced = SH.enforceStoredSettings(newValue, oldValue);
    if (enforced.changed) writes[SETTINGS_KEY] = enforced.settings;
  }
  if (changes[WHITELIST_KEY]) {
    const value = changes[WHITELIST_KEY].newValue;
    if (Array.isArray(value) && value.length) writes[WHITELIST_KEY] = [];
  }
  if (changes[SH.TEMP_DISABLE_KEY] && changes[SH.TEMP_DISABLE_KEY].newValue !== undefined) {
    removals.push(SH.TEMP_DISABLE_KEY);
  }
  if (changes[SH.EXT_PAGE_OPEN_KEY] && changes[SH.EXT_PAGE_OPEN_KEY].newValue !== undefined) {
    removals.push(SH.EXT_PAGE_OPEN_KEY);
  }
  if (changes[SH.FOCUS_KEY]) {
    const fixed = SH.enforceFocus(changes[SH.FOCUS_KEY].newValue, changes[SH.FOCUS_KEY].oldValue, Date.now());
    if (fixed) writes[SH.FOCUS_KEY] = fixed;
  }
  if (Object.keys(writes).length) await browserAPI.storage.local.set(writes);
  if (removals.length) await browserAPI.storage.local.remove(removals);
}

let managedApply = Promise.resolve();

// Bring every part of the engine in line with the managed state.
function applyManagedState() {
  managedApply = managedApply.then(async () => {
    const state = await managedState();
    clearAllCaches();
    if (state.active) await enforceManagedStorage();
    await setStaticRuleset(state.active);
    await rebuildCompiledPatterns();
    await updateDnrRules();
    await checkExtensionStateChange('ShieldHero');
    if (!state.active) await closeOffscreenDocument();
    extLockSweep().catch(() => {});
    siteAccessSweep().catch(() => {});
    if (state.active) focusSweep().catch(() => {});
  }).catch((error) => console.error('ShieldHero: could not apply the managed state', error));
  return managedApply;
}

function onManagedStateChange(next, previous) {
  console.log('ShieldHero: protection', next.active ? 'on' : 'off',
    `(${next.custom.length} sites, ${next.keywords.length} keywords)`);
  return applyManagedState();
}

browserAPI.storage.onChanged.addListener((changes, area) => {
  if (area !== 'local') return;
  if (changes[SH.STATE_KEY]) {
    // Only the hello client writes this. Anything else is put back.
    const fix = shieldhero.guard(changes[SH.STATE_KEY].newValue);
    if (fix) browserAPI.storage.local.set({ [SH.STATE_KEY]: fix }).catch(() => {});
  }
  enforceManagedChange(changes).catch((e) => console.warn('ShieldHero: enforcement failed', e));
});

// Every wake: the stored settings are checked, and the engine follows the
// stored state until the next hello answers.
managedState()
  .then(() => isReady ? null : initReady)
  .then(() => applyManagedState())
  .catch((e) => console.warn('ShieldHero: managed state check failed', e));
