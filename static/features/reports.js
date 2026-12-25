/* Reports page. Every chart also has its numbers in a table or beside its marks. */
const $ = (id) => document.getElementById(id);
const SORTS = { need: "Needs", want: "Wants", unsorted: "Not sorted" };
const NONE = "Not enough history yet";
let r = null, chartNo = 0, asked = 0;
const charts = new Map();   // id -> {tip(index), count, at(x)}

const dayName = (d) => new Date(`${d}T00:00:00`).toLocaleDateString("en-GB", { day: "numeric", month: "short" });
const addDays = (d, n) => { const x = new Date(`${d}T12:00:00`); x.setDate(x.getDate() + n); return x.toISOString().slice(0, 10); };
const whole = (n) => Number(n).toLocaleString("en-EG", { maximumFractionDigits: 0 });
const compact = (n) => Math.abs(n) >= 1e6 ? `${+(n / 1e6).toFixed(1)}M` : Math.abs(n) >= 1e4 ? `${+(n / 1e3).toFixed(1)}K` : whole(n);
const catName = (n) => n === "Uncategorised" ? "Not sorted yet" : n;
const times = (n, one, many = `${one}s`) => `${n} ${n === 1 ? one : many}`;
const section = (title, note, body) => `<section class="rp-section"><div class="mm-section-head"><h2 class="section-title">${title}</h2><span>${note || ""}</span></div>${body}</section>`;
const card = (body, cls = "") => `<div class="card ${cls}">${body}</div>`;
const quiet = (text) => card(`<p class="rp-note rp-flush">${text}</p>`);
const said = (s) => esc(s).replaceAll(`${CUR} `, `${CUR}&nbsp;`);   // keep the amount beside its currency
const line = (name, value, note = "", cls = "") => `<div class="ps-line ${cls}"><span>${name}${note ? ` <small>${note}</small>` : ""}</span><span>${value}</span></div>`;
const table = (head, rows) => `<details class="rp-table"><summary>Show as a table</summary><div class="rp-scroll"><table><thead><tr>${head.map(h => `<th scope="col">${esc(h)}</th>`).join("")}</tr></thead><tbody>${rows.map(c => `<tr>${c.map((v, i) => i ? `<td>${esc(v)}</td>` : `<th scope="row">${esc(v)}</th>`).join("")}</tr>`).join("")}</tbody></table></div></details>`;

/* "120.00 less than October 2026" */
function versus(now, then, name) {
  if (then === null || then === undefined || now === null) return "";
  const gap = Math.round((now - then) * 100) / 100;
  if (Math.abs(gap) < 0.01) return `Same as ${name}`;
  return `<b>${fmtAmount(Math.abs(gap))} ${gap > 0 ? "more" : "less"}</b> than ${name}`;
}

/* ── charts ─────────────────────────────────────────────────────────────── */

/* Clean axis steps: 0 / 1,000 / 2,000 */
function ticks(max, min = 0) {
  const span = max - min || 1, raw = span / 3, unit = 10 ** Math.floor(Math.log10(raw));
  // Whole steps only: the labels are rounded, and 2.5 shown as 3 would be wrong.
  const step = Math.max([1, 2, ...(unit >= 10 ? [2.5] : []), 5, 10].map(m => m * unit).find(s => s >= raw), 1);
  const out = [];
  for (let v = Math.floor(min / step) * step; v < max + step * 0.999; v += step) out.push(+v.toFixed(6));
  return out;
}

const W = 400, H = 190, L = 44, R = 10, T = 14, B = 24;

function frame(marks, label) {
  const lo = marks[0], hi = marks[marks.length - 1];
  const y = (v) => T + (hi - v) / (hi - lo || 1) * (H - T - B);
  const grid = marks.map(v => `<line class="${v === 0 ? "rp-axis" : "rp-grid"}" x1="${L}" x2="${W - R}" y1="${y(v)}" y2="${y(v)}"/>
    <text class="rp-tick" x="${L - 6}" y="${y(v) + 3.5}" text-anchor="end">${label(v)}</text>`).join("");
  return { y, grid };
}

function chart(name, body, hits, tip) {
  const id = `ch${++chartNo}`;
  charts.set(id, tip);
  return `<svg class="rp-chart" id="${id}" viewBox="0 0 ${W} ${H}" role="group" aria-label="${esc(name)}">${body}${hits}</svg>`;
}

