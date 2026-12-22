// shared/shieldhero.js
// ShieldHero managed mode: the local ShieldHero service decides, not the
// extension's own pages.
//
// The background says hello to the ShieldHero service on this computer
// (POST http://127.0.0.1:47613/ext/hello, every 30 s and on browsing
// activity). The answer is the configuration:
//   { active: bool, custom: [domains], keywords: [words], scanPages: bool }
// It is kept under STATE_KEY. The hello is also the heartbeat: the service
// closes a Chrome/Brave/Edge whose extension stops saying hello.
//
// While `active` is true every protection is forced on (forceProtection) and
// nothing the extension's pages write can weaken it (enforceStoredSettings).
// The user may still ADD blocked sites and words. While `active` is false
// (ShieldHero was turned off on this computer) nothing is blocked.
//
// Pure logic plus a small hello client and a storage wrapper for content
// scripts. Loaded with importScripts in the service worker, as a content
// script, as a classic <script> in pages, and with require() in node tests.

(function (root) {
  'use strict';

  var SERVICE = 'http://127.0.0.1:47613';
  var HELLO_URL = SERVICE + '/ext/hello';
  var HELLO_TIMEOUT_MS = 5000;
  var HELLO_ALARM = 'shieldhero-hello';
  var HELLO_PERIOD_MINUTES = 0.5;
  // Browsing activity says hello again when the last good one is older than
  // this (the alarm is the guaranteed path; this only makes it faster).
  var STALE_MS = 20000;
  // ...but not more often than this while the service is not answering.
  var RETRY_GAP_MS = 3000;

  // storage.local keys.
  var STATE_KEY = 'shieldhero_state';            // { active, custom, keywords, scanPages, configTime }
  var LAST_HELLO_KEY = 'shieldhero_last_hello';  // { at, ok, attemptAt }
  var SETTINGS_KEY = 'pblocker_settings';
  var WHITELIST_KEY = 'pblocker_whitelist';
  var TEMP_DISABLE_KEY = 'pblocker_temp_disable_until';
  var REMOTE_WHITELIST_KEY = 'pblocker_remote_whitelist_v1';
  var EXT_PAGE_OPEN_KEY = 'pblocker_extensions_page_open';
  var FOCUS_KEY = 'pblocker_focus';

  // Built-in gateways (shared/gateways.js) forced on while managed: none.
  // The user turns gateways on in Settings; while managed, one that is on
  // can't be turned off again (enforceStoredSettings).
  var FORCED_GATEWAYS = [];
  var MIN_GATEWAY_PAUSE = 10;
  var STRICTNESS_RANK = { relaxed: 0, balanced: 1, strict: 2 };
  var MIN_STRICTNESS = 'balanced';
  var IMAGE_MODEL = 'nsfwjs';   // the only bundled image model

  // What ShieldHero runs with. Also the managed values: forceProtection
  // writes the protection fields of these over whatever is stored.
  var DEFAULT_SETTINGS = {
    enabled: true,
    useSmartBlocking: true,
    customPatterns: [],
    customKeywordList: [],
    trustedImageDomains: [],
    debugMode: false,
    searchResultTreatment: 'hide',
    searchSummaryEnabled: true,
    quickBlockButtons: true,
    blockCountDisplay: 'badge',
    dnsFilterEnabled: false,
    safeSearchEnabled: true,
    unsafeSearchEnabled: true,
    pageTextScan: true,
    facebookReelsEnabled: true,
    instagramReelsEnabled: true,
    imageFilterLevel: 'strict',
    aiImageBlocker: true,
    aiImageScanAllSites: true,
    aiImageModel: IMAGE_MODEL,
    aiImageModelChosen: true,
    aiStrictness: MIN_STRICTNESS,
    aiTextBlocker: true,
    aiTextStrictness: MIN_STRICTNESS,
    gateways: FORCED_GATEWAYS.slice(),
    gatewaysCustom: [],
    gatewayPauseSeconds: MIN_GATEWAY_PAUSE,
    lockExtensionsPage: true,
    blockedPageType: 'default'
  };

  // Protection switches that are always on while managed.
  var FORCED_ON = [
    'enabled', 'useSmartBlocking', 'safeSearchEnabled', 'unsafeSearchEnabled',
    'pageTextScan', 'facebookReelsEnabled', 'instagramReelsEnabled',
    'aiImageBlocker', 'aiImageScanAllSites', 'aiTextBlocker', 'lockExtensionsPage'
  ];
  // Optional extras that can be turned on but not off again while managed.
  var STICKY_ON = ['searchImagesBlurred'];
  // Lists that may only grow while managed.
  var GROW_ONLY = ['customPatterns', 'customKeywordList', 'gatewaysCustom'];

  // The state before the first hello: protection on.
  var DEFAULT_STATE = { active: true, custom: [], keywords: [], scanPages: true, allowPaths: [], configTime: 0 };

  // ---------------------------------------------------------------- helpers

  function isObject(v) {
    return !!v && typeof v === 'object' && !Array.isArray(v);
  }

  function copy(v) {
    return v === undefined ? undefined : JSON.parse(JSON.stringify(v));
  }

  function strList(v) {
    return Array.isArray(v) ? v.filter(function (x) { return typeof x === 'string'; }) : [];
  }

  function union(a, b) {
    var out = strList(a).slice();
    strList(b).forEach(function (x) { if (out.indexOf(x) === -1) out.push(x); });
    return out;
  }

  // Key order does not matter: pages write settings in their own order.
  function stable(v) {
    if (Array.isArray(v)) return v.map(stable);
    if (v && typeof v === 'object') {
      var out = {};
      Object.keys(v).sort().forEach(function (k) { out[k] = stable(v[k]); });
      return out;
    }
    return v;
  }

  function sameJson(a, b) {
    return JSON.stringify(stable(a)) === JSON.stringify(stable(b));
  }

  function normalizeDomain(d) {
    if (typeof d !== 'string') return null;
    var s = d.trim().toLowerCase();
    if (!s) return null;
    s = s.replace(/^[a-z][a-z0-9+.-]*:\/\//, '').replace(/^\*\./, '').replace(/^\.+/, '');
    s = s.split(/[\/?#]/)[0];
    try {
      var host = new URL('http://' + s).hostname.replace(/\.+$/, '');
      if (!host || host.indexOf('.') === -1) return null;
      return host;
    } catch (_) {
      return null;
    }
  }

  function normalizeKeyword(k) {
    if (typeof k !== 'string') return null;
    var s = k.trim().toLowerCase().split(/\s+/).join(' ');
    return s.length >= 2 ? s : null;
  }

  // An allowed path: "reddit.com/r/earthporn". Lowercase, no scheme, no
  // www./old./new./np./m., no trailing slash, no query. null when unusable.
  function normalizeAllowPath(p) {
    if (typeof p !== 'string') return null;
    var s = p.trim().toLowerCase().replace(/^[a-z][a-z0-9+.-]*:\/\//, '').split(/[?#]/)[0];
    var slash = s.indexOf('/');
    var host = slash < 0 ? s : s.slice(0, slash);
    var path = slash < 0 ? '' : s.slice(slash);
    host = host.replace(/:\d+$/, '').replace(/\.+$/, '');
    while (/^(www|old|new|np|m)\./.test(host) && host.split('.').length > 2) host = host.replace(/^[^.]+\./, '');
    if (!/^[a-z0-9-]+(\.[a-z0-9-]+)+$/.test(host)) return null;
    path = path.replace(/\/{2,}/g, '/').replace(/\/+$/, '');
    return host + path;
  }

  // Is this address on an allowed path? Every subdomain of the host, every
  // path under the entry's, at segment boundaries ("/r/earthporn" does not
  // cover "/r/earthpornx"), case-insensitive.
  function allowedPath(url, list) {
    if (!Array.isArray(list) || !list.length || typeof url !== 'string') return false;
    var u;
    try { u = new URL(url); } catch (_) { return false; }
    if (u.protocol !== 'http:' && u.protocol !== 'https:') return false;
    var host = u.hostname.toLowerCase().replace(/\.+$/, '');
    var path = (u.pathname || '/').toLowerCase();
    try { path = decodeURIComponent(path); } catch (_) {}
    for (var i = 0; i < list.length; i++) {
      var entry = normalizeAllowPath(list[i]);
      if (!entry) continue;
      var slash = entry.indexOf('/');
      var eHost = slash < 0 ? entry : entry.slice(0, slash);
      var ePath = slash < 0 ? '' : entry.slice(slash);
      if (host !== eHost && host.slice(-(eHost.length + 1)) !== '.' + eHost) continue;
      if (!ePath || path === ePath || path.indexOf(ePath + '/') === 0) return true;
    }
    return false;
  }

  // Page-level verdicts an allowed path still gets: the adult-site list and
  // Reddit's own NSFW (over 18) flag. Everything else that reads the address
  // or the page's words is skipped there. Images and media are judged as
  // everywhere else.
  var ALLOW_PATH_KEEPS = ['default_blocklist', 'instant_host_match', 'reddit_nsfw'];

  function allowPathSkips(reason, url, list) {
    return ALLOW_PATH_KEEPS.indexOf(reason) === -1 && allowedPath(url, list);
  }

  function uniqMap(arr, f) {
    var out = [];
    (Array.isArray(arr) ? arr : []).forEach(function (x) {
      var v = f(x);
      if (v && out.indexOf(v) === -1) out.push(v);
    });
    return out;
  }

  // ---------------------------------------------------------------- config

  // The service's answer, cleaned. Only `active: true` turns protection on.
  function cleanConfig(c) {
    c = isObject(c) ? c : {};
    return {
      active: c.active === true,
      custom: uniqMap(c.custom, normalizeDomain),
      keywords: uniqMap(c.keywords, normalizeKeyword),
      scanPages: c.scanPages === true,
      allowPaths: uniqMap(c.allowPaths, normalizeAllowPath)
    };
  }

  // What storage holds, read back. Missing or damaged reads as active: the
  // extension fails closed until the service says otherwise.
  function normalizeState(raw) {
    if (!isObject(raw)) return copy(DEFAULT_STATE);
    return {
      active: raw.active !== false,
      custom: uniqMap(raw.custom, normalizeDomain),
      keywords: uniqMap(raw.keywords, normalizeKeyword),
      scanPages: raw.scanPages !== false,
      allowPaths: uniqMap(raw.allowPaths, normalizeAllowPath),
      configTime: Number(raw.configTime) > 0 ? Number(raw.configTime) : 0
    };
  }

  function stateKey(state) {
    var s = normalizeState(state);
    return JSON.stringify([s.active, s.custom, s.keywords, s.scanPages, s.allowPaths]);
  }

  // ---------------------------------------------------------------- settings

  function rank(level) {
    var k = String(level || '').toLowerCase();
    return Object.prototype.hasOwnProperty.call(STRICTNESS_RANK, k) ? STRICTNESS_RANK[k] : -1;
  }

  // The stored settings with every protection at its managed value. Lists
  // are left as they are (see enforceStoredSettings for what may change).
  function forceProtection(settings) {
    var s = Object.assign({}, DEFAULT_SETTINGS, isObject(settings) ? settings : {});
    FORCED_ON.forEach(function (k) { s[k] = true; });
    s.dnsFilterEnabled = false;
    s.aiImageModel = IMAGE_MODEL;
    s.aiImageModelChosen = true;
    if (rank(s.aiStrictness) < rank(MIN_STRICTNESS)) s.aiStrictness = MIN_STRICTNESS;
    if (rank(s.aiTextStrictness) < rank(MIN_STRICTNESS)) s.aiTextStrictness = MIN_STRICTNESS;
    s.imageFilterLevel = 'strict';
    s.searchResultTreatment = 'hide';
    s.trustedImageDomains = [];
    s.gateways = union(FORCED_GATEWAYS, s.gateways);
    var pause = Number(s.gatewayPauseSeconds);
    if (!(pause >= MIN_GATEWAY_PAUSE)) s.gatewayPauseSeconds = MIN_GATEWAY_PAUSE;
    // A blocked page hosted elsewhere would send the blocked address off the
    // computer; ShieldHero always uses its own.
    if (s.blockedPageType === 'custom') s.blockedPageType = 'default';
    GROW_ONLY.forEach(function (k) { s[k] = strList(s[k]); });
    return s;
  }

  // What the engine runs with. Managed sites join the user's blocked sites;
  // managed keywords travel separately (they block addresses, and pages by
  // score, rather than every page that mentions one).
  function effectiveSettings(stored, state) {
    var st = normalizeState(state);
    if (!st.active) {
      var off = Object.assign({}, DEFAULT_SETTINGS, isObject(stored) ? stored : {});
      off.enabled = false;
      off.shieldheroActive = false;
      off.shieldheroKeywords = [];
      off.shieldheroScanPages = false;
      off.shieldheroAllowPaths = [];
      return off;
    }
    var s = forceProtection(stored);
    s.customPatterns = union(s.customPatterns, st.custom);
    s.shieldheroActive = true;
    s.shieldheroCustom = st.custom.slice();
    s.shieldheroKeywords = st.keywords.slice();
    s.shieldheroScanPages = st.scanPages;
    s.shieldheroAllowPaths = st.allowPaths.slice();
    return s;
  }

  // A settings write while managed, made safe: forced switches back on,
  // nothing removed from the lists that may only grow, sticky extras kept on.
  // `prev` is what was stored before the write. Returns { settings, changed }.
  function enforceStoredSettings(next, prev) {
    var before = isObject(prev) ? prev : {};
    var raw = isObject(next) ? next : {};
    var s = forceProtection(raw);
    GROW_ONLY.forEach(function (k) { s[k] = union(s[k], before[k]); });
    STICKY_ON.forEach(function (k) { if (before[k] === true) s[k] = true; });
    if (rank(before.aiStrictness) > rank(s.aiStrictness)) s.aiStrictness = before.aiStrictness;
    if (rank(before.aiTextStrictness) > rank(s.aiTextStrictness)) s.aiTextStrictness = before.aiTextStrictness;
    var prevPause = Number(before.gatewayPauseSeconds);
    if (prevPause > Number(s.gatewayPauseSeconds)) s.gatewayPauseSeconds = prevPause;
    s.gateways = union(s.gateways, before.gateways);
    return { settings: s, changed: !sameJson(s, raw) };
  }

  // Focus (shared/focus.js) holds sites the user picked. While managed a
  // focus that is running can't be ended early, and a schedule can't be
  // removed or skipped. Returns the value to store, or null when `next` is fine.
  function enforceFocus(next, prev, now) {
    if (!isObject(prev)) return null;
    var out = isObject(next) ? copy(next) : {};
    var changed = false;
    var ps = prev.session;
    if (isObject(ps) && Number(ps.until) > now) {
      var ns = out.session;
      if (!isObject(ns) || ns.list !== ps.list || !(Number(ns.until) >= Number(ps.until))) {
        out.session = copy(ps);
        changed = true;
      }
    }
    var prevSchedules = Array.isArray(prev.schedules) ? prev.schedules : [];
    var schedules = Array.isArray(out.schedules) ? out.schedules : [];
    prevSchedules.forEach(function (p) {
      if (!isObject(p)) return;
      var match = null;
      for (var i = 0; i < schedules.length; i++) if (schedules[i] && schedules[i].id === p.id) match = schedules[i];
      if (!match) {
        schedules.push(copy(p));
        changed = true;
      } else if (match.skip !== p.skip) {
        match.skip = p.skip;
        changed = true;
      }
    });
    if (changed) out.schedules = schedules;
    // The lists a schedule or session points at stay too.
    var prevLists = Array.isArray(prev.lists) ? prev.lists : [];
    var lists = Array.isArray(out.lists) ? out.lists : [];
    prevLists.forEach(function (p) {
      if (!isObject(p)) return;
      var match = null;
      for (var i = 0; i < lists.length; i++) if (lists[i] && lists[i].id === p.id) match = lists[i];
      if (!match) {
        lists.push(copy(p));
        changed = true;
      } else {
        var sites = union(match.sites, p.sites);
        if (sites.length !== strList(match.sites).length) { match.sites = sites; changed = true; }
      }
    });
    if (changed) out.lists = lists;
    return changed ? out : null;
  }

  // ---------------------------------------------------------------- messages

  // Messages from the extension's pages that would weaken protection. While
  // managed they are refused with { ok: false, error: MANAGED_ERROR }.
  var MANAGED_ERROR = 'managed-by-shieldhero';
  var WEAKENING_MESSAGES = [
    'pact_enqueue', 'pact_cancel', 'pact_apply_now', 'pact_verify_code', 'pact_process',
    'run_end', 'subscription_remove', 'subscription_toggle', 'ai_clear_model_weights',
    'temp_disable', 'disable_protection', 'whitelist_add', 'focus_end'
  ];

  function isWeakeningMessage(message) {
    if (!message || typeof message.type !== 'string') return false;
    if (WEAKENING_MESSAGES.indexOf(message.type) >= 0) return true;
    return message.type.indexOf('pact_') === 0;
  }

  // ---------------------------------------------------------------- keywords

  function escapeRe(s) {
    return s.replace(/[.*+?^${}()|[\]\\\/]/g, '\\$&');
  }

  // One regex for the managed keywords: whole words, a phrase's spaces match
  // any run of separators. null when there are none.
  function keywordRegex(keywords, flags) {
    var alt = uniqMap(keywords, normalizeKeyword).map(function (k) {
      return k.split(' ').map(escapeRe).join('[^\\p{L}\\p{N}]+');
    });
    if (!alt.length) return null;
    return new RegExp('(?<![\\p{L}\\p{N}])(?:' + alt.join('|') + ')(?![\\p{L}\\p{N}])', flags || 'iu');
  }

  function urlTexts(url) {
    var s = String(url || '');
    var texts = [s];
    var spaced = s.replace(/\+/g, ' ');
    try {
      texts.push(decodeURIComponent(spaced));
    } catch (_) {
      texts.push(spaced.replace(/%20/gi, ' '));
    }
    return texts;
  }

  // Does an address carry a managed keyword? Own pages and the service are
  // never matched.
  function urlHasKeyword(url, re) {
    if (!re || typeof url !== 'string' || !/^https?:/i.test(url)) return false;
    if (url.indexOf(SERVICE + '/') === 0) return false;
    var texts = urlTexts(url);
    for (var i = 0; i < texts.length; i++) {
      re.lastIndex = 0;
      if (re.test(texts[i])) return true;
    }
    return false;
  }

  // The page scan the ShieldHero PC and Linux extensions use: keyword hits in
  // the title count 3, in meta tags 2, in the body 1 (and 1 more for a word
  // used three times). Body words alone need three different keywords.
  var PAGE_THRESHOLD = 4;
  var TITLE_POINTS = 3;
  var META_POINTS = 2;
  var BODY_POINTS = 1;
  var MIN_BODY_ONLY_KEYWORDS = 3;

  function hits(text, re) {
    var out = {};
    var size = 0;
    if (!text || !re) return { map: out, size: 0 };
    var g = new RegExp(re.source, re.flags.indexOf('g') >= 0 ? re.flags : re.flags + 'g');
    var m;
    while ((m = g.exec(text)) !== null) {
      var k = m[0].toLowerCase().replace(/[^\p{L}\p{N}]+/gu, ' ');
      if (!out[k]) { out[k] = 0; size++; }
      out[k]++;
      if (m[0].length === 0) g.lastIndex++;
    }
    return { map: out, size: size };
  }

  function scorePage(page, re) {
    if (!re || !page) return 0;
    var title = hits(page.title || '', re);
    var meta = hits(page.meta || '', re);
    var body = hits(page.body || '', re);
    var s = title.size * TITLE_POINTS + meta.size * META_POINTS + body.size * BODY_POINTS;
    Object.keys(body.map).forEach(function (k) { if (body.map[k] >= 3) s += 1; });
    var strong = title.size > 0 || meta.size > 0;
    if (!strong && body.size < MIN_BODY_ONLY_KEYWORDS) return 0;
    return s;
  }

  // ---------------------------------------------------------------- storage reads in content scripts

  function keyList(keys) {
    if (keys === null || keys === undefined) return null;
    if (typeof keys === 'string') return [keys];
    if (Array.isArray(keys)) return keys.slice();
    if (isObject(keys)) return Object.keys(keys);
    return null;
  }

  // A storage read as the engine must see it: settings made effective, and
  // while managed no allow-list, no temporary off and no remote allow-list.
  function protectStore(result, state, requested) {
    var out = Object.assign({}, result || {});
    var all = requested === null || requested === undefined;
    var asked = function (k) { return all || requested.indexOf(k) >= 0; };
    var st = normalizeState(state);
    if (asked(SETTINGS_KEY)) out[SETTINGS_KEY] = effectiveSettings(out[SETTINGS_KEY], st);
    if (st.active) {
      if (asked(WHITELIST_KEY)) out[WHITELIST_KEY] = [];
      if (asked(REMOTE_WHITELIST_KEY)) out[REMOTE_WHITELIST_KEY] = [];
      delete out[TEMP_DISABLE_KEY];
    }
    return out;
  }

  // The browser API for content scripts, with storage.local.get going
  // through protectStore, and a change of the managed state reported to
  // storage.onChanged listeners as a settings and allow-list change.
  function protectApi(raw) {
    if (!raw || !raw.storage || !raw.storage.local) return raw;
    var local = raw.storage.local;
    var rawChanged = raw.storage.onChanged;

    function get(keys, callback) {
      var list = keyList(keys);
      var ask = list === null ? null : (list.indexOf(STATE_KEY) >= 0 ? list : list.concat([STATE_KEY]));
      var p = Promise.resolve(local.get(ask)).then(function (res) {
        var got = Object.assign({}, res || {});
        var state = got[STATE_KEY];
        if (list !== null && list.indexOf(STATE_KEY) === -1) delete got[STATE_KEY];
        if (isObject(keys)) {
          Object.keys(keys).forEach(function (k) { if (got[k] === undefined) got[k] = keys[k]; });
        }
        return protectStore(got, state, list);
      });
      if (typeof callback === 'function') {
        p.then(callback, function () { callback({}); });
        return undefined;
      }
      return p;
    }

    var wrapped = new Map();
    function wrapListener(fn) {
      if (wrapped.has(fn)) return wrapped.get(fn);
      var w = function (changes, area) {
        if (area === 'local' && changes && changes[STATE_KEY]) {
          var extra = Object.assign({}, changes);
          if (!extra[SETTINGS_KEY]) extra[SETTINGS_KEY] = { shieldhero: true };
          if (!extra[WHITELIST_KEY]) extra[WHITELIST_KEY] = { shieldhero: true };
          return fn(extra, area);
        }
        return fn(changes, area);
      };
      wrapped.set(fn, w);
      return w;
    }

    var onChanged = rawChanged ? {
      addListener: function (fn) { return rawChanged.addListener(wrapListener(fn)); },
      removeListener: function (fn) { return rawChanged.removeListener(wrapListener(fn)); },
      hasListener: function (fn) { return wrapped.has(fn) && rawChanged.hasListener(wrapped.get(fn)); }
    } : rawChanged;

    var localProxy = new Proxy(local, {
      get: function (target, prop) {
        if (prop === 'get') return get;
        var v = target[prop];
        return typeof v === 'function' ? v.bind(target) : v;
      }
    });
    var storageProxy = new Proxy(raw.storage, {
      get: function (target, prop) {
        if (prop === 'local') return localProxy;
        if (prop === 'onChanged') return onChanged;
        var v = target[prop];
        return typeof v === 'function' ? v.bind(target) : v;
      }
    });
    return new Proxy(raw, {
      get: function (target, prop) {
        if (prop === 'storage') return storageProxy;
        var v = target[prop];
        return typeof v === 'function' ? v.bind(target) : v;
      }
    });
  }

  // ---------------------------------------------------------------- hello client

  // opts: { fetch, storage (a storage.local), now, version, ua, onState(state, previous),
  //         timeoutMs (default HELLO_TIMEOUT_MS, 5 s),
  //         filterAllowPaths(list) -> list or Promise (drops entries that must not be allowed) }
  function createHelloClient(opts) {
    var o = opts || {};
    var now = o.now || function () { return Date.now(); };
    var doFetch = o.fetch;
    var storage = o.storage;
    var state = null;
    var lastHello = 0;
    var lastAttempt = 0;
    var inFlight = null;
    var loading = null;

    function load() {
      if (state) return Promise.resolve(state);
      if (loading) return loading;
      loading = Promise.resolve()
        .then(function () { return storage.get([STATE_KEY, LAST_HELLO_KEY]); })
        .then(function (got) {
          got = got || {};
          if (!state) state = normalizeState(got[STATE_KEY]);
          var lh = got[LAST_HELLO_KEY];
          if (isObject(lh) && Number(lh.at) > lastHello) lastHello = Number(lh.at);
          return state;
        }, function () {
          if (!state) state = copy(DEFAULT_STATE);
          return state;
        })
        .then(function (s) { loading = null; return s; });
      return loading;
    }

    function hello(reason) {
      if (inFlight) return inFlight;
      inFlight = (async function () {
        lastAttempt = now();
        var controller = typeof AbortController !== 'undefined' ? new AbortController() : null;
        var timer = controller ? setTimeout(function () { controller.abort(); }, o.timeoutMs || HELLO_TIMEOUT_MS) : null;
        var previous = await load();
        try {
          var res = await doFetch(HELLO_URL, {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ version: o.version || '', ua: o.ua || '' }),
            cache: 'no-store',
            credentials: 'omit',
            signal: controller ? controller.signal : undefined
          });
          if (!res || !res.ok) throw new Error('HTTP ' + (res ? res.status : '?'));
          var raw = await res.json();
          var cfg = cleanConfig(raw);
          // The build of the extension files the service has installed. When it differs from the running one, the
          // browser is still running old files: let the background reload them.
          if (raw && typeof raw.build === 'string' && raw.build && typeof o.onBuild === 'function') {
            try { await o.onBuild(raw.build); } catch (_) {}
          }
          if (typeof o.filterAllowPaths === 'function') {
            try { cfg.allowPaths = uniqMap(await o.filterAllowPaths(cfg.allowPaths.slice()), normalizeAllowPath); } catch (_) {}
          }
          var at = now();
          lastHello = at;
          var changed = stateKey(cfg) !== stateKey(previous) || !previous.configTime;
          var next = { active: cfg.active, custom: cfg.custom, keywords: cfg.keywords, scanPages: cfg.scanPages,
            allowPaths: cfg.allowPaths, configTime: changed ? at : previous.configTime };
          state = next;
          var writes = {};
          writes[LAST_HELLO_KEY] = { at: at, ok: true, attemptAt: at };
          // The state key is written only when the configuration changed:
          // every tab's content script reacts to it.
          if (changed) writes[STATE_KEY] = next;
          try { await storage.set(writes); } catch (_) {}
          if (changed && typeof o.onState === 'function') {
            try { await o.onState(next, previous); } catch (_) {}
          }
          return { ok: true, reason: reason || '', state: next };
        } catch (err) {
          // Service briefly unreachable: keep the last configuration.
          var w = {};
          w[LAST_HELLO_KEY] = { at: lastHello, ok: false, attemptAt: lastAttempt };
          try { await storage.set(w); } catch (_) {}
          return { ok: false, reason: reason || '', state: state, error: String(err && err.message || err) };
        } finally {
          if (timer) clearTimeout(timer);
        }
      })().then(function (r) { inFlight = null; return r; }, function (e) { inFlight = null; throw e; });
      return inFlight;
    }

    function helloIfStale() {
      var t = now();
      if (t - lastHello > STALE_MS && t - lastAttempt > RETRY_GAP_MS) return hello('activity');
      return null;
    }

    // Someone wrote the state key who isn't this client (a page, devtools).
    // Put back what the service last said.
    function guard(written) {
      if (!state) return null;
      if (stateKey(written) === stateKey(state) && isObject(written) && written.configTime === state.configTime) return null;
      return copy(state);
    }

    return {
      load: load,
      hello: hello,
      helloIfStale: helloIfStale,
      guard: guard,
      getState: function () { return state ? copy(state) : copy(DEFAULT_STATE); },
      lastHello: function () { return lastHello; },
      lastAttempt: function () { return lastAttempt; }
    };
  }

  var exported = {
    SERVICE: SERVICE,
    HELLO_URL: HELLO_URL,
    HELLO_TIMEOUT_MS: HELLO_TIMEOUT_MS,
    HELLO_ALARM: HELLO_ALARM,
    HELLO_PERIOD_MINUTES: HELLO_PERIOD_MINUTES,
    STALE_MS: STALE_MS,
    STATE_KEY: STATE_KEY,
    LAST_HELLO_KEY: LAST_HELLO_KEY,
    SETTINGS_KEY: SETTINGS_KEY,
    WHITELIST_KEY: WHITELIST_KEY,
    TEMP_DISABLE_KEY: TEMP_DISABLE_KEY,
    REMOTE_WHITELIST_KEY: REMOTE_WHITELIST_KEY,
    EXT_PAGE_OPEN_KEY: EXT_PAGE_OPEN_KEY,
    FOCUS_KEY: FOCUS_KEY,
    FORCED_GATEWAYS: FORCED_GATEWAYS,
    DEFAULT_SETTINGS: DEFAULT_SETTINGS,
    DEFAULT_STATE: DEFAULT_STATE,
    MANAGED_ERROR: MANAGED_ERROR,
    WEAKENING_MESSAGES: WEAKENING_MESSAGES,
    PAGE_THRESHOLD: PAGE_THRESHOLD,
    normalizeDomain: normalizeDomain,
    normalizeKeyword: normalizeKeyword,
    normalizeAllowPath: normalizeAllowPath,
    allowedPath: allowedPath,
    allowPathSkips: allowPathSkips,
    ALLOW_PATH_KEEPS: ALLOW_PATH_KEEPS,
    cleanConfig: cleanConfig,
    normalizeState: normalizeState,
    stateKey: stateKey,
    forceProtection: forceProtection,
    effectiveSettings: effectiveSettings,
    enforceStoredSettings: enforceStoredSettings,
    enforceFocus: enforceFocus,
    isWeakeningMessage: isWeakeningMessage,
    keywordRegex: keywordRegex,
    urlHasKeyword: urlHasKeyword,
    scorePage: scorePage,
    protectStore: protectStore,
    protectApi: protectApi,
    createHelloClient: createHelloClient
  };

  if (typeof module !== 'undefined' && module.exports) {
    module.exports = exported;
  } else if (root) {
    root.ShieldHero = exported;
  }
})(typeof self !== 'undefined' ? self : (typeof globalThis !== 'undefined' ? globalThis : this));
