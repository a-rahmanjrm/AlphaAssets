/* The unread count in the navigation and the dashboard strip. The server adds
   X-Alerts-Unread to every successful change, so the count follows right away. */
(() => {
  const spots = [...document.querySelectorAll('[data-nav="alerts"]')];
  // On phones an unpinned page lives under "More".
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

  function strip({ top, unread }) {
    const box = document.getElementById("alertsStrip");
    if (!box) return;
    box.hidden = !top;
    if (!top) return;
    box.dataset.unread = unread;
    box.className = `al-strip ${top.level}`;
    box.innerHTML = `<a href="/alerts"><strong>${esc(top.title)}</strong><span>${esc(top.text)}</span>
      ${unread > 1 ? `<em>and ${unread - 1} more</em>` : ""}</a>
      <button type="button" aria-label="Mark as read">✕</button>`;
    box.querySelector("button").onclick = () => call(`/api/alerts/${top.id}/read`, "POST", {});
  }

  const send = window.fetch;
  async function refresh() {
    try {
      const r = await send("/api/alerts/unread");
      if (!r.ok) return;
      const got = await r.json();
      paint(got.unread);
      strip(got);
    } catch { /* offline: keep what is shown */ }
  }
  window.fetch = async (...args) => {
    const r = await send(...args);
    const n = r.headers.get("X-Alerts-Unread");
    if (n !== null && (Number(n) !== shown || document.getElementById("alertsStrip"))) refresh();
    return r;
  };

  refresh();
  setInterval(() => { if (!document.hidden) refresh(); }, 120000);
  document.addEventListener("visibilitychange", () => { if (!document.hidden) refresh(); });
})();
