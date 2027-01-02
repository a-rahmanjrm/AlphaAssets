/* What the Debts page works out without the server: who a new entry is most likely with, and the
   report someone is sent. Plain functions, without the page: the app has the same ones in
   native/android/core/.../DebtReport.kt, and tests/debt_reports.json tests both. */
const DebtReport = (() => {
  const MONTHS = "January February March April May June July August September October November December".split(" ");
  const MOST = 40;            // entries of one kind that are written out; the older ones are one line
  const cents = (n) => Math.round(parseFloat(n) * 100);
  const signed = (e) => (e.txn_type === "Gave" ? 1 : -1) * cents(e.amount);
  const day = (e) => String(e.txn_date || "").slice(0, 10);
  const total = (entries) => entries.reduce((sum, e) => sum + cents(e.amount), 0);

  /* The three people a new entry is most likely with: first those it would pay back, who owes the most
     first, then whoever there was money with last. The chosen one is always among them. */
  function likely(people, gave, chosen = null) {
    const pays = (p) => gave ? cents(p.balance) < 0 : cents(p.balance) > 0, size = (p) => Math.abs(cents(p.balance));
    const name = (a, b) => a.full_name < b.full_name ? -1 : 1;
    const row = people.filter(p => !p.is_archived || p === chosen)
      .sort((a, b) => pays(b) - pays(a) || (pays(a) ? size(b) - size(a) : (b.last_day || "").localeCompare(a.last_day || "") || size(b) - size(a)) || name(a, b)).slice(0, 3);
    return !chosen || row.includes(chosen) ? row : [chosen, ...row.slice(0, 2)];
  }

  // The entries since nothing was open between the two, the oldest first. When nothing is open now: those of the account they closed last.
  function account(entries) {
    const all = [...entries].sort((a, b) => day(a).localeCompare(day(b)) || a.id - b.id);
    let sum = 0, from = 0;
    all.forEach((e, i) => { sum += signed(e); if (!sum && i < all.length - 1) from = i + 1; });
    return all.slice(from);
  }

  // [day, cents] of what is still to be paid back. What came back is taken off the nearest day first, as on the server.
  function dues(entries, left) {
    const open = entries.filter(e => (signed(e) > 0) === (left > 0)).sort((a, b) => (a.due_date || "9999").localeCompare(b.due_date || "9999") || day(a).localeCompare(day(b)) || a.id - b.id);
    const days = new Map();
    let paid = total(open) - Math.abs(left);
    for (const e of open) {
      const off = Math.min(paid, cents(e.amount)), rest = cents(e.amount) - off;
      paid -= off;
      if (rest && e.due_date) days.set(e.due_date, (days.get(e.due_date) || 0) + rest);
    }
    return [...days];
  }

  // Abd, Abu and Um are half a name.
  function firstName(name) {
    const [first, second] = name.trim().split(/\s+/);
    return second && /^(abd|abdel|abdul|abo|abu|um|umm|عبد|أبو|ابو|أم|ام)$/i.test(first) ? `${first} ${second}` : first;
  }

  /* The message itself, for WhatsApp (*…* is bold there). say: a sentence in the language of the page; money: an amount. */
  function text(name, entries, today, say, money) {
    const all = account(entries);
    if (!all.length) return "";
    let left = 0, above = false, below = false;
    for (const e of all) { left += signed(e); above ||= left > 0; below ||= left < 0; }
    const theyOwe = left ? left > 0 : signed(all[0]) > 0, turned = above && below;      // turned: each owed the other at some time, so nothing in it is just paid back
    const sum = (n) => `*${money(n / 100)}*`;
    const long = (iso) => `${+iso.slice(8, 10)} ${MONTHS[iso.slice(5, 7) - 1]} ${iso.slice(0, 4)}`, short = (iso) => long(iso).replace(/[a-z]+/i, (m) => m.slice(0, 3));

    function part(gave) {
      const those = all.filter(e => (signed(e) > 0) === gave), back = gave !== theyOwe && !turned;
      if (!those.length) return "";
      const older = those.length > MOST ? those.slice(0, 1 - MOST) : [];
      const title = gave ? (back ? "I paid back" : "You got from me") : back ? "You paid back" : "I got from you";
      return [`${back ? "✅" : "💸"} *${say(title)}*`,
        older.length ? `• ${say(`Up to ${short(day(older.at(-1)))}`)} (${older.length}): ${sum(total(older))}` : "",
        ...those.slice(older.length).map(e => {
          const what = (e.description || "").replace(/\s*\(SMS\)$/, "").replace(/\s+/g, " ").trim();
          return `• ${day(e) ? `${say(short(day(e)))}: ` : ""}${sum(cents(e.amount))}${what ? `\n  ${what}` : ""}`;
        }),
        those.length > 1 ? `${say("Total")}: ${sum(total(those))}` : ""].filter(Boolean).join("\n");
    }

    const days = left ? dues(all, left) : [], whole = days.length === 1 && days[0][1] === Math.abs(left);
    return [
      `🧾 *${say(`Our account, ${long(today)}`)}*\n${say(`Hi ${firstName(name)}`)} 👋`,
      part(theyOwe), part(!theyOwe),
      [left ? `💰 *${say(theyOwe ? "Left" : "Left for me to pay")}: ${money(Math.abs(left) / 100)}*` : `🎉 *${say("All paid, nothing is left")}*`,
        ...days.map(([due, rest]) => `📅 ${say(`${due < today ? "It was due on" : "By"} ${long(due)}`)}${whole ? "" : `: ${sum(rest)}`}`)].join("\n"),
      `${say("Thank you")} 🙏`,
    ].filter(Boolean).join("\n\n");
  }

  return { likely, text, firstName };
})();
