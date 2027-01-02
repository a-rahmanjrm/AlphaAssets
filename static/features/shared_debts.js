/* Debts two people keep together: questions from the other person, asking them, the day to pay
   back and a reminder by WhatsApp. For debts.html, which has _people, personOf(), loadPeople() and
   openPerson(). Server side: features/shared_debts.py. */
const say = (text) => window.Language ? Language.say(text) : text;      // for words that leave the page

// Phones that can hand over one chosen contact (Chrome on Android). The page sees only that one.
const CAN_PICK = "contacts" in navigator && "ContactsManager" in window;

async function pickContact() {
  try {
    const [c] = await navigator.contacts.select(["name", "tel"], { multiple: false });
    return c ? { name: (c.name?.[0] || "").trim(), phone: (c.tel?.[0] || "").trim() } : null;
  } catch { return null; }
}

// ─── Questions from others ───────────────────────────────────────────────────
let _asks = [];

async function loadAsks() {
  _asks = (await call("/api/debts/asks"))?.asks || [];
  $("asks").innerHTML = _asks.length ? `<h2 class="section-title">Waiting for your answer</h2>` + _asks.map(askCard).join("") : "";
  _asks.forEach(syncAsk);
}

function askCard(a) {
  const own = a.has_row ? "Delete mine too" : "OK";
  const buttons = a.workspace && !a.workspace.open ? [["open", "Open that database", "primary"]] : {
    new: [["no", "No", "secondary"], ["yes", "Yes, that's right", "primary"]],
    declined: a.has_row ? [["no", "Keep mine", "secondary"], ["yes", own, "danger"]] : [["yes", own, "secondary"]],
    delete: a.has_row ? [["no", "Keep mine", "secondary"], ["yes", own, "danger"]] : [["yes", own, "secondary"]],
    due: [["no", "Keep my day", "secondary"], ["yes", "Use that day", "primary"]],
    due_no: [["yes", "OK", "secondary"]],
  }[a.ask];
  return `<div class="card sd-ask" data-ask="${a.id}">
    <div class="sd-from"><b translate="no">${esc(a.from)}</b>${a.phone ? `<span translate="no" dir="ltr">${esc(a.phone)}</span>` : ""}</div>
    <p>${esc(a.text)}</p>
    <div class="small muted"><span>${esc(a.detail)}</span>${a.description ? ` · <span translate="no">${esc(a.description)}</span>` : ""}</div>
    ${a.workspace && !a.workspace.open ? `<div class="small muted">It belongs to your database <strong translate="no">${esc(a.workspace.name)}</strong>.</div>` : ""}
    ${a.ask === "new" && !(a.workspace && !a.workspace.open) ? askFields(a) : ""}
    <div class="sd-acts">${buttons.map(([act, label, look]) => `<button type="button" class="btn btn-${look}" data-answer="${act}">${label}</button>`).join("")}</div>
    ${a.first ? `<button type="button" class="link-btn" data-answer="block">No, and no more questions from them</button>` : ""}
  </div>`;
}

// Who it is in this list, what it is in this money, and whether it is written here already.
function askFields(a) {
  const who = a.person?.sure ? `<div class="small muted">In your list: <strong translate="no">${esc(a.person.full_name)}</strong></div>` : `
    <div class="form-group"><label for="askWho${a.id}">Who is it in your list?</label>
      <select id="askWho${a.id}" data-who>
        <option value="">Someone new</option>
        ${_people.map(p => `<option translate="no" value="${esc(p.uid)}" ${a.person?.uid === p.uid ? "selected" : ""}>${esc(p.full_name)}</option>`).join("")}
      </select></div>`;
  return who + (a.own_amount ? `<div class="form-group"><label for="askAmt${a.id}">How much is that in ${esc(a.my_currency)}?</label>
      <input type="number" id="askAmt${a.id}" data-amount min="0.01" step="0.01" placeholder="0.00"></div>` : "")
    + `<label class="check-row" data-have hidden style="margin:10px 0 0"><input type="checkbox" ${a.there ? "checked" : ""}> <span>It's in my list already, don't add it again</span></label>`;
}

// "It's in my list already" makes sense only for someone there is something with.
function syncAsk(a) {
  const card = document.querySelector(`[data-ask="${a.id}"]`), have = card.querySelector("[data-have]");
  if (!have) return;
  const uid = a.person?.sure ? a.person.uid : card.querySelector("[data-who]").value;
  const open = Math.abs(parseFloat(personOf(uid)?.balance || 0)) > 0.005;
  have.hidden = !(open || a.there);
  if (have.hidden) have.querySelector("input").checked = false;
}

$("asks").addEventListener("change", (e) => {
  if (e.target.matches("[data-who]")) syncAsk(_asks.find(a => a.id === Number(e.target.closest("[data-ask]").dataset.ask)));
});

