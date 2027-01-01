/**
 * Shield Home — Google Calendar & Family Board Bridge (Google Apps Script)
 *
 * 一支腳本同時搞定：
 * 1. 多人 Gmail 行事曆自動同步（電視讀取：直接用部署網址）
 * 2. 留言板手機網頁（手機開啟：部署網址 + ?page=board，免登入、5G 也能留、可加到主畫面！）
 * 3. 電視輕量留言同步（?mode=notes，每 2 分鐘自動同步客廳與房間兩台電視）
 *
 * 部署／更新步驟：
 * 1. 開啟 https://script.google.com/ 你的專案 → 全選貼上這份程式碼 → Ctrl+S 儲存。
 * 2. 右上角「部署」→ 若是首次選「新增部署作業」，若已部署過選「管理部署作業」→ 點鉛筆編輯 → 版本選「新版本」→「部署」
 *    （網址會維持完全不變，電視不用重貼！）。
 *    - 執行身分：「我」
 *    - 誰可以存取：「所有人」
 * 3. 手機留言網址：在你的部署網址後面加上 ?page=board（若有設 SECRET_KEY 則加上 ?key=你的密碼&page=board），
 *    或在電視點「日曆／天氣」→「留言板 QR」直接用手機掃描加入主畫面！
 */

// 選填：若想加一層密碼保護，可在此填入自訂密碼（例如 "myhome2027"）。
// 留空 "" 則直接透過隨機長網址存取。
const SECRET_KEY = "";

// 日曆同步範圍：往前 2 個月 ～ 往後 24 個月
const MONTHS_BACK = 2;
const MONTHS_AHEAD = 24;

// 選填：想排除的日曆名稱關鍵字（例如 ["生日", "Contacts"]）
const EXCLUDE_CALENDAR_NAMES = [];

const NOTES_PROP_KEY = "SHIELD_HOME_FAMILY_NOTES_V1";
const MAX_NOTES = 20;

function doGet(e) {
  const params = (e && e.parameter) ? e.parameter : {};
  if (!isAuthorized_(params.key)) {
    return jsonResponse_({ error: "Unauthorized" });
  }

  // 1. 手機留言板網頁（?page=board）
  if (params.page === "board") {
    const html = buildMobileBoardHtml_(params.key || "");
    return HtmlService.createHtmlOutput(html)
      .setTitle("留言板 · Shield Home")
      .addMetaTag("viewport", "width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no")
      .setXFrameOptionsMode(HtmlService.XFrameOptionsMode.ALLOWALL);
  }

  // 2. 電視輕量留言同步（?mode=notes）
  if (params.mode === "notes") {
    return jsonResponse_({
      version: 3,
      generatedAt: new Date().toISOString(),
      notes: loadActiveNotes_()
    });
  }

  // 3. 電視端直接清除留言（?mode=deleteNote&id=...）
  if (params.mode === "deleteNote" && params.id) {
    const remaining = deleteNoteInternal_(params.id);
    return jsonResponse_({
      ok: true,
      notes: remaining
    });
  }

  // 4. 電視端直接釘選／取消釘選留言（?mode=togglePin&id=...）
  if (params.mode === "togglePin" && params.id) {
    const updated = togglePinInternal_(params.id);
    return jsonResponse_({
      ok: true,
      notes: updated
    });
  }

  // 5. 預設：回傳完整多人 Gmail 日曆 + 留言板 JSON
  return jsonResponse_(buildCalendarAndNotesPayload_());
}

function isAuthorized_(providedKey) {
  if (!SECRET_KEY) return true;
  return String(providedKey || "") === SECRET_KEY;
}

function jsonResponse_(obj) {
  return ContentService
    .createTextOutput(JSON.stringify(obj))
    .setMimeType(ContentService.MimeType.JSON);
}

// ===== 手機網頁 RPC（由 google.script.run 呼叫） =====

function apiListNotes(key) {
  if (!isAuthorized_(key)) throw new Error("Unauthorized");
  return loadActiveNotes_();
}

