#!/usr/bin/env bash
set -euo pipefail

if [[ $# -lt 1 ]]; then
  echo "用法: $0 <SHIELD_IP> [APK_PATH]"
  echo "範例: $0 192.168.1.50"
  exit 1
fi

SHIELD_IP="$1"
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
if [[ $# -ge 2 ]]; then
  APK_PATH="$2"
elif [[ -f "${SCRIPT_DIR}/../ShieldHome-v1.0.0.apk" ]]; then
  APK_PATH="${SCRIPT_DIR}/../ShieldHome-v1.0.0.apk"
else
  APK_PATH="${SCRIPT_DIR}/../app/build/outputs/apk/release/app-release.apk"
fi
PKG="tw.shield.home"
HOME_COMPONENT="${PKG}/.MainActivity"
WATSON_PKG="com.google.android.tvlauncher"

if [[ ! -f "$APK_PATH" ]]; then
  echo "找不到 APK：$APK_PATH"
  echo "請先執行 ./gradlew assembleRelease（或 gradle assembleRelease）"
  exit 1
fi

echo "==> 1. 連線到 NVIDIA Shield TV Pro ($SHIELD_IP:5555)..."
adb connect "${SHIELD_IP}:5555"
adb -s "${SHIELD_IP}:5555" wait-for-device

echo "==> 2. 安裝 Shield Home APK..."
adb -s "${SHIELD_IP}:5555" install -r "$APK_PATH"

echo "==> 3. 確認 Shield Home 已註冊為 HOME..."
if ! adb -s "${SHIELD_IP}:5555" shell cmd package query-activities -a android.intent.action.MAIN -c android.intent.category.HOME | grep -q "$PKG"; then
  echo "錯誤：系統未辨識 $PKG 為 HOME，已中止，未停用原廠啟動器。"
  exit 1
fi

echo "==> 4. 設定為預設主畫面並停用原廠 Watson Launcher ($WATSON_PKG)..."
echo "    （不會動到 com.google.android.tvrecommendations 或任何 NVIDIA 核心服務）"
adb -s "${SHIELD_IP}:5555" shell cmd package set-home-activity "$HOME_COMPONENT"
adb -s "${SHIELD_IP}:5555" shell pm disable-user --user 0 "$WATSON_PKG"

echo "==> 5. 啟動新的首頁..."
adb -s "${SHIELD_IP}:5555" shell am start -a android.intent.action.MAIN -c android.intent.category.HOME "$HOME_COMPONENT"

echo ""
echo "✓ 完成！原廠廣告首頁已停用（未解除安裝），新首頁已生效。"
echo "  如需還原原廠 Watson Launcher，隨時執行："
echo "  $(dirname "$0")/restore-shield.sh $SHIELD_IP"
echo ""
echo "  建議完成後到 Shield「設定 → 裝置偏好設定 → 開發人員選項」關閉網路偵錯。"
