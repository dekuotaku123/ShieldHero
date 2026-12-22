// ShieldHero blocked page: "Access Denied".
//
// The engine reaches this page in one of two ways:
//   blocked.html?k=<key>             the detail ({ reason, ... }) waits in
//                                    storage.session under <key>;
//   blocked.html?reason=<code>&...   the older query-string form.
// Only the reason is used, and only through the fixed sentences below, so a
// website that opens this page (it is web-accessible) cannot put its own words
// on it. The blocked address is never shown.
'use strict';
(() => {
  const api = globalThis.browser ?? globalThis.chrome;
  const params = new URLSearchParams(location.search);

  const SITE_LIST = 'This site is on your block list.';
  const ADULT_LIST = 'This site is on the adult-site block list.';
  const WORDS = 'This address or search contains blocked words.';
  const PAGE = 'This page contains adult content.';
  const GENERIC = 'This page is blocked by ShieldHero.';

  const REASONS = {
    // ShieldHero (also what the Linux extension sends)
    site: SITE_LIST,
    keyword: WORDS,
    page: PAGE,
    shieldhero: 'ShieldHero blocks this site on this computer.',
    managed: 'ShieldHero blocks this site on this computer.',
    // The engine's own reasons
    custom_blocklist: SITE_LIST,
    custom_title_pattern: SITE_LIST,
    custom_keyword: 'This page has one of your blocked words.',
    default_blocklist: ADULT_LIST,
    instant_host_match: ADULT_LIST,
    dns_blocked: ADULT_LIST,
    blocked: ADULT_LIST,
    content: ADULT_LIST,
    local_filter: ADULT_LIST,
    smart_filter: WORDS,
    instant_keyword_match: WORDS,
    search_query: 'This search asks for adult content.',
    unsafe_search: 'This search engine has no SafeSearch. Use Google, Bing or DuckDuckGo.',
    reddit_nsfw: 'This community is marked NSFW.',
    metadata_scan: PAGE,
    page_text_scan: PAGE,
    ai_text_scan: PAGE,
    managed_keyword: WORDS,
    managed_page: PAGE,
    extensions_page: 'The extensions page is locked while ShieldHero is on.',
    site_access: 'ShieldHero needs access to all sites to protect this browser.',
    focus: 'This site is held while your focus time runs.'
  };

  const reasonEl = document.getElementById('reason');
  function showReason(code) {
    const text = (typeof code === 'string' && Object.prototype.hasOwnProperty.call(REASONS, code))
      ? REASONS[code] : GENERIC;
    reasonEl.textContent = text;
  }

  // Query-string reason first, so something sensible shows at once.
  showReason(params.get('reason'));

  // The stashed detail. content.js writes it without waiting, so this page can
  // arrive first: retry briefly. The record is removed once read.
  const key = params.get('k');
  const area = api && api.storage && api.storage.session;
  if (key && /^pblocker_block_detail_[\w-]{1,80}$/.test(key) && area) {
    (async () => {
      for (const wait of [0, 60, 180, 400]) {
        if (wait) await new Promise((r) => setTimeout(r, wait));
        let record = null;
        try {
          const got = await area.get(key);
          record = got && got[key];
        } catch (_) {
          return;
        }
        if (!record) continue;
        try { area.remove(key); } catch (_) {}
        showReason(record.reason);
        return;
      }
    })();
  }

  // Site access withheld ("When you click the extension"): every page waits
  // here until access is given back. The address it was going to comes from
  // session storage (?hold=<key>) or ?to=; only http(s) is followed.
  if (params.get('reason') === 'site_access') {
    const actions = document.getElementById('access-actions');
    const note = document.getElementById('access-note');
    const button = document.getElementById('allow-access');
    actions.hidden = false;
    let target = '';
    const pickTarget = (url) => {
      if (typeof url === 'string' && /^https?:\/\//i.test(url)) target = url;
    };
    pickTarget(params.get('to'));
    const hold = params.get('hold');
    if (hold && /^pblocker_access_hold_[\w-]{1,80}$/.test(hold) && area) {
      Promise.resolve(area.get(hold)).then((got) => {
        const rec = got && got[hold];
        if (rec) pickTarget(rec.url);
      }).catch(() => {});
    }
    const goOn = () => {
      if (hold && area) { try { area.remove(hold); } catch (_) {} }
      if (target) location.replace(target);
      else history.back();
    };
    button.addEventListener('click', async () => {
      let granted = false;
      try {
        granted = !!(await api.permissions.request({ origins: ['<all_urls>'] }));
      } catch (_) {
        granted = false;
      }
      if (granted) {
        goOn();
      } else {
        note.hidden = false;
        note.textContent = 'Access was not given. Choose "Allow" when the browser asks.';
      }
    });
  }

  // New tab: put the browser's own new-tab page in this tab.
  async function goHome() {
    try {
      const tabs = api && api.tabs;
      const tab = tabs && await tabs.getCurrent();
      if (tab && typeof tab.id === 'number') {
        if (typeof browser === 'undefined') {
          try {
            await tabs.update(tab.id, { url: 'chrome://newtab/' });
            return;
          } catch (_) { /* fall through */ }
        }
        await tabs.create({ windowId: tab.windowId, index: tab.index + 1 });
        await tabs.remove(tab.id);
        return;
      }
    } catch (_) { /* fall through */ }
    location.replace('about:blank');
  }
  document.getElementById('home').addEventListener('click', goHome);

  document.getElementById('back').addEventListener('click', () => {
    const here = location.href;
    if (history.length > 1) history.back();
    // Nothing to go back to (or back led nowhere): open a new tab page instead.
    setTimeout(() => {
      if (location.href === here) goHome();
    }, 700);
  });
})();
