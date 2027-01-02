/* The banks' icons and the list to choose a bank from. The list is /static/shared/banks.json, which the server
   (features/bank_marks.py) and the Android app read too; the pictures are in /static/shared/banks/ and may be missing.
   await BankIcons.ready() first; then tile(code), list(search) and find(text) answer at once, and button() runs the icon
   next to a bank's name in a form. */
const BankIcons = (() => {
  const VERSION = "20270102-a";
  const GENERAL = `<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M3 21h18M4 10h16L12 4zM6 10v8M10 10v8M14 10v8M18 10v8M4 18h16"/></svg>`;
  const PERSON = `<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true"><circle cx="12" cy="8" r="4"/><path d="M4 21c0-4 3.6-7 8-7s8 3 8 7"/></svg>`;
  const MORE = `<svg class="bank-more" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M6 9l6 6 6-6"/></svg>`;
  const CURRENCY = { EGP: "EG", AED: "AE", SAR: "SA", QAR: "QA", KWD: "KW", BHD: "BH", OMR: "OM", JOD: "JO", LBP: "LB", IQD: "IQ", MAD: "MA", TND: "TN", TRY: "TR",
    SDG: "SD", CNY: "CN", USD: "US", GBP: "GB", CHF: "CH", JPY: "JP", CAD: "CA", AUD: "AU", INR: "IN", SGD: "SG" };
  const ALONE = ["EG", "AE", "SA", "QA", "KW", "BH", "OM"], REGION = ["JO", "LB", "IQ", "PS", "MA", "TN", "TR", "SD"];      // the others: "Rest of the world"
  let banks = [], going = null, index = null;
  const ready = () => going ??= fetch(`/static/shared/banks.json?v=${VERSION}`).then(r => r.ok ? r.json() : null).catch(() => null)
    .then(d => { banks = d?.banks || []; for (const b of banks) b.search = plain(`${b.name} ${b.ar} ${b.short} ${b.names.join(" ")} ${country(b.country)}`); });
  const get = (code) => banks.find(b => b.code === code) || null;
  const arabic = () => document.documentElement.lang === "ar";
  const nameOf = (b) => arabic() ? b.ar : b.name;

  function country(code) {
    const say = window.Language ? Language.say("Palestine") : "Palestine";
    try { return code === "PS" ? say : new Intl.DisplayNames(document.documentElement.lang || "en", { type: "region" }).of(code); } catch { return code; }
  }

  /** As bank_marks.plain(): small letters, one form of each Arabic letter, single spaces. */
  function plain(text) {
    return String(text).toLowerCase().normalize("NFKD").replace(/[\u0300-\u036f\u064b-\u0655\u0670\u0640]/g, "")
      .replace(/[أإآٱى]/g, c => c === "ى" ? "ي" : "ا").replace(/ة/g, "ه").replace(/[^\p{L}\p{N}]+/gu, " ").trim();
  }

  /** As bank_marks.find(): the bank whose name is in *text*; of two with one name, the one of the currency's country. */
  function find(text, currency = "") {
    index ??= banks.flatMap(b => {
      const alone = new Set(b.names.filter(n => n[0] === "=").map(plain)), full = [plain(b.name), plain(b.ar)];
      return [...new Set([...b.names.map(plain), ...full, ...full.map(n => n.replace(/ (egypt|مصر)$/, ""))])].map(n => [n, alone.has(n), b]);
    }).sort((x, y) => y[0].length - x[0].length);
    const inside = ` ${plain(text)} `, hits = index.filter(([n, whole]) => whole ? inside === ` ${n} ` : inside.includes(` ${n} `));
    const same = hits.filter(h => h[0].length === hits[0][0].length).map(h => h[2]);
    return (same.find(b => b.country === CURRENCY[currency]) || same[0])?.code || "";
  }

  /** The square with a bank's icon; its letters where the picture is missing, a bank building where there is no bank,
      or a person for a loan that is from one. */
  function tile(code, size = 38, person = false) {
    const b = get(code), box = (kind, inside) => `<span class="bank-icon ${kind}" style="--bank:${size}px" aria-hidden="true">${inside}</span>`;
    if (!b) return box("bank-none", person ? PERSON : GENERAL);
    const letters = `<b translate="no">${esc(b.short.length > 4 ? b.short.slice(0, 2) : b.short)}</b>`;
    return b.store || b.icon ? box("bank-own", `<img src="/static/shared/banks/${b.icon || b.code}.webp?v=${VERSION}" alt="" loading="lazy" decoding="async"><template>${letters}</template>`) : box("", letters);
  }
  document.addEventListener("error", (e) => {
    const at = e.target.closest?.(".bank-own"), instead = at?.querySelector("template");
    if (instead) { at.classList.remove("bank-own"); at.replaceChildren(instead.content); }
  }, true);

  const row = (b, chosen, where) => `<button type="button" class="bank-row" data-bank="${esc(b.code)}" aria-pressed="${b.code === chosen}">${tile(b.code)}
    <span><span translate="no" dir="auto">${esc(nameOf(b))}</span><small>${[`<bdi translate="no">${esc(arabic() ? b.name : b.ar)}</bdi>`, where && `<bdi translate="no">${esc(country(b.country))}</bdi>`, b.type === "islamic" && "<bdi>Islamic bank</bdi>"].filter(Boolean).join(" · ")}</small></span></button>`;

  /** The banks that fit a search, by country: Egypt, the Gulf, the region, the rest. "" when none does. */
  function list(search = "", chosen = "", fits = () => true) {
    const words = plain(search).split(" ").filter(Boolean), groups = new Map();
    for (const b of banks) {
      if (!fits(b) || !words.every(w => b.search.includes(w))) continue;
      const title = ALONE.includes(b.country) ? `<span translate="no">${esc(country(b.country))}</span>` : REGION.includes(b.country) ? "Rest of the region" : "Rest of the world";
      groups.set(title, (groups.get(title) || "") + row(b, chosen, !ALONE.includes(b.country)));
    }
    return [...groups].map(([title, rows]) => `<h3 class="bank-land">${title}</h3><div class="bank-rows">${rows}</div>`).join("");
  }

  /** One bank as in the list. */
  const one = (code) => get(code) ? row(get(code), "", true) : "";

  /** A sheet with the list. *now*: "" (found by itself), "none" or a bank. *own*: the bank found by itself. *done* gets the choice. */
  async function pick(now, own, done) {
    await ready();
    document.getElementById("bankModal")?.remove();
    document.body.insertAdjacentHTML("beforeend", `<div class="modal-overlay" id="bankModal"><div class="modal"><button class="modal-close" type="button" aria-label="Close" data-close>✕</button>
      <div class="modal-title">Which bank is it?</div><input type="text" inputmode="search" id="bankSearch" autocomplete="off" placeholder="Search in English or Arabic" aria-label="Search banks" dir="auto"><div class="bank-list"></div></div></div>`);
    const box = document.getElementById("bankModal"), found = get(own);
    const other = (code, html, title, sub) => `<button type="button" class="bank-row" data-bank="${code}" aria-pressed="${now === code}">${html}<span><span>${title}</span><small>${sub}</small></span></button>`;
    const show = (text) => {
      const first = text.trim() ? "" : `<div class="bank-rows">${found ? other("", tile(own), "Found by itself", `<bdi translate="no">${esc(nameOf(found))}</bdi>`) : ""}${other(found ? "none" : "", tile(""), "No bank", "A general bank icon")}</div>`;
      box.querySelector(".bank-list").innerHTML = first + list(text, now) || `<p class="small muted">No bank with this name</p>`;
    };
    box.addEventListener("click", (e) => {
      const b = e.target.closest("[data-bank]");
      if (b || e.target.closest("[data-close]")) closeModal("bankModal");
      if (b) done(b.dataset.bank);
    });
    box.querySelector("#bankSearch").addEventListener("input", (e) => show(e.target.value));
    show("");
    requestAnimationFrame(() => openModal("bankModal"));
  }

  /** The icon at the start of a form's bank field: it follows what is typed until a bank is chosen from the list.
      *about()* gives {text, currency, own}; own: the bank of the account when nothing is typed. Returns {set(choice), value(), draw()}. */
  function button(el, input, about) {
    let chosen = "";
    const own = () => { const { text, currency, own: account } = about(); return text.trim() ? find(text, currency) : account || ""; };
    const draw = () => {
      const code = chosen === "none" ? "" : chosen || own(), b = get(code);
      el.innerHTML = tile(code, 44) + MORE;
      el.setAttribute("aria-label", b ? `Bank: ${nameOf(b)}` : "Choose the bank");
    };
    input.addEventListener("input", () => { if (find(input.value)) chosen = ""; draw(); });
    el.addEventListener("click", () => pick(chosen, own(), (code) => {
      chosen = code;
      const b = get(code);
      if (b && (!input.value.trim() || find(input.value))) { input.value = nameOf(b); input.dispatchEvent(new Event("input", { bubbles: true })); chosen = code; }
      draw();
    }));
    return { set(choice) { chosen = choice || ""; ready().then(draw); }, value: () => chosen, draw };
  }

  return { ready, get, nameOf, find, tile, list, one, pick, button };
})();
