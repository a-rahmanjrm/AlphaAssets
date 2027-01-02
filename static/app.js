/* ── Shared utilities ───────────────────────────────────────────────────── */

// A real minus sign, so an amount never breaks after it and looks the same on every page.
// Rounded to the piaster first, so a leftover like -0.001 never shows as "-0.00".
const fmtAmount = (n) => (Math.round(Number(n ?? 0) * 100) / 100 || 0)
  .toLocaleString("en-EG", { minimumFractionDigits: 2, maximumFractionDigits: 2 }).replace("-", "−");
// The open database's main currency (base.html). egp() writes an amount in it, money() in any other.
const CUR = window.MAIN_CURRENCY || "EGP";
const money = (n, code = CUR) => `${code} ${fmtAmount(n)}`.replace(`${code} −`, `−${code} `);
const egp = (n) => money(n);
/** Which of the six card colors of the wallet: the last card has the strongest. More than five behind it share the other five evenly. */
const cardShade = (i, last) => i === last ? 5 : last <= 5 ? 5 - (last - i) : Math.round(4 * i / (last - 1));
/** An amount for a large figure: what comes after the point is small, as in the app. HTML. */
const smallCents = (text) => text.replace(/^(.*)(\.\d+)$/, (_, whole, cents) => `<span dir="ltr">${whole}<small class="cents">${cents}</small></span>`);
const bigAmount = (n) => smallCents(fmtAmount(n));
/** The class of a figure that says what is left over or missing: green, red, and none at zero. */
const freeTone = (n) => (n > 0 ? "free-plus" : n < 0 ? "free-short" : "");

/** Interest still to come from certificates, and the ones that end, as rows for the plans ("coming" in the answers). */
const comingRows = (c) => c.rows.map(r => `
    <a class="list-item row-pad coming-row" href="/certificates"><div class="list-item-body"><div class="list-item-title">Interest from <span translate="no">${esc(r.name)}</span></div>
      <div class="list-item-sub">${[shortDay(r.day), r.account_name && `into ${esc(r.account_name)}`, r.donation && `${money(r.donation, r.currency)} of it to give`,
        !r.counts && "not in Free to spend"].filter(Boolean).join(" · ")}</div></div>
      <div class="list-item-right"><div class="row-amount ${r.counts ? "free-plus" : ""}">+${money(r.amount - r.donation, r.currency)}</div></div></a>`).join("")
  + c.ends.map(e => `
    <a class="list-item row-pad coming-row" href="/certificates"><div class="list-item-body"><div class="list-item-title"><span translate="no">${esc(e.name)}</span> ends</div>
      <div class="list-item-sub">${[shortDay(e.day), esc(e.plan_label), "not counted"].join(" · ")}</div></div>
      <div class="list-item-right"><div class="row-amount muted">${money(e.amount, e.currency)}</div></div></a>`).join("");
/** The last row under them: Free to spend once the interest before the next paycheck is there. */
const comingThen = (c) => {
  const last = c.rows.filter(r => r.counts && r.this_cycle).pop();
  return !last || TO_CONFIRM ? "" : `<div class="list-item row-pad"><div class="list-item-body"><div class="list-item-title">Free to spend then</div>
      <div class="list-item-sub">With the interest coming by ${shortDay(last.day)}</div></div>
      <div class="list-item-right"><div class="row-amount ${freeTone(c.free_then)}">${egp(c.free_then)}</div></div></div>`;
};
/** Bank messages wait for the person: everything marked data-balance is gone until they are confirmed. */
function holdBalance(n) {
  window.TO_CONFIRM = n;
  document.body.classList.toggle("balance-held", n > 0);
  const note = document.getElementById("heldNote");
  if (!note) return;
  note.hidden = !n || !document.querySelector("[data-balance]");
  note.querySelector("small").textContent = n === 1 ? "Confirm 1 bank message to see it again." : `Confirm ${n} bank messages to see it again.`;
}
/** A bank balance, or "Hidden" while it isn't known. */
const ifKnown = (text) => window.TO_CONFIRM ? "Hidden" : text;
holdBalance(window.TO_CONFIRM || 0);
/** What Free to spend will be once the interest before the next paycheck is there. "" when none comes. */
const freeLater = (c) => {
  const last = c.rows.filter(r => r.counts && r.this_cycle).pop();
  const sum = (n) => egp(n).replace(" ", "\u00a0");        // EGP stays with its amount at the end of a line
  return !last ? "" : c.free_then < 0 ? `With the interest coming by ${shortDay(last.day)}: short by ${sum(-c.free_then)}`
    : `With the interest coming by ${shortDay(last.day)}: ${sum(c.free_then)}`;
};

