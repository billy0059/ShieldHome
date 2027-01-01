/**
 * Shield Home — Google Calendar Family Bridge (Google Apps Script)
 *
 * 一勞永逸同步多人的 Gmail 行事曆（無 OAuth 過期問題、免建 Google Cloud 專案）：
 * 1. 打開 https://script.google.com/ → 點「新專案」→ 把整份程式碼貼上去取代原本內容 → 儲存。
 * 2. 右上角「部署」→「新增部署作業」→ 類型選「網頁應用程式」：
 *    - 執行身分：「我」
 *    - 誰可以存取：「所有人」（放心，網址本身含有高強度隨機雜湊碼；也可在下方設定 SECRET_KEY 加雙重保護）
 * 3. 首次部署會跳出授權視窗：點「審查權限」→ 選你的 Google 帳號 →「進階」→「前往未命名專案（不安全）」→「允許」。
 * 4. 複製產出的「網頁應用程式網址」（https://script.google.com/macros/s/.../exec），
 *    在電視點「日曆／天氣」掃 QR Code 貼進「Google 家庭日曆橋接網址」即可！
 *
 * 加入家人／伴侶的 Gmail 日曆（以後完全不用再動電視設定）：
 * - 請家人在電腦或手機版 Google 日曆 → 設定 → 共用對象 → 加入你的 Gmail（「查看所有活動詳細資料」）。
 * - 你的 Google 日曆出現對方的日曆後，電視下次同步（或按「立即同步」）就會自動出現對方的行程與顏色！
 */

// 選填：若想加一層密碼保護，可在此填入自訂密鑰（例如 "my-family-2027"），
// 貼到電視的網址最後加上 ?key=my-family-2027 即可；留空 "" 則直接透過部署網址存取。
const SECRET_KEY = "";

// 同步範圍：往前 2 個月 ～ 往後 24 個月（確保「接下來」永遠抓得到未來行程）
const MONTHS_BACK = 2;
const MONTHS_AHEAD = 24;

// 選填：想要在腳本端直接排除的日曆名稱關鍵字（例如 ["生日", "Contacts"]），
// 留空 [] 則全部傳到電視，可在電視或手機設定頁個別勾選開關。
const EXCLUDE_CALENDAR_NAMES = [];

function doGet(e) {
  if (SECRET_KEY && (!e || !e.parameter || e.parameter.key !== SECRET_KEY)) {
    return ContentService
      .createTextOutput(JSON.stringify({ error: "Unauthorized" }))
      .setMimeType(ContentService.MimeType.JSON);
  }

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

    // 只同步在 Google 日曆側邊欄有打勾顯示（或由自己擁有／被共用）的日曆；
    // 若想連隱藏的也抓進來在電視選，可直接保留所有 cal。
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
        // 用腳本時區格式化純日期 yyyy-MM-dd，避免 UTC 偏移造成日期提早一天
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

  const payload = {
    version: 2,
    generatedAt: Utilities.formatDate(now, tz, "yyyy-MM-dd'T'HH:mm:ssXXX"),
    timezone: tz,
    calendars: calendarsOut,
    events: eventsOut
  };

  return ContentService
    .createTextOutput(JSON.stringify(payload))
    .setMimeType(ContentService.MimeType.JSON);
}
