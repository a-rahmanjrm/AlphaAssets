/* The unread count on the bell and in the menu. The server adds
   X-Alerts-Unread to every successful change, so the count follows right away. */
(() => {
  const spots = [...document.querySelectorAll('[data-nav="alerts"]')].filter((a) => !a.closest(".menu-tiles"));      // its tile in the menu says it in words (static/app.js)
  // Without a button of its own the page is in the menu.
  if (!document.querySelector('.nav-item.pinned[data-nav="alerts"]')) spots.push(document.querySelector(".nav-more"));
  let shown = null;

  function paint(n) {
    shown = n;
    spots.filter(Boolean).forEach((spot) => {
      let badge = spot.querySelector(".al-badge");
      if (!badge) {
        badge = document.createElement("span");
        badge.className = "al-badge";
        spot.append(badge);
      }
      badge.hidden = !n;
      badge.textContent = n > 9 ? "9+" : n;
      badge.setAttribute("aria-label", `${n} unread alert${n === 1 ? "" : "s"}`);
    });
  }

  const send = window.fetch;
  async function refresh() {
    try {
      const r = await send("/api/alerts/unread");
      if (!r.ok) return;
      const got = await r.json();
      paint(got.unread);
    } catch { /* offline: keep what is shown */ }
  }
  window.fetch = async (...args) => {
    const r = await send(...args);
    const n = r.headers.get("X-Alerts-Unread");
    if (n !== null && Number(n) !== shown) refresh();
    return r;
  };

  refresh();
  setInterval(() => { if (!document.hidden) refresh(); }, 120000);
  document.addEventListener("visibilitychange", () => { if (!document.hidden) refresh(); });
})();