function apiAddNote(key, author, colorHex, icon, text, ttlMode) {
  if (!isAuthorized_(key)) throw new Error("Unauthorized");
  const cleanText = String(text || "").trim().slice(0, 160);
  if (!cleanText) throw new Error("請輸入留言內容");
  const cleanAuthor = String(author || "不知誰").trim().slice(0, 20) || "不知誰";
  const cleanColor = /^#[0-9a-fA-F]{6}$/.test(String(colorHex || "")) ? colorHex : "#6BA3D6";
  const cleanIcon = String(icon || "💬").trim().slice(0, 4) || "💬";

  const nowMs = Date.now();
  let expiresAtMs = 0; // 0 = 永久常駐
  let pinned = false;
  if (ttlMode === "today") {
    const endOfDay = new Date();
    endOfDay.setHours(23, 59, 59, 999);
    expiresAtMs = endOfDay.getTime();
  } else if (ttlMode === "pin") {
    expiresAtMs = 0;
    pinned = true;
  } else {
    // 預設 3 天後自動消失
    expiresAtMs = nowMs + 3 * 24 * 60 * 60 * 1000;
  }

  const lock = LockService.getScriptLock();
  lock.waitLock(10000);
  try {
    const notes = loadActiveNotes_();
    const note = {
      id: "n_" + nowMs + "_" + Math.floor(Math.random() * 10000),
      author: cleanAuthor,
      color: cleanColor,
      icon: cleanIcon,
      text: cleanText,
      createdAtMs: nowMs,
      expiresAtMs: expiresAtMs,
      pinned: pinned
    };
    notes.unshift(note);
    const trimmed = sortNotes_(notes).slice(0, MAX_NOTES);
    saveNotes_(trimmed);
    return trimmed;
  } finally {
    lock.releaseLock();
  }
}

function apiDeleteNote(key, noteId) {
  if (!isAuthorized_(key)) throw new Error("Unauthorized");
  return deleteNoteInternal_(noteId);
}

function apiTogglePinNote(key, noteId) {
  if (!isAuthorized_(key)) throw new Error("Unauthorized");
  return togglePinInternal_(noteId);
}

function togglePinInternal_(noteId) {
  const lock = LockService.getScriptLock();
  lock.waitLock(10000);
  try {
    const notes = loadActiveNotes_();
    for (let i = 0; i < notes.length; i++) {
      if (notes[i].id === noteId) {
        notes[i].pinned = !notes[i].pinned;
        if (notes[i].pinned) notes[i].expiresAtMs = 0;
        break;
      }
    }
    const sorted = sortNotes_(notes);
    saveNotes_(sorted);
    return sorted;
  } finally {
    lock.releaseLock();
  }
}

function deleteNoteInternal_(noteId) {
  const lock = LockService.getScriptLock();
  lock.waitLock(10000);
  try {
    const notes = loadActiveNotes_().filter(n => n.id !== noteId);
    saveNotes_(notes);
    return notes;
  } finally {
    lock.releaseLock();
  }
}

function loadActiveNotes_() {
  const raw = PropertiesService.getScriptProperties().getProperty(NOTES_PROP_KEY);
  if (!raw) return [];
  try {
    const arr = JSON.parse(raw);
    if (!Array.isArray(arr)) return [];
    const nowMs = Date.now();
    const active = arr.filter(n => n && n.text && (!n.expiresAtMs || n.expiresAtMs > nowMs));
    return sortNotes_(active);
  } catch (err) {
    return [];
  }
}

function sortNotes_(list) {
  return list.slice().sort((a, b) => {
    if (!!a.pinned !== !!b.pinned) return a.pinned ? -1 : 1;
    return (b.createdAtMs || 0) - (a.createdAtMs || 0);
  });
}

function saveNotes_(list) {
  PropertiesService.getScriptProperties().setProperty(NOTES_PROP_KEY, JSON.stringify(list));
}

// ===== 多人 Google 日曆同步 =====