$("asks").addEventListener("click", async (e) => {
  const button = e.target.closest("[data-answer]");
  if (!button) return;
  const card = button.closest("[data-ask]"), a = _asks.find(x => x.id === Number(card.dataset.ask)), act = button.dataset.answer;
  if (act === "open") {
    if (await call(`/api/workspaces/${a.workspace.id}/switch`, "POST")) location.reload();
    return;
  }
  const body = { yes: act === "yes" };
  if (a.ask === "new" && body.yes) {
    body.uid = a.person?.sure ? a.person.uid : card.querySelector("[data-who]").value;
    body.have = card.querySelector("[data-have] input").checked;
    if (a.own_amount) {
      body.amount = parseFloat(card.querySelector("[data-amount]").value);
      if (!(body.amount > 0)) { toast("Enter the amount", true); return; }
    }
  } else if (act === "block") {
    if (!await confirmAction("No more questions from them?\nThey are told no to everything that waits. You can change this on your Account page.", { confirmText: "Yes, block them", danger: true })) return;
    body.block = true;
  } else if (a.ask === "new" && !await confirmAction("Say no?\nThey are told. Nothing is added to your list.", { confirmText: "Yes, say no" })) return;
  button.disabled = true;
  const r = await call(`/api/debts/asks/${a.id}`, "POST", body);
  if (r) toast(r.full_name ? `Added. ${r.full_name}: ${balanceText(r.balance)}` : "Saved");
  loadPeople();
});

// ─── Asking someone ──────────────────────────────────────────────────────────
async function connect(uid, username) {
  const p = personOf(uid), open = Math.abs(parseFloat(p.balance));
  const what = open > 0.005 ? `They are asked to confirm ${egp(open)}. ` : "";
  if (!await confirmAction(`Keep this debt together with ${username}?\n${what}They see your username, and the amount, day and note of what you write here from now on. It counts for them only after they say yes.`, { confirmText: "Yes, ask them", cancelText: "Not now" })) return false;
  const r = await call(`/api/persons/${encodeURIComponent(uid)}/connect`, "POST", { who: username });
  if (r) toast(r.asked ? "They are asked to confirm it" : "Connected");
  return Boolean(r);
}

async function findAndConnect(uid) {
  const p = personOf(uid);
  const who = await askText({ title: "Are they here too?", text: "Type their username or phone number.", value: p.phone_shown || "", placeholder: "+20 10 1234 5678", maxLength: 64, confirmText: "Find" });
  if (!who || !who.trim()) return false;
  const r = await call("/api/people/find", "POST", { who: who.trim() });
  if (!r) return false;
  if (!r.found) {
    await confirmAction("Nobody found\nThey may not have an account here, their number may not be confirmed yet, or they don't want to be found. Their username may work.", { confirmText: "OK", cancelText: "Close" });
    return false;
  }
  return connect(uid, r.found.username);
}

// ─── What the sheet of one person says about the other side ──────────────────
const SHARED_TAGS = { waiting: "Waiting for them", agreed: "Confirmed", declined: "They said no", closed: "Only in your list" };

function sharedBox(p, shared) {
  const links = [
    `<button type="button" class="link-btn" data-do="edit">Name and number</button>`,
    p.phone && parseFloat(p.balance) > 0.005 ? `<a class="link-btn" target="_blank" rel="noopener noreferrer" href="${esc(reminder(p))}">Remind by WhatsApp</a>` : "",
    shared ? `<button type="button" class="link-btn" data-do="disconnect">Disconnect</button>` : "",
  ].join("");
  const line = (text) => `<p>${text}</p>`;
  const signed = (n) => n > 0 ? `they owe you ${egp(n)}` : n < 0 ? `you owe them ${egp(-n)}` : "nothing is open";
  const box = shared ? `
    <p>Kept together with <strong translate="no">${esc(shared.username)}</strong>${shared.phone ? ` · <span translate="no" dir="ltr">${esc(shared.phone)}</span>` : ""}</p>
    ${line(`You both agree: ${signed(shared.agreed)}`)}
    ${shared.waiting ? line(`Waiting for their answer: ${egp(Math.abs(shared.waiting))}`) : ""}
    ${Math.abs(shared.rest) > 0.005 ? line(`They weren't asked about ${egp(Math.abs(shared.rest))}`) + `<button type="button" class="btn btn-secondary btn-sm" data-do="ask">Ask about it</button>` : ""}` : `
    <p>If they are here too, you can both keep this debt: each of you confirms what the other writes.</p>
    <button type="button" class="btn btn-secondary btn-sm" data-do="connect">Ask them to confirm</button>`;
  const report = p.last_day ? `<button type="button" class="btn btn-secondary btn-full" data-do="report">Send the debt report</button>` : "";
  return `${report}<div class="sd-box">${box}</div><div class="sd-links">${links}</div>`;
}

function reminder(p) {
  const words = [`Hello, a friendly reminder: ${egp(p.balance)} is still open between us.`, p.next_due ? `We said ${dueDay(p.next_due.day)}.` : ""];
  return `https://wa.me/${p.phone.replace("+", "")}?text=${encodeURIComponent(words.filter(Boolean).map(say).join(" "))}`;
}

