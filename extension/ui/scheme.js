// ShieldHero: the colour scheme.
//
// ShieldHero pages have one look, the light neo-brutalist one from the
// ShieldHero app, so this only pins <html> to light before the first paint.
// UiScheme stays as a small stand-in for any page script that still asks.
(function (root) {
  'use strict';
  const html = document.documentElement;
  html.setAttribute('data-scheme', 'light');
  html.style.colorScheme = 'light';
  root.UiScheme = {
    current: function () { return 'light'; },
    isDark: function () { return false; },
    get: function () { return 'light'; },
    set: function () { return Promise.resolve('light'); },
    onChange: function () { return function () {}; },
    getLook: function () { return null; },
    setLook: function () { return Promise.resolve(null); }
  };
})(typeof self !== 'undefined' ? self : globalThis);
