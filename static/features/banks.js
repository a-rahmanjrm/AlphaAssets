/* The bank side of the Accounts page: which bank, what kind, the bank's published figures,
   and the fee calendar. The page (accounts.html) owns the rest of the account form. */
const BankForm = (() => {
  "use strict";
  const $ = (id) => document.getElementById(id);
  const RIBA = `<a href="/loans"><span lang="ar" dir="rtl">ربا</span></a>`;
  let meta = { banks: [], products: { bank: {}, card: {} }, fields: {}, field_order: [], units: {} };
  let s = {};   // the open form: kind, code (undefined = never asked), product, tier, tiers, figures, byTier, touched

  const ready = call("/api/banks").then((r) => { if (r) meta = r; drawGrid(); });
  const bankOf = (code) => meta.banks.find((b) => b.code === code) || null;
  const dateText = (iso) => {
    const [y, m, d] = String(iso).split("-").map(Number);
    return new Date(y, (m || 1) - 1, d || 1).toLocaleDateString("en-GB",
      d ? { day: "numeric", month: "short", year: "numeric" } : m ? { month: "short", year: "numeric" } : { year: "numeric" });
  };
  const mono = (b) => `<span class="bk-mono" aria-hidden="true">${esc(b.short)}</span>`;

  // ── steps ──
  function show(step) {
    $("bkStepBank").hidden = step !== "bank";
    $("bkStepType").hidden = step !== "type";
    $("accForm").hidden = step !== "form";
    if (step === "bank") { $("bkSearch").value = ""; filterGrid(); markGrid(); $("bkGrid").scrollTop = 0; }
  }

  function drawGrid() {
    $("bkGrid").innerHTML = meta.banks.map((b) => `
      <button type="button" class="bk-tile" data-bank="${esc(b.code)}">${mono(b)}
        <span><span>${esc(b.name_en)}</span><small lang="ar" dir="rtl">${esc(b.name_ar)}</small>
        ${b.islamic ? "<small>Islamic bank</small>" : ""}</span></button>`).join("");
  }

  // Arabic spellings vary (أ/ا, ة/ه, ى/ي) and accents don't matter.
  const plain = (t) => t.normalize("NFD").replace(/[\u0300-\u036f\u064b-\u0655\u0640]/g, "").toLowerCase()
    .replace(/[أإآ]/g, "ا").replace(/ة/g, "ه").replace(/ى/g, "ي");

  function filterGrid() {
    const words = plain($("bkSearch").value).split(/\s+/).filter(Boolean);
    let shown = 0;
    document.querySelectorAll("#bkGrid .bk-tile").forEach((tile) => {
      const b = bankOf(tile.dataset.bank);
      const text = plain(`${b.name_en} ${b.name_ar} ${b.short}`);
      tile.hidden = !(words.every((w) => text.includes(w)) && (s.kind !== "card" || b.type !== "wallet"));
      if (!tile.hidden) shown++;
    });
    $("bkNone").hidden = shown > 0;
  }

  const markGrid = () => document.querySelectorAll("#bkGrid .bk-tile")
    .forEach((t) => t.classList.toggle("active", t.dataset.bank === s.code));

  async function pickBank(code) {
    s.code = code;
    if (code === "") {                       // skipped: nothing more to ask
      Object.assign(s, { product: null, tier: "" });
      await refresh(true);
      show("form");
      return;
    }
    const r = await call(`/api/banks/terms?${new URLSearchParams({ bank: code, kind: s.kind })}`);
    if (!r) return;
    if (r.products.length === 1 && s.kind === "bank") { pickType(r.products[0]); return; }
    $("bkTypes").innerHTML = r.products.map((p) =>
      `<button type="button" class="bk-type${p === s.product ? " active" : ""}" data-type="${esc(p)}">${esc(meta.products[s.kind][p])}</button>`).join("");
    show("type");
  }

  async function pickType(product) {
    s.product = product;
    s.tier = "";
    const bank = bankOf(s.code), name = $("accName");
    const what = bank && (s.kind === "card" ? "card" : meta.products.bank[product].toLowerCase());
    const suggested = bank ? `${bank.short} ${window.Language ? Language.say(what) : what}`.slice(0, 40) : "";
    if (!s.editing && s.kind === "bank") {
      $("accSavings").checked = product === "savings";
      $("accSavings").dispatchEvent(new Event("change"));
    }
    if (!s.editing && (!name.value.trim() || name.value === s.suggested)) name.value = suggested;
    s.suggested = suggested;
    await refresh(true);
    show("form");
  }

  // ── the figures ──
  async function refresh(changed) {
    if (changed) readFields();
    const params = { bank: s.code || "", kind: s.kind, product: s.product || "", tier: s.tier || "" };
    const r = bankOf(s.code) && s.product ? await call(`/api/banks/terms?${new URLSearchParams(params)}`) : null;
    s.tiers = r?.tiers || [];
    s.byTier = r?.by_tier || [];
    s.published = r?.figures || {};
    if (changed) {
      // The user's own numbers stay; everything else follows the bank, type and level picked.
      const own = Object.entries(s.figures).filter(([, f]) => f.origin === "user");
      s.figures = { ...s.published, ...Object.fromEntries(own) };
    }
    draw();
  }

  function source(key, fig) {
    if (fig?.origin === "bank") {
      const when = dateText(fig.as_of);
      const who = {
        official: fig.as_of_kind === "retrieved" ? `Bank's published figure, page read ${when}` : `Bank's published figure, ${when}`,
        official_low: `${fig.as_of_kind === "retrieved" ? `Bank's published figure, page read ${when}` : `Bank's published figure, ${when}`}. The document is hard to read, so please confirm it`,
        third_party: `From a comparison site, not the bank, ${when}. Please confirm it`,
        press: `From a news report, ${when}. Please confirm it`,
      }[fig.confidence] || when;
      const range = key === "late_payment_fee" && fig.min_value !== undefined
        ? ` At least EGP ${fmtAmount(fig.min_value)}, at most EGP ${fmtAmount(fig.max_value)}.` : "";
      return `${esc(who)}. <a href="${esc(fig.source_url)}" target="_blank" rel="noopener noreferrer">See source</a>${esc(range)}${fig.note ? ` ${esc(fig.note)}` : ""}`;
    }
    if (fig) return "Your figure";
    if (s.byTier?.includes(key)) return `Depends on the level. Pick it above, or check your contract.`;
    return "Not known. Check your contract.";
  }

  function draw() {
    const bank = bankOf(s.code), isCard = s.kind === "card";
    const type = meta.products[s.kind][s.product] || "";
    $("accBankLine").innerHTML = s.code
      ? `<div class="bk-line">${bank ? mono(bank) : ""}<span><b>${esc(bank ? bank.name_en : "Other bank")}</b><br>
          <span class="muted">${esc(type)}${bank?.islamic ? `${type ? " · " : ""}Islamic bank` : ""}</span></span>
          <button type="button" class="btn btn-secondary btn-sm" data-bk="change">Change</button></div>`
      : `<div class="bk-line"><span class="muted">Tell us the bank to fill in its fees.</span>
          <button type="button" class="btn btn-secondary btn-sm" data-bk="change">Choose bank</button></div>`;
    $("accSmsHint").textContent = isCard
      ? "Every number the bank uses for this card in its SMS (one card can have several)."
      : "The account number and debit card numbers the bank uses in its SMS.";

    const tierBox = s.tiers.length ? `<div class="form-group"><label for="bkTier">Which ${isCard ? "card" : "account level"}?</label>
      <select id="bkTier"><option value="">Not sure</option>${s.tiers.map((t) =>
        `<option value="${esc(t)}"${t === s.tier ? " selected" : ""}>${esc(t)}</option>`).join("")}</select></div>` : "";
    const fields = meta.field_order.map((key) => [key, meta.fields[key]])
      .filter(([, f]) => f.kind === s.kind && !(f.not_for || []).includes(s.product))
      .map(([key, f]) => {
        const fig = s.figures[key], unit = fig?.unit || f.units[0];
        const units = f.units.length > 1
          ? `<select data-bk-unit="${key}" aria-label="${esc(f.label)}: unit">${f.units.map((u) =>
              `<option value="${esc(u)}"${u === unit ? " selected" : ""}>${esc(meta.units[u])}</option>`).join("")}</select>`
          : `<span class="bk-unit">${esc(meta.units[unit])}</span>`;
        const month = key === "credit_card_annual_fee" ? `<div class="form-group"><label for="bkMonth">Month it's charged</label>
          <select id="bkMonth"><option value="0">Not sure</option>${Array.from({ length: 12 }, (_, i) =>
            `<option value="${i + 1}"${i + 1 === s.month ? " selected" : ""}>${new Date(2000, i, 1).toLocaleDateString("en-GB", { month: "long" })}</option>`).join("")}</select></div>` : "";
        return `<div class="form-group bk-field"><label for="bk-${key}">${esc(f.label)}${f.riba && window.RIBA_VIEW ? ` · ${RIBA}` : ""} <span class="muted">(optional)</span></label>
          <input type="number" id="bk-${key}" data-bk-field="${key}" data-unit="${esc(unit.startsWith("percent") ? "%" : unit === "days" ? "days" : "EGP")}"
            step="${unit === "days" ? 1 : 0.01}" min="0" placeholder="Check your contract" value="${fig ? fig.value : ""}">
          ${units}<div class="bk-src" id="bk-src-${key}">${source(key, fig)}</div></div>${month}`;
      }).join("");
    // Few banks' sender names are verified, and a bank can use more than one, so the user can give theirs.
    const known = bank?.senders || [];
    const sender = s.code ? `<div class="form-group"><label for="bkSender">Sender name on the bank's SMS <span class="muted">(optional)</span></label>
      <input type="text" id="bkSender" maxlength="11" autocomplete="off" value="${esc(s.sender)}" placeholder="As your Messages app shows it">
      <p class="small muted" style="margin-top:4px">${known.length ? `${esc(known.join(", "))} is read already. Type another one if your bank also uses it.` : "Only messages from this sender are read for this bank."}</p></div>` : "";
    const riba = isCard && s.product !== "islamic_card" && window.RIBA_VIEW
      ? `<p class="bk-note">Card interest is ${RIBA}. Pay the full statement by its due date and the bank has no interest to add on purchases.</p>` : "";
    $("accTerms").innerHTML = `${sender}<div class="section-title">Fees and limits</div>${tierBox}${fields}${riba}`;
  }

  function readFields() {
    document.querySelectorAll("[data-bk-field]").forEach((el) => {
      const key = el.dataset.bkField, old = s.figures[key];
      if (el.value === "") { delete s.figures[key]; return; }
      const unit = document.querySelector(`[data-bk-unit="${key}"]`)?.value || meta.fields[key].units[0];
      const value = parseFloat(el.value);
      if (!old || old.value !== value || old.unit !== unit) {
        const p = s.published?.[key];
        s.figures[key] = p && p.value === value && p.unit === unit ? p : { value, unit, origin: "user" };
      }
    });
    if ($("bkMonth")) s.month = Number($("bkMonth").value);
    if ($("bkSender")) s.sender = $("bkSender").value.trim();
  }

  async function start(kind, account, pick) {
    s = {
      kind, editing: !!account, code: account && !account.ask_bank ? account.bank_code : undefined,
      product: account?.product_type || null, tier: account?.tier || "", figures: { ...(account?.figures || {}) },
      month: account?.annual_fee_month || 0, sender: account?.sms_sender || "", tiers: [], byTier: [], published: {},
    };
    $("accTerms").innerHTML = "";
    $("accBankLine").innerHTML = "";
    show(!account || pick ? "bank" : "form");
    if (account) await refresh(false);
  }

  function values() {
    readFields();
    const terms = {};
    document.querySelectorAll("[data-bk-field]").forEach((el) => {
      const key = el.dataset.bkField, f = s.figures[key];
      terms[key] = f ? { value: f.value, unit: f.unit } : null;
    });
    const out = { terms, product_type: s.product, tier: s.tier, sms_sender: s.sender };
    if (s.kind === "card") out.annual_fee_month = s.month;
    if (s.code !== undefined) out.bank_code = s.code;
    return out;
  }

  // ── account cards ──
  function head(a) {
    const bits = [a.bank?.name_en, a.product_label, a.tier, a.bank?.islamic ? "Islamic bank" : ""].filter(Boolean);
    return `<div class="bk-head">${a.bank ? mono(a.bank) : ""}<div><div class="list-item-title">${esc(a.name)}</div>
      ${bits.length ? `<div class="list-item-sub">${bits.map(esc).join(" · ")}</div>` : ""}</div></div>`;
  }

  function notes(a) {
    const low = a.below_min ? `<div class="bk-low">⚠ ${esc(a.below_min.text)}</div>` : "";
    const save = a.savings_note ? `<div class="bk-note" translate="no" lang="en" dir="ltr"><span lang="ar" dir="rtl">ربا</span>: ${esc(a.savings_note.text)}
      ${a.savings_note.links.map((l) => `<a href="${esc(l.url)}" target="_blank" rel="noopener noreferrer">${esc(l.label)}</a>`).join(" · ")}</div>` : "";
    const ask = a.ask_bank ? `<div class="bk-ask"><span>Which bank is this with?</span>
      <button class="btn btn-secondary btn-sm" onclick="openAccountModal('${a.kind}', ${Number(a.id)}, true)">Tell us the bank</button></div>` : "";
    return low + save + ask;
  }

  // ── fee calendar ──
  let fees = { expected: [], recorded: [] };

  async function loadFees() {
    fees = await call("/api/bank-fees") || fees;
    $("feeSection").hidden = !fees.expected.length && !fees.recorded.length;
    $("feeList").hidden = !fees.expected.length;
    $("feeList").innerHTML = fees.expected.map((f, i) => `<div class="bk-fee">
      <div class="bk-fee-top"><span>${esc(f.label)}</span><span>${egp(f.amount)}</span></div>
      <div class="list-item-sub">${esc(f.account)} · ${f.expected_by ? `by ${esc(dateText(f.expected_by))}` : "once a year, month not set"}</div>
      <div class="ws-actions">
        ${f.in_budget ? `<span class="pill pill-green">In your budget</span>` : `<button class="btn btn-secondary btn-sm" data-fee-budget="${i}">Add to budget</button>`}
        ${f.can_record ? `<button class="btn btn-secondary btn-sm" data-fee-charge="${i}">The bank took it</button>` : ""}
      </div></div>`).join("");
    $("feeDone").innerHTML = fees.recorded.map((r) => `<div class="bk-done">
      <span>${esc(r.label)} · ${esc(r.account)}<br><span class="muted">${egp(r.amount)} on ${esc(dateText(r.day))}</span></span>
      <button class="btn btn-secondary btn-sm" data-fee-undo="${Number(r.id)}">Undo</button></div>`).join("");
  }

  async function feeClick(e) {
    const t = e.target.closest("[data-fee-budget],[data-fee-charge],[data-fee-undo]");
    if (!t) return;
    if (t.dataset.feeUndo) {
      if (!await confirmAction("Undo this fee?\nThe money goes back on the account.", { confirmText: "Undo" })) return;
      if (await call(`/api/bank-fees/${t.dataset.feeUndo}`, "DELETE")) { toast("Undone"); loadAccounts(); }
      return;
    }
    const f = fees.expected[Number(t.dataset.feeBudget ?? t.dataset.feeCharge)];
    const body = { account_id: f.account_id, fee_key: f.fee_key, period: f.period };
    if (t.dataset.feeBudget !== undefined) {
      if (await call("/api/bank-fees/budget", "POST", body)) { toast("Added to your budget"); loadFees(); }
      return;
    }
    const amount = await askAmount({ title: "The bank took it", subtitle: `${f.label} · ${f.account}`, value: f.amount,
      min: 0.01, max: 1e9, confirmText: "Record" });
    if (amount === null) return;
    if (await call("/api/bank-fees/charge", "POST", { ...body, amount })) { toast("Recorded"); loadAccounts(); }
  }

  // ── events ──
  $("bkSearch").addEventListener("input", filterGrid);
  $("bkGrid").addEventListener("click", (e) => { const t = e.target.closest("[data-bank]"); if (t) pickBank(t.dataset.bank); });
  $("bkOther").addEventListener("click", () => pickBank("other"));
  $("bkSkip").addEventListener("click", () => (s.editing && s.code !== undefined ? show("form") : pickBank("")));
  $("bkBack").addEventListener("click", () => show("bank"));
  $("bkTypes").addEventListener("click", (e) => { const t = e.target.closest("[data-type]"); if (t) pickType(t.dataset.type); });
  $("accBankLine").addEventListener("click", (e) => { if (e.target.closest("[data-bk]")) { readFields(); show("bank"); } });
  $("accTerms").addEventListener("change", (e) => {
    if (e.target.id === "bkTier") { s.tier = e.target.value; refresh(true); return; }
    const key = e.target.dataset.bkField || e.target.dataset.bkUnit;
    if (!key) return;
    readFields();
    $(`bk-src-${key}`).innerHTML = source(key, s.figures[key]);
    if (e.target.dataset.bkUnit) $(`bk-${key}`).dataset.unit = e.target.value.startsWith("percent") ? "%" : "EGP";
  });
  $("feeSection").addEventListener("click", feeClick);

  return { ready, start, values, head, notes, loadFees };
})();