// The message they would get. It leaves the page only when the person sends it in WhatsApp.
async function openReport(uid) {
  const data = await call(`/api/persons/${encodeURIComponent(uid)}/transactions`);
  if (!data) return;
  const p = personOf(uid), root = document.documentElement;
  // The app's own words for a repayment are in its language; what someone wrote stays as it is.
  const entries = data.transactions.map(t => ["Debt settled", "Partial debt payment"].includes(t.description) ? { ...t, description: say(t.description) } : t);
  const text = DebtReport.text(p.full_name, entries, localToday(), say, (n) => root.lang === "ar" && CUR === "EGP" ? `${fmtAmount(n)} ج.م` : egp(n));
  $("reportTitle").textContent = `Debt report for ${DebtReport.firstName(p.full_name)}`;
  $("reportAbout").textContent = "This is the message they get. You can still change it in WhatsApp." + (p.phone ? "" : " There is no phone number here, so WhatsApp asks who it goes to.");
  $("reportText").innerHTML = esc(text).replace(/\*([^*\n]+)\*/g, "<b>$1</b>");
  $("reportSend").href = `https://wa.me/${p.phone.replace("+", "")}?text=${encodeURIComponent(text)}`;
  $("reportCopy").onclick = () => copyText(text);
  openModal("reportModal");
}
$("reportSend").addEventListener("click", () => closeModal("reportModal"));

const dueDay = (iso) => shortDay(iso) + (iso.slice(0, 4) !== localToday().slice(0, 4) ? ` ${iso.slice(0, 4)}` : "");

async function personAction(uid, what) {
  const url = `/api/persons/${encodeURIComponent(uid)}`, p = personOf(uid);
  if (what === "connect") return findAndConnect(uid);
  if (what === "report") { openReport(uid); return false; }
  if (what === "ask") {
    const r = await call(`${url}/ask`, "POST");
    if (r) toast("They are asked to confirm it");
    return Boolean(r);
  }
  if (what === "disconnect") {
    if (!await confirmAction("Stop keeping it together?\nBoth of you keep your own list as it is now. What waits for an answer is taken back.", { confirmText: "Disconnect", danger: true })) return false;
    return Boolean(await call(`${url}/connect`, "DELETE"));
  }
  $("editName").value = p.full_name;
  $("editPhone").value = p.phone_shown || "";
  $("editPersonModal").dataset.uid = uid;
  openModal("editPersonModal");
  return false;
}

$("savePerson").addEventListener("click", async () => {
  const uid = $("editPersonModal").dataset.uid;
  if (!await call(`/api/persons/${encodeURIComponent(uid)}`, "PUT", { full_name: $("editName").value.trim(), phone: $("editPhone").value.trim() })) return;
  closeModal("editPersonModal");
  toast("Saved");
  await loadPeople();
  openPerson(uid);
});

// ─── The day to pay it back ──────────────────────────────────────────────────
function openDue(row, uid) {
  $("dueDay").value = row.due_date || "";
  $("dueDay").min = String(row.txn_date).slice(0, 10);
  $("dueModal").dataset.row = row.id;
  $("dueModal").dataset.uid = uid;
  $("dueNone").hidden = !row.due_date;
  openModal("dueModal");
}

async function saveDue(day) {
  const { row, uid } = $("dueModal").dataset;
  const r = await call(`/api/debt-transaction/${row}/due`, "PUT", { due: day });
  if (!r) return;
  closeModal("dueModal");
  toast(day ? "You are reminded that morning" : "Saved");
  await loadPeople();
  openPerson(uid);
}

$("saveDue").addEventListener("click", () => {
  if (!$("dueDay").value) { toast("Choose a day", true); return; }
  saveDue($("dueDay").value);
});
$("dueNone").addEventListener("click", () => saveDue(""));

// ─── From the contacts of the phone ──────────────────────────────────────────
document.querySelectorAll("[data-contacts]").forEach((button) => {
  button.hidden = !CAN_PICK;
  button.addEventListener("click", async () => {
    const c = await pickContact();
    if (!c) return;
    if (button.dataset.contacts === "edit") { $("editPhone").value = c.phone; return; }
    $("txnPerson").value = c.name;
    pickTyped();
    $("txnPhone").value = c.phone;
  });
});