function buildCalendarAndNotesPayload_() {
  const tz = Session.getScriptTimeZone() || "Asia/Taipei";
  const now = new Date();
  const startWindow = new Date(now.getFullYear(), now.getMonth() - MONTHS_BACK, 1, 0, 0, 0);
  const endWindow = new Date(now.getFullYear(), now.getMonth() + MONTHS_AHEAD + 1, 0, 23, 59, 59);

  const fallbackPalette = ["#6BA3D6", "#D97766", "#78B894", "#C8A464", "#A78EC9", "#E5E5EA"];
  const allCals = CalendarApp.getAllCalendars();
  const calendarsOut = [];
  const eventsOut = [];

  for (let i = 0; i < allCals.length; i++) {
    const cal = allCals[i];
    const calName = (cal.getName() || "").trim();
    if (!calName) continue;
    if (EXCLUDE_CALENDAR_NAMES.some(kw => kw && calName.indexOf(kw) >= 0)) continue;

    const calId = cal.getId();
    const rawColor = (cal.getColor() || "").trim();
    const color = /^#[0-9a-fA-F]{6}$/.test(rawColor)
      ? rawColor
      : fallbackPalette[i % fallbackPalette.length];

    calendarsOut.push({
      id: calId,
      name: calName,
      color: color,
      isOwned: cal.isOwnedByMe(),
      isSelected: !cal.isHidden()
    });

    let calEvents = [];
    try {
      calEvents = cal.getEvents(startWindow, endWindow);
    } catch (err) {
      continue;
    }

    for (let j = 0; j < calEvents.length; j++) {
      const ev = calEvents[j];
      const isAllDay = ev.isAllDayEvent();
      let startStr;
      let endStr;

      if (isAllDay) {
        startStr = Utilities.formatDate(ev.getAllDayStartDate(), tz, "yyyy-MM-dd");
        endStr = Utilities.formatDate(ev.getAllDayEndDate(), tz, "yyyy-MM-dd");
      } else {
        startStr = Utilities.formatDate(ev.getStartTime(), tz, "yyyy-MM-dd'T'HH:mm:ssXXX");
        endStr = Utilities.formatDate(ev.getEndTime(), tz, "yyyy-MM-dd'T'HH:mm:ssXXX");
      }

      eventsOut.push({
        id: ev.getId() + "_" + startStr,
        calendarId: calId,
        calendarName: calName,
        color: color,
        title: ev.getTitle() || "(無標題)",
        location: ev.getLocation() || "",
        start: startStr,
        end: endStr,
        allDay: isAllDay
      });
    }
  }

  return {
    version: 3,
    generatedAt: Utilities.formatDate(now, tz, "yyyy-MM-dd'T'HH:mm:ssXXX"),
    timezone: tz,
    calendars: calendarsOut,
    events: eventsOut,
    notes: loadActiveNotes_()
  };
}

// ===== 手機端深色質感留言板網頁 =====