/* Columns side by side: series = [{name, cls, values}] */
function columns(name, labels, series, format) {
  const all = series.flatMap(s => s.values).filter(v => v !== null);
  if (!all.length) return "";
  const marks = ticks(Math.max(...all, 0), Math.min(...all, 0)), { y, grid } = frame(marks, format.tick);
  const band = (W - L - R) / labels.length, thick = Math.min(24, (band * 0.62 - 2 * (series.length - 1)) / series.length);
  const bars = labels.map((l, i) => series.map((s, k) => {
    const v = s.values[i];
    if (v === null) return "";
    const x = L + band * i + (band - thick * series.length - 2 * (series.length - 1)) / 2 + k * (thick + 2);
    const top = y(Math.max(v, 0)), h = Math.max(Math.abs(y(v) - y(0)), v ? 1 : 0), c = Math.min(4, h, thick / 2), end = top + h;
    return v >= 0
      ? `<path class="${s.cls}" d="M${x},${end}V${top + c}Q${x},${top} ${x + c},${top}H${x + thick - c}Q${x + thick},${top} ${x + thick},${top + c}V${end}Z"/>`
      : `<path class="${s.cls}" d="M${x},${top}V${end - c}Q${x},${end} ${x + c},${end}H${x + thick - c}Q${x + thick},${end} ${x + thick},${end - c}V${top}Z"/>`;
  }).join("")).join("");
  const names = labels.map((l, i) => `<text class="rp-tick" x="${L + band * (i + .5)}" y="${H - 6}" text-anchor="middle">${esc(l.split(" ")[0].slice(0, 3))}</text>`).join("");
  const read = (i) => ({ title: labels[i], rows: series.map(s => ({ cls: s.cls, name: s.name, value: s.values[i] === null ? "Not recorded" : format.value(s.values[i]) })) });
  const hits = labels.map((l, i) => `<rect class="rp-hit" tabindex="0" role="img" data-i="${i}" x="${L + band * i}" y="${T}" width="${band}" height="${H - T}" aria-label="${esc(`${l}: ${read(i).rows.map(v => `${v.name} ${v.value}`).join(", ")}`)}"/>`).join("");
  return chart(name, grid + bars + names, hits, read)
    + (series.length > 1 ? `<div class="mm-legend">${series.map(s => `<span><i class="${s.cls}"></i>${esc(s.name)}</span>`).join("")}</div>` : "")
    + table(["Period", ...series.map(s => s.name)], labels.map((l, i) => [l, ...read(i).rows.map(v => v.value)]));
}

/* Spending added up day by day */
function paceChart(p) {
  const n = Math.max(p.length, p.prev ? p.prev.length : 0, 2);
  const marks = ticks(Math.max(...p.days, ...(p.prev || []), p.planned || 0, 1), Math.min(...p.days, ...(p.prev || []), 0));
  const { y, grid } = frame(marks, compact), x = (i) => L + i / (n - 1) * (W - L - R);
  const path = (v) => v.map((a, i) => `${i ? "L" : "M"}${x(i).toFixed(1)},${y(a).toFixed(1)}`).join("");
  const last = p.days.length - 1;
  let body = grid;
  if (p.planned) body += `<line class="rp-ref" x1="${L}" x2="${W - R}" y1="${y(p.planned)}" y2="${y(p.planned)}"/>
    <text class="rp-ref-name" x="${L + 4}" y="${y(p.planned) - 5}">Plan ${whole(p.planned)}</text>`;
  if (p.prev) body += `<path class="rp-line rp-before" d="${path(p.prev)}"/>`;
  body += `<path class="rp-wash" d="${path(p.days)}L${x(last)},${y(0)}L${x(0)},${y(0)}Z"/><path class="rp-line rp-now" d="${path(p.days)}"/>
    <circle class="rp-dot" cx="${x(last)}" cy="${y(p.days[last])}" r="4.5"/>`;
  [0, Math.round((n - 1) / 2), n - 1].forEach((i, k) => {
    body += `<text class="rp-tick" x="${x(i)}" y="${H - 6}" text-anchor="${["start", "middle", "end"][k]}">Day ${i + 1}</text>`;
  });
  body += `<line class="rp-cross" y1="${T}" y2="${H - B}" hidden/>`;
  const read = (i) => ({ title: `Day ${i + 1}, ${dayName(addDays(p.start, i))}`, x: x(i), rows: [
    ...(i <= last ? [{ cls: "rp-key-now", name: "This period", value: fmtAmount(p.days[i]) }] : []),
    ...(p.prev && i < p.prev.length ? [{ cls: "rp-key-before", name: p.prev_label, value: fmtAmount(p.prev[i]) }] : []),
    ...(p.planned ? [{ cls: "rp-key-ref", name: "Plan", value: fmtAmount(p.planned) }] : [])] });
  read.count = n;
  const hits = `<rect class="rp-hit" tabindex="0" role="slider" data-line="${last}" aria-label="Spending by day" aria-valuemin="1" aria-valuemax="${n}" aria-valuenow="${last + 1}" x="${L}" y="${T}" width="${W - L - R}" height="${H - T - B}"/>`;
  const rows = Array.from({ length: n }, (_, i) => i).filter(i => i % 5 === 4 || i === last || i === n - 1);
  return chart("Spending added up day by day", body, hits, read)
    + `<div class="mm-legend"><span><i class="rp-key-now"></i>This period</span>${p.prev ? `<span><i class="rp-key-before"></i>${esc(p.prev_label)}</span>` : ""}</div>`
    + table(["Day", "This period", ...(p.prev ? [p.prev_label] : [])], rows.map(i => [`Day ${i + 1}`, i <= last ? fmtAmount(p.days[i]) : "", ...(p.prev ? [i < p.prev.length ? fmtAmount(p.prev[i]) : ""] : [])]));
}

