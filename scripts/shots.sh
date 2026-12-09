#!/bin/bash
set -x
adb install -r apk/thermal-hud-debug.apk
adb shell appops set com.rez.thermalhud SYSTEM_ALERT_WINDOW allow
adb shell pm grant com.rez.thermalhud android.permission.POST_NOTIFICATIONS || true
adb shell am start -n com.rez.thermalhud/.MainActivity --ez show_overlay true
sleep 8
mkdir -p shots
adb exec-out screencap -p > shots/1-app-with-overlay.png
adb shell input keyevent KEYCODE_HOME
sleep 4
adb exec-out screencap -p > shots/2-compact.png
adb shell input tap 110 185
sleep 4
adb exec-out screencap -p > shots/3-expanded.png
adb shell dumpsys window | grep -i thermalhud | head -5 || true
ls -la shots
