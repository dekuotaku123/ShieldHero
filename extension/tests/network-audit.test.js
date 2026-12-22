// Network audit: the extension talks to nothing but the ShieldHero service on
// this computer, its own packaged files, and the pictures and pages the user
// is already looking at. Fails on any other fetch target, on any
// XMLHttpRequest / WebSocket / EventSource / sendBeacon, and on importScripts
// of anything that isn't a packaged file.
'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('fs');
const path = require('path');

const EXT = path.resolve(__dirname, '..');
function walk(dir, out = []) {
  for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
    const f = path.join(dir, e.name);
    if (e.isDirectory()) {
      // vendor/: the TF.js and NSFW.js libraries. They fetch only what they're
      // given, and they're only given packaged files (nsfwjs/model.json).
      if (!['vendor', 'tests', 'node_modules'].includes(e.name)) walk(f, out);
    } else if (/\.(js|html)$/.test(e.name)) out.push(f);
  }
  return out;
}
const rel = (f) => path.relative(EXT, f).split(path.sep).join('/');

// Every fetch( call, by file and the start of its first argument, with why.
const ALLOWED_FETCH = [
  { file: 'background.js', arg: 'url, init', why: 'hello client transport: only ShieldHero.HELLO_URL (127.0.0.1:47613) is passed' },
  { file: 'background.js', arg: "browserAPI.runtime.getURL('data/public-suffixes.txt')", why: 'packaged file' },
  { file: 'background.js', arg: "browserAPI.runtime.getURL('blocklist.json')", why: 'packaged file' },
  { file: 'background.js', arg: 'message.src', why: "the page's own picture, judged on this computer (no cookies)" },
  { file: 'offscreen.js', arg: 'src', why: "the page's own picture, judged on this computer (no cookies)" },
  { file: 'content.js', arg: "browserAPI.runtime.getURL('text-model.json')", why: 'packaged file' },
  { file: 'content.js', arg: 'apiUrl', why: "Reddit's about.json, only from a page on reddit.com (the site being viewed)" },
  { file: 'shared/shieldhero.js', arg: 'HELLO_URL', why: 'the ShieldHero service on 127.0.0.1:47613' }
];

const files = walk(EXT);

test('every fetch() goes to an allowed target', () => {
  const found = [];
  for (const f of files) {
    const src = fs.readFileSync(f, 'utf8');
    const lines = src.split('\n');
    lines.forEach((line, i) => {
      if (/^\s*(\/\/|\*)/.test(line)) return;
      for (const m of line.matchAll(/(?<![\w.])(?:await\s+)?(?:doFetch|fetch)\(([^)]*\)?[^,{)]*)/g)) {
        if (/function\s+\w*\s*$/.test(line.slice(0, m.index))) continue;
        found.push({ file: rel(f), line: i + 1, arg: m[1].trim(), text: line.trim() });
      }
    });
  }
  const unexplained = found.filter((c) => !ALLOWED_FETCH.some((a) => a.file === c.file && c.arg.startsWith(a.arg)));
  assert.deepEqual(unexplained, [], 'fetch calls without a justification');
  // And the hello client is only ever pointed at the local service.
  const SH = require('../shared/shieldhero.js');
  assert.equal(SH.HELLO_URL, 'http://127.0.0.1:47613/ext/hello');
});

test('no fetch() is given a non-local URL literal', () => {
  const bad = [];
  for (const f of files) {
    const src = fs.readFileSync(f, 'utf8');
    for (const m of src.matchAll(/fetch\(\s*['"`](https?:\/\/[^'"`]+)/g)) {
      if (!/^http:\/\/127\.0\.0\.1:47613\//.test(m[1])) bad.push(rel(f) + ': ' + m[1]);
    }
  }
  assert.deepEqual(bad, []);
});

test('no XMLHttpRequest, WebSocket, EventSource or sendBeacon', () => {
  const bad = [];
  for (const f of files) {
    fs.readFileSync(f, 'utf8').split('\n').forEach((line, i) => {
      if (/^\s*(\/\/|\*)/.test(line)) return;
      if (/\b(XMLHttpRequest|WebSocket|EventSource|sendBeacon)\b/.test(line)) bad.push(rel(f) + ':' + (i + 1));
    });
  }
  assert.deepEqual(bad, []);
});

test('no remote server addresses remain in code', () => {
  const REMOTE = /(raw\.githubusercontent\.com|codepurse|monolab\.dev|polar\.sh|appwrite|cloudflare-dns|dns-family\.adguard|cleanbrowsing|clients2\.google\.com)/i;
  const bad = [];
  for (const f of [...files, path.join(EXT, 'manifest.json')]) {
    fs.readFileSync(f, 'utf8').split('\n').forEach((line, i) => {
      if (!/^\s*(\/\/|\*)/.test(line) && REMOTE.test(line)) bad.push(rel(f) + ':' + (i + 1) + ' ' + line.trim().slice(0, 100));
    });
  }
  assert.deepEqual(bad, []);
});

test('importScripts loads packaged files only', () => {
  const bg = fs.readFileSync(path.join(EXT, 'background.js'), 'utf8');
  const lists = [...bg.matchAll(/const (ENGINE_MODULES|AI_RUNTIME_SCRIPTS) = \[([\s\S]*?)\]/g)];
  assert.equal(lists.length, 2);
  for (const [, , body] of lists) {
    for (const [, p] of body.matchAll(/'([^']+)'/g)) {
      assert.ok(!/^https?:/.test(p) && fs.existsSync(path.join(EXT, p)), p);
    }
  }
});
