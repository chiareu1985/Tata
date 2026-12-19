"use strict";

const COLORS = { vocals: "#6ea8fe", drums: "#ff8fab", bass: "#ffd166", other: "#36d399", instrumental: "#8b7bff" };

const $ = (s) => document.querySelector(s);
const drop = $("#drop"), fileInput = $("#file"), go = $("#go"), engineSel = $("#engine");
const statusBox = $("#status"), barFill = $("#bar-fill"), statusMsg = $("#status-msg");
const statusFile = $("#status-file"), statusEngine = $("#status-engine");
const resultBox = $("#result"), stemsBox = $("#stems"), errorBox = $("#error");
const zipLink = $("#zip"), playAllBtn = $("#playall"), badge = $("#engine-badge");

let selected = null;
let players = {}; // name -> <audio>
let poll = null;

// ---- engine availability badge ----
fetch("/api/health").then(r => r.json()).then(h => {
  if (h.ai_available) { badge.textContent = "AI engine ready"; badge.className = "badge ok"; }
  else { badge.textContent = "DSP engine ready"; badge.className = "badge warn";
    badge.title = h.ai_message || "Demucs not available — using built-in DSP"; }
}).catch(() => { badge.textContent = "engine: unknown"; });

// ---- file selection ----
$("#browse").addEventListener("click", (e) => { e.stopPropagation(); fileInput.click(); });
drop.addEventListener("click", () => fileInput.click());
fileInput.addEventListener("change", () => setFile(fileInput.files[0]));
["dragenter", "dragover"].forEach(ev =>
  drop.addEventListener(ev, (e) => { e.preventDefault(); drop.classList.add("drag"); }));
["dragleave", "drop"].forEach(ev =>
  drop.addEventListener(ev, (e) => { e.preventDefault(); drop.classList.remove("drag"); }));
drop.addEventListener("drop", (e) => { if (e.dataTransfer.files[0]) setFile(e.dataTransfer.files[0]); });

function setFile(f) {
  if (!f) return;
  selected = f;
  $(".drop-title").textContent = f.name;
  $(".drop-sub").innerHTML = `${(f.size / 1e6).toFixed(1)} MB · ready to separate`;
  go.disabled = false;
}

// ---- run ----
go.addEventListener("click", async () => {
  if (!selected) return;
  hide(errorBox); hide(resultBox); stopAll();
  stemsBox.innerHTML = ""; players = {};
  go.disabled = true;

  const fd = new FormData();
  fd.append("file", selected);
  fd.append("engine", engineSel.value);
  fd.append("mode", document.querySelector("#mode").value);
  fd.append("fmt", document.querySelector("#format").value);

  show(statusBox);
  statusFile.textContent = selected.name;
  statusEngine.textContent = "starting…";
  setBar(0.02, "Uploading");

  let res;
  try {
    res = await fetch("/api/jobs", { method: "POST", body: fd });
  } catch (e) { return fail("Network error while uploading."); }
  if (!res.ok) { return fail((await safeMsg(res))); }

  const { id } = await res.json();
  poll = setInterval(() => checkJob(id), 800);
});

async function checkJob(id) {
  let res;
  try { res = await fetch(`/api/jobs/${id}`); } catch { return; }
  if (!res.ok) return;
  const j = await res.json();
  statusEngine.textContent = (j.engine_used || j.engine_requested) + " engine";
  setBar(j.progress, j.message);

  if (j.status === "done") {
    clearInterval(poll);
    renderStems(id, j);
  } else if (j.status === "error") {
    clearInterval(poll);
    fail(j.error || "Separation failed.");
  }
}

function renderStems(id, j) {
  hide(statusBox); show(resultBox);
  go.disabled = false;
  zipLink.href = `/api/jobs/${id}/zip`;

  j.stems.forEach((name) => {
    const url = `/api/jobs/${id}/stems/${name}`;
    const el = document.createElement("div");
    el.className = "stem";
    el.innerHTML = `
      <div class="stem-top">
        <span class="stem-dot" style="background:${COLORS[name] || '#888'}"></span>
        <span class="stem-name">${name}</span>
        <div class="controls-row">
          <input class="vol" type="range" min="0" max="1" step="0.01" value="1" title="volume" />
          <button class="mini mute">Mute</button>
          <button class="mini solo">Solo</button>
          <a class="mini" href="${url}" download>⬇</a>
        </div>
      </div>
      <audio controls preload="none" src="${url}"></audio>`;
    stemsBox.appendChild(el);

    const au = el.querySelector("audio");
    players[name] = au;
    el.querySelector(".vol").addEventListener("input", (e) => { au.volume = +e.target.value; });
    el.querySelector(".mute").addEventListener("click", (e) => {
      au.muted = !au.muted; e.target.classList.toggle("active", au.muted);
    });
    el.querySelector(".solo").addEventListener("click", (e) => {
      const on = !e.target.classList.contains("active");
      document.querySelectorAll(".solo").forEach(b => b.classList.remove("active"));
      Object.values(players).forEach(p => p.muted = on);
      if (on) { au.muted = false; e.target.classList.add("active"); }
      document.querySelectorAll(".mute").forEach(b => b.classList.remove("active"));
    });
  });
}

playAllBtn.addEventListener("click", () => {
  const list = Object.values(players);
  const anyPlaying = list.some(p => !p.paused);
  if (anyPlaying) { stopAll(); playAllBtn.textContent = "▶ Play all"; return; }
  list.forEach(p => { p.currentTime = 0; p.play().catch(() => {}); });
  playAllBtn.textContent = "⏸ Stop all";
});

function stopAll() { Object.values(players).forEach(p => { p.pause(); }); }

// ---- helpers ----
function setBar(frac, msg) { barFill.style.width = Math.round((frac || 0) * 100) + "%"; if (msg) statusMsg.textContent = msg; }
function fail(m) { if (poll) clearInterval(poll); hide(statusBox); go.disabled = false; errorBox.textContent = m; show(errorBox); }
function show(el) { el.classList.remove("hidden"); }
function hide(el) { el.classList.add("hidden"); }
async function safeMsg(res) { try { const j = await res.json(); return j.detail || ("Error " + res.status); } catch { return "Error " + res.status; } }
