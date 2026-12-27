#!/usr/bin/env bash
# Reproduces the phone install scenarios with adb and records the exact results.
set -u
OUT="${1:-install-diag.txt}"
: > "$OUT"
log() { echo "$*" | tee -a "$OUT"; }
try() {
  local label="$1"; shift
  local out
  out="$(timeout 300 adb "$@" 2>&1)"
  log "[$label] adb $* -> $(echo "$out" | grep -E 'Success|Failure|INSTALL_|Error' | tail -n 1)"
}
log "device abilist: $(adb shell getprop ro.product.cpu.abilist | tr -d '\r')"
log "sdk: $(adb shell getprop ro.build.version.sdk | tr -d '\r')"

adb uninstall org.zenconverter.app >/dev/null 2>&1 || true
adb uninstall org.zenconverter.app.ahura >/dev/null 2>&1 || true

try "1 upstream v0.2.6 (Jason key, arm64)" install apks/upstream.apk
try "2 fork 6aa46f8 debug OVER upstream" install -r apks/old-debug.apk
adb uninstall org.zenconverter.app >/dev/null 2>&1 || true
try "3 fork 6aa46f8 debug, clean device" install apks/old-debug.apk
adb uninstall org.zenconverter.app >/dev/null 2>&1 || true
try "4 upstream reinstalled" install apks/upstream.apk
try "5 universal release next to upstream" install apks/universal.apk
log "installed: $(adb shell pm list packages | grep zenconverter | tr -d '\r' | tr '\n' ' ')"
log "universal primaryCpuAbi: $(adb shell dumpsys package org.zenconverter.app.ahura | grep -m1 primaryCpuAbi | tr -d '\r' | xargs)"

adb logcat -c || true
adb shell am start -W -n org.zenconverter.app.ahura/org.zenconverter.app.MainActivity 2>&1 | tr -d '\r' | tee -a "$OUT"
sleep 10
pid="$(adb shell pidof org.zenconverter.app.ahura | tr -d '\r')"
log "universal app running after 10 s: ${pid:-NO}"
crash="$(adb logcat -d -b crash 2>/dev/null | grep -A5 'org.zenconverter.app.ahura' | head -n 20)"
log "crash buffer: ${crash:-none}"
exit 0
