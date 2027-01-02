/* Faces for people and brand icons for bills. The drawings are in /static/shared/, which the Android app reads too.
   await Looks.ready() before drawing a list; then Looks.face(person) and Looks.mark(item, its category's icon) give the HTML. */
const Looks = (() => {
  const VERSION = "20270102-b", INK = "#1F1815";
  let faces = null, brands = [], going = null;
  const load = (name) => fetch(`/static/shared/${name}.json?v=${VERSION}`).then(r => r.ok ? r.json() : null).catch(() => null);
  const ready = () => going ??= Promise.all([load("faces"), load("brands")]).then(([f, b]) => { faces = f; brands = b?.brands || []; });

  // ── faces ──
  const initials = (name) => {
    const words = String(name).trim().split(/\s+/).map(w => w.replace(/^[^\p{L}\p{N}]+/u, "")).filter(Boolean);
    const letters = [words[0], words.length > 1 ? words.at(-1) : ""].filter(Boolean).map(w => [...w][0].toUpperCase());
    return letters.every(l => l < "\u0250") ? letters.join("") : letters[0];
  };
  const read = (face) => /^d:(\d)-(\d)-(\d)-(\d)-(\d)-(\d)$/.exec(face || "")?.slice(1).map(Number);

  function drawn([skin, hair, color, beard, glasses, clothes]) {
    const f = faces, style = f.hair[hair], chin = f.beard[beard], tone = f.skin[skin];
    const tint = (style.scarf ? f.scarf : f.color)[color];
    const layers = [[style.back, tint], [f.body, f.clothes[clothes]], [f.neck, tone], [f.neck, "#00000022"], [style.scarf ? "" : f.ears, tone], [f.head, tone],
      [chin.front, style.scarf ? f.color[0] : tint], [f.eyes, INK], [f.mouth, chin.light ? "#FFF2EA" : "#7B2F2A"], [style.front, tint], [glasses ? f.glasses : "", "#26303D"]];
    return `<svg viewBox="0 0 48 48" aria-hidden="true">${layers.filter(l => l[0]).map(([d, fill]) => `<path d="${d}" fill="${fill}"/>`).join("")}</svg>`;
  }

  /** The square next to a name: the face, or the letters it starts with. */
  function face(person, size = 40) {
    const how = read(person.face), name = person.full_name || person.name || "";
    const inside = how && faces ? drawn(how) : String(person.face || "").startsWith("data:image/") ? `<img src="${esc(person.face)}" alt="">` : `<b translate="no">${esc(initials(name) || "")}</b>`;
    return `<span class="look-face" style="--look:${size}px" aria-hidden="true">${inside}</span>`;
  }

  // ── brands ──
  /** As the names in brands.json are written: small letters, one form of each Arabic letter, single spaces. */
  const plain = (text) => String(text).toLowerCase().normalize("NFKD").replace(/[\u0300-\u036f\u064b-\u0652\u0670\u0640\u0653-\u0655]/g, "")
    .replace(/[أإآٱ]/g, "ا").replace(/ى/g, "ي").replace(/ة/g, "ه").replace(/[^\p{L}\p{N}]+/gu, " ").trim();
  let index = null;
  function found(name) {
    // A name that starts with "=" has to be all that is written: "we" is a company, "what we eat" isn't.
    index ??= brands.flatMap(b => b.names.map(n => [` ${plain(n)} `, b, n[0] === "="])).sort((a, b) => b[0].length - a[0].length);
    const text = ` ${plain(name)} `;
    return index.find(([n, , whole]) => whole ? text === n : text.includes(n))?.[1] || null;
  }
  /** What the person chose, else what the name says. */
  const brandOf = (item) => item.icon === "none" ? null : brands.find(b => b.key === item.icon) || found(item.description || item.name || "");

  const light = (hex) => {
    const [r, g, b] = [1, 3, 5].map(i => parseInt(hex.slice(i, i + 2), 16) / 255).map(v => v <= .03928 ? v / 12.92 : ((v + .055) / 1.055) ** 2.4);
    return 1.05 / (.2126 * r + .7152 * g + .0722 * b + .05) < 2.4;
  };
  /** The mark of a brand: its shape, or the app's own icon. *other* stands in when that one isn't on this server. */
  const tile = (b, other = "") => b.store ? `<span class="look-brand look-app" title="${esc(b.name)}"><img src="/static/shared/apps/${b.key}.webp?v=${VERSION}" alt="" loading="lazy" decoding="async"><template><span class="cat-chip">${other}</span></template></span>` : `<span class="look-brand" style="background:${b.color};color:${light(b.color) ? "#111" : "#fff"}" title="${esc(b.name)}"><svg viewBox="0 0 24 24" aria-hidden="true"><path d="${b.path}"/></svg></span>`;
  /** A bill's icon: its brand's, or *other*, the HTML of its category's. */
  const mark = (item, other) => { const b = brandOf(item); return b ? tile(b, other) : `<span class="cat-chip">${other}</span>`; };
  document.addEventListener("error", (e) => {
    const at = e.target.closest?.(".look-app"), instead = at?.querySelector("template");
    if (instead) at.replaceWith(instead.content);
  }, true);

  // ── choosing ──
  function sheet(id, html) {
    document.getElementById(id)?.remove();
    document.body.insertAdjacentHTML("beforeend", `<div class="modal-overlay" id="${id}"><div class="modal"><button class="modal-close" type="button" aria-label="Close" data-close>✕</button>${html}</div></div>`);
    const box = document.getElementById(id);
    box.addEventListener("click", (e) => { if (e.target.closest("[data-close]")) closeModal(id); });
    requestAnimationFrame(() => openModal(id));
    return box;
  }

  /** A picture as a square of 160 px, small enough to be kept with the person. */
  async function shrink(file) {
    const url = URL.createObjectURL(file);
    try {
      const img = new Image();
      await new Promise((ok, no) => { img.onload = ok; img.onerror = no; img.src = url; });
      for (const size of [160, 128, 96]) {
        const c = Object.assign(document.createElement("canvas"), { width: size, height: size }), g = c.getContext("2d");
        const side = Math.min(img.naturalWidth, img.naturalHeight);
        g.drawImage(img, (img.naturalWidth - side) / 2, (img.naturalHeight - side) / 2, side, side, 0, 0, size, size);
        const clear = g.getImageData(0, 0, size, size).data.some((v, i) => i % 4 === 3 && v < 250);      // a sticker
        const made = [c.toDataURL("image/webp", .85), clear ? c.toDataURL("image/png") : c.toDataURL("image/jpeg", .85)]
          .filter(u => u.length < 46000 && (!clear || !u.startsWith("data:image/jpeg")));
        if (made.length) return made.sort((a, b) => a.length - b.length)[0];
      }
    } catch { /* not a picture */ } finally { URL.revokeObjectURL(url); }
    return null;
  }

  /** Draw a face, add a picture or take it away. Calls *done* once it is saved. */
  async function editFace(person, done) {
    await ready();
    if (!faces) { toast("No connection", true); return; }
    const dice = (n) => Math.floor(Math.random() * n);
    const most = [faces.skin.length, faces.hair.length, faces.color.length, faces.beard.length, 2, faces.clothes.length];
    let parts = read(person.face) || [1, 1, 0, 0, 0, 0], picture = String(person.face || "").startsWith("data:") ? person.face : "";
    const box = sheet("faceModal", `<div class="modal-title">Face</div><p class="small muted"><bdi>${esc(person.full_name)}</bdi></p>
      <div class="look-top"><span id="faceNow"></span><div>
        <button class="btn btn-secondary btn-sm" type="button" data-do="dice">Surprise me</button>
        <label class="btn btn-secondary btn-sm">Use a picture<input type="file" accept="image/*" id="facePicture" hidden></label>
        ${person.face ? `<button class="btn btn-secondary btn-sm" type="button" data-do="none">No face</button>` : ""}</div></div>
      <p class="small muted">A photo, or a Memoji or sticker saved as a picture. You can also paste one here.</p>
      <div id="faceParts"></div>
      <button class="btn btn-primary btn-full" type="button" data-do="save" style="margin-top:12px">Save</button>`);
    const show = () => {
      box.querySelector("#faceNow").innerHTML = face({ ...person, face: picture || `d:${parts.join("-")}` }, 96);
      const on = (i, n) => `aria-pressed="${!picture && parts[i] === n}" data-part="${i}" data-n="${n}"`;
      const small = (i, n) => drawn(parts.map((v, k) => k === i ? n : v));
      const look = (i, title, names) => `<div class="field-label">${title}</div><div class="look-row">${names.map((n, k) => `<button type="button" class="look-pick" aria-label="${esc(n)}" ${on(i, k)}>${small(i, k)}</button>`).join("")}</div>`;
      const dots = (i, title, colors) => `<div class="field-label">${title}</div><div class="look-row">${colors.map((c, k) => `<button type="button" class="look-dot" aria-label="${title} ${k + 1}" style="background:${c}" ${on(i, k)}></button>`).join("")}</div>`;
      const scarf = faces.hair[parts[1]].scarf;
      box.querySelector("#faceParts").innerHTML = look(1, "Hair", faces.hair.map(h => h.name)) + dots(2, scarf ? "Headscarf color" : "Hair color", scarf ? faces.scarf : faces.color)
        + dots(0, "Skin", faces.skin) + look(3, "Beard", faces.beard.map(b => b.name)) + look(4, "Glasses", ["None", "Glasses"]) + dots(5, "Clothes", faces.clothes);
    };
    const take = async (file) => {
      if (!file) return;
      const made = await shrink(file);
      if (!made) { toast("This picture can't be used. Choose a smaller one", true); return; }
      picture = made; show();
    };
    const save = async (value) => {
      if (!await call(`/api/persons/${encodeURIComponent(person.uid)}`, "PUT", { face: value })) return;
      closeModal("faceModal"); toast("Saved"); done();
    };
    box.addEventListener("click", (e) => {
      const part = e.target.closest("[data-part]"), act = e.target.closest("[data-do]")?.dataset.do;
      if (part) { picture = ""; parts[+part.dataset.part] = +part.dataset.n; show(); box.querySelector(`[data-part="${part.dataset.part}"][data-n="${part.dataset.n}"]`).focus(); }
      if (act === "dice") { picture = ""; parts = most.map(dice); show(); }
      if (act === "none") save("");
      if (act === "save") save(picture || `d:${parts.join("-")}`);
    });
    box.querySelector("#facePicture").addEventListener("change", (e) => { take(e.target.files[0]); e.target.value = ""; });
    const paste = (e) => { if (box.classList.contains("open")) take([...(e.clipboardData?.files || [])].find(f => f.type.startsWith("image/"))); else document.removeEventListener("paste", paste); };
    document.addEventListener("paste", paste);
    show();
  }

  /** Another icon for a bill. *other*: its category's. Gives "" (by its name), "none" or a brand's key to *pick*. */
  async function pickIcon(item, other, pick) {
    await ready();
    const own = found(item.description || "");
    const box = sheet("iconModal", `<div class="modal-title">Icon</div>
      <div class="form-group"><input type="text" inputmode="search" id="iconSearch" placeholder="Search" aria-label="Search" autocomplete="off"></div><div class="look-icons" id="iconList"></div>`);
    const one = (key, html, name) => `<button type="button" data-icon="${key}" aria-pressed="${(item.icon || "") === key}">${html}<small>${name}</small></button>`;
    const show = (text) => {
      const q = plain(text);
      box.querySelector("#iconList").innerHTML = (q ? "" : (own ? one("", tile(own, other), "By its name") + one("none", `<span class="cat-chip">${other}</span>`, "Its category") : one("", `<span class="cat-chip">${other}</span>`, "Its category")))
        + brands.filter(b => !q || plain(b.name).includes(q) || b.names.some(n => plain(n).includes(q))).map(b => one(b.key, tile(b, other), `<span translate="no">${esc(b.name)}</span>`)).join("");
    };
    box.querySelector("#iconSearch").addEventListener("input", (e) => show(e.target.value));
    box.addEventListener("click", (e) => { const b = e.target.closest("[data-icon]"); if (b) { closeModal("iconModal"); pick(b.dataset.icon); } });
    show("");
  }

  return { ready, face, mark, brandOf, editFace, pickIcon };
})();
