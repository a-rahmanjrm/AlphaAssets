/* "Add spending" as a page of its own, as in the app: the card it is paid with (swiped to) with the amount on it, what it was for, the keypad
   and Save. It lives on the Spending page (?add=1). AddSpending({ known, saved }): known() is a promise of the answer of /api/spending,
   saved(day) runs when something was added and the list is under this page. */
const AddSpending = ({ known, saved }) => {
  const $ = (id) => document.getElementById(id);
  const PICTURE = { bank: "M3 10l9-6 9 6M5 10v9M19 10v9M10 10v9M14 10v9M3 20h18", card: "M3 7a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2zM3 10h18",
    cash: "M2 7a1 1 0 0 1 1-1h18a1 1 0 0 1 1 1v10a1 1 0 0 1-1 1H3a1 1 0 0 1-1-1zM9 12a3 3 0 1 0 6 0a3 3 0 1 0-6 0M6 12h.01M18 12h.01" };
  let wallet = [], icons = {}, categories = [], today = localToday(), loaded = null;
  let at = "", amount = null, category = "", note = "", off = {}, busy = false;
  const now = () => wallet.find(c => c.key === at);

  // ── the cards: the main bank first, then the other banks, cash, the credit cards, and savings accounts at the end ──
  function held(d, sms) {
    const main = (list) => [...list].filter(a => !a.unused).sort((a, b) => b.is_primary - a.is_primary);
    const banks = main(d.banks).filter(b => !b.currency || b.currency === CUR), bank = (b) => ({ key: `bank:${b.id}`, kind: "bank", id: b.id, name: b.name, has: TO_CONFIRM ? null : b.balance, sms: sms[b.id] });
    return [...banks.filter(b => !b.is_savings).map(bank), { key: "cash", kind: "cash", id: null, name: "Cash", has: d.cash },
      ...main(d.cards).map(c => ({ key: `card:${c.id}`, kind: "card", id: c.id, name: c.name, has: c.available })), ...banks.filter(b => b.is_savings).map(bank)];
  }
  const takesOff = (c) => c.kind === "bank" && (off[c.key] ?? !c.sms);       // a bank that sends messages takes its money off by itself
  function says(c) {
    if (c.has === null) return "";
    const has = fmtAmount(c.has), left = fmtAmount(c.has - amount);
    if (c.kind === "cash") return `${has} by your last count`;
    if (c.kind === "card") return amount ? `${has} left to use, ${left} after this` : `${has} left to use`;
    return amount && takesOff(c) ? `<span dir="ltr">${has} → ${left}</span>` : amount && c.sms && !(c.key in off) ? `The message from ${esc(c.name)} will take it off` : `${has} now`;
  }
  function drawCards() {
    $("payCards").innerHTML = wallet.map(c => `<div class="pay-card" data-pay="${c.key}"><div class="pay-top"><h2>${c.kind === "cash" ? "Cash" : `<bdi translate="no">${esc(c.name)}</bdi>`}</h2>
        <svg viewBox="0 0 24 24" aria-hidden="true"><path d="${PICTURE[c.kind]}"/></svg></div>
      <div class="pay-sum"></div><div class="pay-figure"></div>
      <div class="pay-foot"><span class="pay-says"></span>${c.kind === "bank" ? `<label class="pay-off"><span>Take it off</span><span class="toggle"><input type="checkbox" data-off="${c.key}"><span class="toggle-track"></span><span class="toggle-thumb"></span></span></label>` : ""}</div></div>`).join("");
    $("payHint").hidden = wallet.length < 2;
    const card = $("payCards").querySelector(`[data-pay="${CSS.escape(at)}"]`) || $("payCards").firstElementChild;
    card?.scrollIntoView({ block: "nearest", inline: "center", behavior: "instant" });
    pick(card?.dataset.pay || "");
  }
  /** What the keypad shows: on every card, so that it is there while the cards move. */
  let sum = "", shown = 0;
  function write() {
    for (const c of wallet) {
      const card = $("payCards").querySelector(`[data-pay="${CSS.escape(c.key)}"]`);
      if (!card) continue;
      card.querySelector(".pay-sum").innerHTML = sum;
      card.querySelector(".pay-figure").innerHTML = bigAmount(shown);
      card.querySelector(".pay-says").innerHTML = says(c);
      const box = card.querySelector("[data-off]");
      if (box) box.checked = takesOff(c);
    }
    $("saveAdd").disabled = busy || !amount || !at;
  }
  function pick(key) {
    at = key;
    $("payCards").querySelectorAll(".pay-card").forEach(card => { const on = card.dataset.pay === at; card.classList.toggle("on", on); card.inert = false; card.querySelectorAll("input").forEach(i => { i.tabIndex = on ? 0 : -1; }); });
    write();
  }
  let waiting = 0;
  $("payCards").addEventListener("scroll", () => {
    cancelAnimationFrame(waiting);
    waiting = requestAnimationFrame(() => {
      const box = $("payCards").getBoundingClientRect(), middle = box.left + box.width / 2;
      const near = [...$("payCards").children].map(card => { const r = card.getBoundingClientRect(); return [Math.abs(r.left + r.width / 2 - middle), card.dataset.pay]; }).sort((a, b) => a[0] - b[0])[0];
      if (near && near[1] !== at) pick(near[1]);
    });
  }, { passive: true });
  $("payCards").addEventListener("click", (e) => {
    const card = e.target.closest(".pay-card");
    if (card && card.dataset.pay !== at) { e.preventDefault(); card.scrollIntoView({ block: "nearest", inline: "center", behavior: "smooth" }); }
  });
  $("payCards").addEventListener("change", (e) => { if (e.target.dataset.off) { off[e.target.dataset.off] = e.target.checked; write(); } });

  // ── what it was for ──
  /** "Transport & Fuel" is a pair: next to its picture the first half is enough. A category the person made keeps its whole name. */
  const brief = (name) => icons[name]?.own_id ? name : (window.Language?.say(name) ?? name).split(/ (?:& |y |e |و)/)[0];
  function drawCategories() {
    $("payCats").innerHTML = categories.map(c => `<button type="button" class="pay-cat" role="radio" aria-checked="${c.name === category}" data-cat="${esc(c.name)}"><span><svg viewBox="0 0 24 24" aria-hidden="true">${icons[c.name]?.icon || ""}</svg></span><small translate="no">${esc(brief(c.name))}</small></button>`).join("");
  }
  $("payCats").addEventListener("click", (e) => {
    const one = e.target.closest("[data-cat]");
    if (!one) return;
    category = category === one.dataset.cat ? "" : one.dataset.cat;
    $("payCats").querySelectorAll("[data-cat]").forEach(b => b.setAttribute("aria-checked", b.dataset.cat === category));
  });

  // ── the day and the note ──
  function drawDay() {
    const day = $("addDay").value, before = new Date(`${today}T12:00:00`);
    before.setDate(before.getDate() - 1);
    $("payDay").textContent = day === today ? "Today" : day === before.toLocaleDateString("en-CA") ? "Yesterday" : new Date(`${day}T00:00:00`).toLocaleDateString("en-GB", { weekday: "short", day: "numeric", month: "short" });
  }
  $("addDay").addEventListener("change", () => { if (!$("addDay").value) $("addDay").value = today; drawDay(); });
  $("addDay").addEventListener("click", () => { try { $("addDay").showPicker(); } catch { /* the browser opens it by itself */ } });
  const drawNote = () => { $("payNote").innerHTML = note ? `<span translate="no" dir="auto">${esc(note)}</span>` : "<span>Add a note</span>"; };
  $("payNote").addEventListener("click", async () => {
    const text = await askText({ title: "Add a note", subtitle: "In your own words, so that you recognize it later.", value: note, placeholder: "e.g. Vegetables", maxLength: 300, confirmText: "Done" });
    if (text !== null) { note = text.trim().replace(/\s+/g, " "); drawNote(); }
  });

  // ── another currency ──
  async function openForeign() {
    $("fxAmount").value = ""; $("fxSays").textContent = "";
    openModal("fxModal");
    if ($("fxCode").options.length) return;
    const r = await call("/api/fx");
    if (!r) return;
    $("fxCode").innerHTML = r.currencies.map(c => `<option>${esc(c)}</option>`).join("");
    if (!r.currencies.length) $("fxSays").textContent = `There are no exchange rates yet. Enter the amount in ${CUR}.`;
  }
  $("fxUse").addEventListener("click", async () => {
    const paid = parseFloat($("fxAmount").value), card = now()?.kind === "card" ? `&card_id=${now().id}` : "";
    if (!(paid > 0) || !$("fxCode").value) { toast("Enter the amount", true); return; }
    const r = await call(`/api/fx/convert?amount=${encodeURIComponent(paid)}&currency=${encodeURIComponent($("fxCode").value)}${card}`);
    if (!r) return;
    closeModal("fxModal");
    keys.set(r.total);
    const day = new Date(`${r.rate_day}T00:00:00`).toLocaleDateString("en-GB", { day: "numeric", month: "short" }), about = `${money(paid, r.currency)} is about ${egp(r.total)}`;
    $("payForeign").textContent = `${about}${r.fee > 0 ? " with this card's fee" : ""}, at the sell rate of ${day} from ${r.source_name}. Change the ${CUR} amount if you paid differently.`;
  });

  // ── the page ──
  const keys = inlineKeys($("payKeys"), { shake: $("payCards"), enter: () => save(), draw: (ready, value, html, wrong) => {
    amount = ready; shown = value; sum = wrong && html ? `${html} <span>${wrong}</span>` : html;
    $("payForeign").textContent = "";
    write();
  } });
  const page = detailPage("add", () => {
    if (page.key) return;                 // it is open, and something may be typed on it already
    category = note = ""; off = {};
    keys.set(0);
    $("addDay").value = $("addDay").max = today = localToday();
    drawDay(); drawNote(); drawCategories();
    document.querySelector('[data-detail="add"] .detail-acts').innerHTML = rowMenu("Add spending", "add", [{ act: "foreign", label: "Paid in another currency?", icon: "restore" }, { act: "cash", label: "Cash received", icon: "pay" }]);
    at = new URLSearchParams(location.search).get("from") || localStorage.getItem("paid-from") || "";
    loaded = Promise.all([known(), call("/api/dashboard"), call("/api/categories")]).then(([spending, d, all]) => {
      if (!spending || !d) return;
      icons = Object.fromEntries((all || []).map(c => [c.name, c]));
      categories = spending.categories;
      wallet = held(d, Object.fromEntries(spending.banks.map(b => [b.id, b.sms])));
      drawCards(); drawCategories();
    });
  });
  document.querySelector('[data-detail="add"]').addEventListener("click", (e) => {
    const act = e.target.closest("[data-act]")?.dataset.act;
    if (act === "foreign") openForeign();
    else if (act === "cash") openCashIn(() => leave("", today));
  });
  function leave(text, day) {
    if (page.alone) { if (text) sayNext(text); page.close(); return; }
    if (text) toast(text);
    page.close();
    saved(day);
  }

  async function save() {
    const c = now(), day = $("addDay").value;
    if (!amount || !c || busy) return;
    const wait = (on) => { busy = on; write(); };
    wait(true);
    try {
      const typed = { amount, category };
      let res;
      if (c.kind === "card") res = await call("/api/cc/transaction", "POST", { ...typed, card_id: c.id, type: "Debit", description: note || category || "Card purchase", date: day });
      else {
        const body = { ...typed, source: c.kind, account_id: c.id, day, merchant: note.slice(0, 80), note: note.length > 80 ? note : "", take_off: takesOff(c) };
        res = await call("/api/spending", "POST", body);
        if (res?.same) {
          const other = await confirmAction(`Is this another one?\n${res.same.label || "A charge"} for ${egp(amount)} on ${new Date(`${res.same.day}T00:00:00`).toLocaleDateString("en-GB", { weekday: "short", day: "numeric", month: "short" })} is already here.`, { confirmText: "Yes, add it too" });
          if (!other) { leave("", day); return; }
          res = await call("/api/spending", "POST", { ...body, anyway: true });
        }
      }
      if (!res) return;
      localStorage.setItem("paid-from", c.key);
      leave(res.recount_cash ? "Saved. Recount your cash when you can" : "Saved", day);
    } finally { wait(false); }
  }
  $("saveAdd").addEventListener("click", save);
  return page;
};
