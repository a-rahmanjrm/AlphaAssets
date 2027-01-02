/* ── App sheets: number keypad with calculator, Yes/No and text sheets ──────
   Replaces the phone keyboard for every <input type="number"> and the browser's
   prompt()/confirm() popups with sheets that follow the app theme.

   Number fields stay type="number", so page code keeps working untouched: the
   keypad shows the sum in its own display, then writes only the final number into
   the field and fires bubbling "input" + "change" events.
   Field rules come from the input itself:
     - whole numbers when `step` is missing or a whole number ("." is dimmed)
     - negatives allowed only when the field has no `min` (a ± chip appears)
     - `min` / `max` are checked before Save; empty is allowed unless `required`
     - `data-unit` names the unit shown next to the number (absent = the main currency, "" = none)
     - `data-numpad="off"` keeps the normal keyboard for that field
   Globals: askAmount(), askText(), confirmAction(), inlineKeys(). */
(function () {
  "use strict";

  const OPS = { "+": "+", "-": "−", "*": "×", "/": "÷" };
  const isOp = (c) => c === "+" || c === "-" || c === "*" || c === "/";
  const round2 = (n) => Math.round(n * 100) / 100;

  const ICON_BACK = '<svg width="28" height="20" viewBox="0 0 28 20" fill="none" stroke="currentColor" stroke-width="2" stroke-linejoin="round" stroke-linecap="round" aria-hidden="true"><path d="M9 2h16a1 1 0 0 1 1 1v14a1 1 0 0 1-1 1H9l-7-8z"/><path d="M13 7l6 6M19 7l-6 6"/></svg>';
  const ICON_X = '<svg width="16" height="16" viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" aria-hidden="true"><path d="M3 3l10 10M13 3L3 13"/></svg>';

  /* ── Calculator: tokenizer + recursive-descent evaluator (never eval) ── */
  function tokenize(expr) {
    const out = [];
    let num = "";
    for (const c of expr) {
      if (/[0-9.]/.test(c)) num += c;
      else { if (num) { out.push(num); num = ""; } out.push(c); }
    }
    if (num) out.push(num);
    return out;
  }

  function evaluate(expr) {
    const toks = tokenize(expr);
    // Drop an unfinished tail ("850 +" reads as 850, "2 × (" as 2), then close any open brackets.
    while (toks.length && (isOp(toks[toks.length - 1]) || toks[toks.length - 1] === "(")) toks.pop();
    if (!toks.length) return { empty: true };
    let depth = 0;
    for (const t of toks) depth += t === "(" ? 1 : t === ")" ? -1 : 0;
    for (; depth > 0; depth--) toks.push(")");
    let i = 0;
    function factor() {
      const t = toks[i];
      if (t === "-") { i++; return -factor(); }
      if (t === "(") {
        i++;
        const v = sum();
        if (toks[i] !== ")") throw new Error("bad");
        i++;
        return v;
      }
      i++;
      const v = parseFloat(t);
      if (!Number.isFinite(v)) throw new Error("bad");
      return v;
    }
    function term() {
      let v = factor();
      while (toks[i] === "*" || toks[i] === "/") {
        const op = toks[i++];
        const r = factor();
        if (op === "/") { if (r === 0) throw new Error("div0"); v /= r; } else v *= r;
      }
      return v;
    }
    function sum() {
      let v = term();
      while (toks[i] === "+" || toks[i] === "-") {
        const op = toks[i++];
        const r = term();
        v = op === "+" ? v + r : v - r;
      }
      return v;
    }
    try {
      const v = sum();
      if (i < toks.length || !Number.isFinite(v)) throw new Error("bad");
      if (Math.abs(v) >= 1e12) throw new Error("big");
      return { value: round2(v) + 0 }; // "+ 0" turns -0 into 0
    } catch (e) {
      const msg = { div0: "You can't divide by 0", big: "That number is too big" }[e.message] || "Check the sum";
      return { error: msg };
    }
  }

  const groupInt = (s) => s.replace(/\B(?=(\d{3})+(?!\d))/g, ",");
  function fmtToken(t) {
    if (!t.includes(".")) return groupInt(t);
    const [ip, dp] = t.split(".");
    return groupInt(ip) + "." + dp;
  }
  // Returns HTML made only of digits, separators, operator glyphs and brackets; open brackets show faded.
  function prettyExpr(expr) {
    const toks = tokenize(expr);
    let depth = 0;
    const html = toks.map((t, idx) => {
      if (t === "(") { depth++; return "("; }
      if (t === ")") { depth--; return ")"; }
      if (isOp(t)) {
        const unary = t === "-" && (idx === 0 || toks[idx - 1] === "(");
        return unary ? OPS[t] : " " + OPS[t] + " ";
      }
      return fmtToken(t);
    }).join("");
    return depth > 0 ? html + `<span class="np-ghost">${")".repeat(depth)}</span>` : html;
  }

  /* ── Markup, built once ── */
  const KEYS = [
    ["(", "(", "Open bracket"], [")", ")", "Close bracket"], ["clear", "C", "Clear"], ["/", OPS["/"], "Divide"],
    ["1"], ["2"], ["3"], ["*", OPS["*"], "Multiply"],
    ["4"], ["5"], ["6"], ["-", OPS["-"], "Minus"],
    ["7"], ["8"], ["9"], ["+", "+", "Plus"],
    [".", ".", "Decimal point"], ["0"], ["back", ICON_BACK, "Backspace, hold to clear"], ["=", "=", "Equals, shows the result"],
  ];
  const keysHtml = KEYS.map(([k, label, aria]) => {
    const cls = isOp(k) || k === "=" ? " op" : k === "(" || k === ")" || k === "clear" ? " fn" : "";
    return `<button type="button" class="np-key${cls}" data-np-key="${k}" aria-label="${aria || k}">${label || k}</button>`;
  }).join("");

  function build(html) {
    const t = document.createElement("template");
    t.innerHTML = html.trim();
    return t.content.firstElementChild;
  }

  const pad = build(`
<div class="np-overlay" id="npOverlay">
  <div class="np-sheet" role="dialog" aria-modal="true" aria-labelledby="npTitle" tabindex="-1">
    <div class="np-grab" aria-hidden="true"></div>
    <div class="np-head">
      <div><h2 class="np-title" id="npTitle"></h2><p class="np-sub" id="npSub"></p></div>
      <button type="button" class="np-x" data-np-close aria-label="Close">${ICON_X}</button>
    </div>
    <div class="np-display" id="npDisplay">
      <div class="np-expr" id="npExpr"></div>
      <div class="np-result" id="npResult" aria-live="polite"><span class="np-unit pre" id="npPre"></span><span class="np-num" id="npNum"></span><span class="np-unit post" id="npPost"></span></div>
      <div class="np-hint" id="npHint"></div>
    </div>
    <div class="np-chips" id="npChips"></div>
    <div class="np-keys" id="npKeys">${keysHtml}</div>
    <button type="button" class="np-save" id="npSave">Save</button>
  </div>
</div>`);

  const ask = build(`
<div class="np-overlay" id="askOverlay">
  <div class="np-sheet" role="dialog" aria-modal="true" aria-labelledby="askTitle" aria-describedby="askText" tabindex="-1">
    <div class="np-grab" aria-hidden="true"></div>
    <div class="np-head">
      <div><h2 class="np-title" id="askTitle"></h2><p class="np-sub" id="askSub"></p></div>
      <button type="button" class="np-x" data-np-close aria-label="Close">${ICON_X}</button>
    </div>
    <p class="np-text" id="askText"></p>
    <div class="np-field" id="askField" hidden>
      <textarea id="askInput" rows="4"></textarea>
      <div class="np-count" id="askCount"></div>
    </div>
    <div class="np-btns">
      <button type="button" class="btn btn-secondary" data-np-close id="askNo">Cancel</button>
      <button type="button" class="btn btn-primary" id="askYes">Confirm</button>
    </div>
  </div>
</div>`);

  document.body.append(pad, ask);
  const $ = (id) => document.getElementById(id);
  const isOpen = (ov) => ov.classList.contains("open");

  /* ── Opening and closing (focus goes back where it came from) ── */
  let returnFocus = null;
  let skipFocusEl = null; // the field we refocus on close must not reopen the keypad

  function show(ov) {
    if (!isOpen(pad) && !isOpen(ask)) returnFocus = document.activeElement;
    ov.classList.add("open");
    document.body.classList.add("np-sheet-open");
    ov.querySelector(".np-sheet").focus({ preventScroll: true });
  }

  function hide(ov) {
    ov.classList.remove("open");
    if (isOpen(pad) || isOpen(ask)) return;
    document.body.classList.remove("np-sheet-open");
    const back = returnFocus;
    returnFocus = null;
    if (back && back.isConnected && typeof back.focus === "function" && back !== document.body) {
      skipFocusEl = back;
      back.focus({ preventScroll: true });
      skipFocusEl = null;
    }
  }

  [pad, ask].forEach((ov) => {
    let downOnBackdrop = false;
    ov.addEventListener("pointerdown", (e) => { downOnBackdrop = e.target === ov; });
    ov.addEventListener("click", (e) => {
      const onBackdrop = e.target === ov && downOnBackdrop;
      downOnBackdrop = false;
      if (!onBackdrop && !e.target.closest("[data-np-close]")) return;
      if (ov === pad) cancelPad(); else finishAsk(askState && askState.kind === "text" ? null : false);
    });
  });

  /* ── Keypad ── */
  let S = { expr: "", fresh: false, ctx: null };

  const unitOf = () => (S.ctx.unit == null ? CUR : S.ctx.unit);
  function fmtValue(v) {
    return Number(v).toLocaleString("en-US", unitOf() === CUR
      ? { minimumFractionDigits: 2, maximumFractionDigits: 2 }
      : { maximumFractionDigits: 2 });
  }
  function withUnit(v) {
    const u = unitOf(), n = fmtValue(v);
    if (u === CUR) return CUR + " " + n;
    if (!u) return n;
    return u === "%" || u === "×" ? n + u : n + " " + u;
  }

  function openPad(ctx) {
    if (isOpen(ask)) finishAsk(askState && askState.kind === "text" ? null : false);
    if (isOpen(pad) && S.ctx) { const prev = S.ctx; S.ctx = null; if (prev.onCancel) prev.onCancel(); }
    S.ctx = ctx;
    const start = String(ctx.value == null ? "" : ctx.value).trim();
    S.expr = /^-?\d+(\.\d+)?$/.test(start) ? start : "";
    S.fresh = S.expr !== "";
    $("npTitle").textContent = ctx.title || "Enter amount";
    $("npSub").textContent = ctx.sub && ctx.sub !== ctx.title ? ctx.sub : "";
    const u = unitOf();
    $("npPre").textContent = u === CUR ? CUR : "";
    $("npPost").textContent = u && u !== CUR ? u : "";
    const chips = (ctx.chips || []).map((c, i) =>
      `<button type="button" class="np-chip main" data-np-chip="${i}"></button>`);
    if (ctx.allowNeg) chips.push(`<button type="button" class="np-chip" data-np-chip="sign" aria-label="Change sign">±</button>`);
    $("npChips").innerHTML = chips.join("");
    (ctx.chips || []).forEach((c, i) => { $("npChips").querySelector(`[data-np-chip="${i}"]`).textContent = c.label; });
    pad.querySelector('[data-np-key="."]').classList.toggle("is-off", !!ctx.integer);
    render();
    show(pad);
  }

  function check(r) {
    const c = S.ctx;
    if (r.empty) return c.allowEmpty ? { ok: true, value: null } : { ok: false };
    if (r.error) return { ok: false, msg: r.error };
    const v = r.value;
    if (c.integer && !Number.isInteger(v)) return { ok: false, msg: "Whole numbers only" };
    if (c.min != null && v < c.min) return { ok: false, msg: c.minMsg || `Must be at least ${withUnit(c.min)}` };
    if (c.max != null && v > c.max) return { ok: false, msg: c.maxMsg || `No more than ${withUnit(c.max)}` };
    if (!c.allowNeg && v < 0) return { ok: false, msg: "Must be 0 or more" };
    return { ok: true, value: v };
  }

  function render() {
    const c = S.ctx;
    const r = evaluate(S.expr);
    const chk = check(r);
    const showSum = /[+*/()]/.test(S.expr) || /.-/.test(S.expr);
    if (c.draw) { c.draw(chk.ok ? chk.value : null, r.value === undefined ? 0 : r.value, showSum ? prettyExpr(S.expr) : "", chk.msg || ""); return; }
    const exprEl = $("npExpr");
    exprEl.innerHTML = !S.expr ? (c.integer ? "Type a number" : "Type an amount, or add figures with +")
      : S.fresh ? "Type to replace it, or press + to add to it"
      : showSum ? prettyExpr(S.expr) : "";
    exprEl.scrollLeft = exprEl.scrollWidth;

    const res = $("npResult");
    res.classList.toggle("is-fresh", S.fresh);
    res.classList.toggle("is-empty", !!r.empty);
    $("npNum").textContent = r.value !== undefined ? fmtValue(r.value) : r.empty ? fmtValue(0) : "–";

    const hint = $("npHint");
    hint.className = "np-hint";
    hint.textContent = "";
    if (chk.msg) { hint.textContent = chk.msg; hint.classList.add("bad"); }
    else if (chk.ok && chk.value != null && c.hint) {
      const h = c.hint(chk.value) || {};
      hint.textContent = h.text || "";
      if (h.tone) hint.classList.add(h.tone);
    }

    const save = $("npSave");
    const label = c.confirmText || "Save";
    save.disabled = !chk.ok;
    save.textContent = !chk.ok ? label : chk.value == null ? "Leave empty" : `${label} ${withUnit(chk.value)}`;
  }

  function reject() {
    const d = S.ctx.shake || $("npDisplay");
    d.classList.remove("np-shake");
    void d.offsetWidth;
    d.classList.add("np-shake");
  }

  // Keys work on a copy of the sum, so a rejected key leaves the sum (and the highlight) untouched.
  function press(k) {
    const c = S.ctx;
    const startsNew = S.fresh && (/^[0-9]$/.test(k) || k === "." || k === "(");
    let e = startsNew ? "" : S.expr;
    const last = e.slice(-1);
    const numTail = (e.match(/[0-9.]*$/) || [""])[0];
    const open = (e.match(/\(/g) || []).length - (e.match(/\)/g) || []).length;
    if (/^[0-9]$/.test(k)) {
      if (last === ")") e += "*";
      if (numTail.includes(".")) { if (numTail.split(".")[1].length >= 2) return reject(); }
      else if (numTail.length >= 9) return reject();
      if (numTail === "0") e = e.slice(0, -1);
      e += k;
    } else if (k === ".") {
      if (c.integer || numTail.includes(".")) return reject();
      if (last === ")") e += "*";
      e += numTail === "" ? "0." : ".";
    } else if (k === "(") {
      if (last === ".") e = e.slice(0, -1);
      if (/[0-9)]/.test(e.slice(-1))) e += "*"; // 2(3+4) means 2 × (3 + 4)
      e += "(";
    } else if (k === ")") {
      if (open <= 0 || !/[0-9.)]/.test(last)) return reject();
      if (last === ".") e = e.slice(0, -1);
      e += ")";
    } else if (isOp(k)) {
      if (e === "" || last === "(") {
        if (k !== "-" || (e === "" && !c.allowNeg)) return reject(); // a leading − only where negatives are allowed
        e += k;
      } else if (isOp(last)) {
        const before = e.slice(-2, -1);
        if ((before === "" || before === "(") && k !== "-") return reject();
        e = e.slice(0, -1) + k;
      } else {
        if (last === ".") e = e.slice(0, -1);
        e += k;
      }
    } else if (k === "back") {
      e = e.slice(0, -1);
    } else if (k === "clear") {
      e = "";
    } else if (k === "=") {
      const r = evaluate(e);
      if (r.value === undefined) return reject();
      e = String(r.value);
    }
    S.expr = e;
    S.fresh = false;
    render();
  }

  function savePad() {
    if (!S.ctx) return;
    const chk = check(evaluate(S.expr));
    if (!chk.ok) return reject();
    const c = S.ctx;
    S.ctx = null;
    hide(pad);
    c.onSave(chk.value);
  }

  function cancelPad() {
    if (!isOpen(pad)) return;
    const c = S.ctx;
    S.ctx = null;
    hide(pad);
    if (c && c.onCancel) c.onCancel();
  }

  $("npSave").addEventListener("click", savePad);

  $("npChips").addEventListener("click", (e) => {
    const chip = e.target.closest("[data-np-chip]");
    if (!chip || !S.ctx) return;
    if (chip.dataset.npChip === "sign") {
      const r = evaluate(S.expr);
      if (r.value === undefined) return reject();
      S.expr = String(-r.value + 0);
      S.fresh = false;
    } else {
      S.expr = String(S.ctx.chips[+chip.dataset.npChip].value);
      S.fresh = true;
    }
    render();
  });

  /** Taps on a set of keys. Holding the one that takes a digit away empties the sum. */
  function listen(box, tap) {
    let timer = null, held = false;
    box.addEventListener("pointerdown", (e) => {
      if (!e.target.closest('[data-np-key="back"]')) return;
      held = false;
      timer = setTimeout(() => { held = true; tap("clear"); }, 500);
    });
    ["pointerup", "pointerleave", "pointercancel"].forEach((t) => box.addEventListener(t, () => clearTimeout(timer)));
    box.addEventListener("click", (e) => {
      const k = e.target.closest("[data-np-key]")?.dataset.npKey;
      if (!k || k === "back" && held) { held = false; return; }
      tap(k);
    });
  }
  listen($("npKeys"), (k) => { if (S.ctx) press(k); });

  /** The same keys inside a page, with a sum of their own. draw(the amount or null, what the sum is, the sum as HTML, what is wrong with it)
      runs after every key; *shake* moves when a key doesn't fit; *enter* is the Enter key of a keyboard. */
  window.inlineKeys = (box, { draw, shake, enter }) => {
    const own = { expr: "", fresh: false, ctx: { min: 0.01, draw, shake } };
    const run = (work) => { const was = S; S = own; try { work(); } finally { S = was; } };
    box.innerHTML = keysHtml;
    listen(box, (k) => run(() => press(k)));
    document.addEventListener("keydown", (e) => {
      const k = keyOf(e);
      if (!k || k === "Escape" || !box.offsetParent || isOpen(pad) || isOpen(ask) || document.querySelector(".modal-overlay.open") || e.target.closest?.("input, select, textarea") || k === "Enter" && e.target.closest?.("button, a")) return;
      e.preventDefault();
      if (k === "Enter") enter(); else { run(() => press(k)); flash(box, k); }
    });
    run(render);
    return { set(n) { own.expr = n ? String(n) : ""; own.fresh = !!n; run(render); } };
  };

  function flash(box, k) {
    const b = box.querySelector(`[data-np-key="${k}"]`);
    if (!b) return;
    b.classList.add("down");
    setTimeout(() => b.classList.remove("down"), 110);
  }

  /** The keypad's key for one of a real keyboard. "" when it means nothing here. */
  function keyOf(e) {
    const k = { x: "*", X: "*", ",": ".", c: "clear", C: "clear", Delete: "clear", Backspace: "back" }[e.key] || e.key;
    return !e.ctrlKey && !e.metaKey && !e.altKey && (/^[0-9.+\-*/()=]$/.test(k) || ["back", "clear", "Enter", "Escape"].includes(k)) ? k : "";
  }

  document.addEventListener("keydown", (e) => {
    if (isOpen(ask)) {
      if (e.key === "Escape") { e.preventDefault(); e.stopPropagation(); finishAsk(askState && askState.kind === "text" ? null : false); }
      return;
    }
    const k = isOpen(pad) && S.ctx ? keyOf(e) : "";
    if (!k) return;
    if (k === "Enter") savePad(); else if (k === "Escape") cancelPad(); else { press(k); flash($("npKeys"), k); }
    e.preventDefault();
    e.stopPropagation();
  }, true);

  /* ── Every number field opens the keypad ── */
  const isPadField = (t) => t instanceof HTMLInputElement && t.type === "number"
    && !t.disabled && !t.readOnly && t.dataset.numpad !== "off";

  function sweep(node) {
    if (node.nodeType !== 1) return;
    if (isPadField(node)) node.setAttribute("inputmode", "none");
    node.querySelectorAll('input[type="number"]:not([data-numpad="off"])').forEach((i) => i.setAttribute("inputmode", "none"));
  }
  sweep(document.body);
  new MutationObserver((list) => list.forEach((m) => m.addedNodes.forEach(sweep)))
    .observe(document.body, { childList: true, subtree: true });

  function fieldLabel(inp) {
    let text = "";
    const prev = inp.previousElementSibling;
    const lab = (inp.labels && inp.labels[0])
      || (inp.closest(".form-group") && inp.closest(".form-group").querySelector("label"))
      || (prev && prev.tagName === "LABEL" ? prev : null);
    if (lab) {
      const copy = lab.cloneNode(true);
      copy.querySelectorAll(".muted, .small, small, input, select, textarea").forEach((n) => n.remove());
      text = copy.textContent;
    }
    const ph = inp.placeholder || "";
    if (!text.trim()) text = inp.getAttribute("aria-label") || (/\p{L}{3}/u.test(ph) && !/^(e\.g\.|p\. ej\.|مثل)/i.test(ph) ? ph : "");
    return text.replace(/\(([\u2066\u2069A-Z]{3,5}|optional|opcional|اختياري)\)/g, " ").replace(/\s+/g, " ").trim() || "Enter a number";
  }

  function fieldContext(inp) {
    const modal = inp.closest(".modal");
    const card = inp.closest(".card");
    const el = (modal && modal.querySelector(".modal-title")) || (card && card.querySelector(".card-title, .section-title"));
    return el ? el.textContent.replace(/\s+/g, " ").trim() : "";
  }

  function openForField(inp) {
    const stepAttr = inp.getAttribute("step");
    const step = stepAttr == null || stepAttr === "" ? 1 : stepAttr === "any" ? null : parseFloat(stepAttr);
    const num = (a) => { const v = inp.getAttribute(a); return v == null || v === "" || !Number.isFinite(parseFloat(v)) ? null : parseFloat(v); };
    const min = num("min");
    openPad({
      title: fieldLabel(inp),
      sub: fieldContext(inp),
      unit: inp.hasAttribute("data-unit") ? inp.getAttribute("data-unit") : CUR,
      integer: step !== null && Number.isInteger(step),
      allowNeg: min === null || min < 0,
      allowEmpty: !inp.required,
      min,
      max: num("max"),
      value: inp.value,
      confirmText: "Save",
      onSave(v) {
        inp.value = v == null ? "" : String(v);
        inp.dispatchEvent(new Event("input", { bubbles: true }));
        inp.dispatchEvent(new Event("change", { bubbles: true }));
      },
    });
  }

  // A tap focuses the field and then clicks it: let the click open the keypad, so the
  // same tap's click doesn't land on the freshly opened backdrop. Keyboard focus (Tab,
  // labels, code calling .focus()) opens it from focusin.
  let lastDown = { el: null, at: 0 };
  document.addEventListener("pointerdown", (e) => {
    if (!isPadField(e.target)) return;
    e.target.setAttribute("inputmode", "none");
    lastDown = { el: e.target, at: Date.now() };
  }, true);
  document.addEventListener("click", (e) => {
    if (isPadField(e.target) && !isOpen(pad)) openForField(e.target);
  });
  document.addEventListener("focusin", (e) => {
    const t = e.target;
    if (!isPadField(t) || t === skipFocusEl || isOpen(pad)) return;
    if (lastDown.el === t && Date.now() - lastDown.at < 800) return;
    openForField(t);
  });

  /* ── Prompts: amounts, text and Yes/No ── */
  window.askAmount = function (opts = {}) {
    return new Promise((resolve) => {
      openPad({
        title: opts.title || "Enter amount",
        sub: opts.subtitle || "",
        unit: opts.unit == null ? CUR : opts.unit,
        integer: false,
        allowNeg: false,
        allowEmpty: false,
        min: opts.min == null ? 0.01 : opts.min,
        minMsg: opts.minMsg || "Enter an amount above 0",
        max: opts.max == null ? null : opts.max,
        maxMsg: opts.maxMsg,
        value: opts.value == null ? "" : String(round2(opts.value)),
        chips: opts.chips || [],
        hint: opts.hint,
        confirmText: opts.confirmText || "Save",
        onSave: (v) => resolve(v),
        onCancel: () => resolve(null),
      });
    });
  };

  let askState = null;

  function finishAsk(result) {
    if (!askState) return;
    const { resolve } = askState;
    askState = null;
    hide(ask);
    resolve(result);
  }

  function updateCount() {
    const input = $("askInput");
    $("askCount").textContent = input.maxLength > 0 ? `${input.value.length} / ${input.maxLength}` : "";
  }
  $("askInput").addEventListener("input", updateCount);
  $("askYes").addEventListener("click", () => finishAsk(askState && askState.kind === "text" ? $("askInput").value : true));

  function openAsk(o) {
    if (askState) finishAsk(askState.kind === "text" ? null : false);
    if (isOpen(pad)) cancelPad();
    return new Promise((resolve) => {
      askState = { kind: o.kind, resolve };
      let title = o.title || "";
      let body = o.text || "";
      if (o.kind === "confirm") {
        const [first, ...rest] = String(o.msg == null ? "" : o.msg).split("\n");
        title = title || first;
        body = body || rest.join("\n").trim();
      }
      $("askTitle").textContent = title;
      $("askSub").textContent = o.subtitle || "";
      $("askText").textContent = body;
      const input = $("askInput");
      $("askField").hidden = o.kind !== "text";
      if (o.kind === "text") {
        input.value = o.value || "";
        input.placeholder = o.placeholder || "";
        if (o.maxLength) input.maxLength = o.maxLength; else input.removeAttribute("maxlength");
        updateCount();
      }
      $("askNo").textContent = o.cancelText || "Cancel";
      const yes = $("askYes");
      yes.textContent = o.confirmText || (o.kind === "text" ? "Save" : "Confirm");
      yes.className = "btn " + (o.danger ? "btn-danger" : "btn-primary");
      show(ask);
      if (o.kind === "text") input.focus({ preventScroll: true });
    });
  }

  // Yes/No sheet. Resolves true or false. The message's first line is the title, the rest the body.
  window.confirmAction = function (msg, opts = {}) {
    return openAsk(Object.assign({ kind: "confirm", msg }, opts));
  };

  // Text sheet with the normal keyboard. Resolves the text, or null when cancelled.
  window.askText = function (opts = {}) {
    return openAsk(Object.assign({}, opts, { kind: "text" }));
  };
})();