/* ── tooltip ── */
function showTip(svg, i) {
  const read = charts.get(svg.id), got = read(i), tip = $("rpTip"), box = svg.getBoundingClientRect();
  tip.replaceChildren();
  const title = document.createElement("div");
  title.className = "rp-tip-title"; title.textContent = got.title; tip.append(title);
  for (const v of got.rows) {
    const row = document.createElement("div"), key = document.createElement("i"), b = document.createElement("b"), s = document.createElement("span");
    key.className = v.cls; b.textContent = v.value; s.textContent = v.name; row.append(key, b, s); tip.append(row);
  }
  tip.hidden = false;
  const hit = svg.querySelector(`.rp-hit[data-i="${i}"]`);
  const at = got.x ?? (hit.x.baseVal.value + hit.width.baseVal.value / 2);
  const left = box.left + at / W * box.width - tip.offsetWidth / 2;
  tip.style.left = `${Math.min(Math.max(left, 8), innerWidth - tip.offsetWidth - 8)}px`;
  tip.style.top = `${Math.max(box.top - tip.offsetHeight + 4, 8)}px`;
  const cross = svg.querySelector(".rp-cross");
  if (cross) { cross.removeAttribute("hidden"); cross.setAttribute("x1", at); cross.setAttribute("x2", at); }
}
function hideTip() {
  $("rpTip").hidden = true;
  document.querySelectorAll(".rp-cross").forEach(c => c.setAttribute("hidden", ""));
}
function indexAt(e, hit) {
  if (!("line" in hit.dataset)) return +hit.dataset.i;
  const box = hit.getBoundingClientRect(), n = charts.get(hit.ownerSVGElement.id).count;
  return Math.min(Math.max(Math.round((e.clientX - box.left) / box.width * (n - 1)), 0), n - 1);
}
const overHit = (e) => e.target.classList?.contains("rp-hit") ? e.target : null;
for (const type of ["pointermove", "pointerdown"]) document.addEventListener(type, (e) => {
  const hit = overHit(e);
  if (hit) showTip(hit.ownerSVGElement, indexAt(e, hit)); else if (!$("rpTip").hidden) hideTip();
});
document.addEventListener("focusin", (e) => { const h = overHit(e); if (h && h.matches(":focus-visible")) showTip(h.ownerSVGElement, +(h.dataset.i ?? h.dataset.line)); });
document.addEventListener("focusout", hideTip);
document.addEventListener("scroll", hideTip, { passive: true });
document.addEventListener("keydown", (e) => {
  if (e.key === "Escape") return hideTip();
  const h = overHit(e), by = { ArrowRight: 1, ArrowUp: 1, ArrowLeft: -1, ArrowDown: -1 }[e.key];
  if (!h || !("line" in h.dataset) || !by) return;
  e.preventDefault();
  const read = charts.get(h.ownerSVGElement.id), i = Math.min(Math.max(+h.dataset.line + by, 0), read.count - 1), got = read(i);
  h.dataset.line = i; h.setAttribute("aria-valuenow", i + 1);
  h.setAttribute("aria-valuetext", `${got.title}: ${got.rows.map(v => `${v.name} ${v.value}`).join(", ")}`);
  showTip(h.ownerSVGElement, i);
});

/* ── sections ───────────────────────────────────────────────────────────── */

const averageName = () => `your average of ${r.compared.average_of} ${r.kind === "cycle" ? "cycles" : "months"}`;

