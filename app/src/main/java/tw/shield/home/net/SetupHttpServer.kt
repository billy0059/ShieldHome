package tw.shield.home.net

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import tw.shield.home.calendar.CalendarSource
import tw.shield.home.calendar.DiscoveredCalendar
import tw.shield.home.data.LauncherPrefs
import tw.shield.home.data.TvAppInfo
import tw.shield.home.weather.WeatherRepository
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket

/**
 * On-demand LAN HTTP server opened ONLY while the user views the TV "日曆／天氣" QR modal.
 * Zero background ports or services when on the home screen.
 * Supports Google Apps Script Family Calendar Bridge (multi-member Gmail calendars),
 * optional .ics sources, weather city selection, and Dock apps.
 */
class SetupHttpServer(
    private val prefs: LauncherPrefs,
    private val weatherRepo: WeatherRepository,
    private val installedAppsProvider: () -> List<TvAppInfo>,
    private val currentDockPackagesProvider: () -> List<String>,
    private val discoveredCalendarsProvider: () -> List<DiscoveredCalendar>,
    private val onConfigUpdated: suspend () -> Int
) {
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    var port: Int = 8787
        private set

    fun start(scope: CoroutineScope): String? {
        stop()
        val ip = findLocalIpv4() ?: return null
        val sock = bindAvailablePort() ?: return null
        serverSocket = sock
        port = sock.localPort

        acceptJob = scope.launch(Dispatchers.IO) {
            while (isActive && !sock.isClosed) {
                try {
                    val client = sock.accept()
                    launch(Dispatchers.IO) { handleClient(client) }
                } catch (_: Exception) {
                    if (sock.isClosed) break
                }
            }
        }
        return "http://$ip:$port"
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
    }

    private fun bindAvailablePort(): ServerSocket? {
        for (candidate in 8787..8799) {
            try {
                return ServerSocket(candidate)
            } catch (_: Exception) {
            }
        }
        return null
    }

    private suspend fun handleClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 15_000
            val input = BufferedInputStream(s.getInputStream())
            val req = readHttpRequest(input) ?: return
            val output = s.getOutputStream()

            try {
                when {
                    req.method == "GET" && (req.path == "/" || req.path == "/index.html") -> {
                        writeResponse(output, 200, "text/html; charset=utf-8", buildWebPage())
                    }
                    req.method == "GET" && req.path == "/api/config" -> {
                        writeResponse(output, 200, "application/json; charset=utf-8", buildConfigJson())
                    }
                    req.method == "POST" && req.path == "/api/config" -> {
                        val eventCount = applyConfigJson(req.body)
                        val disabled = prefs.getDisabledCalendarIds()
                        val discovered = JSONArray()
                        for (c in discoveredCalendarsProvider()) {
                            discovered.put(
                                JSONObject().apply {
                                    put("id", c.id)
                                    put("name", c.name)
                                    put("colorHex", c.colorHex)
                                    put("enabled", c.id !in disabled)
                                }
                            )
                        }
                        val resp = JSONObject().apply {
                            put("ok", true)
                            put("eventCount", eventCount)
                            put("discoveredCalendars", discovered)
                        }
                        writeResponse(output, 200, "application/json; charset=utf-8", resp.toString())
                    }
                    else -> {
                        writeResponse(output, 404, "text/plain; charset=utf-8", "Not Found")
                    }
                }
            } catch (e: Exception) {
                val err = JSONObject().apply {
                    put("ok", false)
                    put("error", e.message ?: "Server error")
                }
                writeResponse(output, 500, "application/json; charset=utf-8", err.toString())
            }
        }
    }

    private fun isBridgeSource(s: CalendarSource): Boolean =
        s.id == BRIDGE_SOURCE_ID || s.url.contains("script.google.com/macros/")

    private fun buildConfigJson(): String {
        val allSources = prefs.getCalendarSources()
        val bridgeSource = allSources.firstOrNull { isBridgeSource(it) }
        val extraSources = allSources.filterNot { isBridgeSource(it) }

        val sources = JSONArray()
        for (src in extraSources) {
            sources.put(
                JSONObject().apply {
                    put("id", src.id)
                    put("name", src.name)
                    put("url", src.url)
                    put("colorHex", src.colorHex)
                    put("enabled", src.enabled)
                }
            )
        }

        val disabledIds = prefs.getDisabledCalendarIds()
        val discovered = JSONArray()
        for (c in discoveredCalendarsProvider()) {
            discovered.put(
                JSONObject().apply {
                    put("id", c.id)
                    put("name", c.name)
                    put("colorHex", c.colorHex)
                    put("enabled", c.id !in disabledIds)
                }
            )
        }

        val apps = JSONArray()
        for (app in installedAppsProvider()) {
            apps.put(
                JSONObject().apply {
                    put("packageName", app.packageName)
                    put("label", app.label)
                }
            )
        }
        val dock = JSONArray()
        val activeDock = prefs.getDockPackages().ifEmpty { currentDockPackagesProvider() }
        activeDock.forEach { dock.put(it) }

        val weatherLoc = prefs.getWeatherLocation()
        return JSONObject().apply {
            put("bridgeUrl", bridgeSource?.url ?: "")
            put("sources", sources)
            put("discoveredCalendars", discovered)
            put("apps", apps)
            put("dock", dock)
            put("weatherAuto", weatherLoc == null)
            put("weatherCity", weatherLoc?.name ?: "")
            put("is24Hour", prefs.is24Hour)
            put("showMobileApps", prefs.showMobileApps)
            put("syncIntervalMinutes", prefs.syncIntervalMinutes)
            put("taiwanHolidaysUrl", LauncherPrefs.TAIWAN_HOLIDAYS_ICS)
        }.toString()
    }

    private suspend fun applyConfigJson(body: String): Int {
        val root = JSONObject(body)

        val hasBridgeField = root.has("bridgeUrl")
        val hasSourcesField = root.has("sources")
        if (hasBridgeField || hasSourcesField) {
            val existing = prefs.getCalendarSources()
            val bridgeUrl = if (hasBridgeField) {
                root.optString("bridgeUrl", "").trim()
            } else {
                existing.firstOrNull { isBridgeSource(it) }?.url ?: ""
            }

            val parsed = mutableListOf<CalendarSource>()
            if (bridgeUrl.isNotEmpty()) {
                parsed.add(
                    CalendarSource(
                        id = BRIDGE_SOURCE_ID,
                        name = "Google 家庭日曆",
                        url = bridgeUrl,
                        colorHex = "#6BA3D6",
                        enabled = true
                    )
                )
            }

            if (hasSourcesField) {
                val arr = root.getJSONArray("sources")
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val url = o.optString("url", "").trim()
                    if (url.isEmpty()) continue
                    if (url == bridgeUrl) continue
                    parsed.add(
                        CalendarSource(
                            id = o.optString("id", "cal_${System.currentTimeMillis()}_$i"),
                            name = o.optString("name", "日曆").trim().ifBlank { "日曆" },
                            url = url,
                            colorHex = o.optString("colorHex", "#6BA3D6"),
                            enabled = o.optBoolean("enabled", true)
                        )
                    )
                }
            } else {
                parsed.addAll(existing.filterNot { isBridgeSource(it) })
            }
            prefs.setCalendarSources(parsed)
        }

        if (root.has("disabledCalendarIds")) {
            val arr = root.getJSONArray("disabledCalendarIds")
            val disabled = (0 until arr.length())
                .mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
                .toSet()
            prefs.setDisabledCalendarIds(disabled)
        }

        if (root.has("dock")) {
            val arr = root.getJSONArray("dock")
            val dock = (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
            prefs.setDockPackages(dock)
        }
        if (root.has("weatherAuto")) {
            val isAuto = root.optBoolean("weatherAuto", true)
            val city = root.optString("weatherCity", "").trim()
            if (isAuto || city.isEmpty()) {
                prefs.setWeatherLocation(null)
            } else {
                val resolved = weatherRepo.geocodeCity(city)
                if (resolved != null) {
                    prefs.setWeatherLocation(resolved)
                }
            }
        }
        if (root.has("is24Hour")) prefs.is24Hour = root.optBoolean("is24Hour", true)
        if (root.has("showMobileApps")) prefs.showMobileApps = root.optBoolean("showMobileApps", false)
        if (root.has("syncIntervalMinutes")) {
            prefs.syncIntervalMinutes = root.optInt("syncIntervalMinutes", 30)
        }
        return onConfigUpdated()
    }

    private data class HttpReq(val method: String, val path: String, val body: String)

    private fun readHttpRequest(input: BufferedInputStream): HttpReq? {
        val headerBytes = ByteArrayOutputStream()
        var prev = 0
        var crlfCount = 0
        while (true) {
            val b = input.read()
            if (b == -1) return null
            headerBytes.write(b)
            if (headerBytes.size() > 32_768) return null
            if (prev == '\r'.code && b == '\n'.code) {
                crlfCount++
                if (crlfCount == 2) break
            } else if (b != '\r'.code) {
                crlfCount = 0
            }
            prev = b
        }

        val headerStr = headerBytes.toString(Charsets.UTF_8.name())
        val lines = headerStr.split("\r\n")
        val firstParts = lines.firstOrNull()?.split(" ") ?: return null
        if (firstParts.size < 2) return null
        val method = firstParts[0].uppercase()
        val path = firstParts[1].substringBefore('?')

        var contentLength = 0
        for (line in lines.drop(1)) {
            val idx = line.indexOf(':')
            if (idx > 0 && line.substring(0, idx).equals("Content-Length", ignoreCase = true)) {
                contentLength = line.substring(idx + 1).trim().toIntOrNull() ?: 0
            }
        }
        if (contentLength > 512_000) return null

        val bodyBuf = ByteArray(contentLength)
        var readTotal = 0
        while (readTotal < contentLength) {
            val n = input.read(bodyBuf, readTotal, contentLength - readTotal)
            if (n <= 0) break
            readTotal += n
        }
        return HttpReq(method, path, String(bodyBuf, 0, readTotal, Charsets.UTF_8))
    }

    private fun writeResponse(out: java.io.OutputStream, status: Int, contentType: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val statusText = when (status) {
            200 -> "OK"
            404 -> "Not Found"
            else -> "Error"
        }
        val headers = "HTTP/1.1 $status $statusText\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        out.write(headers.toByteArray(Charsets.US_ASCII))
        out.write(bytes)
        out.flush()
    }

    companion object {
        const val BRIDGE_SOURCE_ID = "apps_script_bridge"

        fun findLocalIpv4(): String? {
            return try {
                val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
                var fallback: String? = null
                for (ni in ifaces) {
                    if (!ni.isUp || ni.isLoopback) continue
                    for (addr in ni.inetAddresses) {
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            val ip = addr.hostAddress ?: continue
                            if (ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.")) {
                                return ip
                            }
                            if (fallback == null) fallback = ip
                        }
                    }
                }
                fallback
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun buildWebPage(): String = """
<!doctype html>
<html lang="zh-Hant">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Shield Home 設定</title>
<style>
  :root { color-scheme: dark; }
  * { box-sizing: border-box; }
  body {
    margin: 0; padding: 24px 16px 48px;
    background: #000; color: #f2f2f7;
    font-family: -apple-system, BlinkMacSystemFont, "Noto Sans TC", "Segoe UI", sans-serif;
    line-height: 1.5;
  }
  .wrap { max-width: 640px; margin: 0 auto; }
  h1 { font-size: 22px; font-weight: 500; margin: 0 0 6px; letter-spacing: -0.01em; }
  .sub { color: #8e8e93; font-size: 14px; margin: 0 0 22px; }
  section {
    background: #111114; border: 1px solid rgba(255,255,255,0.09);
    border-radius: 14px; padding: 18px; margin-bottom: 16px;
  }
  h2 { font-size: 15px; font-weight: 500; margin: 0 0 10px; color: #e5e5ea; }
  .badge {
    display: inline-block; font-size: 11px; padding: 2px 7px; border-radius: 99px;
    background: rgba(107,163,214,0.18); color: #7cc4fa; margin-left: 6px; vertical-align: middle;
  }
  .hint { font-size: 13px; color: #8e8e93; margin: 0 0 12px; }
  .src-item {
    border: 1px solid rgba(255,255,255,0.08); border-radius: 10px;
    padding: 12px; margin-bottom: 10px; background: #18181c;
  }
  .row { display: flex; gap: 8px; align-items: center; margin-bottom: 8px; flex-wrap: wrap; }
  input[type=text], input[type=url], select {
    background: #0b0b0d; color: #f2f2f7;
    border: 1px solid rgba(255,255,255,0.14); border-radius: 8px;
    padding: 9px 11px; font-size: 14px; width: 100%;
  }
  input[type=text]:focus, input[type=url]:focus { outline: none; border-color: rgba(107,163,214,0.8); }
  .color-dot {
    width: 22px; height: 22px; border-radius: 50%; border: 2px solid transparent;
    cursor: pointer; flex: 0 0 auto;
  }
  .color-dot.active { border-color: #fff; }
  .cal-dot { width: 10px; height: 10px; border-radius: 50%; flex: 0 0 auto; }
  .btn {
    appearance: none; border: 1px solid rgba(255,255,255,0.16);
    background: rgba(255,255,255,0.08); color: #f2f2f7;
    padding: 8px 13px; border-radius: 9px; font-size: 13.5px; cursor: pointer;
  }
  .btn:active { opacity: 0.75; }
  .btn-primary { background: #f2f2f7; color: #000; border-color: #f2f2f7; font-weight: 500; width: 100%; padding: 12px; font-size: 15px; }
  .btn-danger { color: #e07a72; border-color: rgba(224,122,114,0.3); background: transparent; padding: 6px 10px; font-size: 13px; }
  .dock-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(145px, 1fr)); gap: 8px; max-height: 240px; overflow-y: auto; }
  .app-chip {
    display: flex; align-items: center; gap: 8px; padding: 8px 10px;
    border-radius: 8px; background: #18181c; border: 1px solid rgba(255,255,255,0.08);
    font-size: 13px; cursor: pointer; user-select: none;
  }
  .app-chip.selected { border-color: rgba(107,163,214,0.75); background: rgba(107,163,214,0.14); }
  .app-chip.dim { opacity: 0.45; }
  .toggle-row { display: flex; justify-content: space-between; align-items: center; padding: 8px 0; font-size: 14px; }
  details summary { cursor: pointer; color: #9ea6b2; font-size: 13.5px; user-select: none; }
  #status { margin-top: 12px; font-size: 14px; color: #7cc4fa; min-height: 22px; text-align: center; }
</style>
</head>
<body>
<div class="wrap">
  <h1>Shield Home 設定</h1>
  <p class="sub">透過區域網路同步到電視，關閉電視上的設定視窗後即自動停止連線。</p>

  <section>
    <h2>Google 家庭日曆橋接 <span class="badge">推薦・多人 Gmail</span></h2>
    <p class="hint">
      貼上一次你的 Google Apps Script 網址即可永遠同步（無 OAuth 過期問題）。<br>
      之後只要家人把 Gmail 日曆「共用」給你，電視會自動抓出所有成員日曆與原本顏色，不用再碰任何設定！
    </p>
    <input type="url" id="bridgeUrl" placeholder="https://script.google.com/macros/s/.../exec">
    <div id="discoveredWrap" style="margin-top:14px; display:none;">
      <div style="font-size:13px;color:#b8c7d9;margin-bottom:8px;">已自動偵測的成員／日曆（點一下可切換顯示）</div>
      <div id="discoveredCals" class="dock-grid"></div>
    </div>
  </section>

  <section>
    <details>
      <summary>其他 .ics 日曆網址（選填，例如台灣國定假日）</summary>
      <div style="margin-top:12px;">
        <div id="sources"></div>
        <div class="row" style="margin-top:8px;margin-bottom:0;">
          <button class="btn" type="button" onclick="addSource()">＋ 新增 .ics 網址</button>
          <button class="btn" type="button" onclick="addTaiwanHolidays()">＋ 加入台灣國定假日</button>
        </div>
      </div>
    </details>
  </section>

  <section>
    <h2>天氣地點設定</h2>
    <label class="toggle-row">
      <span>自動偵測目前位置</span>
      <input type="checkbox" id="weatherAuto" onchange="toggleWeatherCityInput()">
    </label>
    <div id="weatherCityWrap" style="margin-top:8px;">
      <input type="text" id="weatherCity" placeholder="輸入城市或行政區（例如：台北市 中正區、新北市 板橋區、新竹市 東區）">
      <div class="row" style="margin-top:8px;margin-bottom:0;">
        <button class="btn" type="button" onclick="pickCity('台北市')">台北</button>
        <button class="btn" type="button" onclick="pickCity('新北市')">新北</button>
        <button class="btn" type="button" onclick="pickCity('桃園市')">桃園</button>
        <button class="btn" type="button" onclick="pickCity('新竹市')">新竹</button>
        <button class="btn" type="button" onclick="pickCity('台中市')">台中</button>
        <button class="btn" type="button" onclick="pickCity('台南市')">台南</button>
        <button class="btn" type="button" onclick="pickCity('高雄市')">高雄</button>
      </div>
    </div>
  </section>

  <section>
    <h2>底部快捷列 App（最多選 7 個）</h2>
    <div id="dockApps" class="dock-grid"></div>
  </section>

  <section>
    <h2>顯示選項</h2>
    <label class="toggle-row">
      <span>24 小時制時鐘</span>
      <input type="checkbox" id="is24Hour">
    </label>
    <label class="toggle-row">
      <span>全部 App 顯示側載手機版 App</span>
      <input type="checkbox" id="showMobileApps">
    </label>
    <div class="toggle-row">
      <span>自動同步日曆間隔</span>
      <select id="syncMinutes" style="width:auto;">
        <option value="15">每 15 分鐘</option>
        <option value="30">每 30 分鐘</option>
        <option value="60">每 60 分鐘</option>
      </select>
    </div>
  </section>

  <button class="btn btn-primary" type="button" onclick="saveAll()">儲存並立即同步到電視</button>
  <div id="status"></div>
</div>

<script>
const PALETTE = ['#E5E5EA','#6BA3D6','#D97766','#78B894','#C8A464','#A78EC9'];
let state = { bridgeUrl: '', sources: [], discoveredCalendars: [], apps: [], dock: [], taiwanHolidaysUrl: '' };

async function load() {
  const res = await fetch('/api/config');
  state = await res.json();
  document.getElementById('bridgeUrl').value = state.bridgeUrl || '';
  document.getElementById('weatherAuto').checked = state.weatherAuto !== false;
  document.getElementById('weatherCity').value = state.weatherCity || '';
  toggleWeatherCityInput();
  document.getElementById('is24Hour').checked = !!state.is24Hour;
  document.getElementById('showMobileApps').checked = !!state.showMobileApps;
  document.getElementById('syncMinutes').value = String(state.syncIntervalMinutes || 30);
  renderDiscovered();
  renderSources();
  renderDock();
}

function renderDiscovered() {
  const wrap = document.getElementById('discoveredWrap');
  const el = document.getElementById('discoveredCals');
  const list = state.discoveredCalendars || [];
  if (!list.length) {
    wrap.style.display = 'none';
    return;
  }
  wrap.style.display = 'block';
  el.innerHTML = list.map((c, i) => `
    <div class="app-chip ${'$'}{c.enabled ? 'selected' : 'dim'}" onclick="toggleDiscovered(${'$'}{i})">
      <span class="cal-dot" style="background:${'$'}{esc(c.colorHex)}"></span>
      <span style="overflow:hidden;text-overflow:ellipsis;white-space:nowrap;flex:1;">${'$'}{esc(c.name)}</span>
      <span>${'$'}{c.enabled ? '✓' : '—'}</span>
    </div>
  `).join('');
}

function toggleDiscovered(i) {
  state.discoveredCalendars[i].enabled = !state.discoveredCalendars[i].enabled;
  renderDiscovered();
}

function toggleWeatherCityInput() {
  const auto = document.getElementById('weatherAuto').checked;
  document.getElementById('weatherCityWrap').style.display = auto ? 'none' : 'block';
}

function pickCity(name) {
  document.getElementById('weatherAuto').checked = false;
  document.getElementById('weatherCity').value = name;
  toggleWeatherCityInput();
}

function renderSources() {
  const el = document.getElementById('sources');
  if (!state.sources.length) {
    el.innerHTML = '<p class="hint">尚未新增額外 .ics 日曆。</p>';
    return;
  }
  el.innerHTML = state.sources.map((s, idx) => `
    <div class="src-item">
      <div class="row">
        <input type="text" value="${'$'}{esc(s.name)}" placeholder="日曆名稱"
          style="flex:1;" oninput="state.sources[${'$'}{idx}].name=this.value">
        <button class="btn btn-danger" type="button" onclick="removeSource(${'$'}{idx})">移除</button>
      </div>
      <div class="row">
        <input type="url" value="${'$'}{esc(s.url)}" placeholder="https://calendar.google.com/calendar/ical/.../basic.ics"
          oninput="state.sources[${'$'}{idx}].url=this.value">
      </div>
      <div class="row" style="margin-bottom:0; justify-content:space-between;">
        <div class="row" style="margin-bottom:0;">
          ${'$'}{PALETTE.map(c => `<span class="color-dot ${'$'}{s.colorHex===c?'active':''}" style="background:${'$'}{c}" onclick="setColor(${'$'}{idx},'${'$'}{c}')"></span>`).join('')}
        </div>
        <label style="font-size:13px;color:#8e8e93;">
          <input type="checkbox" ${'$'}{s.enabled!==false?'checked':''} onchange="state.sources[${'$'}{idx}].enabled=this.checked"> 啟用
        </label>
      </div>
    </div>
  `).join('');
}

function renderDock() {
  const el = document.getElementById('dockApps');
  el.innerHTML = state.apps.map(a => {
    const idx = state.dock.indexOf(a.packageName);
    const sel = idx >= 0;
    return `<div class="app-chip ${'$'}{sel?'selected':''}" onclick="toggleDock('${'$'}{esc(a.packageName)}')">
      <span>${'$'}{sel ? (idx + 1) + '.' : '○'}</span>
      <span style="overflow:hidden;text-overflow:ellipsis;white-space:nowrap;">${'$'}{esc(a.label)}</span>
    </div>`;
  }).join('');
}

function toggleDock(pkg) {
  const i = state.dock.indexOf(pkg);
  if (i >= 0) state.dock.splice(i, 1);
  else if (state.dock.length < 7) state.dock.push(pkg);
  renderDock();
}

function addSource() {
  const color = PALETTE[state.sources.length % PALETTE.length];
  state.sources.push({ id: 'cal_' + Date.now(), name: '', url: '', colorHex: color, enabled: true });
  renderSources();
}

function addTaiwanHolidays() {
  if (state.sources.some(s => s.url === state.taiwanHolidaysUrl)) return;
  state.sources.push({ id: 'tw_holidays', name: '台灣國定假日', url: state.taiwanHolidaysUrl, colorHex: '#D97766', enabled: true });
  renderSources();
}

function removeSource(i) { state.sources.splice(i, 1); renderSources(); }
function setColor(i, c) { state.sources[i].colorHex = c; renderSources(); }

async function saveAll() {
  const st = document.getElementById('status');
  st.textContent = '同步中（首次讀取多人日曆可能需要數秒）...';
  try {
    const disabledIds = (state.discoveredCalendars || []).filter(c => !c.enabled).map(c => c.id);
    const res = await fetch('/api/config', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        bridgeUrl: document.getElementById('bridgeUrl').value.trim(),
        sources: state.sources,
        disabledCalendarIds: disabledIds,
        dock: state.dock,
        weatherAuto: document.getElementById('weatherAuto').checked,
        weatherCity: document.getElementById('weatherCity').value,
        is24Hour: document.getElementById('is24Hour').checked,
        showMobileApps: document.getElementById('showMobileApps').checked,
        syncIntervalMinutes: Number(document.getElementById('syncMinutes').value)
      })
    });
    const data = await res.json();
    if (data.ok) {
      if (Array.isArray(data.discoveredCalendars)) {
        state.discoveredCalendars = data.discoveredCalendars;
        renderDiscovered();
      }
      st.textContent = '已儲存並同步到電視（共載入 ' + data.eventCount + ' 筆行程）';
    } else {
      st.textContent = '錯誤：' + (data.error || '儲存失敗');
    }
  } catch (e) {
    st.textContent = '連線失敗，請確認電視設定視窗仍在開啟狀態。';
  }
}

function esc(s) { return String(s||'').replace(/[&<>"']/g, m => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[m])); }
load();
</script>
</body>
</html>
""".trimIndent()
}
