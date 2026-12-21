"use strict";
(() => {
  const api = globalThis.browser ?? globalThis.chrome;
  const REASONS = {
    site: "This site is on your block list.",
    keyword: "This address or search contains blocked words.",
    page: "This page contains adult content.",
  };
  const reason = new URLSearchParams(location.search).get("reason");
  document.getElementById("reason").textContent = REASONS[reason] || REASONS.site;

  const goHome = () => Promise.resolve()
    .then(() => api.runtime.sendMessage({ type: "shieldhero-go-home" }))
    .catch(() => location.replace("about:blank"));
  document.getElementById("home").addEventListener("click", goHome);

  document.getElementById("back").addEventListener("click", () => {
    const here = location.href;
    if (history.length > 1) history.back();
    // Nothing to go back to (or back led nowhere): open a new tab page instead.
    setTimeout(() => {
      if (location.href === here) goHome();
    }, 700);
  });
})();