function spentHtml() {
  if (!r.has_spending) return card(`<div class="card-title">Spent</div><p class="rp-flush">No spending is recorded for this period.</p>
    <p class="rp-note"><a href="/spending">Add spending</a> or turn on bank messages, and this page fills up by itself.</p>`);
  const parts = r.by_need.filter(c => c.amount > 0), sum = parts.reduce((t, c) => t + c.amount, 0);
  const same = r.compared.days ? `the first ${r.compared.days === 1 ? "day" : times(r.compared.days, "day")} of ` : "";
  const lines = [versus(r.spent.amount, r.spent.prev, same + esc(r.compared.prev)),
    versus(r.spent.amount, r.spent.avg, averageName() + (same ? " up to the same day" : ""))].filter(Boolean);
  return card(`<div class="card-title">Spent${r.open ? " so far" : ""}</div><div class="rp-hero">${egp(r.spent.amount)}</div>
    ${lines.length ? lines.map(l => `<div class="rp-note">${l}</div>`).join("") : `<div class="rp-note">To compare: ${NONE.toLowerCase()}.</div>`}
    ${sum ? `<div class="rp-bar" role="img" aria-label="${parts.map(c => `${SORTS[c.name] || esc(c.name)} ${Math.round(c.amount / sum * 100)}%`).join(", ")}">${parts.map(c => `<span class="rp-${esc(c.name)}" style="flex-grow:${c.amount}"></span>`).join("")}</div>
    <div class="rp-parts">${Object.keys(SORTS).map(k => r.by_need.find(c => c.name === k) || { name: k, amount: 0 }).map(c => `<span><i class="rp-${c.name}"></i>${SORTS[c.name]}<b>${fmtAmount(c.amount)}</b></span>`).join("")}</div>` : ""}
    ${r.unsorted.count ? `<a class="rp-link" href="${r.spending_link}">${times(r.unsorted.count, "entry", "entries")} not sorted. Sort ${r.unsorted.count === 1 ? "it" : "them"}</a>` : ""}`);
}

function scoreHtml() {
  const s = r.score;
  if (!s || s.score === null) return section("Progress score", "", quiet(`${NONE}. The score needs one closed ${r.kind === "cycle" ? "cycle" : "month"} and at least two of its five parts.`));
  const change = s.before === null ? "" : s.score === s.before ? `Same as ${esc(s.before_label)}.` : `${Math.abs(s.score - s.before)} ${s.score > s.before ? "up" : "down"} from ${esc(s.before_label)}.`;
  const out = s.parts.filter(p => !p.counted);
  const past = s.history.filter(h => h.score !== null);
  return section("Progress score", esc(s.period), card(`
    <div class="rp-score"><div class="rp-hero">${s.score}<small> of 100</small></div>
      <div class="rp-note">${change} ${s.best !== null && s.score > s.best ? "Your best so far." : ""} It is only compared with your own past.${s.same_parts ? "" : " Different parts were counted last time, so compare with care."}</div></div>
    ${s.parts.filter(p => p.counted).map(p => `<div class="rp-part"><div class="rp-row"><span>${p.label} <small>counts ${p.weight}</small></span><b>${p.value}</b></div>
      <div class="progress-wrap"><div class="progress-bar" style="width:${p.value}%"></div></div><small>${esc(p.why)}</small></div>`).join("")}
    ${out.length ? `<p class="rp-note">Left out: ${out.map(p => `${p.label.toLowerCase()} (${esc(p.why.toLowerCase().replace(CUR.toLowerCase(), CUR))})`).join(", ")}. The other parts share the weight.</p>` : ""}
    ${past.length > 1 ? columns("Progress score by period", past.map(h => h.label), [{ name: "Score", cls: "rp-now-fill", values: past.map(h => h.score) }], { tick: whole, value: whole }) : ""}
    <details class="rp-table"><summary>How it is worked out</summary>${s.parts.map(p => `<p class="rp-note"><b>${p.label}, ${p.weight} of 100.</b> ${p.how}</p>`).join("")}</details>`));
}

function goodHtml() {
  if (!r.good_period) return "";
  if (!r.good) return "";
  return section("What went well", esc(r.good_period), card(`<div class="rp-good"><span class="pill pill-green">✓ Well done</span><p>${said(r.good.text)}</p></div>
    ${r.good.figures.length ? `<div class="rp-figs">${r.good.figures.map(f => `<span>${esc(f.label)}<b>${esc(f.value)}</b></span>`).join("")}</div>` : ""}`));
}

