// Every .js file parses (node --check), and every file the manifest, the
// pages and background.js refer to exists.
'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('fs');
const path = require('path');
const { spawnSync } = require('child_process');

const EXT = path.resolve(__dirname, '..');
const rel = (f) => path.relative(EXT, f).split(path.sep).join('/');

function walk(dir, out = []) {
  for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
    const f = path.join(dir, e.name);
    if (e.isDirectory()) { if (e.name !== 'node_modules') walk(f, out); } else out.push(f);
  }
  return out;
}
const files = walk(EXT);

test('node --check passes on every .js file', () => {
  const js = files.filter((f) => f.endsWith('.js'));
  assert.ok(js.length > 10);
  const failed = [];
  for (const f of js) {
    const r = spawnSync(process.execPath, ['--check', f], { encoding: 'utf8' });
    if (r.status !== 0) failed.push(rel(f) + ': ' + (r.stderr || '').split('\n').slice(0, 4).join(' '));
  }
  assert.deepEqual(failed, []);
});

test('manifest: name, version, no key/update_url, icons and scripts exist', () => {
  const m = JSON.parse(fs.readFileSync(path.join(EXT, 'manifest.json'), 'utf8'));
  assert.equal(m.name, 'ShieldHero');
  assert.equal(m.version, '2.0.0');
  assert.equal(m.description, 'Blocks porn and adult content. Managed by ShieldHero on this computer.');
  assert.equal(m.key, undefined);
  assert.equal(m.update_url, undefined);
  assert.equal(m.action.default_title, 'ShieldHero');
  assert.equal(m.browser_specific_settings.gecko.id, 'shieldhero@shieldhero.app');
  assert.ok(m.host_permissions.includes('http://127.0.0.1:47613/*'));
  assert.ok(m.content_scripts[0].exclude_matches.includes('http://127.0.0.1:47613/*'));
  const refs = [
    ...Object.values(m.icons), ...Object.values(m.action.default_icon), m.action.default_popup,
    m.background.service_worker, m.options_ui.page, ...m.content_scripts[0].js,
    ...m.declarative_net_request.rule_resources.map((r) => r.path),
    ...m.web_accessible_resources.flatMap((w) => w.resources)
  ];
  const missing = refs.filter((r) => !fs.existsSync(path.join(EXT, r)));
  assert.deepEqual(missing, []);
});

test('pages load only scripts and styles that exist', () => {
  const missing = [];
  for (const f of files.filter((x) => x.endsWith('.html'))) {
    const html = fs.readFileSync(f, 'utf8');
    for (const m of html.matchAll(/<(?:script[^>]*\ssrc|link[^>]*\shref)="([^"]+)"/g)) {
      const ref = m[1];
      if (/^(https?:|data:|#|chrome)/.test(ref)) continue;
      if (!fs.existsSync(path.resolve(path.dirname(f), ref.split(/[?#]/)[0]))) missing.push(rel(f) + ' -> ' + ref);
    }
  }
  assert.deepEqual(missing, []);
});

test('background.js imports and opens only files that exist', () => {
  const bg = fs.readFileSync(path.join(EXT, 'background.js'), 'utf8');
  const modules = [...bg.matchAll(/'(shared\/[a-z0-9-]+\.js|vendor\/[a-z0-9./-]+\.js)'/g)].map((m) => m[1]);
  assert.ok(modules.includes('shared/shieldhero.js'));
  for (const p of modules) assert.ok(fs.existsSync(path.join(EXT, p)), p);
  const pages = [...bg.matchAll(/['`]([a-z-]+\.html)/g)].map((m) => m[1]);
  for (const p of new Set(pages)) assert.ok(fs.existsSync(path.join(EXT, p)), 'page ' + p);
  for (const gone of ['release.html', 'onboarding.html', 'goodnight.html', 'access.html', 'changelog.html', 'community.html']) {
    assert.ok(!bg.includes(gone), 'background opens ' + gone);
  }
  assert.ok(!/tabs\.create\(/.test(bg), 'background never opens a tab');
});
