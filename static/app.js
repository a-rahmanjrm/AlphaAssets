/* ── Shared utilities ───────────────────────────────────────────────────── */

const egp = (n) => `EGP ${Number(n ?? 0).toLocaleString("en-EG", { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`;
const fmtAmount = (n) => Number(n ?? 0).toLocaleString("en-EG", { minimumFractionDigits: 2, maximumFractionDigits: 2 });

let toastTimer = null;
function toast(msg, isError = false) {
  const el = document.getElementById("toast");
  if (!el) return;
  el.textContent = msg;
  el.className = "show" + (isError ? " error" : "");
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => { el.className = ""; }, 2800);
}

async function api(url, method = "GET", body = null) {
  const opts = { method, headers: { "Content-Type": "application/json" } };
  if (body !== null) opts.body = JSON.stringify(body);
  const res = await fetch(url, opts);
  if (res.status === 401) { location.href = "/login?next=" + encodeURIComponent(location.pathname); }
  if (res.status === 409) { location.href = "/account"; }
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  return res.json();
}

// Like api(), but shows the server's error message and resolves to null on failure.
async function call(url, method = "GET", body = null) {
  const opts = { method, headers: { "Content-Type": "application/json" } };
  if (body !== null) opts.body = JSON.stringify(body);
  const res = await fetch(url, opts);
  if (res.status === 401) { location.href = "/login"; return null; }
  const data = await res.json().catch(() => ({}));
  if (!res.ok) { toast(data.error || `HTTP ${res.status}`, true); return null; }
  return data;
}

const esc = (s) => String(s ?? "").replace(/[&<>"']/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));

/* ── Credit card cutoff text ────────────────────────────────────────────── */
function cutoffLabel(day) {
  return day ? `Day ${day} of each month` : "Day 20 (21 in 31-day months)";
}

function cutoffDue(card) {
  const when = new Date(`${card.next_cutoff}T00:00:00`)
    .toLocaleDateString("en-GB", { day: "numeric", month: "short" });
  const days = card.days_to_cutoff;
  return `${when} (${days === 0 ? "today" : days === 1 ? "tomorrow" : `in ${days} days`})`;
}

function openModal(id)  { document.getElementById(id).classList.add("open"); }
function closeModal(id) { document.getElementById(id).classList.remove("open"); }

// Close modal when tapping backdrop
document.addEventListener("click", (e) => {
  if (e.target.classList.contains("modal-overlay")) {
    e.target.classList.remove("open");
  }
});

// Mark active nav item
(function () {
  const path = location.pathname.replace(/\/$/, "") || "/dashboard";
  let activeIsPinned = true;
  document.querySelectorAll(".nav-item[href], .nav-sheet-item").forEach((a) => {
    if (a.getAttribute("href") !== path) return;
    a.classList.add("active");
    if (a.classList.contains("nav-item") && !a.classList.contains("pinned")) activeIsPinned = false;
  });
  // On phones an unpinned page lives under "More", so highlight that instead.
  if (!activeIsPinned) document.querySelector(".nav-more")?.classList.add("active");
})();

/* ── Theme helpers (mirror themes.py) ───────────────────────────────────── */
function hexLuminance(hex) {
  const [r, g, b] = [1, 3, 5].map((i) => {
    const c = parseInt(hex.slice(i, i + 2), 16) / 255;
    return c <= 0.03928 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4;
  });
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}

function applyTheme(c1, c2, c3) {
  const contrast = (a, b) => (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
  const accent = hexLuminance(c3);
  const ink = contrast(accent, hexLuminance("#0a0a0a")) >= contrast(accent, 1) ? "#0a0a0a" : "#ffffff";
  const root = document.documentElement;
  root.style.setProperty("--t1", c1);
  root.style.setProperty("--t2", c2);
  root.style.setProperty("--t3", c3);
  root.style.setProperty("--t3-ink", ink);
  root.dataset.mode = hexLuminance(c1) > 0.4 ? "light" : "dark";
  document.querySelector('meta[name="theme-color"]')?.setAttribute("content", c1);
}

/* ── Confirm helper ─────────────────────────────────────────────────────── */
function confirmAction(msg) {
  return new Promise((res) => res(window.confirm(msg)));
}

/* ── Action flyout menus (⋯) ─────────────────────────────────────────────── */
function setPersonMenuOpen(menu, open) {
  menu.classList.toggle("is-open", open);
  menu.querySelector(".person-action-trigger").setAttribute("aria-expanded", String(open));
  if (open) positionPersonMenu(menu);
}

function positionPersonMenu(menu) {
  const trigger = menu.querySelector(".person-action-trigger");
  const flyout = menu.querySelector(".person-action-flyout");
  const triggerRect = trigger.getBoundingClientRect();
  const bottomNav = document.querySelector(".bottom-nav");
  const bottomBoundary = bottomNav
    ? Math.min(window.innerHeight, bottomNav.getBoundingClientRect().top)
    : window.innerHeight;
  const margin = 8;
  flyout.style.width = "";
  flyout.style.maxHeight = `${Math.max(0, bottomBoundary - margin * 2)}px`;
  const flyoutRect = flyout.getBoundingClientRect();
  const gap = 8;
  const fitsRight = triggerRect.right + gap + flyoutRect.width <= window.innerWidth - margin;
  const fitsLeft = triggerRect.left - gap - flyoutRect.width >= margin;
  let left;

  if (fitsRight) {
    left = triggerRect.right + gap;
  } else if (fitsLeft) {
    left = triggerRect.left - gap - flyoutRect.width;
  } else {
    const availableLeft = triggerRect.left - gap - margin;
    if (availableLeft >= 150) {
      flyout.style.width = `${Math.min(flyoutRect.width, availableLeft)}px`;
      left = triggerRect.left - gap - flyout.getBoundingClientRect().width;
    } else {
      left = Math.max(margin, Math.min(
        triggerRect.right - flyoutRect.width,
        window.innerWidth - flyoutRect.width - margin
      ));
    }
  }

  const positionedFlyoutRect = flyout.getBoundingClientRect();
  const top = Math.max(margin, Math.min(
    triggerRect.top,
    bottomBoundary - positionedFlyoutRect.height - margin
  ));
  flyout.style.left = `${left}px`;
  flyout.style.top = `${top}px`;
}

document.addEventListener("click", (event) => {
  if (event.target.closest(".person-action-menu")) return;
  document.querySelectorAll(".person-action-menu.is-open").forEach(menu => {
    setPersonMenuOpen(menu, false);
  });
});

function repositionOpenPersonMenus() {
  document.querySelectorAll(".person-action-menu.is-open").forEach(positionPersonMenu);
}

window.addEventListener("resize", repositionOpenPersonMenus);
document.addEventListener("scroll", repositionOpenPersonMenus, true);

document.addEventListener("keydown", (event) => {
  if (event.key !== "Escape") return;
  const openMenus = document.querySelectorAll(".person-action-menu.is-open");
  openMenus.forEach(menu => {
    setPersonMenuOpen(menu, false);
  });
  if (openMenus.length) document.activeElement.blur();
});