function coachHtml() {
  if (!r.coach) return "";
  const c = r.coach, results = { better: "✓ It helped", same: "No change", worse: "It went the other way" };
  const items = c.items.map((s, n) => card(`
    <div class="rp-row rp-top"><strong>${n + 1}. ${esc(s.title)}</strong>${s.status === "accepted" ? `<span class="pill pill-blue">On it</span>` : ""}</div>
    <p>${said(s.text)}</p>${s.worked ? `<p class="rp-note">Advice like this helped you before.</p>` : ""}
    <div class="rp-figs">${s.figures.map(f => `<span>${esc(f.label)}<b>${esc(f.value)}</b></span>`).join("")}</div>
    <div class="rp-actions"><a class="btn btn-secondary btn-sm" href="${esc(s.href)}">${esc(s.action)}</a>
      ${s.status === "accepted" ? `<button class="btn btn-secondary btn-sm" data-coach="${s.id}" data-status="shown">Undo</button>`
      : `<button class="btn btn-primary btn-sm" data-coach="${s.id}" data-status="accepted">I’ll do it</button>
         <button class="btn btn-secondary btn-sm" data-coach="${s.id}" data-status="dismissed">Not for me</button>`}</div>`, "rp-tipcard")).join("");
  const past = c.past.length ? card(`<div class="card-title">What you took on before</div>${c.past.map(p => `<div class="rp-past"><b>${results[p.outcome]}</b><span>${said(p.text)}</span></div>`).join("")}`) : "";
  const empty = r.has_spending && r.compared.average_of ? "Nothing stands out. Carry on." : `${NONE}. Advice starts when there are two whole periods to compare.`;
  return section("What to do next", c.items.length ? `For ${esc(r.periods[0].label)}` : "", (items || quiet(empty))
    + (c.hidden.length ? `<button class="btn btn-secondary btn-sm" id="unhide">Show ${times(c.hidden.length, "hidden suggestion")} again</button>` : "") + past);
}

function categoriesHtml() {
  if (!r.has_spending) return "";
  const top = Math.max(...r.by_category.flatMap(c => [c.amount, c.avg || 0]), 1), avg = r.compared.average_of > 0;
  const note = (c) => [c.avg !== null ? `average ${whole(c.avg)}` : "", c.prev !== null ? `before ${whole(c.prev)}` : ""].filter(Boolean).join(" · ") || times(c.count, "entry", "entries");
  const row = (c) => `<div class="rp-cat"><div class="rp-row"><span dir="auto">${esc(catName(c.name))}</span><b>${fmtAmount(c.amount)}</b></div>
      <div class="rp-track"><span style="width:${Math.max(c.amount, 0) / top * 100}%"></span>${c.avg ? `<i style="inset-inline-start:${Math.max(c.avg, 0) / top * 100}%"></i>` : ""}</div><small>${note(c)}</small></div>`;
  // The first six, and always what has no category.
  const first = r.by_category.filter((c, i) => i < 6 || c.name === "Uncategorised"), rest = r.by_category.filter(c => !first.includes(c));
  return section("Where the money went", "", card(`${first.map(row).join("")}
    ${rest.length ? `<details class="rp-table"><summary>${times(rest.length, "more category", "more categories")}</summary>${rest.map(row).join("")}</details>` : ""}
    ${avg ? `<div class="mm-legend"><span><i class="rp-now-fill"></i>This period</span><span><i class="rp-mark"></i>Your average${r.compared.days ? " up to the same day" : ""}</span></div>` : `<p class="rp-note">Your average: ${NONE.toLowerCase()}.</p>`}`));
}

function merchantsHtml() {
  if (!r.has_spending) return "";
  const m = r.merchants;
  if (!m.rows.length) return section("Biggest shops", "", quiet("No shop names in this period. Ticked bills and entries without a name aren’t listed here."));
  return section("Biggest shops", m.more ? `and ${m.more} more` : "", card(m.rows.map(x => `<div class="list-item"><div class="list-item-body"><div class="list-item-title rp-clip" dir="auto">${esc(x.name)}</div>
    <div class="list-item-sub">${times(x.count, "time")} · ${esc(catName(x.category))}</div></div><div class="list-item-right">${fmtAmount(x.amount)}</div></div>`).join(""), "rp-list"));
}

