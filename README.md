# Shield Home — 極簡無廣告 Android TV 月曆啟動器

專為 **NVIDIA Shield TV Pro 2019（Android TV 11）** 打造的極簡原生 Launcher，視覺風格參考 CleanYourTV Default 主題（純黑底色、克制字體、微光環境色、底部圓角快捷列），首頁直接整合 **Google 行事曆月曆（週日起始）與行程清單**。

## 特色

- **無廣告、極輕量**：原生 Kotlin + Android View，無任何廣告、追蹤、背景常駐服務。
- **首頁即月曆（週日～週六）**：
  - 左側 6×7 月曆格支援遙控器 D-Pad 游標選日、自動跨月、每格顯示行程色點與短標題預覽。
  - 右側即時顯示所選日期的完整行程 ＋ 未來 21 天即將到來的行程。
  - 本機磁碟快取：開機瞬間顯示快取月曆，背景自動同步更新。
- **手機掃 QR Code 設定（免拿遙控器打長網址）**：
  - 按首頁上方「**日曆設定**」會顯示 QR Code，只在開啟該視窗時啟動區域網路設定頁，關閉即停止。
  - 支援多組 **Google 日曆私密 `.ics` 網址**、**一鍵加入台灣國定假日**、也相容 **Google Apps Script JSON** 網址。
  - 手機端同時可調整底部快捷列 App 與時鐘格式。
- **CleanYourTV 風格底部快捷列 ＋ 全部 App**：
  - 開機焦點直接落在第一個常用 App，按上鍵逛月曆，按下鍵開全部 App 格線，長按 OK 鍵可釘選／排序／隱藏 App。

## 安裝到 NVIDIA Shield TV Pro 2019

1. **在 Shield 開啟網路偵錯**：
   - `設定` → `裝置偏好設定` → `關於` → 在「版本號碼」連續按 OK 7 次開啟開發人員選項。
   - 回到 `開發人員選項` → 開啟 **網路偵錯（Network debugging）**，記下顯示的 IP（例如 `192.168.1.50`）。
2. **在電腦執行安裝腳本（會自動設為預設首頁並停用原廠 Watson Launcher，不解除安裝）**：
   - macOS / Linux：
     ```bash
     chmod +x scripts/install-shield.sh scripts/restore-shield.sh
     ./scripts/install-shield.sh 192.168.1.50
     ```
   - Windows PowerShell：
     ```powershell
     .\scripts\install-shield.ps1 -ShieldIp 192.168.1.50
     ```
   - Shield 畫面彈出「允許偵錯」時按 **永遠允許**。
   - 安裝腳本**只停用 `com.google.android.tvlauncher`**，絕不動 `com.google.android.tvrecommendations` 或 NVIDIA 音效／AI 畫質升頻／遙控器服務。
3. **一鍵還原原廠首頁**：
   ```bash
   ./scripts/restore-shield.sh 192.168.1.50
   ```

## 如何串接 Google 行事曆（無 OAuth 過期問題）

1. 在電視首頁按上方「**日曆設定**」，手機掃描畫面上的 QR Code（需與 Shield 在同一個 Wi-Fi）。
2. 電腦打開 [Google 日曆](https://calendar.google.com/) → 右上齒輪「設定」→ 左側點選你的日曆 → 捲動到「**整合日曆**」→ 複製「**iCal 格式的私密網址**」。
3. 貼到手機設定頁並選一個沉穩色標，按「**儲存並立即同步到電視**」即可（也可順手按「＋ 加入台灣國定假日」）。

## 自行編譯 APK

需要 JDK 17+ 與 Android SDK Platform 34：

```bash
gradle testDebugUnitTest assembleRelease
```

編譯完成後的 APK 位於 `app/build/outputs/apk/release/app-release.apk`。