// Small helpers for every page. On window (not const), so a page that still has its
// own copy under the same name keeps working.
Object.assign(window, {
  // Today in the person's own time zone (toISOString() is UTC: yesterday until 2-3 am here).
  localToday() {
    const d = new Date();
    return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
  },
  shortDay: (iso) => iso
    ? new Date(`${String(iso).slice(0, 10)}T00:00:00`).toLocaleDateString("en-GB", { day: "numeric", month: "short" }) : "",
  fullDay: (iso) => iso
    ? new Date(`${String(iso).slice(0, 10)}T00:00:00`).toLocaleDateString("en-GB", { day: "numeric", month: "short", year: "numeric" }) : "",
  monthLabel: (period) => period
    ? new Date(`${period}-01T00:00:00`).toLocaleDateString("en-GB", { month: "short", year: "numeric" }) : "",
  pctOf: (part, whole) => whole > 0 ? Math.max(0, Math.min(100, part / whole * 100)) : 0,
});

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

// navigator.clipboard only exists on https pages, and this server may run on http.
async function copyText(text) {
  try {
    await navigator.clipboard.writeText(text);
  } catch {
    const box = document.createElement("textarea");
    box.value = text;
    box.style.position = "fixed";
    box.style.opacity = "0";
    document.body.appendChild(box);
    box.select();
    const copied = document.execCommand("copy");
    box.remove();
    if (!copied) { toast("Couldn't copy. Press and hold the text instead.", true); return; }
  }
  toast("Copied");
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

// The language of the pages: kept with the account, and in this browser for the pages before signing in.
async function setLanguage(code, signedIn) {
  document.cookie = `language=${code};path=/;max-age=31536000;samesite=lax${location.protocol === "https:" ? ";secure" : ""}`;
  if (!signedIn || await call("/api/account/language", "POST", { language: code })) location.reload();
}

function openModal(id)  { document.getElementById(id).classList.add("open"); }
function closeModal(id) { document.getElementById(id).classList.remove("open"); }

// Close modal when tapping backdrop
document.addEventListener("click", (e) => {
  if (e.target.classList.contains("modal-overlay")) {
    e.target.classList.remove("open");
  }
});

/** This page was opened from another one of the app, so going back leads there. */
const cameFrom = history.length > 1 && document.referrer.startsWith(location.origin + "/") && ![location.pathname, "/login"].includes(new URL(document.referrer).pathname);

/* ── The menu's facts ────────────────────────────────────────────────────────
   Under the name of each page the one thing to know about it, as in the app. They are asked for when the menu opens, and kept nowhere. */
const MENU_FACTS = {
  "/api/dashboard": (d) => {
    const o = d.overview, some = (n) => Math.abs(n) >= .005, owed = d.disc_breakdown.to_pay.card_owed, p = d.life, next = o.next_month, give = o.donation;
    const fund = p && (p.paycheck <= 0 ? "Waiting for a paycheck" : p.ready_to_invest ? "Ready to invest" : p.stage === "savings" ? "Backup full, filling Savings"
      : `Backup ${p.multiple}×, filling to ${p.stage === "backup_min" ? p.min_multiple : p.max_multiple}×`);
    return {
      accounts: d.banks.every(b => b.unused) ? "None yet" : TO_CONFIRM ? "Hidden" : d.moods?.where && `${fmtAmount(d.moods.where.banks)} in your banks`,
      "credit-card": d.cards.every(c => c.unused) ? "None yet" : !some(owed) ? "Nothing to pay" : owed > 0 ? `${fmtAmount(owed)} to pay` : `${fmtAmount(-owed)} credit`,
      debts: [some(o.people.owed_to_me) && `${fmtAmount(o.people.owed_to_me)} owed to you`, some(o.people.i_owe) && `${fmtAmount(o.people.i_owe)} you owe`].filter(Boolean).join("\n") || "Nothing open",
      installments: o.installments.monthly ? `${fmtAmount(o.installments.monthly)} a month` : "None running",
      budget: o.budget.total ? `${o.budget.paid} of ${o.budget.total} paid` : "Add your bills",
      "next-month": TO_CONFIRM ? "Hidden" : !next.planned ? "Not planned yet" : next.needed > 0 ? `${fmtAmount(next.needed)} needed` : "Covered",
      life: fund || (d.savings === undefined ? "" : fmtAmount(d.savings)),
      "bucket-list": o.bucket.total ? `${o.bucket.done} of ${o.bucket.total} done` : "None yet",
      donations: give.target > 0 ? `${fmtAmount(give.given)} of ${fmtAmount(give.target)}` : `${fmtAmount(give.given)} given`,
      marriage: o.marriage?.items ? `${o.marriage.bought} of ${o.marriage.items} bought` : "",
      "bank-sms": o.bank_sms_waiting ? `${o.bank_sms_waiting} waiting` : "Nothing waiting",
      "disc-log": o.log_today ? `${o.log_today} today` : "Nothing today",
    };
  },
  "/api/alerts/unread": ({ unread: n }) => ({ alerts: n ? `${n} new` : "Nothing new" }),
  "/api/loans": ({ summary: s }) => ({ loans: s.loans.some(l => l.status === "active") ? `${fmtAmount(s.total_owed)} left` : s.loans.length ? "Nothing open" : "None yet" }),
  "/api/certificates": ({ totals: t }) => ({ certificates: t.principal ? `${fmtAmount(t.principal)} in them` : "None yet" }),
  "/api/spending?at=": (s) => ({ spending: `${fmtAmount(s.total)} this month` }),
  "/api/overview/banks": ({ totals: t }) => ({ banks: t.owe ? `${fmtAmount(t.owe)} you owe` : "Nothing to pay" }),
  "/api/metals": ({ rows }) => { const gold = (rows || []).find(r => r.metal === "gold" && r.purity === "21"); return { metals: gold ? `${fmtAmount(gold.gram)} a gram, 21 karat` : "" }; },
  "": () => ({ "full-report": "All on one page" }),
};
function fillMenu(menu) {
  for (const [url, facts] of Object.entries(MENU_FACTS)) (async () => {
    const answer = url ? await fetch(url).then(r => r.ok ? r.json() : null).catch(() => null) : {};
    if (!answer) return;
    for (const [key, text] of Object.entries(facts(answer))) {
      const at = menu.querySelector(`.menu-tiles [data-nav="${key}"] > span`);
      if (!at) continue;
      at.querySelectorAll("small").forEach(s => s.remove());
      for (const line of (text || "").split("\n").filter(Boolean)) at.append(Object.assign(document.createElement("small"), { textContent: line }));
    }
  })();
}

// Mark active nav item
(function () {
  const path = location.pathname.replace(/\/$/, "") || "/dashboard";
  let here = "";
  document.querySelectorAll(".nav-item[href], .nav-sheet-item").forEach((a) => {
    if (a.getAttribute("href") !== path) return;
    a.classList.add("active");
    a.setAttribute("aria-current", "page");
    here = a.dataset.nav;
  });
  // A page without a button of its own lives in the menu, so that is highlighted instead.
  const inMenu = here && !document.querySelector(".main-nav .active"), more = document.querySelector(".nav-more"), menu = document.getElementById("navMoreSheet");
  if (inMenu) more?.classList.add("active");
  // The arrow on a page that none of the five buttons opens: to where the person came from, else to the wallet.
  const back = document.getElementById("goBack");
  if (back && (inMenu || !here && (path.startsWith("/account/") || cameFrom && ["/privacy", "/terms"].includes(path)))) {
    back.hidden = false;
    back.addEventListener("click", () => { if (cameFrom) history.back(); else location.href = "/dashboard"; });
  }
  // The menu opens like a page of its own. The button closes it again, and so do its arrow, Esc and going back.
  const show = (open) => {
    menu.hidden = !open;
    more.setAttribute("aria-expanded", String(open));
    document.querySelector(".page").inert = document.querySelector(".top-bar").inert = open;
    document.documentElement.style.overflow = open ? "hidden" : "";
    document.querySelectorAll(".main-nav .nav-item[href]").forEach((a) => a.classList.toggle("active", !open && a.dataset.nav === here));
    more.classList.toggle("active", open || !!inMenu);
    if (open) { menu.scrollTop = 0; if (menu.querySelector(".menu-more, [data-nav=marriage]")) fillMenu(menu); }      // those two are only there with a database
  };
  const turn = () => { if (menu.hidden) { history.pushState({ ...history.state, menu: true }, ""); show(true); } else if (history.state?.menu) history.back(); else show(false); };
  more?.addEventListener("click", turn);
  menu?.querySelector("[data-menu-back]").addEventListener("click", turn);
  // Back from a page that was opened from the menu: the menu is there again.
  if (menu) { addEventListener("popstate", () => { if (menu.hidden === !!history.state?.menu) show(menu.hidden); }); if (history.state?.menu) show(true); }
  // The + adds what the open page is about: it presses the page's own [data-plus] button, or follows its link. A page without one, and the menu, add spending.
  const plus = document.querySelector(".nav-add"), own = document.querySelector("[data-plus]");
  if (plus && own) {
    plus.setAttribute("aria-label", own.dataset.plus);
    plus.addEventListener("click", (e) => { if (menu.hidden) { e.preventDefault(); own.click(); } });
  }
  document.addEventListener("keydown", (e) => { if (e.key === "Escape" && !menu.hidden) { turn(); more.focus(); } });
  // The page opened last fills an empty place in the bar (_recent_page in app.py).
  if (here && here !== "dashboard") document.cookie = `recent_page=${here};path=/;max-age=31536000;samesite=lax${location.protocol === "https:" ? ";secure" : ""}`;
})();

/* On a home screen a page stays open for days. After a quarter of an hour away it is asked for again, unless something is being filled in. */
{
  let left = 0, typed = false;
  document.addEventListener("input", () => { typed = true; });
  document.addEventListener("visibilitychange", () => {
    if (document.hidden) { left = Date.now(); return; }
    const alone = navigator.standalone || matchMedia("(display-mode: standalone)").matches;
    if (alone && left && Date.now() - left > 9e5 && !typed && !document.querySelector('.modal-overlay.open, .np-overlay.open, [data-detail="add"]:not([hidden])')) location.reload();
  });
}

/** A message for the page that comes next, or the one that going back shows again. */
const sayNext = (text) => sessionStorage.setItem("say", text);
addEventListener("pageshow", (e) => {
  const text = sessionStorage.getItem("say");
  if (!text) return;
  if (e.persisted) { location.reload(); return; }      // the browser kept it as it was, so its figures are from before
  sessionStorage.removeItem("say");
  toast(text);
});

/* ── One thing of a list on a page of its own ────────────────────────────────
   A person, an account, a plan: <section class="detail" data-detail="person">, over its list. It has an address (?person=KAR), so the
   arrow, the browser's back and a swipe from the edge of an iPhone all lead back to the list as it was. In a wide window it is a sheet.
   draw(key) fills .detail-title, .detail-acts and .detail-body, at once with what is known and then with what it has to ask for,
   and answers false when there is no such thing. */
function detailPage(name, draw) {
  const page = document.querySelector(`.detail[data-detail="${name}"]`), box = page.querySelector(".detail-in");
  let shown = "", leaving = false;
  const asked = () => new URLSearchParams(location.search).get(name) || "";
  const show = (open) => {
    if (page.hidden === !open) return;
    page.hidden = !open;
    document.documentElement.style.overflow = open ? "hidden" : "";
    if (open) { box.scrollTop = 0; page.querySelector(".back-btn").focus({ preventScroll: true }); }
  };
  /** Draws what the address asks for. The page calls it once its list is there, and again after a change. */
  async function sync() {
    const key = shown = asked(), drawn = key && draw(key);
    show(!!key);
    if (key && await drawn === false && shown === key) close();
  }
  function open(key) {
    if (asked()) history.replaceState(history.state, "", `?${name}=${encodeURIComponent(key)}`);
    else history.pushState({ over: true }, "", `?${name}=${encodeURIComponent(key)}`);
    return sync();
  }
  function close() {
    if (history.state?.over || cameFrom) { if (!leaving) history.back(); leaving = true; return; }      // once: what is gone may be asked for again meanwhile
    history.replaceState(null, "", location.pathname);
    sync();
  }
  page.querySelector(".back-btn").addEventListener("click", close);
  page.addEventListener("click", (e) => { if (e.target === page) close(); });
  document.addEventListener("keydown", (e) => { if (e.key === "Escape" && !page.hidden && !document.querySelector(".modal-overlay.open, .np-overlay.open")) close(); });
  addEventListener("popstate", () => { leaving = false; sync(); });
  /** alone: there is no list under it, closing it leads back to another page. */
  return { open, close, sync, get key() { return page.hidden ? "" : shown; }, get alone() { return !history.state?.over && cameFrom; } };
}

/** The colored card at the top of such a page: what it is, the amount, a few words, how far along it is, and what can be done. Everything is HTML.
    acts: [attributes, label]; with an href it is a link. */
const bigCard = ({ title, mark = "", figure, lines = [], share = null, more = "", acts = [] }) => {
  const list = acts.filter(Boolean);
  return `<div class="out-card"><div class="out-top"><h2>${title}</h2>${mark}</div>
    <div class="out-figure">${figure}</div>${lines.filter(Boolean).map(t => `<p>${t}</p>`).join("")}
    ${share === null ? "" : `<span class="mm-bar mm-bar-lg" aria-hidden="true"><span class="out-owed" style="width:${share}%"></span></span>`}${more}
    ${list.length ? `<div class="out-acts">${list.map(([attrs, label]) => attrs.startsWith("href") ? `<a class="out-act" ${attrs}>${label}</a>` : `<button type="button" class="out-act" ${attrs}>${label}</button>`).join("")}</div>` : ""}</div>`;
};
/** One line of a table of facts: HTML. Nothing when there is no value. */
const fact = (label, value, small = "") => value ? `<div class="ps-line"><span>${label}${small && `<small>${small}</small>`}</span><span>${value}</span></div>` : "";

/* confirmAction(), askAmount() and askText() live in static/sheets.js (in-app sheets). */

/* ── List rows and their ⋯ menus ─────────────────────────────────────────── */
const ROW_ICONS = {
  add: "M12 5v14M5 12h14",
  pay: "M3 7a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2zM3 10h18M7 15h3",
  edit: "M4 20h4L19 9l-4-4L4 16v4zM13.5 6.5l4 4",
  face: "M4 12a8 8 0 1 0 16 0a8 8 0 1 0 -16 0M9 10h.01M15 10h.01M9 14.500a4 4 0 0 0 6 0",
  send: "M21 3L10 14M21 3l-7 18-4-7-7-4z",
  settle: "M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0zM8 12l2.5 2.5L16 9",
  archive: "M3 4h18v4H3zM5 8v12h14V8M12 17v-5m-3 3 3-3 3 3",
  restore: "M3 4h18v4H3zM5 8v12h14V8M12 12v5m-3-3 3 3 3-3",
  undo: "M9 14L4 9l5-5M4 9h10a6 6 0 0 1 0 12h-3",
  delete: "M3 6h18M8 6V4h8v2m3 0-1 14H6L5 6m4 4v6m6-6v6",
};

// A row's ⋯ menu. `actions`: [{act, label, icon, disabled}]. Opening and closing is
// handled here; the page listens for clicks on [data-act], with data-row = `id`.
function rowMenu(name, id, actions) {
  return `<div class="person-action-menu" data-row-menu>
    <button class="person-action-trigger" type="button" aria-label="Actions for ${esc(name)}" aria-haspopup="true" aria-expanded="false">
      <svg viewBox="0 0 24 24" width="18" height="18" fill="currentColor" aria-hidden="true"><circle cx="5" cy="12" r="1.8"/><circle cx="12" cy="12" r="1.8"/><circle cx="19" cy="12" r="1.8"/></svg>
    </button>
    <div class="person-action-flyout" aria-label="Actions for ${esc(name)}">
      ${actions.filter(Boolean).map(a => `<button class="person-action-item action-${a.icon}" type="button" data-act="${a.act}" data-row="${esc(id)}" ${a.disabled ? "disabled" : ""}>
        <svg viewBox="0 0 24 24" aria-hidden="true"><path d="${ROW_ICONS[a.icon]}"/></svg><span>${esc(a.label)}</span></button>`).join("")}
    </div>
  </div>`;
}

// One record as a list row that never needs sideways scrolling. Texts are escaped
// here; `menu` is markup from rowMenu(). `tone`: good | bad | "".
function recordRow({ title, sub = "", amount = "", amountSub = "", tone = "", menu = "" }) {
  return `<div class="list-item row-pad">
    <div class="list-item-body">
      <div class="list-item-title">${esc(title)}</div>
      ${sub ? `<div class="list-item-sub">${esc(sub)}</div>` : ""}
    </div>
    <div class="list-item-right"><div class="row-amount ${tone ? "tone-" + tone : ""}">${esc(amount)}</div>
      ${amountSub ? `<div class="list-item-sub">${esc(amountSub)}</div>` : ""}</div>
    ${menu}
  </div>`;
}

document.addEventListener("click", (event) => {
  const menu = event.target.closest("[data-row-menu]");
  if (!menu) return;
  const open = !!event.target.closest(".person-action-trigger") && !menu.classList.contains("is-open");
  document.querySelectorAll(".person-action-menu.is-open").forEach((m) => setPersonMenuOpen(m, false));
  if (open) setPersonMenuOpen(menu, true);
});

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
  // The buttons are at the bottom of a phone, and at the side of anything wider.
  const navTop = document.querySelector(".main-nav")?.getBoundingClientRect().top || 0;
  const bottomBoundary = navTop > 0 ? Math.min(window.innerHeight, navTop) : window.innerHeight;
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
