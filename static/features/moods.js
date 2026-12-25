/* Dashboard moods (features/moods.py): the picker, the order of the blocks, and the blocks
   the moods add. Figures come from /api/dashboard only; nothing is worked out here.
   Loaded before the dashboard's own script, which calls moods.render(d) after its own. */
const moods = (() => {
  const $ = (id) => document.getElementById(id);
  let state = MOOD_STATE;
  let shown = state.mood;       // a preview in the first steps can differ from what is saved
  let data = null, sub = "";
  let ticked = null;            // the bill just marked as paid, to undo
  let saving = Promise.resolve();

  const longDay = (iso) => new Date(`${iso}T00:00:00`).toLocaleDateString("en-GB", { weekday: "short", day: "numeric", month: "short" });
  const egpWhole = (n) => `${CUR} ${Number(n).toLocaleString("en-EG", { maximumFractionDigits: 0 })}`;
  const link = (step) => step ? `<a class="md-step" href="${esc(step.href)}">${esc(step.label)}</a>` : "";
  const current = () => state.moods.find(m => m.key === shown);

  // ── the order ──
  // The nodes themselves move, so the keyboard and screen readers follow the same order.
  function place() {
    document.querySelectorAll("[data-mood-pick]").forEach(b =>
      b.setAttribute("aria-pressed", String(b.dataset.moodPick === shown)));
    const root = document.querySelector(".dashboard-content");
    if (!root) return;
    document.body.dataset.mood = shown;
    const { order, hidden } = current();
    const fold = $("moodFold"), foldBody = fold.lastElementChild;
    const block = (key) => root.querySelector(`[data-block="${key}"]`);
    const cut = order.indexOf("fold");
    const top = order.slice(0, cut).map(block).filter(Boolean);
    const folded = order.slice(cut + 1).map(block).filter(Boolean);
    Object.keys(state.blocks).forEach(key => block(key)?.classList.toggle("md-off", hidden.includes(key)));
    // Never hidden: first steps, shortfalls, late payments, the top alert, card warnings.
    const first = root.querySelector("[data-mood-picker]");
    const always = [$("moodAttention"), $("alertsStrip"), $("cardWarning")].filter(Boolean);
    const known = new Set([first, $("setupCard"), ...always, ...top, ...folded, fold, $("moodArrange"), $("moodSheet")]);
    const others = [...root.children].filter(el => !known.has(el) && el.tagName !== "SCRIPT");
    const lead = shown === "full" ? top.filter(el => !el.classList.contains("md-off")).slice(0, 1) : [];
    const focused = document.activeElement;
    root.append(first, $("setupCard"), ...lead, ...always, ...top.filter(el => !lead.includes(el)), ...others,
                fold, $("moodArrange"), $("moodSheet"));
    foldBody.append(...folded);
    fold.hidden = !folded.some(el => !el.classList.contains("md-off") && !el.hidden);
    if (focused && focused !== document.body && focused !== document.activeElement) focused.focus({ preventScroll: true });
  }

  function show(mood) { shown = mood; ticked = null; if ($("moodFold")) $("moodFold").open = false; place(); if (data) draw(); }

  async function choose(mood) {
    const before = shown;
    show(mood);
    const saved = await call("/api/account/moods", "POST", { mood });
    if (!saved) { show(before); return false; }
    state = saved;
    document.querySelector(".md-question")?.remove();
    return true;
  }

  // ── the first question for someone new ──
  function question() {
    if (state.chosen) return "";
    return `<details class="md-question"><summary>Choose how this page looks <small>${esc(current().name)}</small></summary>
      <div class="md-list" role="group" aria-label="Which helps you most right now?">${state.moods.map(m =>
        `<button type="button" data-mood-try="${esc(m.key)}" aria-pressed="${m.key === shown}"><b>${esc(m.name)}</b><small>${esc(m.line)}</small></button>`).join("")}</div>
      <button type="button" class="btn btn-primary btn-full" data-mood-keep>Use this view</button>
      <p class="md-sub" style="margin-top:8px">You can switch any time from the top of the page.</p></details>`;
  }

  // ── what always shows ──
  function attention(rows) {
    const box = $("moodAttention");
    box.hidden = !rows.length;
    box.innerHTML = rows.map(r => `<a class="${r.level === "warn" ? "warn" : ""}" href="${esc(r.href)}">
      <b>${esc(r.title)}</b><small>${esc(r.text)}</small></a>`).join("");
  }

  // The top alert's strip (features/alerts.py) steps aside when a note here already says it.
  function strip() {
    const el = $("alertsStrip");
    if (!el || !data?.moods) return;
    const said = data.moods.told.includes(window.Language ? Language.english(el.querySelector("strong")) : el.querySelector("strong")?.textContent);
    el.classList.toggle("md-off", said);
    const others = Number(el.dataset.unread || 0) - 1 - data.moods.told_unread;
    if (!said && el.querySelector("em")) el.querySelector("em").textContent = others > 0 ? `and ${others} more` : "";
    $("moodAttention").querySelector(".more")?.remove();
    const more = said ? Number(el.dataset.unread || 0) - data.moods.told_unread : 0;
    if (more > 0) $("moodAttention").insertAdjacentHTML("beforeend", `<a class="more" href="/alerts"><small>and ${more} more in Alerts</small></a>`);
  }

  // ── bills ──
  function billSub(i) {
    const bits = [];
    if (i.due) bits.push(i.overdue ? `<span class="late">Was due ${longDay(i.due)}</span>` : `Due ${longDay(i.due)}`);
    if (i.closes) bits.push(`Next statement ${longDay(i.closes)}`);
    if (i.paid > 0) bits.push(`${amt(i.paid)} of ${amt(i.total)} paid`);
    if (!i.covered) bits.push("Not covered by what you have now");
    return bits.length ? `<span class="md-sub">${bits.join(". ")}</span>` : "";
  }
  function bills(b) {
    $("billsNote").textContent = b.items.length ? `${amt(b.items.reduce((s, i) => s + i.amount, 0))} left` : "";
    const undo = ticked ? `<div class="md-done"><span>${esc(ticked.name)} is marked as paid. If it left your bank, update that balance too.</span>
      <button type="button" class="link-btn" data-bill-undo>Undo</button></div>` : "";
    const progress = b.count ? `<div><span class="md-sub">${b.done} of ${b.count} budget items finished</span>${bar(pctOf(b.done, b.count), "good")}</div>` : "";
    const [next, ...rest] = b.items;
    if (!next) {
      $("moodBills").innerHTML = undo + progress + (b.count
        ? `<b>All finished for this month.</b><span class="md-sub">What's in Free to spend is really free.</span>`
        : `<b>No bills yet.</b><a class="md-step" href="/budget?add=1">Add your first bill</a>`);
      return;
    }
    const row = (i) => `<a class="md-row" href="${esc(i.href)}"><span><bdi>${esc(i.name)}</bdi>${billSub(i)}</span><strong>${amt(i.amount)}</strong></a>`;
    $("moodBills").innerHTML = `${undo}${progress}
      <div class="md-next"><div><span class="md-sub">Finish this one next</span><b><bdi>${esc(next.name)}</bdi></b>${billSub(next)}</div>
        <strong>${amt(next.amount)}</strong>
        ${next.kind === "budget" ? `<button type="button" class="btn btn-primary" data-bill-paid="${next.id}">I paid it</button>`
          : `<a class="btn btn-primary" href="${esc(next.href)}">Open it</a>`}</div>
      <div>${rest.slice(0, 4).map(row).join("")}</div>
      ${rest.length > 4 ? `<details class="md-rest"><summary>${rest.length - 4} more after these</summary>${rest.slice(4).map(row).join("")}</details>` : ""}
      ${b.credit > 0 ? `<div class="md-end">Credit on your cards takes off ${amt(b.credit)}</div>` : ""}`;
  }

  async function tick(id, name, button) {
    button.disabled = true;
    if (!await call(`/api/budget/${id}/check`, "POST")) { button.disabled = false; return; }
    ticked = name === null ? null : { id, name };
    await loadDashboard();
    draw();
    $("moodBills").querySelector("button, a")?.focus({ preventScroll: true });
  }

  // ── enjoy ──
  const HEADS = { short: "Not today", tight: "Not today", limit: "Not today", used: "Enjoyed for today", empty: "Your number starts here" };
  function enjoy(e) {
    const next = !e.today && e.changes_on
      ? `<p><strong>This can change on ${longDay(e.changes_on)}${e.changes_on === e.next_pay ? ", pay day" : ""}.</strong></p>` : "";
    $("moodEnjoy").innerHTML = (e.today > 0
      ? `<h2 class="md-lead" id="enjoyHeading">You can enjoy</h2><div class="md-big">${egpWhole(e.today)} <small>today</small></div>`
      : `<h2 class="md-big words" id="enjoyHeading">${HEADS[e.state]}</h2>`)
      + `<p>${esc(e.text)}</p>${next}`
      + (e.step ? `<p>${esc(e.step.text)}</p>${link(e.step)}` : "");
    how(e);
    treat(e.treat);
  }
  function how(e) {
    const h = e.how;
    const line = (label, value, cls = "", note = "") =>
      `<div class="ps-line ${cls}"><span>${esc(label)}${note ? `<small>${esc(note)}</small>` : ""}</span><span>${value}</span></div>`;
    const days = `${e.days} ${e.days === 1 ? "day" : "days"}`;
    const rows = [line("Free to spend", amt(h.start), "ps-strong")];
    h.kept.forEach(k => rows.push(line(k.label, `−${amt(k.amount)}`, "", k.note)));
    rows.push(line(h.pool_raw < 0 ? "Still needed before anything is free" : `Safe until pay day, ${longDay(e.next_pay)}`, amt(h.pool_raw), `ps-total${h.pool_raw < 0 ? " short" : ""}`));
    if (e.pool > 0) {
      if (h.spent_today) rows.push(line("Already enjoyed today", `+${amt(h.spent_today)}`, "", "Put back first, so today is one full share"));
      rows.push(line(`Shared over ${days}`, amt(h.share), "", "The days before pay day, today included"));
      if (h.limit) rows.push(line("Your own limit on wants makes it", amt(h.limit.per_day), "", `${amt(h.limit.left)} left of ${amt(h.limit.amount)} until ${longDay(h.limit.end)}`));
      if (h.spent_today) rows.push(line("Already enjoyed today", `−${amt(h.spent_today)}`));
    }
    rows.push(line("To enjoy today", amt(e.today), "ps-total", e.today > 0 ? "Rounded down to a whole pound" : ""));
    $("moodHow").innerHTML = `<div class="ps-table">${rows.join("")}</div>
      <p class="md-sub">It only ever takes away from Free to spend. Undated treats and your savings are not counted.
      ${e.pay_day_set ? "" : "Your pay day isn't set, so this counts to the 1st."}</p>
      ${e.pay_day_set ? "" : `<button type="button" class="md-step" data-set-payday>Set your pay day</button>`}`;
  }
  function treat(t) {
    if (!t) {
      $("moodTreat").innerHTML = `<a class="md-ticket blank" href="/bucket-list"><span class="md-plan"><b>Plan something nice for yourself</b>
        <small>Give it a date and set its money aside. Then it's already paid for when the day comes.</small></span></a>`;
      return;
    }
    const saved = `${CUR} ${amt(t.saved)} set aside${t.cost > 0 ? ` of ${amt(t.cost)}` : ""}`;
    const day = t.planned_date ? new Date(`${t.planned_date}T00:00:00`) : null;
    $("moodTreat").innerHTML = `<a class="md-ticket${day ? "" : " blank"}" href="/bucket-list">
      ${day ? `<span class="md-stub">${day.toLocaleDateString("en-GB", { weekday: "short" })}<b>${day.getDate()}</b>${day.toLocaleDateString("en-GB", { month: "short", year: day.getFullYear() === new Date().getFullYear() ? undefined : "numeric" })}</span>` : ""}
      <span class="md-plan"><small>${day ? "You've already planned something nice for yourself" : "You have a treat in mind"}</small>
        <b dir="auto">${esc(t.name)}</b>${t.cost > 0 ? bar(pctOf(t.saved, t.cost), "accent") : ""}
        <small>${saved}${day ? "" : ". Give it a date to make it real."}</small></span></a>`;
  }

  // ── debts ──
  function debt(d) {
    if (!d.rows.length) {
      $("moodDebt").innerHTML = `<b>No debts on record.</b><span class="md-sub">If you have a loan or owe someone, add it and this shows the way out.</span><a class="md-step" href="/loans">Add a loan</a>`;
      return;
    }
    const ahead = d.months_left - 1;
    const months = `${ahead} ${ahead === 1 ? "month" : "months"} from now`;
    const lines = [];
    if (d.never.length) lines.push(`At the current payments, ${esc(d.never.join(", "))} never ends. A little more each month changes that.`);
    else if (d.ends) lines.push(`At your current plan the last payment is in ${monthLabel(d.ends)}${d.months_left === 1 ? ", this month" : `, ${months}`}.`);
    if (d.next_payoff) lines.push(`Next to finish: <strong>${esc(d.next_payoff.name)}</strong>, ${monthLabel(d.next_payoff.ends)}.`);
    if (d.undated.length) lines.push(`No end date for ${esc(d.undated.join(", "))}.`);
    $("moodDebt").innerHTML = `
      <div><div class="md-total">${CUR} ${amt(d.total)}</div>
        ${d.riba_owed > 0 ? `<span class="md-sub late">${CUR} ${amt(d.riba_owed)} of it carries ${window.RIBA_VIEW ? "riba. Clear that first." : "interest."}</span>` : ""}</div>
      ${lines.map(l => `<p class="small">${l}</p>`).join("")}
      ${d.step ? `<div class="md-end"><b>Next step.</b> ${esc(d.step.text)}<br><a class="md-step" href="/loans">Open loans</a></div>` : ""}
      <div class="md-debt">${d.rows.map(r => `<a class="md-row" href="${esc(r.href)}"><span><bdi>${esc(r.name)}</bdi>${r.riba ? `<span class="md-riba" lang="ar" title="Riba" dir="rtl">ربا</span>` : ""}
        <span class="md-sub">${esc(r.kind)}${r.ends ? `, until ${monthLabel(r.ends)}` : ""}</span>${r.progress === null ? "" : bar(r.progress, "good")}</span>
        <strong>${amt(r.owed)}</strong></a>`).join("")}</div>`;
  }

  // ── where the money is ──
  function where(w) {
    const places = [
      ["bank", "In your banks", w.banks, w.bank_names.length > 1 ? w.bank_names.join(", ") : "", "/accounts"],
      ["cash", "Cash", w.cash, "", null],
      ["accent", "Savings", w.savings, w.for_goals > 0 ? `${amt(w.for_goals)} of it set aside for goals. Kept apart from Free to spend` : "Kept apart from Free to spend", "/bucket-list"],
      ["owed", "Owed to you", w.owed_to_you, w.owed_to_you > 0 ? "Not in your hands yet" : "", "/debts"],
    ];
    const total = places.reduce((s, p) => s + Math.max(p[2], 0), 0);
    const row = ([tone, name, value, note, href], sign = "") => {
      const inner = `<i class="seg-${tone}" aria-hidden="true"></i><span dir="auto">${name}${note ? `<span class="md-sub">${esc(note)}</span>` : ""}</span><strong>${sign}${amt(value)}</strong>`;
      return href ? `<a href="${href}">${inner}</a>` : `<a href="#" data-cash role="button">${inner}</a>`;
    };
    $("moodWhere").innerHTML = `
      ${total > 0 ? `<span class="mm-bar mm-bar-lg" aria-hidden="true">${places.map(p => `<span class="seg-${p[0]}" style="width:${pctOf(p[2], total)}%"></span>`).join("")}</span>` : ""}
      ${places.filter(p => p[2] || p[0] === "bank" || p[0] === "cash").map(p => row(p)).join("")}
      ${w.bills > 0 ? row(["budget", "Promised to bills", w.bills, "Bills, cards, loans and donation this month", "/budget"], "−") : ""}
      ${w.bills < 0 ? row(["credit", "Credit on your cards", -w.bills, "More than this month's bills", "/credit-card"]) : ""}
      ${w.you_owe > 0 ? row(["owe", "You owe people", w.you_owe, "", "/debts"], "−") : ""}
      <div class="md-line"><span>Free to spend</span><strong class="${w.free < 0 ? "tone-bad" : ""}">${amt(w.free)}</strong></div>`;
  }

  // ── wording of the free block ──
  function freeWords(m) {
    let text = sub;
    if (m.enjoy.state !== "empty") {
      if (shown === "bills") text = data.disc >= 0 ? "After every bill this month is paid" : "Even after every pound you have, some bills are left";
      if (shown === "calm") {
        text = data.disc < 0 ? "This month needs more than you have. One step at a time: start with the note above."
          : m.attention.length ? "This month is covered. The note above just needs a look."
          : `Everything due this month is set aside. This is what's left until pay day, ${longDay(m.enjoy.next_pay)}.`;
      }
    }
    $("discSub").textContent = text;
  }

  function draw() {
    const m = data.moods;
    if (!m) {   // the server couldn't work them out: leave the rest of the page as it is
      ["bills", "enjoy", "debt", "where"].forEach(k => document.querySelector(`[data-block="${k}"]`).hidden = true);
      return;
    }
    attention(m.attention); strip(); bills(m.bills); enjoy(m.enjoy); debt(m.debt); where(m.where); freeWords(m);
  }
  function render(d) {
    data = d;
    sub = $("discSub").textContent;
    draw();
    place();
  }

  // ── arranging ──
  function sheet() {
    const { order, hidden, name, own } = current();
    $("moodSheetTitle").textContent = `Arrange ${name}`;
    $("moodReset").disabled = !own;
    $("moodOrder").innerHTML = order.map((key, i) => {
      const label = key === "fold" ? "Below this line is folded away" : state.blocks[key];
      const move = (by, text, sign) => `<button type="button" data-move="${by}" data-key="${key}" aria-label="Move ${esc(label)} ${text}" ${order[i + by] === undefined ? "disabled" : ""}>${sign}</button>`;
      return `<li class="${key === "fold" ? "line" : hidden.includes(key) ? "off" : ""}"><span>${esc(label)}</span>${move(-1, "up", "↑")}${move(1, "down", "↓")}${key === "fold" ? `<span class="gap" style="flex:0 0 54px"></span>`
        : `<label class="toggle"><input type="checkbox" data-show="${key}" aria-label="Show ${esc(label)}" ${hidden.includes(key) ? "" : "checked"}><div class="toggle-track"></div><div class="toggle-thumb"></div></label>`}</li>`;
    }).join("");
  }
  function arrange(change) {
    const m = current();
    change(m);
    m.own = true;
    sheet(); place();
    const body = { order: [...m.order], hidden: [...m.hidden] };
    saving = saving.then(() => call(`/api/account/moods/${m.key}/layout`, "PUT", body))
      .then(saved => { if (saved) state.chosen = true; });
  }

  document.addEventListener("click", async (e) => {
    const on = (sel) => e.target.closest(sel);
    let el;
    if ((el = on("[data-mood-pick]"))) {
      if (await choose(el.dataset.moodPick) && !$("moodFold")) toast(`Your dashboard now opens as ${current().name}`);
    } else if ((el = on("[data-mood-try]"))) {
      show(el.dataset.moodTry);
      document.querySelectorAll("[data-mood-try]").forEach(b => b.setAttribute("aria-pressed", String(b === el)));
    } else if (on("[data-mood-keep]")) {
      if (await choose(shown)) toast(`${current().name} is your view now`);
    } else if ((el = on("[data-bill-paid]"))) {
      const item = data.moods.bills.items.find(i => i.kind === "budget" && i.id === Number(el.dataset.billPaid));
      if (item) tick(item.id, item.name, el);
    } else if ((el = on("[data-bill-undo]"))) { tick(ticked.id, null, el);
    } else if (on("[data-set-payday]")) { openModal("paydayModal");
    } else if (on('a[href="#"][data-cash]')) { e.preventDefault();   // the dashboard opens the sheet
    } else if (on("#moodArrange")) { sheet(); openModal("moodSheet"); $("moodSheet").querySelector(".modal-close").focus();
    } else if (on("#moodReset")) {
      await saving;
      const saved = await call(`/api/account/moods/${shown}/layout`, "DELETE");
      if (saved) { state = saved; sheet(); place(); toast("Back to the original order"); }
    } else if ((el = on("[data-move]"))) {
      const { move, key } = el.dataset;
      arrange(m => {
        const i = m.order.indexOf(key), j = i + Number(move);
        [m.order[i], m.order[j]] = [m.order[j], m.order[i]];
      });
      const same = [...$("moodOrder").querySelectorAll(`[data-key="${key}"]`)];
      (same.find(b => b.dataset.move === move && !b.disabled) || same.find(b => !b.disabled))?.focus();
    }
  });
  document.addEventListener("change", (e) => {
    const key = e.target.dataset?.show;
    if (!key) return;
    arrange(m => { m.hidden = e.target.checked ? m.hidden.filter(k => k !== key) : [...m.hidden, key]; });
    $("moodOrder").querySelector(`[data-show="${key}"]`).focus();
  });

  if ($("alertsStrip")) new MutationObserver(strip).observe($("alertsStrip"), { childList: true });
  place();   // this script sits below the page, so the blocks are there already
  return { render, question };
})();