function paceHtml() {
  const p = r.pace;
  if (!r.has_spending) return "";
  let words = p.days.length < 3 && r.open ? "Too early for a daily figure." : `About <b>${egp(p.per_day)}</b> a day.`;
  if (p.left_days) words += p.left_per_day > 0 ? ` <b>${egp(p.left_per_day)}</b> a day for the ${times(p.left_days, "day")} left keeps you inside the plan.` : ` The plan is used up, with ${times(p.left_days, "day")} left.`;
  return section("Daily pace", "", card(`<p class="rp-flush">${words}</p>${paceChart(p)}`));
}

function budgetHtml() {
  const b = r.budget;
  if (!b) return section("Budget: planned and paid", "", quiet(r.open ? `There is no budget yet. <a href="/budget">Make one</a>.` : "No budget was kept for this period. The app keeps each period’s plan from now on."));
  const row = (x) => { const over = x.paid > x.planned + 0.005, share = x.planned > 0 ? x.paid / x.planned * 100 : x.paid > 0 ? 100 : 0;
    return `<div class="rp-cat"><div class="rp-row"><span dir="auto">${esc(x.name)}</span><b>${fmtAmount(x.paid)}</b></div>
      <div class="progress-wrap"><div class="progress-bar ${over ? "over" : share >= 99.99 ? "complete" : ""}" style="width:${Math.min(share, 100)}%"></div></div>
      <small>of ${fmtAmount(x.planned)}${over ? ` · ${fmtAmount(x.paid - x.planned)} over` : share >= 99.99 ? " · paid" : x.paid > 0 ? ` · ${fmtAmount(x.planned - x.paid)} to go` : " · not paid"}</small></div>`; };
  return section("Budget: planned and paid", "", card(`<div class="rp-figs rp-big"><span>Planned<b>${fmtAmount(b.planned)}</b></span><span>Paid<b>${fmtAmount(b.paid)}</b></span></div>
    ${b.rows.slice(0, 6).map(row).join("")}${b.rows.length > 6 ? `<details class="rp-table"><summary>${times(b.rows.length - 6, "more item")}</summary>${b.rows.slice(6).map(row).join("")}</details>` : ""}
    <p class="rp-note">Savings items are left out here.</p>`));
}

function moneyHtml() {
  const m = r.money, h = r.history;
  let body;
  if (m.income === null) body = `<p class="rp-flush">No paycheck is recorded yet, so income can’t be compared. Add it with <a href="/dashboard">Add paycheck</a>.</p>`;
  else body = `<div class="ps-table">${line("Paychecks", fmtAmount(m.income), m.paychecks ? times(m.paychecks, "paycheck") : "none in this period")}
    ${line("Spending", m.spent === null ? "—" : `−${fmtAmount(m.spent)}`)}
    ${m.installments_paid ? line("Installments", `−${fmtAmount(m.installments_paid)}`) : ""}${m.donations ? line("Donations", `−${fmtAmount(m.donations)}`) : ""}
    ${m.loan_principal_paid ? line("Loans paid back", `−${fmtAmount(m.loan_principal_paid)}`, "interest is in spending") : ""}
    ${m.saved !== null ? line("Added to savings", m.saved >= 0 ? `−${fmtAmount(m.saved)}` : `+${fmtAmount(-m.saved)}`) : ""}
    ${m.left_over !== null ? line(m.left_over < 0 ? "Short" : "Left over", `<b class="${freeTone(m.left_over)}">${fmtAmount(m.left_over)}</b>`, r.open ? "so far" : "", "ps-total") : ""}</div>
    <p class="rp-note">This is what was recorded, not a bank balance.</p>`;
  const some = h.filter(x => x.income !== null || x.out !== null);
  if (some.length > 1) body += columns("Money in and money out by period", some.map(x => x.label), [
    { name: "In", cls: "rp-in", values: some.map(x => x.income) }, { name: "Out", cls: "rp-out", values: some.map(x => x.out) }], { tick: compact, value: egp });
  let save;
  if (m.saved === null) save = quiet(`${NONE}. Type your savings balance on the <a href="/life">Savings page</a>; the change shows here next time.`);
  else {
    const rates = h.filter(x => x.savings_rate !== null);
    save = card(`<div class="rp-hero rp-mid">${m.savings_rate === null ? egp(m.saved) : `${(m.savings_rate * 100).toFixed(1)}%`}</div>
      <div class="rp-note">${m.savings_rate === null ? "added to savings. There was no paycheck in this period, so there is no rate." : `of income went to savings: ${egp(m.saved)}.`} The balance went from ${fmtAmount(m.savings_start)} to ${fmtAmount(m.savings_end)}.${m.emergency_months !== null ? ` It covers ${m.emergency_months.toFixed(1)} months of your needs.` : ""}</div>
      ${rates.length > 1 ? columns("Savings rate by period", rates.map(x => x.label), [{ name: "Savings rate", cls: "rp-now-fill", values: rates.map(x => +(x.savings_rate * 100).toFixed(1)) }], { tick: v => `${whole(v)}%`, value: v => `${v}%` }) : ""}`);
  }
  return section("Money in and out", "", card(body)) + section("Savings rate", "", save);
}

