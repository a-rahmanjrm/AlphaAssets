/* Shared by the sign-in, sign-up, account and people pages. */

document.addEventListener("click", (e) => {
  const button = e.target.closest(".pw-show");
  if (!button) return;
  const input = button.parentElement.querySelector("input");
  const show = input.type === "password";
  input.type = show ? "text" : "password";
  button.textContent = show ? "Hide" : "Show";
  button.setAttribute("aria-pressed", String(show));
});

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

function copyCodes() {
  copyText([...document.querySelectorAll("#codeList li")].map(li => li.textContent).join("\n"));
}

/* Password sheet (_password_sheet.html). Resolves to the password, or null. */
let answerPassword = null;

function askPassword(title, text, action, danger = false) {
  document.getElementById("pwSheetTitle").textContent = title;
  document.getElementById("pwSheetText").textContent = text;
  const input = document.getElementById("pwSheetInput");
  input.value = "";
  input.type = "password";
  const button = document.getElementById("pwSheetGo");
  button.textContent = action;
  button.className = `btn btn-full ${danger ? "btn-danger" : "btn-primary"}`;
  openModal("pwSheet");
  setTimeout(() => input.focus(), 50);
  return new Promise(resolve => { answerPassword = resolve; });
}

function finishPassword(value) {
  closeModal("pwSheet");
  document.getElementById("pwSheetInput").value = "";
  if (answerPassword) answerPassword(value);
  answerPassword = null;
}
