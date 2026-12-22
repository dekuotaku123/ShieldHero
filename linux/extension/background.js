// ShieldHero background service worker.
// Says hello to the local ShieldHero service (this is also the heartbeat: the service closes any
// browser whose extension stops saying hello), keeps the last config in storage, and blocks
// custom domains and adult keywords with declarativeNetRequest plus a webNavigation fallback.
"use strict";

const api = globalThis.browser ?? globalThis.chrome;
const SERVICE = "http://127.0.0.1:47613";
const HELLO_URL = SERVICE + "/ext/hello";
const HELLO_ALARM = "shieldhero-hello";
const HELLO_TIMEOUT_MS = 5000;
const VERSION = api.runtime.getManifest().version;
const BLOCKED_PAGE = api.runtime.getURL("blocked.html");

const DOMAINS_PER_RULE = 1000;
const MAX_REGEX_CHUNKS = 400;   // 2 rules per chunk; Chromium allows 1000 regex rules
const KEYWORD_RULE_BASE = 100000;
const ALLOW_RULE_BASE = 50000;

// URL keyword boundaries. A keyword must not touch a letter or digit on either side; a
// percent-escape such as "%20" also counts as a separator. Inside a phrase any run of separators
// ("+", "%20", "-", "_", ...) stands for the space.
const RE_LEFT = "(?:[^a-z0-9]|%[0-9a-f]{2})";
const RE_RIGHT = "(?:[^a-z0-9]|$)";
const RE_GAP = "(?:[^a-z0-9]|%[0-9a-f]{2})+";

let config = { active: false, custom: [], keywords: [], scanPages: false, allowPaths: [] };
let matcher = null;          // { domains: [...], keywordRe: RegExp|null } used by the JS fallback
let appliedKey = null;       // JSON of the config the current rules were built from
let applying = Promise.resolve();
let lastHello = 0;
let helloInFlight = null;

// ---------------------------------------------------------------------------- helpers

function escapeRe(s) {
  return s.replace(/[.*+?^${}()|[\]\\\/]/g, "\\$&");
}

