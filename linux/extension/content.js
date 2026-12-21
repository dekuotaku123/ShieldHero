// ShieldHero page scanner. When page scanning is on, scores the page's title, meta tags and
// visible text for adult keywords and asks the background worker to block the page.
"use strict";
(() => {
  const api = globalThis.browser ?? globalThis.chrome;
  if (window.top !== window) return;
  if (location.protocol !== "http:" && location.protocol !== "https:") return;
  if (location.hostname === "127.0.0.1" && location.port === "47613") return;

  const BODY_LIMIT = 50000;
  const THRESHOLD = 4;
  const TITLE_POINTS = 3;
  const META_POINTS = 2;
  const BODY_POINTS = 1;
  const MIN_BODY_ONLY_KEYWORDS = 3;
  const MAX_RECHECKS = 3;
  const RECHECK_DELAY_MS = 1500;

  let re = null;
  let rechecks = 0;
  let blocked = false;
  let timer = null;
  let pendingNodes = 0;
  let observer = null;

  function escapeRe(s) {
    return s.replace(/[.*+?^${}()|[\]\\\/]/g, "\\$&");
  }

  function buildRegex(keywords) {
    const alt = keywords
      .filter((k) => typeof k === "string" && k.trim().length >= 2)
      .map((k) => k.trim().toLowerCase().split(/\s+/).map(escapeRe).join("[^\\p{L}\\p{N}]+"));
    if (!alt.length) return null;
    return new RegExp("(?<![\\p{L}\\p{N}])(?:" + alt.join("|") + ")(?![\\p{L}\\p{N}])", "giu");
  }

  // Map of keyword (normalized) -> number of hits in text.
  function hits(text) {
    const out = new Map();
    if (!text) return out;
    re.lastIndex = 0;
    let m;
    while ((m = re.exec(text)) !== null) {
      const k = m[0].toLowerCase().replace(/[^\p{L}\p{N}]+/gu, " ");
      out.set(k, (out.get(k) || 0) + 1);
      if (m[0].length === 0) re.lastIndex++;
    }
    return out;
  }

  function metaText() {
    const parts = [];
    for (const sel of ['meta[name="description" i]', 'meta[name="keywords" i]',
      'meta[property="og:title" i]', 'meta[property="og:description" i]']) {
      const el = document.querySelector(sel);
      if (el && el.content) parts.push(el.content);
    }
    return parts.join(" \n ").slice(0, 5000);
  }

  function bodyText() {
    const b = document.body;
    if (!b) return "";
    let t = "";
    try { t = b.innerText || ""; } catch (e) { t = b.textContent || ""; }
    return t.slice(0, BODY_LIMIT);
  }

  function score() {
    const title = hits(document.title || "");
    const meta = hits(metaText());
    const body = hits(bodyText());
    let s = 0;
    s += title.size * TITLE_POINTS;
    s += meta.size * META_POINTS;
    s += body.size * BODY_POINTS;
    for (const n of body.values()) if (n >= 3) s += 1;   // repeated use counts a little more
    const strongSignal = title.size > 0 || meta.size > 0;
    if (!strongSignal && body.size < MIN_BODY_ONLY_KEYWORDS) return 0;
    return s;
  }

  function check() {
    if (blocked || !re) return;
    if (score() < THRESHOLD) return;
    blocked = true;
    if (observer) observer.disconnect();
    Promise.resolve(api.runtime.sendMessage({ type: "shieldhero-block-page" }))
      .then((r) => {
        if (r && r.ok && r.url) location.replace(r.url);
        else blocked = false;
      })
      .catch(() => { blocked = false; });
  }

  function scheduleRecheck() {
    if (blocked || rechecks >= MAX_RECHECKS) return;
    clearTimeout(timer);
    timer = setTimeout(() => {
      pendingNodes = 0;
      rechecks++;
      check();
      if (rechecks >= MAX_RECHECKS && observer) observer.disconnect();
    }, RECHECK_DELAY_MS);
  }

  function watch() {
    if (!document.documentElement || typeof MutationObserver === "undefined") return;
    observer = new MutationObserver((records) => {
      for (const r of records) {
        const t = r.target;
        const inTitle = t && (t.nodeName === "TITLE" || (t.parentNode && t.parentNode.nodeName === "TITLE"));
        if (inTitle) pendingNodes += 50;   // a title change is always significant
        else if (r.type === "childList") pendingNodes += r.addedNodes.length;
      }
      if (pendingNodes >= 20) scheduleRecheck();
    });
    observer.observe(document.documentElement, { childList: true, subtree: true, characterData: false });
    const t = document.querySelector("title");
    if (t) observer.observe(t, { childList: true, characterData: true, subtree: true });
  }

  // The worker asks the page to replace itself (keeps "Go back" from returning here).
  api.runtime.onMessage.addListener((msg, sender, sendResponse) => {
    if (msg && msg.type === "shieldhero-replace" && typeof msg.url === "string" &&
        msg.url.startsWith(api.runtime.getURL(""))) {
      sendResponse({ ok: true });
      location.replace(msg.url);
    }
    return false;
  });

  Promise.resolve(api.storage.local.get("config")).then((got) => {
    const c = got && got.config;
    if (!c || c.active !== true || c.scanPages !== true || !Array.isArray(c.keywords)) return;
    re = buildRegex(c.keywords);
    if (!re) return;
    check();
    if (!blocked) watch();
  }).catch(() => {});
})();