function debtHtml() {
  const m = r.money, h = r.history.filter(x => x.debt !== null);
  let body;
  if (m.debt_end === null) body = quiet(`No loans here. If you have one, <a href="/loans">add it</a> to see its real cost and the way out.`);
  else {
    const change = Math.round((m.debt_start + m.debt_new - m.debt_end) * 100) / 100;
    body = card(`<div class="ps-table">${line("At the start", fmtAmount(m.debt_start))}${m.debt_new ? line("Added", `+${fmtAmount(m.debt_new)}`) : ""}
      ${line(change >= 0 ? "Paid down" : "Grew by", fmtAmount(Math.abs(change)))}${line("Still owed", fmtAmount(m.debt_end), "", "ps-total")}</div>
      <p class="rp-note">${m.riba_paid > 0 ? `<b>${egp(m.riba_paid)}</b> of what you paid was ${window.RIBA_VIEW ? `riba <span lang="ar" dir="rtl">(ربا)</span>` : "interest"}. <a href="/loans">See how to end it</a>.` : window.RIBA_VIEW ? "No riba was paid in this period." : "No interest was paid in this period."}</p>
      ${h.length > 1 ? columns("Owed on loans by period", h.map(x => x.label), [{ name: "Owed on loans", cls: "rp-now-fill", values: h.map(x => x.debt) }], { tick: compact, value: egp }) : ""}`);
  }
  return section(window.RIBA_VIEW ? "Loans and riba" : "Loans", "", body + (m.people_owed_end > 0 ? `<p class="rp-note">You also owe people ${egp(m.people_owed_end)}. <a href="/debts">Debts</a></p>` : ""))
    + `<div class="metric-grid rp-section"><div class="card"><div class="card-title">Donations given</div><div class="card-value">${fmtAmount(m.donations)}</div></div>
      <div class="card"><div class="card-title">Bank fees recorded</div><div class="card-value">${fmtAmount(m.bank_fees)}</div></div></div>`;
}

function billsHtml() {
  if (!r.bills.length) return section("Bills on time", "", quiet(r.open ? "No bill has come due yet in this period. Budget items with a due day show here." : "No bill with a due day in this period. Give budget items a due day to follow them here."));
  const state = (b) => b.on_time ? `<span class="pill pill-green">✓ On time</span>` : b.paid ? `<span class="pill pill-yellow">Late</span>` : `<span class="pill pill-red">Not recorded</span>`;
  return section("Bills on time", `${r.money.bills_on_time} of ${r.money.bills_due}`, card(r.bills.map(b => `<div class="list-item"><div class="list-item-body"><div class="list-item-title rp-clip" dir="auto">${esc(b.name)}</div>
    <div class="list-item-sub">Due ${dayName(b.due)}${b.paid ? `, paid ${dayName(b.paid)}` : ""}</div></div><div class="list-item-right">${state(b)}</div></div>`).join(""), "rp-list")
    + `<p class="rp-note">Credit card statements aren’t followed here.</p>`);
}

function subscriptionsHtml() {
  const s = r.subscriptions;
  if (!s.rows.length) return section("Subscriptions", "", quiet("No active subscription found."));
  return section("Subscriptions", "as of today", card(`<div class="rp-hero rp-mid">${egp(s.yearly)}</div><div class="rp-note">a year, if nothing changes</div>
    ${s.rows.map(x => `<div class="list-item"><div class="list-item-body"><div class="list-item-title rp-clip" dir="auto">${esc(x.name)}</div>
      <div class="list-item-sub">${fmtAmount(x.amount)} ${x.every}${x.planned ? ", from your budget" : x.guessed ? ", taken as monthly after one charge" : ""}</div></div><div class="list-item-right">${fmtAmount(x.yearly)}</div></div>`).join("")}`));
}