function normalizeDomain(d) {
  if (typeof d !== "string") return null;
  let s = d.trim().toLowerCase();
  if (!s) return null;
  s = s.replace(/^[a-z][a-z0-9+.-]*:\/\//, "").replace(/^\*\./, "").replace(/^\.+/, "");
  s = s.split(/[\/?#]/)[0];
  try {
    const host = new URL("http://" + s).hostname.replace(/\.+$/, "");
    if (!host || !host.includes(".")) return null;
    return host;
  } catch (e) {
    return null;
  }
}

function normalizeKeyword(k) {
  if (typeof k !== "string") return null;
  const s = k.trim().toLowerCase().split(/\s+/).join(" ");
  return s.length >= 2 ? s : null;
}

// Shared whitelist entry "host/path" (e.g. "reddit.com/r/earthporn"), already normalised by the service.
function normalizeAllowPath(a) {
  if (typeof a !== "string") return null;
  const s = a.trim().toLowerCase().replace(/^[a-z]+:\/\//, "").replace(/[?#].*$/, "").replace(/\/+$/, "");
  const host = s.split("/")[0];
  if (!/^([a-z0-9-]+\.)+[a-z0-9-]{2,}$/.test(host) || s.includes("*") || s.includes("..")) return null;
  return s;
}

const ALLOW_SUBDOMAINS = ["www.", "old.", "new.", "np.", "m."];

/**
 * "Name only" whitelist: true if the page is on a whitelisted host/path (www./old./new./np./m. and every
 * path under it). Such a page skips the word rules only; blocked sites stay blocked.
 */
function isAllowedPath(url) {
  if (!config.allowPaths.length) return false;
  let u;
  try { u = new URL(url); } catch (e) { return false; }
  let host = u.hostname.toLowerCase().replace(/\.$/, "");
  for (const sub of ALLOW_SUBDOMAINS) if (host.startsWith(sub)) { host = host.slice(sub.length); break; }
  let path = decodeURIComponentSafe(u.pathname).toLowerCase().replace(/\/+$/, "");
  return config.allowPaths.some((a) => {
    const i = a.indexOf("/");
    const ah = i < 0 ? a : a.slice(0, i);
    const ap = i < 0 ? "" : a.slice(i);
    if (host !== ah && !host.endsWith("." + ah)) return false;
    return ap === "" || path === ap || path.startsWith(ap + "/");
  });
}

function decodeURIComponentSafe(s) {
  try { return decodeURIComponent(s); } catch (e) { return s; }
}

function cleanConfig(c) {
  c = c && typeof c === "object" ? c : {};
  const uniq = (arr, f) => [...new Set((Array.isArray(arr) ? arr : []).map(f).filter(Boolean))];
  return {
    active: c.active === true,
    custom: uniq(c.custom, normalizeDomain),
    keywords: uniq(c.keywords, normalizeKeyword),
    scanPages: c.scanPages === true,
    allowPaths: uniq(c.allowPaths, normalizeAllowPath),
  };
}

// Regex (RE2 syntax, also valid JS) for one keyword in a URL.
function urlKeywordPattern(k) {
  return k.split(" ").map(escapeRe).join(RE_GAP);
}

function blockedUrl(reason) {
  return BLOCKED_PAGE + "?reason=" + encodeURIComponent(reason);
}

function isOwnOrLocal(url) {
  return typeof url !== "string" ||
    url.startsWith(BLOCKED_PAGE.split("blocked.html")[0]) ||
    url.startsWith(SERVICE + "/") || url === SERVICE ||
    !/^https?:/i.test(url);
}

// ---------------------------------------------------------------------------- config / hello

async function loadStoredConfig() {
  try {
    const got = await api.storage.local.get("config");
    if (got && got.config) config = cleanConfig(got.config);
  } catch (e) { /* keep defaults */ }
  return config;
}

function hello(reason) {
  if (helloInFlight) return helloInFlight;
  helloInFlight = (async () => {
    const ctrl = new AbortController();
    const timer = setTimeout(() => ctrl.abort(), HELLO_TIMEOUT_MS);
    try {
      const res = await fetch(HELLO_URL, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ version: VERSION, ua: navigator.userAgent }),
        cache: "no-store",
        credentials: "omit",
        signal: ctrl.signal,
      });
      if (!res.ok) throw new Error("HTTP " + res.status);
      const next = cleanConfig(await res.json());
      lastHello = Date.now();
      config = next;
      await api.storage.local.set({ config: next, configTime: lastHello });
    } catch (e) {
      // Service briefly unreachable: keep blocking with the last stored config.
      await loadStoredConfig();
    } finally {
      clearTimeout(timer);
    }
    await applyConfig();
  })().finally(() => { helloInFlight = null; });
  return helloInFlight;
}

function ensureAlarm() {
  // Re-creating an alarm resets its timer, so only create it when it is missing.
  const create = () => api.alarms.create(HELLO_ALARM, { periodInMinutes: 0.5, delayInMinutes: 0.5 });
  Promise.resolve(api.alarms.get(HELLO_ALARM)).then((a) => { if (!a) create(); }).catch(create);
}

// Extra heartbeat while the browser is in use: browsing events wake the worker, so say hello if
// the last one is older than 20 s (alarms are the guaranteed path; this only makes it faster).
function helloIfStale() {
  if (Date.now() - lastHello > 20000) hello("activity");
}

// ---------------------------------------------------------------------------- rules

function buildMatcher(c) {
  if (!c.active) return null;
  let keywordRe = null;
  if (c.keywords.length) {
    const alt = c.keywords.map((k) => k.split(" ").map(escapeRe).join("[^\\p{L}\\p{N}]+")).join("|");
    keywordRe = new RegExp("(?<![\\p{L}\\p{N}])(?:" + alt + ")(?![\\p{L}\\p{N}])", "iu");
  }
  return { domains: c.custom, keywordRe };
}

async function regexSupported(regex) {
  const dnr = api.declarativeNetRequest;
  if (!dnr.isRegexSupported) return regex.length < 300;
  try {
    const r = await dnr.isRegexSupported({ regex, isCaseSensitive: false });
    return !!(r && r.isSupported);
  } catch (e) {
    return false;
  }
}

// Group keywords into as few RE2 regexes as fit the 2 KB compiled-size limit.
async function keywordRegexes(keywords) {
  const out = [];
  let cur = [];
  const make = (ks) => RE_LEFT + "(?:" + ks.map(urlKeywordPattern).join("|") + ")" + RE_RIGHT;
  for (const k of keywords) {
    if (out.length >= MAX_REGEX_CHUNKS) break;
    const trial = cur.concat([k]);
    if (await regexSupported(make(trial))) {
      cur = trial;
      continue;
    }
    if (cur.length) out.push(make(cur));
    cur = (await regexSupported(make([k]))) ? [k] : [];  // unsupported alone: JS fallback only
  }
  if (cur.length && out.length < MAX_REGEX_CHUNKS) out.push(make(cur));
  return out;
}

async function buildRules(c) {
  const rules = [];
  let id = 1;
  for (let i = 0; i < c.custom.length; i += DOMAINS_PER_RULE) {
    const requestDomains = c.custom.slice(i, i + DOMAINS_PER_RULE);
    rules.push({
      id: id++, priority: 3,
      action: { type: "redirect", redirect: { extensionPath: "/blocked.html?reason=site" } },
      condition: { requestDomains, resourceTypes: ["main_frame"] },
    });
    rules.push({
      id: id++, priority: 3,
      action: { type: "block" },
      condition: { requestDomains, resourceTypes: ["sub_frame"] },
    });
  }
  // Whitelisted pages (priority 2) beat keyword rules (1) but never site rules (3).
  id = ALLOW_RULE_BASE;
  for (const a of c.allowPaths) {
    rules.push({
      id: id++, priority: 2,
      action: { type: "allow" },
      condition: { urlFilter: "||" + a + "^", isUrlFilterCaseSensitive: false, resourceTypes: ["main_frame", "sub_frame"] },
    });
  }
  id = KEYWORD_RULE_BASE;
  for (const regexFilter of await keywordRegexes(c.keywords)) {
    rules.push({
      id: id++, priority: 1,
      action: { type: "redirect", redirect: { extensionPath: "/blocked.html?reason=keyword" } },
      condition: { regexFilter, isUrlFilterCaseSensitive: false, resourceTypes: ["main_frame"] },
    });
    rules.push({
      id: id++, priority: 1,
      action: { type: "block" },
      condition: { regexFilter, isUrlFilterCaseSensitive: false, resourceTypes: ["sub_frame"] },
    });
  }
  return rules;
}

async function replaceRules(rules) {
  const dnr = api.declarativeNetRequest;
  const old = await dnr.getDynamicRules();
  const removeRuleIds = old.map((r) => r.id);
  try {
    await dnr.updateDynamicRules({ removeRuleIds, addRules: rules });
  } catch (e) {
    // One bad rule fails the whole batch: clear, then add rules one by one, skipping bad ones.
    console.warn("ShieldHero: batch rule update failed, adding one by one", e);
    await dnr.updateDynamicRules({ removeRuleIds }).catch(() => {});
    for (const r of rules) {
      await dnr.updateDynamicRules({ addRules: [r] }).catch((err) =>
        console.warn("ShieldHero: rule skipped", r.id, err));
    }
  }
}

function applyConfig() {
  applying = applying.then(async () => {
    matcher = buildMatcher(config);
    const key = JSON.stringify(config.active ? [config.custom, config.keywords, config.allowPaths] : null);
    if (key === appliedKey) return;
    try {
      await replaceRules(config.active ? await buildRules(config) : []);
      appliedKey = key;
    } catch (e) {
      console.warn("ShieldHero: could not update rules", e);
    }
  });
  return applying;
}

// ---------------------------------------------------------------------------- JS fallback

function hostBlocked(host) {
  if (!matcher) return false;
  host = host.toLowerCase().replace(/\.$/, "");
  return matcher.domains.some((d) => host === d || host.endsWith("." + d));
}

function urlTexts(url) {
  const texts = [url];
  try {
    texts.push(decodeURIComponent(url.replace(/\+/g, " ")));
  } catch (e) {
    texts.push(url.replace(/\+/g, " ").replace(/%20/gi, " "));
  }
  return texts;
}

// Returns "site", "keyword" or null.
function checkUrl(url) {
  if (!matcher || isOwnOrLocal(url)) return null;
  let u;
  try { u = new URL(url); } catch (e) { return null; }
  if (hostBlocked(u.hostname)) return "site";
  if (isAllowedPath(url)) return null;   // whitelisted page: word rules don't apply
  if (matcher.keywordRe && urlTexts(url).some((t) => matcher.keywordRe.test(t))) return "keyword";
  return null;
}

// committed=false: navigation not committed yet, so tabs.update() replaces it.
async function blockTab(tabId, reason, committed) {
  const url = blockedUrl(reason);
  if (committed) {
    // Ask the page to location.replace() so "Go back" does not land on the blocked URL again.
    try {
      const r = await api.tabs.sendMessage(tabId, { type: "shieldhero-replace", url }, { frameId: 0 });
      if (r && r.ok) return;
    } catch (e) { /* no content script there */ }
  }
  try { await api.tabs.update(tabId, { url }); } catch (e) { /* tab gone */ }
}

async function ready() {
  if (!matcher && appliedKey === null) {
    await loadStoredConfig();
    await applyConfig();
  }
  await applying;
}

async function onNav(details, committed) {
  if (details.frameId !== 0 || details.tabId < 0) return;
  helloIfStale();
  await ready();
  const reason = checkUrl(details.url);
  if (reason) blockTab(details.tabId, reason, committed);
}

// ---------------------------------------------------------------------------- events

api.runtime.onInstalled.addListener(() => { ensureAlarm(); hello("installed"); });
api.runtime.onStartup.addListener(() => { ensureAlarm(); hello("startup"); });
api.alarms.onAlarm.addListener((a) => { if (a.name === HELLO_ALARM) hello("alarm"); });

api.webNavigation.onBeforeNavigate.addListener((d) => onNav(d, false));
api.webNavigation.onHistoryStateUpdated.addListener((d) => onNav(d, true));
api.webNavigation.onReferenceFragmentUpdated.addListener((d) => onNav(d, true));
api.tabs.onUpdated.addListener((tabId, info) => {
  if (info.url) onNav({ tabId, frameId: 0, url: info.url }, true);
});

api.runtime.onMessage.addListener((msg, sender, sendResponse) => {
  if (!msg || typeof msg !== "object") return false;
  if (msg.type === "shieldhero-block-page" && sender.tab && sender.tab.id >= 0) {
    ready().then(() => {
      const pageUrl = sender.tab.url || sender.url;
      if (!config.active || !config.scanPages || isOwnOrLocal(pageUrl) || isAllowedPath(pageUrl)) {
        sendResponse({ ok: false });
        return;
      }
      sendResponse({ ok: true, url: blockedUrl("page") });
    });
    return true;
  }
  if (msg.type === "shieldhero-go-home" && sender.tab && sender.tab.id >= 0) {
    api.tabs.update(sender.tab.id, { url: "chrome://newtab/" })
      .catch(() => api.tabs.update(sender.tab.id, { url: "about:blank" }))
      .catch(() => {});
    return false;
  }
  return false;
});

// Every time the worker wakes (alarm, navigation, message, browser start) say hello at once.
ensureAlarm();
loadStoredConfig().then(applyConfig).then(() => hello("wake"));
