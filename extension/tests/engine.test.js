// The URL / keyword / gateway engines, loaded directly.
'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('fs');
const path = require('path');
const HostKeywords = require('../shared/host-keywords.js');
const ProxiedUrl = require('../shared/proxied-url.js');
const Gateways = require('../shared/gateways.js');
const UrlScan = require('../shared/url-scan.js');
const UnsafeSearch = require('../shared/unsafe-search.js');
const DomainValidate = require('../shared/validate-domain.js');
const AiImageModels = require('../shared/ai-image-models.js');
const SH = require('../shared/shieldhero.js');

const blocklist = new Set(JSON.parse(fs.readFileSync(path.join(__dirname, '..', 'blocklist.json'), 'utf8')));
function inBlocklist(host) {
  const labels = host.replace(/^www\./, '').split('.');
  for (let i = 0; i < labels.length - 1; i++) if (blocklist.has(labels.slice(i).join('.'))) return true;
  return false;
}

test('bundled blocklist holds known porn domains and not ordinary sites', () => {
  for (const h of ['pornhub.com', 'xvideos.com', 'xhamster.com', 'www.pornhub.com']) assert.equal(inBlocklist(h), true, h);
  for (const h of ['wikipedia.org', 'en.wikipedia.org', 'google.com', 'github.com']) assert.equal(inBlocklist(h), false, h);
});

test('static DNR ruleset is bundled and well formed', () => {
  const rules = JSON.parse(fs.readFileSync(path.join(__dirname, '..', 'rules', 'blocklist-rules.json'), 'utf8'));
  assert.ok(Array.isArray(rules) && rules.length > 0);
  assert.ok(rules.every((r) => Number.isInteger(r.id) && r.action && r.condition));
});

test('host keywords: adult hosts match, lookalikes do not', () => {
  for (const h of ['porn-videos.example', 'xxx.example.com', 'pornhub.net']) assert.equal(HostKeywords.matchesAdultKeywordHost(h), true, h);
  for (const h of ['wikipedia.org', 'essex.ac.uk', 'sussex.gov.uk', 'expertsexchange.example']) assert.equal(HostKeywords.matchesAdultKeywordHost(h), false, h);
});

test('proxied URLs unwrap to the real site', () => {
  const t = ProxiedUrl.unwrap('https://www-pornhub-com.translate.goog/view?_x_tr_sl=auto&_x_tr_tl=en');
  assert.match(t, /^https:\/\/www\.pornhub\.com\/view/);
  assert.match(ProxiedUrl.unwrap('https://translate.google.com/translate?u=https://xvideos.com/&sl=auto'), /xvideos\.com/);
  assert.match(ProxiedUrl.unwrap('https://web.archive.org/web/2024/https://xhamster.com/'), /xhamster\.com/);
  assert.equal(ProxiedUrl.unwrap('https://en.wikipedia.org/wiki/Main_Page'), null);
});

test('URL keyword scan text and managed keywords', () => {
  const text = UrlScan.buildUrlScanText('https://example.com/videos/free-porn-clips?q=nude+photos');
  assert.match(text, /porn/);
  assert.equal(UrlScan.isRecoverySearch('https://www.google.com/search?q=how+to+quit+porn'), true);
  const re = SH.keywordRegex(['porn', 'nude']);
  assert.equal(SH.urlHasKeyword('https://example.com/videos/free-porn-clips', re), true);
  assert.equal(SH.urlHasKeyword('https://en.wikipedia.org/wiki/Main_Page', re), false);
});

test('unsafe search engines are known without any download', () => {
  assert.ok(Array.isArray(UnsafeSearch.ENGINES) && UnsafeSearch.ENGINES.length > 0);
  assert.equal(UnsafeSearch.matchAddress('https://en.wikipedia.org/wiki/Main_Page', UnsafeSearch.rulesFrom(undefined)), null);
});

test('gateways the user turned on pause reddit and image search, not wikipedia', () => {
  const settings = { gateways: ['reddit', 'image-search'], gatewaysCustom: [] };
  assert.ok(Gateways.match('https://www.reddit.com/r/all', settings));
  assert.ok(Gateways.match('https://www.google.com/search?q=cats&tbm=isch', settings));
  assert.equal(Gateways.match('https://en.wikipedia.org/wiki/Main_Page', settings), null);
});

test('user blocklist entries', () => {
  const re = DomainValidate.siteEntryRegex('example-blocked.com');
  assert.ok(re.test('https://www.example-blocked.com/page'));
  assert.ok(!re.test('https://en.wikipedia.org/'));
});

test('only the bundled image model exists', () => {
  assert.deepEqual(Object.keys(AiImageModels.MODELS), ['nsfwjs']);
  assert.equal(AiImageModels.resolveModel('n017').id, 'nsfwjs');
  assert.equal(AiImageModels.weightShardUrl('vit384', 'x.bin'), null);
  const modelJson = JSON.parse(fs.readFileSync(path.join(__dirname, '..', 'nsfwjs', 'model.json'), 'utf8'));
  for (const group of modelJson.weightsManifest) {
    // nsfwjs.runtime.js tries the path and then the path + '.bin'.
    for (const p of group.paths) {
      const f = path.join(__dirname, '..', 'nsfwjs', p);
      assert.ok(fs.existsSync(f) || fs.existsSync(f + '.bin'), 'weights present: ' + p);
    }
  }
});
