package com.denonmusic.app.lancontrol

/**
 * The browser GUI for [LanControlServer] - a single self-contained HTML document (inline CSS/JS, no
 * external requests) so the raw socket server doesn't need a second route just to serve a script file.
 * Talks to the same JSON API a script would, over `fetch`, using the token typed into the gate screen.
 *
 * Mirrors the app's own screens as tabs: Now Playing, Queue, AVR, Browse (the HEOS-indexed library)
 * and Files (the SMB bridge fallback browser) - see LanControlManager for the endpoints behind each.
 */
internal const val WEB_UI_HTML = """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=1">
<title>Denon Music Control</title>
<style>
  :root {
    color-scheme: dark;
    --bg: #14161a;
    --card: #1e2126;
    --border: #2c3037;
    --text: #e8eaed;
    --muted: #9aa0a8;
    --accent: #5b8cff;
    --danger: #ff5b6a;
  }
  * { box-sizing: border-box; }
  body {
    margin: 0;
    background: var(--bg);
    color: var(--text);
    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
    padding: 16px;
    padding-bottom: 48px;
  }
  h1 { font-size: 18px; margin: 0 0 12px; font-weight: 600; }
  h2 { font-size: 14px; margin: 0 0 8px; font-weight: 600; color: var(--muted); text-transform: uppercase; letter-spacing: 0.04em; }
  .card {
    background: var(--card);
    border: 1px solid var(--border);
    border-radius: 12px;
    padding: 16px;
    margin-bottom: 12px;
    max-width: 560px;
  }
  .row { display: flex; align-items: center; gap: 10px; }
  .row + .row { margin-top: 12px; }
  .spread { justify-content: space-between; }
  .wrap { flex-wrap: wrap; }
  label { font-size: 13px; color: var(--muted); }
  input[type=password], input[type=text] {
    background: var(--bg);
    border: 1px solid var(--border);
    color: var(--text);
    border-radius: 8px;
    padding: 10px;
    font-size: 15px;
    flex: 1;
    min-width: 0;
  }
  input[type=range] { flex: 1; }
  select {
    background: var(--bg);
    border: 1px solid var(--border);
    color: var(--text);
    border-radius: 8px;
    padding: 8px;
    font-size: 14px;
  }
  button {
    background: #2a2e35;
    border: 1px solid var(--border);
    color: var(--text);
    border-radius: 8px;
    padding: 10px 14px;
    font-size: 14px;
    cursor: pointer;
  }
  button:active { background: #33383f; }
  button.primary { background: var(--accent); border-color: var(--accent); color: #0c1220; font-weight: 600; }
  button.big { font-size: 20px; padding: 12px 18px; min-width: 52px; }
  button.danger { color: var(--danger); }
  button.small { padding: 6px 10px; font-size: 13px; }
  .muted { color: var(--muted); font-size: 13px; }
  .err { color: var(--danger); font-size: 13px; min-height: 16px; }
  .song { font-size: 16px; font-weight: 600; }
  .np { display: flex; gap: 12px; align-items: center; }
  .np img { width: 64px; height: 64px; border-radius: 8px; object-fit: cover; background: #000; flex-shrink: 0; }
  .tabs { display: flex; gap: 6px; margin-bottom: 14px; flex-wrap: wrap; max-width: 560px; }
  .tabs button { flex: 1; min-width: 72px; background: var(--card); }
  .tabs button.active { background: var(--accent); border-color: var(--accent); color: #0c1220; font-weight: 600; }
  .page { max-width: 560px; }
  .breadcrumb { display: flex; flex-wrap: wrap; gap: 4px; font-size: 13px; margin-bottom: 10px; }
  .breadcrumb span { color: var(--accent); cursor: pointer; }
  .breadcrumb .sep { color: var(--muted); cursor: default; }
  .list-item { display: flex; justify-content: space-between; align-items: center; gap: 8px; padding: 10px 0; border-bottom: 1px solid var(--border); }
  .list-item:last-child { border-bottom: none; }
  .list-item .meta { min-width: 0; flex: 1; cursor: pointer; }
  .list-item .meta .t { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
  .list-item .actions { display: flex; gap: 6px; flex-shrink: 0; }
  .kv { display: grid; grid-template-columns: auto 1fr; gap: 4px 12px; font-size: 13px; }
  .kv .k { color: var(--muted); }
  [hidden] { display: none !important; }
  #toast {
    position: fixed;
    left: 16px;
    right: 16px;
    bottom: 16px;
    max-width: 528px;
    background: var(--accent);
    color: #0c1220;
    font-weight: 600;
    font-size: 14px;
    padding: 12px 16px;
    border-radius: 10px;
    box-shadow: 0 4px 16px rgba(0,0,0,0.4);
  }
  #toast.err { background: var(--danger); }
  button[disabled] { opacity: 0.6; cursor: default; }
</style>
</head>
<body>

<div id="gate" class="card">
  <h1>Denon Music Control</h1>
  <div class="row">
    <input id="tokenInput" type="password" placeholder="LAN control password" autocomplete="off">
    <button id="connectBtn" class="primary">Connect</button>
  </div>
  <div id="gateErr" class="err"></div>
</div>

<div id="app" hidden>
  <h1>Denon Music Control</h1>

  <div class="tabs">
    <button data-tab="now" class="active">Now Playing</button>
    <button data-tab="queue">Queue</button>
    <button data-tab="avr">AVR</button>
    <button data-tab="browse">Browse</button>
    <button data-tab="files">Files</button>
  </div>

  <div id="page-now" class="page">
    <div class="card">
      <div class="np">
        <img id="art" hidden>
        <div style="min-width:0">
          <div id="song" class="song">-</div>
          <div id="artistAlbum" class="muted">-</div>
        </div>
      </div>
      <div class="row spread" style="margin-top:14px">
        <div class="row">
          <button id="prevBtn">&#9664;&#9664;</button>
          <button id="playPauseBtn" class="big primary">&#9654;</button>
          <button id="stopBtn">&#9632;</button>
          <button id="nextBtn">&#9654;&#9654;</button>
        </div>
        <div id="repeatShuffle" class="muted"></div>
      </div>
    </div>
    <div class="card">
      <div class="row">
        <label style="width:56px">Volume</label>
        <input id="volumeSlider" type="range" min="0" max="100" value="0">
        <span id="volumeLabel" class="muted" style="width:32px;text-align:right">0</span>
      </div>
      <div class="row">
        <button id="muteBtn">Mute</button>
        <button id="unmuteBtn">Unmute</button>
      </div>
    </div>
    <div class="card">
      <div class="row spread">
        <button id="lyricsBtn">Lyrics</button>
        <span id="lyricsSource" class="muted"></span>
      </div>
      <div id="lyrics" hidden style="margin-top:10px;max-height:50vh;overflow-y:auto;white-space:pre-wrap;line-height:1.5"></div>
    </div>
    <div class="card">
      <button id="forgetBtn" class="danger">Forget password</button>
    </div>
  </div>

  <div id="page-queue" class="page" hidden>
    <div class="card">
      <h2>Queue</h2>
      <div id="queueList" class="muted">Loading...</div>
    </div>
  </div>

  <div id="page-avr" class="page" hidden>
    <div class="card">
      <div class="row spread">
        <span>Power: <b id="powerLabel">-</b></span>
        <button id="powerBtn">Toggle</button>
      </div>
      <div class="row">
        <label style="width:56px">Mode</label>
        <select id="soundMode">
          <option value="Movie">Movie</option>
          <option value="Music">Music</option>
          <option value="Game">Game</option>
          <option value="Direct">Direct</option>
          <option value="PureDirect">Pure Direct</option>
          <option value="Stereo">Stereo</option>
          <option value="Auto">Auto</option>
          <option value="MultiChStereo">Multi-Ch Stereo</option>
          <option value="DolbyDigital">Dolby Digital</option>
          <option value="DtsSurround">DTS Surround</option>
          <option value="Virtual">Virtual</option>
          <option value="Auro3d">Auro-3D</option>
          <option value="Auro2dSurround">Auro-2D Surround</option>
        </select>
      </div>
      <div class="row">
        <label style="width:56px">Input</label>
        <input id="inputMnemonic" type="text" placeholder="e.g. NET">
        <button id="inputBtn" class="small">Set</button>
      </div>
      <div class="row">
        <label style="width:56px">Bit-perfect</label>
        <select id="bitPerfect">
          <option value="Off">Off</option>
          <option value="AutoDirect">Auto Direct</option>
          <option value="AutoPureDirect">Auto Pure Direct</option>
        </select>
      </div>
    </div>
    <div class="card">
      <h2>Signal</h2>
      <div class="kv">
        <div class="k">Input</div><div id="avrInput">-</div>
        <div class="k">Signal</div><div id="avrSignal">-</div>
        <div class="k">Sample rate</div><div id="avrSampleRate">-</div>
        <div class="k">Output channels</div><div id="avrChannels">-</div>
      </div>
    </div>
  </div>

  <div id="page-browse" class="page" hidden>
    <div class="card">
      <h2>Library</h2>
      <div id="browseCrumb" class="breadcrumb"></div>
      <div class="row" style="margin-bottom:10px">
        <button id="browsePlayAllBtn" class="small">Play all here</button>
        <button id="browseQueueAllBtn" class="small">Add all to queue</button>
      </div>
      <div id="browseList" class="muted">Loading...</div>
    </div>
  </div>

  <div id="page-files" class="page" hidden>
    <div class="card">
      <h2>SMB share</h2>
      <div id="filesCrumb" class="breadcrumb"></div>
      <div class="row" style="margin-bottom:10px">
        <button id="filesPlayAllBtn" class="small">Play all here</button>
        <button id="filesQueueAllBtn" class="small">Add all to queue</button>
      </div>
      <div id="filesList" class="muted">Loading...</div>
    </div>
  </div>
</div>

<div id="toast" hidden></div>

<script>
(function () {
  var TOKEN_KEY = "lanControlToken";
  var gate = document.getElementById("gate");
  var app = document.getElementById("app");
  var gateErr = document.getElementById("gateErr");
  var statusTimer = null;
  var queueTimer = null;
  var lastStatus = null;
  // True while the slider is being dragged, so that the poll does not pull it back.
  var volumeHeld = false;
  var volumeSending = 0;
  // Status requests are numbered. Answers to those up to statusFloor are out of date: a newer one
  // has been shown, or something was changed after they were asked for.
  var statusAsked = 0;
  var statusFloor = 0;
  var statusPending = 0;
  var activeTab = "now";

  var browseStack = [];
  var filesPath = "";

  function getToken() { return localStorage.getItem(TOKEN_KEY); }
  function setToken(t) { localStorage.setItem(TOKEN_KEY, t); }
  function clearToken() { localStorage.removeItem(TOKEN_KEY); }

  function api(path, opts) {
    opts = opts || {};
    var headers = opts.headers || {};
    headers["X-Lan-Control-Token"] = getToken() || "";
    return fetch(path, Object.assign({}, opts, { headers: headers })).then(function (res) {
      if (res.status === 401) {
        stopPolling();
        clearToken();
        showGate("Wrong password.");
        throw new Error("unauthorized");
      }
      return res.json().then(function (body) {
        if (!res.ok) throw new Error((body && body.error) || ("HTTP " + res.status));
        return body;
      });
    });
  }

  function post(path) { return api(path, { method: "POST" }); }

  /** For a button's own request: a failure is said, not lost. */
  function act(request, after) {
    request.then(function () {
      statusFloor = statusAsked;
      if (after) after();
    }).catch(function (err) {
      if (err && err.message === "unauthorized") return;
      showToast("Failed: " + ((err && err.message) || "request failed"), true);
      setTimeout(function () { if (!busy) hideToast(); }, 4000);
    });
  }

  function withQuery(path, params) {
    var qs = Object.keys(params).map(function (k) {
      return encodeURIComponent(k) + "=" + encodeURIComponent(params[k]);
    }).join("&");
    return path + (qs ? "?" + qs : "");
  }

  function postQuery(path, params) { return post(withQuery(path, params)); }
  function getQuery(path, params) { return api(withQuery(path, params)); }

  // ---- busy feedback: some actions (playing/queuing a big folder) walk a whole SMB/HEOS subtree
  // server-side and can take a while - without this they just look stuck. ----
  var toastEl = document.getElementById("toast");
  var busy = false;

  function showToast(text, isError) {
    toastEl.textContent = text;
    toastEl.classList.toggle("err", !!isError);
    toastEl.hidden = false;
  }

  function hideToast() { toastEl.hidden = true; }

  /**
   * Runs one slow action: disables [trigger] (if given) and shows [label] until it settles, ignores
   * a second tap while one is already in flight, and turns a failure into a toast instead of a silent
   * no-op (except an auth failure, which already shows its own gate screen). While it's in flight,
   * polls GET /progress and swaps the label for the server's own live status (e.g. "Scanning
   * Prince/1989 - Batman…", "Queuing 42/6570…") - see LanControlManager's progress tracking, since a
   * big folder's walk can take tens of seconds with nothing else to show for it.
   */
  function withBusy(trigger, label, promiseFactory) {
    if (busy) return;
    busy = true;
    if (trigger) trigger.disabled = true;
    showToast(label);
    var progressTimer = setInterval(function () {
      api("/progress").then(function (p) {
        if (p.active) showToast(p.message || label);
      }).catch(function () {});
    }, 500);
    promiseFactory().then(function () {
      hideToast();
    }).catch(function (err) {
      if (!err || err.message !== "unauthorized") showToast("Failed: " + ((err && err.message) || "request failed"), true);
    }).then(function () {
      clearInterval(progressTimer);
      busy = false;
      if (trigger) trigger.disabled = false;
    });
  }

  function showGate(err) {
    gateErr.textContent = err || "";
    gate.hidden = false;
    app.hidden = true;
  }

  function showApp() {
    gate.hidden = true;
    app.hidden = false;
  }

  function stopPolling() {
    if (statusTimer) clearInterval(statusTimer);
    if (queueTimer) clearInterval(queueTimer);
    statusTimer = null;
    queueTimer = null;
  }

  // ---- tabs ----
  document.querySelectorAll(".tabs button").forEach(function (btn) {
    btn.onclick = function () { selectTab(btn.getAttribute("data-tab")); };
  });

  function selectTab(tab) {
    activeTab = tab;
    document.querySelectorAll(".tabs button").forEach(function (btn) {
      btn.classList.toggle("active", btn.getAttribute("data-tab") === tab);
    });
    ["now", "queue", "avr", "browse", "files"].forEach(function (t) {
      document.getElementById("page-" + t).hidden = t !== tab;
    });
    if (tab === "queue") refreshQueue();
    if (tab === "browse" && browseStack.length === 0) enterBrowse(null, null, "Library");
    if (tab === "files" && document.getElementById("filesList").textContent === "Loading...") loadFiles(filesPath);
  }

  // ---- now playing ----
  // ---- lyrics: fetched only while the card is open, and again when the track changes ----
  var lyricsOpen = false, lyricsFor = null;
  function lyricsKey(s) { return s ? [s.song, s.artist, s.album].join("|") : null; }
  function loadLyrics() {
    var box = document.getElementById("lyrics"), src = document.getElementById("lyricsSource");
    lyricsFor = lyricsKey(lastStatus);
    box.textContent = "Looking for lyrics…"; src.textContent = "";
    api("/lyrics").then(function (r) {
      if (r.status === "found") {
        box.textContent = r.lines.map(function (l) { return l.text; }).join("\n");
        src.textContent = r.source + (r.synced ? " • synced" : "") + (r.credit ? " • " + r.credit : "");
      } else if (r.status === "instrumental") {
        box.textContent = "Instrumental.";
      } else if (r.status === "none") {
        box.textContent = r.triedLrclib ? "No lyrics found." :
          "Plex has no lyrics for this track. Switch on \"Look up lyrics on LRCLIB\" in the app's Settings to search online too.";
      } else if (r.status === "failed") {
        box.textContent = "Couldn't look up lyrics: " + r.reason;
      } else {
        box.textContent = "Nothing to look up.";
      }
    }).catch(function () { box.textContent = "Couldn't load lyrics."; });
  }
  document.getElementById("lyricsBtn").onclick = function () {
    lyricsOpen = !lyricsOpen;
    document.getElementById("lyrics").hidden = !lyricsOpen;
    document.getElementById("lyricsSource").hidden = !lyricsOpen;
    if (lyricsOpen) loadLyrics();
  };

  function renderStatus(s) {
    lastStatus = s;
    if (lyricsOpen && lyricsKey(s) !== lyricsFor) loadLyrics();
    document.getElementById("song").textContent = s.song || "(nothing playing)";
    document.getElementById("artistAlbum").textContent = [s.artist, s.album].filter(Boolean).join(" — ") || "-";
    var art = document.getElementById("art");
    if (s.imageUrl) { art.src = s.imageUrl; art.hidden = false; } else { art.hidden = true; }
    document.getElementById("playPauseBtn").innerHTML = s.playState === "play" ? "&#10074;&#10074;" : "&#9654;";
    var volume = typeof s.volume === "number" ? s.volume : 0;
    if (!volumeHeld) {
      document.getElementById("volumeSlider").value = volume;
      document.getElementById("volumeLabel").textContent = volume;
    }
    document.getElementById("muteBtn").classList.toggle("primary", s.muted === true);
    var rs = [];
    if (s.repeat && s.repeat !== "off") rs.push("repeat: " + s.repeat);
    if (s.shuffle) rs.push("shuffle on");
    document.getElementById("repeatShuffle").textContent = rs.join(", ");

    document.getElementById("powerLabel").textContent = s.avrPower || "unknown";
    if (s.soundMode) document.getElementById("soundMode").value = s.soundMode;
    if (s.bitPerfectPolicy) document.getElementById("bitPerfect").value = s.bitPerfectPolicy;
    document.getElementById("avrInput").textContent = s.input || "-";
    var sig = s.signalType || "-";
    if (s.sampleRateKhz) sig += " " + s.sampleRateKhz + " kHz";
    document.getElementById("avrSignal").textContent = sig;
    document.getElementById("avrSampleRate").textContent = s.sampleRateKhz ? (s.sampleRateKhz + " kHz") : "-";
    document.getElementById("avrChannels").textContent = s.outputChannels ? s.outputChannels.length : "-";
  }

  function refreshStatus() {
    var mine = ++statusAsked;
    statusPending++;
    api("/status").finally(function () { statusPending--; }).then(function (s) {
      if (mine <= statusFloor) return;
      statusFloor = mine;
      renderStatus(s);
    }).catch(function () {});
  }

  function startPolling() {
    refreshStatus();
    // Not on top of one still unanswered: with a receiver slow to reply they piled up until the
    // browser had no connection left for anything else.
    statusTimer = setInterval(function () { if (statusPending === 0) refreshStatus(); }, 2000);
  }

  // ---- queue ----
  function renderQueue(items) {
    var el = document.getElementById("queueList");
    if (!items.length) { el.textContent = "Queue is empty."; return; }
    el.innerHTML = "";
    items.forEach(function (item) {
      var row = document.createElement("div");
      row.className = "list-item";
      var meta = document.createElement("div");
      meta.className = "meta";
      meta.onclick = function () { act(postQuery("/queue/play", { qid: item.qid }), refreshStatus); };
      var t = document.createElement("div");
      t.className = "t";
      t.textContent = item.song || "-";
      var sub = document.createElement("div");
      sub.className = "t muted";
      sub.textContent = [item.artist, item.album].filter(Boolean).join(" — ");
      meta.appendChild(t);
      meta.appendChild(sub);
      row.appendChild(meta);
      el.appendChild(row);
    });
  }

  function refreshQueue() {
    api("/queue").then(renderQueue).catch(function (err) {
      document.getElementById("queueList").textContent = "Couldn't read the queue: " + ((err && err.message) || "request failed");
    });
  }

  // ---- transport / avr controls ----
  document.getElementById("connectBtn").onclick = function () {
    var v = document.getElementById("tokenInput").value;
    if (!v) return;
    setToken(v);
    init();
  };
  document.getElementById("tokenInput").addEventListener("keydown", function (e) {
    if (e.key === "Enter") document.getElementById("connectBtn").click();
  });

  document.getElementById("prevBtn").onclick = function () { act(post("/previous"), refreshStatus); };
  document.getElementById("nextBtn").onclick = function () { act(post("/next"), refreshStatus); };
  document.getElementById("stopBtn").onclick = function () { act(post("/stop"), refreshStatus); };
  document.getElementById("playPauseBtn").onclick = function () {
    var playing = lastStatus && lastStatus.playState === "play";
    act(post(playing ? "/pause" : "/play"), refreshStatus);
  };
  document.getElementById("muteBtn").onclick = function () { act(postQuery("/mute", { on: true }), refreshStatus); };
  document.getElementById("unmuteBtn").onclick = function () { act(postQuery("/mute", { on: false }), refreshStatus); };
  document.getElementById("powerBtn").onclick = function () {
    var on = !(lastStatus && lastStatus.avrPower === "On");
    act(postQuery("/power", { on: on }), refreshStatus);
  };
  document.getElementById("soundMode").onchange = function (e) {
    act(postQuery("/soundmode", { mode: e.target.value }), refreshStatus);
  };
  document.getElementById("inputBtn").onclick = function () {
    var v = document.getElementById("inputMnemonic").value.trim();
    if (!v) return;
    act(postQuery("/input", { mnemonic: v }), refreshStatus);
  };
  document.getElementById("bitPerfect").onchange = function (e) {
    act(postQuery("/bitperfect", { policy: e.target.value }), refreshStatus);
  };
  document.getElementById("volumeSlider").addEventListener("change", function (e) {
    volumeSending++;
    act(postQuery("/volume", { level: e.target.value }).then(
      function () { volumeSending--; releaseVolume(); },
      function (err) { volumeSending--; releaseVolume(); throw err; }
    ));
  });
  function releaseVolume() { if (volumeSending === 0) volumeHeld = false; }
  // Dragged back to where it started, the slider never says "change". Later than the event, because
  // "change" comes after it.
  ["pointerup", "pointercancel", "touchend", "blur"].forEach(function (name) {
    document.getElementById("volumeSlider").addEventListener(name, function () { setTimeout(releaseVolume, 100); });
  });
  document.getElementById("volumeLabel").textContent = document.getElementById("volumeSlider").value;
  document.getElementById("volumeSlider").addEventListener("input", function (e) {
    volumeHeld = true;
    document.getElementById("volumeLabel").textContent = e.target.value;
  });
  document.getElementById("forgetBtn").onclick = function () {
    stopPolling();
    clearToken();
    showGate("");
  };

  // ---- browse (HEOS library) ----
  function renderCrumb(elId, stack, onJump) {
    var el = document.getElementById(elId);
    el.innerHTML = "";
    stack.forEach(function (level, i) {
      var span = document.createElement("span");
      span.textContent = level.name;
      span.onclick = function () { onJump(i); };
      el.appendChild(span);
      if (i < stack.length - 1) {
        var sep = document.createElement("span");
        sep.className = "sep";
        sep.textContent = " / ";
        el.appendChild(sep);
      }
    });
  }

  /**
   * Enters a new level and pushes it onto the breadcrumb (name/sid/cid all describe the level being
   * entered - sid/cid may be null/undefined for "the library's own root", resolved server-side).
   */
  function enterBrowse(sid, cid, name) {
    browseStack.push({ sid: sid, cid: cid, name: name });
    fetchBrowseLevel();
  }

  /** Re-fetches and renders whatever level is currently last on the breadcrumb, without pushing. */
  function fetchBrowseLevel() {
    var level = browseStack[browseStack.length - 1];
    var params = {};
    if (level.sid) params.sid = level.sid;
    if (level.cid) params.cid = level.cid;
    document.getElementById("browseList").textContent = "Loading...";
    renderCrumb("browseCrumb", browseStack, function (i) {
      browseStack = browseStack.slice(0, i + 1);
      fetchBrowseLevel();
    });
    getQuery("/browse", params).then(function (res) {
      // A slower answer for a folder since left must not replace the one now open.
      if (level !== browseStack[browseStack.length - 1]) return;
      // The server resolves an omitted sid to the auto-detected library root - remember it on the
      // breadcrumb entry so navigating back here (or "Play all") doesn't have to re-resolve it.
      level.sid = res.sid;
      level.cid = res.cid;
      renderBrowseList(res.items, res.sid, res.cid);
      if (res.truncated) {
        var note = document.createElement("div");
        note.className = "muted";
        note.textContent = "Showing the first " + res.items.length + ". Open this folder in the app to see the rest.";
        document.getElementById("browseList").appendChild(note);
      }
    }).catch(function () {
      if (level !== browseStack[browseStack.length - 1]) return;
      document.getElementById("browseList").textContent = "Couldn't load this folder.";
    });
  }

  function browseLevelParams(sid, cid, extra) {
    var params = Object.assign({ sid: sid }, extra);
    if (cid) params.cid = cid;
    return params;
  }

  function renderBrowseList(items, sid, cid) {
    var playAllBtn = document.getElementById("browsePlayAllBtn");
    playAllBtn.onclick = function () {
      withBusy(playAllBtn, "Queuing folder…", function () {
        return postQuery("/browse/playall", browseLevelParams(sid, cid, { criteria: "ReplaceAndPlay" })).then(function () { selectTab("now"); refreshStatus(); });
      });
    };
    var queueAllBtn = document.getElementById("browseQueueAllBtn");
    queueAllBtn.onclick = function () {
      withBusy(queueAllBtn, "Queuing folder…", function () {
        return postQuery("/browse/playall", browseLevelParams(sid, cid, { criteria: "AddToEnd" }));
      });
    };
    var el = document.getElementById("browseList");
    if (!items.length) { el.textContent = "Nothing here."; return; }
    el.innerHTML = "";
    items.forEach(function (item, index) {
      var row = document.createElement("div");
      row.className = "list-item";
      var meta = document.createElement("div");
      meta.className = "meta";
      var t = document.createElement("div");
      t.className = "t";
      t.textContent = (item.isContainer ? "📁 " : "") + item.name;
      var sub = document.createElement("div");
      sub.className = "t muted";
      sub.textContent = [item.artist, item.album].filter(Boolean).join(" — ");
      meta.appendChild(t);
      meta.appendChild(sub);
      row.appendChild(meta);
      if (item.isContainer) {
        meta.onclick = function () { enterBrowse(item.sid || sid, item.sid ? null : item.cid, item.name); };
      } else if (item.isTrack) {
        var actions = document.createElement("div");
        actions.className = "actions";
        var playBtn = document.createElement("button");
        playBtn.className = "small";
        playBtn.textContent = "Play";
        playBtn.onclick = function () {
          act(postQuery("/browse/queue", browseLevelParams(sid, item.cid || cid, { mid: item.mid, criteria: "PlayNow" })), function () { selectTab("now"); refreshStatus(); });
        };
        var addBtn = document.createElement("button");
        addBtn.className = "small";
        addBtn.textContent = "+";
        addBtn.onclick = function () {
          act(postQuery("/browse/queue", browseLevelParams(sid, item.cid || cid, { mid: item.mid, criteria: "AddToEnd" })));
        };
        // Play this track and the rest of the folder after it. The level's own cid, not the
        // track's: the server re-reads the level to find what comes after.
        var fromBtn = document.createElement("button");
        fromBtn.className = "small";
        fromBtn.textContent = "▶…";
        fromBtn.title = "Play from here";
        fromBtn.onclick = function () {
          withBusy(fromBtn, "Queuing…", function () {
            return postQuery("/browse/playfrom", browseLevelParams(sid, cid, { mid: item.mid, index: index })).then(function () { selectTab("now"); refreshStatus(); });
          });
        };
        actions.appendChild(playBtn);
        actions.appendChild(fromBtn);
        actions.appendChild(addBtn);
        row.appendChild(actions);
      }
      el.appendChild(row);
    });
  }

  // ---- files (SMB fallback) ----
  function loadFiles(path) {
    filesPath = path;
    var segments = path ? path.split("/") : [];
    var crumbStack = [{ name: "root", path: "" }];
    var built = "";
    segments.forEach(function (seg) {
      built = built ? built + "/" + seg : seg;
      crumbStack.push({ name: seg, path: built });
    });
    renderCrumb("filesCrumb", crumbStack, function (i) { loadFiles(crumbStack[i].path); });
    document.getElementById("filesList").textContent = "Loading...";
    getQuery("/smb", { path: path }).then(function (entries) {
      if (path === filesPath) renderFilesList(entries, path);
    }).catch(function () {
      document.getElementById("filesList").textContent = "Couldn't list this folder. Check the SMB share is configured.";
    });
  }

  function renderFilesList(entries, path) {
    var playAllBtn = document.getElementById("filesPlayAllBtn");
    playAllBtn.onclick = function () {
      // Recurses the whole folder server-side - can take a while in a big artist folder full of
      // albums, so this always shows the busy toast rather than only on the biggest folders.
      withBusy(playAllBtn, "Queuing folder…", function () {
        return postQuery("/smb/play", { path: path }).then(function () { selectTab("now"); refreshStatus(); });
      });
    };
    var queueAllBtn = document.getElementById("filesQueueAllBtn");
    queueAllBtn.onclick = function () {
      withBusy(queueAllBtn, "Queuing folder…", function () {
        return postQuery("/smb/queue", { path: path });
      });
    };
    var el = document.getElementById("filesList");
    if (!entries.length) { el.textContent = "Empty folder."; return; }
    el.innerHTML = "";
    entries.forEach(function (entry) {
      var row = document.createElement("div");
      row.className = "list-item";
      var meta = document.createElement("div");
      meta.className = "meta";
      var t = document.createElement("div");
      t.className = "t";
      t.textContent = (entry.isDirectory ? "📁 " : "🎵 ") + entry.name;
      meta.appendChild(t);
      row.appendChild(meta);
      if (entry.isDirectory) {
        meta.onclick = function () { loadFiles(entry.path); };
      } else {
        meta.onclick = function () {
          withBusy(null, "Queuing…", function () {
            return postQuery("/smb/play", { path: path, file: entry.path }).then(function () { selectTab("now"); refreshStatus(); });
          });
        };
      }
      el.appendChild(row);
    });
  }

  function init() {
    var t = getToken();
    if (!t) { showGate(""); return; }
    api("/status").then(function (s) {
      showApp();
      renderStatus(s);
      startPolling();
    }).catch(function (err) {
      // With a receiver that is off, the password may still be right: say what is wrong, and leave
      // the way back in open, instead of a blank page.
      if (!err || err.message !== "unauthorized") showGate((err && err.message) || "Couldn't connect.");
    });
  }

  init();
})();
</script>
</body>
</html>
"""