function buildMobileBoardHtml_(key) {
  const safeKey = JSON.stringify(String(key || ""));
  return `<!doctype html>
<html lang="zh-Hant">
<head>
<meta charset="utf-8">
<title>留言板</title>
<style>
  :root { color-scheme: dark; }
  * { box-sizing: border-box; -webkit-tap-highlight-color: transparent; }
  body {
    margin: 0; padding: 18px 16px 48px;
    background: #000; color: #f2f2f7;
    font-family: -apple-system, BlinkMacSystemFont, "Noto Sans TC", "Segoe UI", sans-serif;
    line-height: 1.5;
  }
  .wrap { max-width: 520px; margin: 0 auto; }
  h1 { font-size: 22px; font-weight: 500; margin: 0 0 4px; letter-spacing: -0.01em; }
  .sub { color: #8e8e93; font-size: 13px; margin: 0 0 18px; }
  .card {
    background: #111115; border: 1px solid rgba(255,255,255,0.09);
    border-radius: 16px; padding: 16px; margin-bottom: 16px;
  }
  .row { display: flex; gap: 8px; align-items: center; flex-wrap: wrap; margin-bottom: 12px; }
  .label { font-size: 12.5px; color: #8e8e93; margin-bottom: 6px; }
  input[type=text], textarea {
    width: 100%; background: #0a0a0d; color: #f2f2f7;
    border: 1px solid rgba(255,255,255,0.14); border-radius: 10px;
    padding: 10px 12px; font-size: 15px; font-family: inherit;
  }
  textarea { resize: none; min-height: 82px; }
  input:focus, textarea:focus { outline: none; border-color: #6ba3d6; }
  .dot {
    width: 24px; height: 24px; border-radius: 50%; border: 2px solid transparent;
    cursor: pointer; flex: 0 0 auto;
  }
  .dot.active { border-color: #fff; transform: scale(1.1); }
  .pill {
    appearance: none; border: 1px solid rgba(255,255,255,0.13);
    background: rgba(255,255,255,0.05); color: #d1d1d6;
    padding: 7px 12px; border-radius: 99px; font-size: 13px; cursor: pointer;
  }
  .pill.active {
    background: rgba(107,163,214,0.22); border-color: #6ba3d6; color: #fff; font-weight: 500;
  }
  .btn-send {
    width: 100%; border: none; border-radius: 12px; padding: 13px;
    background: #f2f2f7; color: #000; font-size: 15px; font-weight: 600;
    cursor: pointer; margin-top: 4px;
  }
  .btn-send:disabled { opacity: 0.45; }
  .status { text-align: center; font-size: 13px; color: #7cc4fa; min-height: 20px; margin-top: 8px; }
  .note-item {
    display: flex; align-items: stretch; gap: 10px;
    background: #17171d; border: 1px solid rgba(255,255,255,0.07);
    border-radius: 12px; padding: 12px; margin-bottom: 10px;
  }
  .note-bar { width: 3.5px; border-radius: 4px; flex: 0 0 auto; }
  .note-body { flex: 1; min-width: 0; }
  .note-meta { font-size: 12px; color: #9ea6b2; margin-bottom: 3px; }
  .note-text { font-size: 15px; color: #f2f2f7; word-break: break-word; white-space: pre-wrap; }
  .note-actions { display: flex; flex-direction: column; gap: 6px; justify-content: center; }
  .icon-btn {
    border: 1px solid rgba(255,255,255,0.14); background: rgba(255,255,255,0.06);
    color: #e5e5ea; border-radius: 8px; padding: 6px 9px; font-size: 12.5px; cursor: pointer;
  }
  .icon-btn.done { color: #78b894; border-color: rgba(120,184,148,0.4); }
  .empty { text-align: center; color: #6e6e73; font-size: 13.5px; padding: 18px 0; }
</style>
</head>
<body>
<div class="wrap">
  <h1>📺留言板📺</h1>
  <p class="sub">送出後電視會同步顯示</p>

  <div class="card">
    <div class="label">我是誰 & 代表色</div>
    <div class="row">
      <input type="text" id="author" placeholder="暱稱" style="flex:1; min-width:140px;">
      <div id="colors" class="row" style="margin-bottom:0;"></div>
    </div>

    <div class="label">類型</div>
    <div id="icons" class="row"></div>

    <div class="label">留言內容</div>
    <textarea id="noteText" maxlength="160" placeholder=" "></textarea>

    <div class="row" style="margin-top:10px; justify-content:space-between;">
      <div id="ttls" class="row" style="margin-bottom:0;"></div>
    </div>

    <button id="btnSend" class="btn-send" type="button" onclick="sendNote()">送出</button>
    <div id="status" class="status"></div>
  </div>

  <div class="card">
    <div class="row" style="justify-content:space-between; margin-bottom:10px;">
      <span style="font-size:14.5px; font-weight:500;">目前訊息 <span id="countBadge" style="color:#8e8e93;"></span></span>
      <button class="pill" type="button" onclick="refreshNotes()">重新整理</button>
    </div>
    <div id="notesList"></div>
  </div>
</div>

<script>
const KEY = ${safeKey};
const COLORS = ['#6BA3D6','#D97766','#78B894','#C8A464','#A78EC9','#E5E5EA'];
const ICONS = [
  { icon: '💬', label: '留言' },
  { icon: '🛒', label: '採買' },
  { icon: '📦', label: '包裹' },
  { icon: '❤️', label: '提醒' }
];
const TTLS = [
  { id: 'today', label: '今天結束' },
  { id: '3days', label: '3 天' },
  { id: 'pin', label: '📌 常駐' }
];

let selectedColor = localStorage.getItem('sh_color') || COLORS[0];
let selectedIcon = localStorage.getItem('sh_icon') || '💬';
let selectedTtl = '3days';

document.getElementById('author').value = localStorage.getItem('sh_author') || '';
document.getElementById('author').addEventListener('input', e => {
  localStorage.setItem('sh_author', e.target.value);
});

function renderPickers() {
  document.getElementById('colors').innerHTML = COLORS.map(c =>
    '<span class="dot ' + (c === selectedColor ? 'active' : '') + '" style="background:' + c + '" onclick="pickColor(\\'' + c + '\\')"></span>'
  ).join('');
  document.getElementById('icons').innerHTML = ICONS.map(it =>
    '<button type="button" class="pill ' + (it.icon === selectedIcon ? 'active' : '') + '" onclick="pickIcon(\\'' + it.icon + '\\')">' + it.icon + ' ' + it.label + '</button>'
  ).join('');
  document.getElementById('ttls').innerHTML = TTLS.map(t =>
    '<button type="button" class="pill ' + (t.id === selectedTtl ? 'active' : '') + '" onclick="pickTtl(\\'' + t.id + '\\')">' + t.label + '</button>'
  ).join('');
}

function pickColor(c) { selectedColor = c; localStorage.setItem('sh_color', c); renderPickers(); }
function pickIcon(i) { selectedIcon = i; localStorage.setItem('sh_icon', i); renderPickers(); }
function pickTtl(t) { selectedTtl = t; renderPickers(); }

function formatTime(ms) {
  const diffMin = Math.floor((Date.now() - ms) / 60000);
  if (diffMin < 1) return '剛剛';
  if (diffMin < 60) return diffMin + ' 分鐘前';
  const d = new Date(ms);
  return (d.getMonth() + 1) + '/' + d.getDate() + ' ' + String(d.getHours()).padStart(2, '0') + ':' + String(d.getMinutes()).padStart(2, '0');
}

function renderNotes(list) {
  const el = document.getElementById('notesList');
  document.getElementById('countBadge').textContent = '(' + (list ? list.length : 0) + ')';
  if (!list || !list.length) {
    el.innerHTML = '<div class="empty">目前沒有留言，留一句話給家人吧！</div>';
    return;
  }
  el.innerHTML = list.map(n => {
    const pinMark = n.pinned ? '📌 ' : '';
    return '<div class="note-item">' +
      '<div class="note-bar" style="background:' + esc(n.color || '#6BA3D6') + '"></div>' +
      '<div class="note-body">' +
        '<div class="note-meta">' + pinMark + esc(n.icon || '💬') + ' ' + esc(n.author) + ' · ' + formatTime(n.createdAtMs) + '</div>' +
        '<div class="note-text">' + esc(n.text) + '</div>' +
      '</div>' +
      '<div class="note-actions">' +
        '<button class="icon-btn done" type="button" onclick="removeNote(\\'' + esc(n.id) + '\\')">✓ 完成</button>' +
        '<button class="icon-btn" type="button" onclick="togglePin(\\'' + esc(n.id) + '\\')">' + (n.pinned ? '取消釘選' : '📌 釘選') + '</button>' +
      '</div>' +
    '</div>';
  }).join('');
}

function setStatus(msg) { document.getElementById('status').textContent = msg; }

function sendNote() {
  const author = document.getElementById('author').value.trim() || '不知誰';
  const text = document.getElementById('noteText').value.trim();
  if (!text) { setStatus('請先輸入留言內容'); return; }
  localStorage.setItem('sh_author', author);
  const btn = document.getElementById('btnSend');
  btn.disabled = true;
  setStatus('傳送中...');
  google.script.run
    .withSuccessHandler(list => {
      btn.disabled = false;
      document.getElementById('noteText').value = '';
      renderNotes(list);
      setStatus('已送出！電視將在 2 分鐘內自動顯示 ✓');
    })
    .withFailureHandler(err => {
      btn.disabled = false;
      setStatus('傳送失敗：' + (err && err.message ? err.message : err));
    })
    .apiAddNote(KEY, author, selectedColor, selectedIcon, text, selectedTtl);
}

function removeNote(id) {
  setStatus('更新中...');
  google.script.run
    .withSuccessHandler(list => { renderNotes(list); setStatus('已標記完成 ✓'); })
    .withFailureHandler(err => setStatus('失敗：' + err))
    .apiDeleteNote(KEY, id);
}

function togglePin(id) {
  setStatus('更新中...');
  google.script.run
    .withSuccessHandler(list => { renderNotes(list); setStatus(''); })
    .withFailureHandler(err => setStatus('失敗：' + err))
    .apiTogglePinNote(KEY, id);
}

function refreshNotes() {
  google.script.run
    .withSuccessHandler(list => renderNotes(list))
    .withFailureHandler(() => {})
    .apiListNotes(KEY);
}

function esc(s) { return String(s||'').replace(/[&<>"']/g, m => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[m])); }
renderPickers();
refreshNotes();
</script>
</body>
</html>`;
}
