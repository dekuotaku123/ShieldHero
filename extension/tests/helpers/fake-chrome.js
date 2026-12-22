// A fake `chrome` for running background.js in a node vm context.
'use strict';
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const EXT_DIR = path.resolve(__dirname, '..', '..');
const EXT_ORIGIN = 'chrome-extension://testid/';
const clone = (v) => (v === undefined ? undefined : JSON.parse(JSON.stringify(v)));
const tick = (ms = 0) => new Promise((r) => setTimeout(r, ms));

function event() {
  const fns = [];
  return {
    fns,
    addListener(fn) { fns.push(fn); },
    removeListener(fn) { const i = fns.indexOf(fn); if (i >= 0) fns.splice(i, 1); },
    hasListener(fn) { return fns.includes(fn); }
  };
}

function createChrome() {
  const store = {};
  const session = {};
  const onChanged = event();
  const alarms = {};
  const tabUpdates = [];
  const tabs = [];
  let dynamicRules = [];
  let enabledRulesets = ['blocklist'];

  function keysOf(keys, data) {
    if (keys === null || keys === undefined) return Object.keys(data);
    if (typeof keys === 'string') return [keys];
    if (Array.isArray(keys)) return keys;
    return Object.keys(keys);
  }
  function area(data, name) {
    return {
      async get(keys) {
        const out = {};
        for (const k of keysOf(keys, data)) {
          if (data[k] !== undefined) out[k] = clone(data[k]);
          else if (keys && typeof keys === 'object' && !Array.isArray(keys)) out[k] = keys[k];
        }
        return out;
      },
      async set(obj) {
        const changes = {};
        for (const [k, v] of Object.entries(obj)) {
          changes[k] = { oldValue: clone(data[k]), newValue: clone(v) };
          data[k] = clone(v);
        }
        setTimeout(() => onChanged.fns.slice().forEach((fn) => fn(clone(changes), name)), 0);
      },
      async remove(keys) {
        const changes = {};
        for (const k of [].concat(keys)) {
          if (data[k] === undefined) continue;
          changes[k] = { oldValue: clone(data[k]) };
          delete data[k];
        }
        if (Object.keys(changes).length) setTimeout(() => onChanged.fns.slice().forEach((fn) => fn(clone(changes), name)), 0);
      },
      async setAccessLevel() {}
    };
  }

  const chrome = {
    runtime: {
      id: 'testid',
      getManifest: () => JSON.parse(fs.readFileSync(path.join(EXT_DIR, 'manifest.json'), 'utf8')),
      getURL: (p) => EXT_ORIGIN + String(p).replace(/^\//, ''),
      onMessage: event(),
      onInstalled: event(),
      onStartup: event(),
      onSuspend: event(),
      sendMessage: () => Promise.resolve()
    },
    storage: { local: area(store, 'local'), session: area(session, 'session'), onChanged },
    alarms: {
      create(name, info) { alarms[name] = { name, ...info }; },
      async get(name) { return alarms[name] ? clone(alarms[name]) : undefined; },
      async clear(name) { delete alarms[name]; return true; },
      onAlarm: event()
    },
    tabs: {
      onUpdated: event(),
      onActivated: event(),
      async query() { return clone(tabs); },
      async update(id, props) { tabUpdates.push({ id, ...props }); return { id }; },
      async get(id) { return tabs.find((t) => t.id === id) || null; },
      async create() { throw new Error('ShieldHero must not open tabs'); }
    },
    action: {
      async getBadgeText() { return ''; },
      async setBadgeText() {},
      async setBadgeBackgroundColor() {}
    },
    declarativeNetRequest: {
      async updateDynamicRules({ removeRuleIds = [], addRules = [] }) {
        const ids = new Set(removeRuleIds);
        dynamicRules = dynamicRules.filter((r) => !ids.has(r.id));
        for (const r of addRules) {
          if (dynamicRules.some((x) => x.id === r.id)) throw new Error('duplicate rule id ' + r.id);
          dynamicRules.push(clone(r));
        }
      },
      async getDynamicRules() { return clone(dynamicRules); },
      async isRegexSupported({ regex }) { return { isSupported: regex.length < 2000 }; },
      async updateEnabledRulesets({ enableRulesetIds = [], disableRulesetIds = [] }) {
        enabledRulesets = enabledRulesets.filter((id) => !disableRulesetIds.includes(id));
        for (const id of enableRulesetIds) if (!enabledRulesets.includes(id)) enabledRulesets.push(id);
      },
      async getEnabledRulesets() { return enabledRulesets.slice(); }
    },
    permissions: { async contains() { return true; }, onAdded: event(), onRemoved: event() }
  };

  return {
    chrome, store, session, alarms, tabs, tabUpdates,
    dynamicRules: () => clone(dynamicRules),
    enabledRulesets: () => enabledRulesets.slice()
  };
}

// fetch: extension files come from disk; the ShieldHero service is answered
// by `service(body)` (return a config, or throw for "unreachable"); anything
// else is recorded and refused.
function createFetch(opts) {
  const calls = [];
  const foreign = [];
  async function fakeFetch(url, init = {}) {
    url = String(url);
    calls.push({ url, init: { ...init, signal: undefined } });
    if (url.startsWith(EXT_ORIGIN)) {
      const file = path.join(EXT_DIR, decodeURIComponent(url.slice(EXT_ORIGIN.length).split('?')[0]));
      const text = fs.readFileSync(file, 'utf8');
      return { ok: true, status: 200, text: async () => text, json: async () => JSON.parse(text) };
    }
    if (url === 'http://127.0.0.1:47613/ext/hello') {
      const body = JSON.parse(init.body || '{}');
      const answer = await opts.service(body, init);
      return { ok: true, status: 200, json: async () => clone(answer) };
    }
    foreign.push(url);
    throw new TypeError('network disabled in tests: ' + url);
  }
  return { fetch: fakeFetch, calls, foreign };
}

function loadBackground(opts = {}) {
  const fake = createChrome();
  const net = createFetch({ service: opts.service || (() => { throw new TypeError('connection refused'); }) });
  const logs = [];
  const quiet = { log: (...a) => logs.push(a), warn: (...a) => logs.push(a), error: (...a) => logs.push(a), info() {}, debug() {} };
  const sandbox = {
    chrome: fake.chrome,
    fetch: net.fetch,
    console: opts.verbose ? console : quiet,
    navigator: { userAgent: 'Mozilla/5.0 (test) Chrome/130.0' },
    setTimeout: (fn, ms, ...a) => { const t = setTimeout(fn, ms, ...a); if (t.unref) t.unref(); return t; },
    clearTimeout,
    setInterval: (fn, ms) => { const t = setInterval(fn, ms); if (t.unref) t.unref(); return t; },
    clearInterval,
    URL, URLSearchParams, AbortController, TextDecoder, TextEncoder, Blob, crypto: globalThis.crypto,
    structuredClone, queueMicrotask
  };
  sandbox.self = sandbox;
  sandbox.importScripts = (...files) => {
    for (const f of files) {
      if (f.startsWith('vendor/')) continue; // the 4.5 MB TF.js bundle isn't needed here
      vm.runInContext(fs.readFileSync(path.join(EXT_DIR, f), 'utf8'), ctx, { filename: f });
    }
  };
  const ctx = vm.createContext(sandbox);
  vm.runInContext(fs.readFileSync(path.join(EXT_DIR, 'background.js'), 'utf8'), ctx, { filename: 'background.js' });

  function send(message, sender = { url: EXT_ORIGIN + 'options.html' }) {
    return new Promise((resolve) => {
      let done = false;
      const respond = (r) => { if (!done) { done = true; resolve(clone(r)); } };
      for (const fn of fake.chrome.runtime.onMessage.fns) {
        try { fn(message, sender, respond); } catch (e) { respond({ thrown: String(e) }); }
      }
      setTimeout(() => respond(undefined), 3000).unref();
    });
  }
  const evalIn = (code) => vm.runInContext(code, ctx);
  async function ready() {
    await evalIn('initReady');
    await tick(20);
    await evalIn('managedApply');
    await evalIn('dnrUpdateQueue');
    await tick(20);
  }
  async function settle(ms = 30) {
    for (let i = 0; i < 4; i++) {
      await tick(ms);
      await evalIn('managedApply');
      await evalIn('dnrUpdateQueue');
    }
  }
  return { ...fake, net, ctx, send, evalIn, ready, settle, logs };
}

module.exports = { EXT_DIR, EXT_ORIGIN, createChrome, createFetch, loadBackground, tick, clone };
