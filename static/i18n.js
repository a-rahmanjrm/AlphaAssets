/* The pages in another language. base.html loads this, after the language's dictionary
   (static/i18n/<code>.js), only when the page isn't in English: every text that appears, from the
   server or from a script, is said in the language before it is painted.
   The rules are those of features/languages.py. Change both together (tests/test_languages.py).
   translate="no" keeps an element as it is: names of things to copy, bank messages, religious texts. */
(() => {
  const root = document.documentElement, code = root.lang, rtl = root.dir === "rtl";

  /* ── Saying a sentence ── */
  const LISTED = /( · |^· | ·$| — | – | - | → | \+ | \/ |^\[|\] )/, IN_A_ROW = / · |[:;] |, (?![0-9])|^[·+—–:;]|[·+—–:;]$/, PARTS = /(, |; |: | \(|\) |\)$|^\()/;
  const MONTHS = "January|February|March|April|May|June|July|August|September|October|November|December";
  const DAYS = "Monday|Tuesday|Wednesday|Thursday|Friday|Saturday|Sunday";
  const short = (names) => names.split("|").map((n) => n.slice(0, 3)).join("|");
  const DATE = new RegExp(`^(?:(${DAYS}|${short(DAYS)}),? )?(?:([0-9]{1,2}) )?(${MONTHS}|${short(MONTHS)}|Sept)(?: ([0-9]{1,2})(?=,|$))?(?:,? ([0-9]{4}))?(?:,? ([0-9]{1,2}:[0-9]{2}))?$`);
  const OWN = code === "ar" ? { ", ": "، ", "; ": "؛ ", " → ": " ← " } : {};

  const tidy = (text) => text.replace(/'/g, "’").replace(/\s+/g, " ").trim();
  const wordsOf = (text) => text.match(/[A-Za-z’]+/g) || [];
  const upper = (c) => c !== c.toLowerCase();
  // The small words a name rarely has: where one is left over, a piece of a sentence isn't known.
  // None of them is a Spanish word too.
  const SMALL = /(^|[^A-Za-z’])(the|of|to|is|isn’t|was|are|aren’t|were|it|its|it’s|and|or|in|on|at|for|from|by|with|without|you|your|not|have|had|be|been|this|that|there|then|than|left|more|most|when|if|which|what|what’s|will|would|can|can’t|don’t|doesn’t|didn’t|only|each|every|until|since|below|above)(?![A-Za-z’])/;
  const NEXT = /[.!?…] +[A-Z]/;

  const exact = new Map(), patterns = new Map();
  for (const [english, said] of Object.entries(window.I18N || {})) {
    const key = tidy(english);
    if (!key.includes("{}")) { exact.set(key, said); continue; }
    const parts = key.split("{}");
    let word = "";
    parts.forEach((p) => wordsOf(p).forEach((w) => { if (w.length > word.length) word = w; }));
    if (!patterns.has(word)) patterns.set(word, []);
    const own = parts.flatMap(wordsOf);
    patterns.get(word).push({ key, parts, said, long: parts.join("").length, letters: own.filter((w) => !SMALL.test(w)).join("").length || Math.floor(own.length / 3) });
  }
  // Pay {} {}: a name and an amount, so the amount is looked for first.
  const TWO = "(.+?) (.+?)", NAME_AMOUNT = "(.+?) ([−+]?(?:[A-Z]{3} )?[−+]?[0-9][0-9,.]*%?)";
  function match(p, text) {
    if (!p.shapes) {
      const loose = "^" + p.parts.map((x) => x.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")).join("(.+?)") + "$";
      p.shapes = [...(loose.includes(TWO) ? [loose.replaceAll(TWO, () => NAME_AMOUNT)] : []), loose].map((s) => new RegExp(s));
    }
    for (const shape of p.shapes) { const found = shape.exec(text); if (found) return found; }
    return null;
  }

  // Which of "two~few~many~other" a number takes in Arabic.
  const form = (n) => n === 2 ? 0 : n % 100 >= 3 && n % 100 <= 10 ? 1 : n % 100 >= 11 ? 2 : 3;

  function date(text) {
    const found = DATE.exec(text);
    if (!found) return null;
    const [, weekday, first, month, after, year, time] = found, day = first || after;
    if (!exact.has(month)) return null;
    const said = [day, exact.get(month), year].filter(Boolean).join(code === "es" && month.length > 3 && month !== "Sept" ? " de " : " ");
    return (weekday ? `${exact.get(weekday) ?? weekday}${code === "es" ? ", " : " "}` : "") + said + (time ? ` ${time}` : "");
  }

  function sentence(text, seen) {
    if (exact.has(text)) return exact.get(text);
    const fits = [...new Set(wordsOf(text))].flatMap((w) => patterns.get(w) || [])
      .sort((a, b) => b.long - a.long || (a.key < b.key ? -1 : 1));   // the one that says most first
    for (const p of fits) {
      const found = match(p, text);
      if (!found) continue;
      const names = found.map((hole, i) => i ? name(hole, p.letters, seen) : "");
      if (names.includes(null)) continue;
      let said = p.said;
      if (said.includes("~")) {
        const count = found[1].replace(/,/g, "");
        if (!/^\d+$/.test(count)) continue;
        said = said.split("~")[form(Number(count))];
      } else if (found.some((hole, i) => i && hole !== "1" && !said.includes(`{${i}}`))) continue;   // "one message" is what 1 message is called, not New message
      return said.replace(/\{(\d+)\}/g, (_, i) => names[i]);
    }
    return null;
  }
  // What stands in a {}: a figure, a name or something known, said. null for a piece of a sentence:
  // "{} of {}" is a pattern too, and would fit half of what is written, and the National Bank of Egypt.
  function name(hole, letters, seen) {
    const bare = hole.trim(), own = inside(bare, seen), said = bare ? hole.replace(bare, () => own ?? bare) : hole;
    if (NEXT.test(hole) || (own === null && !letters && /[a-z]/.test(hole))) return null;
    if (letters < 12 && IN_A_ROW.test(bare)) return null;   // several things in a row: each is said by itself
    return SMALL.test(said) && (letters < 12 || hole.split(" ").length > 5) ? null : said;
  }

  function known(text, seen) {
    let said = sentence(text, seen);
    if (said === null && /^\p{L}/u.test(text)) {   // Paid for paid, and the other way round
      const big = upper(text[0]);
      said = sentence((big ? text[0].toLowerCase() : text[0].toUpperCase()) + text.slice(1), seen);
      if (said !== null && code === "es" && big !== upper(said[0])) said = (big ? said[0].toUpperCase() : said[0].toLowerCase()) + said.slice(1);
    }
    if (said === null && text.length > 1 && ".:!?…".includes(text.at(-1))) {
      said = known(text.slice(0, -1), seen);
      if (said !== null) said += text.at(-1) === "?" && code === "ar" ? "؟" : text.at(-1);
    }
    return said;
  }

  function sentences(text) {
    const pieces = [], ends = /([.!?…:]) +(?=[^a-z])|\n+/g;
    let at = 0;
    for (let m; (m = ends.exec(text));) {
      const end = m.index + (m[1] ? 1 : 0);
      pieces.push(text.slice(at, end), text.slice(end, m.index + m[0].length));
      at = m.index + m[0].length;
    }
    return [...pieces, text.slice(at)];
  }

  // null when nothing in it is known. seen holds the pieces already tried, and ends the search in a
  // long text that no pattern fits.
  function inside(text, seen = new Map()) {
    if (!seen.has(text)) {
      if (seen.size >= 400 || !/[A-Za-z]{2}/.test(text)) return null;
      seen.set(text, null);
      seen.set(text, pieces(text, seen));
    }
    return seen.get(text);
  }
  function pieces(text, seen) {
    const said = date(text) || known(text, seen);
    if (said !== null) return said;
    for (const cut of ["sentences", LISTED, PARTS]) {
      const cuts = cut === "sentences" ? sentences(text) : text.split(cut);
      if (cuts.length < 2) continue;
      const out = cuts.map((p, i) => i % 2 || !p ? null : inside(p, seen));
      if (cut === PARTS && cuts.some((p, i) => SMALL.test(out[i] ?? p))) return null;
      if (out.some((o) => o !== null)) return cuts.map((p, i) => out[i] ?? OWN[p] ?? p).join("");
    }
    return null;
  }

  // A religious text is said as a whole or not at all, never a sentence of it.
  const WHOLE = /[Ff]iqh|Quran|\bharam\b|al-Ifta|Azhar|scholar|fatwa/;
  const said = new Map();   // the same few texts come back with every refresh
  const say = (text) => {
    if (!said.has(text)) {
      if (said.size > 3000) said.clear();
      const bare = text.trim(), clean = bare.includes("\n") && !/\n\s/.test(bare) ? bare.split("\n").map(tidy).join("\n") : tidy(text);
      said.set(text, (WHOLE.test(clean) ? exact.get(clean) : inside(clean)) || text);
    }
    return said.get(text);
  };

  /* In a right-to-left line a figure keeps its sign, currency and percent on the side they are read
     from: −512.10, EGP 1,200.00, 50%, 3–5, •• 4444. The marks around it aren't seen. */
  const FIGURE = /(^|[^A-Za-z\d\u2066])((?:≈ )?[−+]?(?:[A-Z]{3}[ \u00a0]?)?[−+]?\d(?:[\d,.:/–-]*\d)?%?|•+[ \u00a0]?\d+)/g;
  const SUM = /\d.* = .*\d/;   // USD 9.99 × 50.1 = EGP 500.50 is read from the left, all of it
  const inOrder = (text) => {
    if (!rtl) return text;
    if (SUM.test(text)) return `\u2066${text.replace(/[\u0600-\u06ff]+( [\u0600-\u06ff]+)*/g, "\u2067$&\u2069")}\u2069`;
    // Among words a currency isn't left at the end of a line, away from its amount.
    return text.replace(FIGURE, (all, first, figure) => `${first}\u2066${text.trim() === figure ? figure : figure.replace(/ /g, "\u00a0")}\u2069`);
  };

  /* ── The page ── */
  const SKIP = "script,style,textarea,noscript,code,pre,[translate=no]", ATTRIBUTES = ["placeholder", "title", "aria-label", "alt"];
  const before = new WeakMap();   // text node → { english, said }

  function text(node) {
    const english = node.data, box = node.parentElement;
    if (!/\S/.test(english) || before.get(node)?.said === english || !box || box.closest(SKIP)) return;
    if (box.localName === "option" && (!box.hasAttribute("value") || box.dataset.own)) {   // its text is what is sent
      box.value = tidy(english).replace(/’/g, "'"); box.dataset.own = "1";
    }
    let now = say(english);
    if (now !== english) now = english.match(/^\s*/)[0] + now + english.match(/\s*$/)[0];
    else if (rtl && /^\s*[→←]\s*$/.test(english)) now = english.replace(/[→←]/, (c) => c === "→" ? "←" : "→");
    now = inOrder(now);
    if (rtl && box.namespaceURI.endsWith("svg") && /[\u0600-\u06ff]/.test(now)) now = `\u2067${now}\u2069`;   // a drawing runs from the left, its words don't
    before.set(node, { english, said: now });
    if (now !== english) node.data = now;
  }
  function attributes(el, names = ATTRIBUTES) {
    if (el.closest("[translate=no]")) return;
    for (const name of names) {
      const english = el.getAttribute(name);
      if (!english || el.getAttribute(`data-said-${name}`) === english) continue;
      const now = say(english);
      if (now === english) continue;
      el.setAttribute(`data-said-${name}`, now);
      el.setAttribute(name, now);
    }
  }
  function sweep(node) {
    if (node.nodeType === 3) return text(node);
    if (node.nodeType !== 1) return;
    const walk = document.createTreeWalker(node, NodeFilter.SHOW_TEXT);
    while (walk.nextNode()) text(walk.currentNode);
    attributes(node);
    node.querySelectorAll("[placeholder],[title],[aria-label],[alt]").forEach((el) => attributes(el));
  }

  // While the page is still coming in, its last text may be half a sentence: it waits for the rest.
  let waiting = null;
  function last() {
    let node = document.body || document.head;
    while (node?.lastChild) node = node.lastChild;
    return node?.nodeType === 3 ? node : null;
  }
  const whole = () => { const node = waiting; waiting = null; if (node?.isConnected) text(node); };
  new MutationObserver((list) => {
    const open = document.readyState === "loading" ? last() : null;
    if (waiting !== open) whole();
    const each = (node) => {
      if (node === open) { waiting = node; return; }
      if (open && node.nodeType === 1 && node.contains(open)) { attributes(node); node.childNodes.forEach(each); return; }
      sweep(node);
    };
    list.forEach((m) => {
      if (m.type === "childList") m.addedNodes.forEach((n) => n.isConnected && each(n));
      else if (m.type === "characterData") each(m.target);
      else attributes(m.target, [m.attributeName]);
    });
  }).observe(root, { childList: true, subtree: true, characterData: true, attributes: true, attributeFilter: ATTRIBUTES });
  document.addEventListener("DOMContentLoaded", whole);

  // For the few scripts that read a text back from the page: what it was in English.
  const english = (el) => {
    if (!el) return "";
    const walk = document.createTreeWalker(el, NodeFilter.SHOW_TEXT), out = [];
    while (walk.nextNode()) { const b = before.get(walk.currentNode); out.push(b?.said === walk.currentNode.data ? b.english : walk.currentNode.data); }
    return out.join("");
  };
  window.Language = { code, say, english };
})();
