#!/usr/bin/env bash
set -euo pipefail

if [[ $# -lt 1 ]]; then
  echo "用法: $0 <SHIELD_IP>"
  exit 1
fi

SHIELD_IP="$1"
WATSON_PKG="com.google.android.tvlauncher"

echo "==> 連線到 Shield ($SHIELD_IP:5555)..."
adb connect "${SHIELD_IP}:5555"
adb -s "${SHIELD_IP}:5555" wait-for-device

echo "==> 重新啟用原廠 Watson Launcher ($WATSON_PKG)..."
adb -s "${SHIELD_IP}:5555" shell pm enable --user 0 "$WATSON_PKG"
adb -s "${SHIELD_IP}:5555" shell cmd package set-home-activity "${WATSON_PKG}/.MainActivity" || true
adb -s "${SHIELD_IP}:5555" shell input keyevent KEYCODE_HOME

echo "✓ 已還原原廠 Android TV 首頁！"