function missingHtml() {
  return `<details class="rp-table rp-section"><summary>What isn’t in these numbers?</summary><div class="planner-note">
    <span><b>Not in “Spent”:</b> installment months and donations. They have their own lines under Money in and out. Paying the card’s bill, moving your own money and loans to people aren’t spending.</span>
    <span><b>Not known to the app:</b> cash you didn’t add, bank balances you corrected by hand, and spending added in the desktop app.</span>
    <span><b>May count twice:</b> a budget item such as Food that you tick as a whole and also pay in several card charges. On the Spending page, open it and choose “Same as a card charge”.</span>
    <span>Everything here is worked out from this database alone and stays in it.</span></div></details>
  <div class="rp-exports rp-section">
    <button class="btn btn-secondary" id="printIt">Print</button>
    <a class="btn btn-secondary" href="/api/export/reports?kind=${r.kind}&period=${r.period}">CSV</a>
    <a class="btn btn-secondary" href="/api/insights/export">All data (JSON)</a></div>`;
}

function render() {
  const at = r.periods.findIndex(p => p.period === r.period);
  document.querySelectorAll("#kindTabs .tab-btn").forEach(b => {
    b.classList.toggle("active", b.dataset.kind === r.kind);
    b.setAttribute("aria-pressed", b.dataset.kind === r.kind);
    b.hidden = r.kinds.length < 2;
  });
  $("kindTabs").hidden = r.kinds.length < 2;
  $("period").innerHTML = r.periods.map(p => `<option value="${p.period}"${p.period === r.period ? " selected" : ""}>${esc(p.label)}${p.open ? " (now)" : ""}</option>`).join("");
  $("older").disabled = at >= r.periods.length - 1; $("newer").disabled = at <= 0;
  $("printName").textContent = r.label;
  $("range").textContent = `${dayName(r.start)} to ${dayName(r.end)}${r.end_is_guess ? " (next pay day)" : ""}${r.has_spending && !r.full_period ? ". Spending wasn’t recorded from the start, so it isn’t compared with others" : ""}`;
  charts.clear(); chartNo = 0; hideTip();
  $("report").innerHTML = spentHtml() + coachHtml() + goodHtml() + scoreHtml() + categoriesHtml() + merchantsHtml() + paceHtml()
    + budgetHtml() + moneyHtml() + debtHtml() + billsHtml() + subscriptionsHtml() + missingHtml();
  // The Android app's web view can't print.
  if (window.AlphaAssetsApp) $("printIt").remove(); else $("printIt").onclick = () => window.print();
}

async function load(kind = "", period = "") {
  const turn = ++asked;
  $("report").setAttribute("aria-busy", "true");
  const got = await call(`/api/reports?kind=${encodeURIComponent(kind)}&period=${encodeURIComponent(period)}`);
  if (turn !== asked) return;
  $("report").setAttribute("aria-busy", "false");
  if (!got) { if (!r) $("report").innerHTML = `<div class="empty">The report didn’t load. Try again in a moment.</div>`; return; }
  r = got;
  history.replaceState(null, "", `?kind=${r.kind}&period=${r.period}`);
  render();
}

$("kindTabs").onclick = (e) => { const b = e.target.closest("[data-kind]"); if (b && b.dataset.kind !== r?.kind) load(b.dataset.kind); };
$("period").onchange = (e) => load(r.kind, e.target.value);
const step = (by) => { const p = r?.periods[r.periods.findIndex(x => x.period === r.period) + by]; if (p) load(r.kind, p.period); };
$("older").onclick = () => step(1);
$("newer").onclick = () => step(-1);
$("report").addEventListener("click", async (e) => {
  if (e.target.id === "unhide") {
    e.target.disabled = true;
    for (const id of r.coach.hidden) await call(`/api/insights/coach/${id}`, "POST", { status: "shown" });
    return load(r.kind, r.period);
  }
  const b = e.target.closest("[data-coach]");
  if (!b) return;
  b.disabled = true;
  const ok = await call(`/api/insights/coach/${b.dataset.coach}`, "POST", { status: b.dataset.status });
  if (ok) {
    toast({ accepted: "Good. We’ll check how it went", dismissed: "Hidden until next time", shown: "Undone" }[b.dataset.status]);
    load(r.kind, r.period);
  } else b.disabled = false;
});

/* Paper is light: print with the light version of the theme, and with the tables open. */
let mode = "", opened = [];
addEventListener("beforeprint", () => {
  mode = document.documentElement.dataset.mode; document.documentElement.dataset.mode = "light";
  opened = [...document.querySelectorAll("#report details:not([open])")]; opened.forEach(d => { d.open = true; });
});
addEventListener("afterprint", () => { document.documentElement.dataset.mode = mode; opened.forEach(d => { d.open = false; }); });

const start = new URLSearchParams(location.search);
load(start.get("kind") || "", start.get("period") || "");
