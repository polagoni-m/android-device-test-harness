#!/usr/bin/env bash
# Start the AVD headless and block until Android reports boot completed.
#   DTH_AVD=dth_api34  DTH_PORT=5554
#   DTH_ALLOW_TCG=1    fall back to software CPU emulation when /dev/kvm is not usable
#                      (works, but boots take tens of minutes instead of tens of seconds)
set -euo pipefail

SDK="${ANDROID_HOME:-$HOME/android-sdk}"
AVD="${DTH_AVD:-dth_api34}"
PORT="${DTH_PORT:-5554}"
SERIAL="emulator-$PORT"
ADB="$SDK/platform-tools/adb"
LOG="${DTH_EMU_LOG:-/tmp/dth-emulator-$PORT.log}"
BOOT_TIMEOUT="${DTH_BOOT_TIMEOUT:-600}"

accel=()
if [[ -r /dev/kvm && -w /dev/kvm ]]; then
  echo "accel: KVM"
elif [[ "${DTH_ALLOW_TCG:-0}" == "1" ]]; then
  echo "accel: none (/dev/kvm not usable) -> software CPU emulation (TCG)"
  export ANDROID_I_WANT_MY_TCG=yes
  accel=(-accel off)
  BOOT_TIMEOUT="${DTH_BOOT_TIMEOUT:-3600}"
else
  echo "/dev/kvm is not usable by $(id -un). Either join the kvm group or set DTH_ALLOW_TCG=1." >&2
  exit 2
fi

"$ADB" start-server >/dev/null
t0=$(date +%s)
nohup "$SDK/emulator/emulator" -avd "$AVD" -port "$PORT" -no-window -no-audio -no-boot-anim \
  -no-snapshot -gpu swiftshader_indirect "${accel[@]}" >"$LOG" 2>&1 &
echo $! >"/tmp/dth-emulator-$PORT.pid"
echo "emulator pid $(cat /tmp/dth-emulator-$PORT.pid), log $LOG"

while :; do
  el=$(( $(date +%s) - t0 ))
  if ! kill -0 "$(cat /tmp/dth-emulator-$PORT.pid)" 2>/dev/null; then
    echo "emulator exited during boot; last log lines:" >&2; tail -20 "$LOG" >&2; exit 1
  fi
  bc=$(timeout 10 "$ADB" -s "$SERIAL" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)
  [[ "$bc" == "1" ]] && break
  (( el > BOOT_TIMEOUT )) && { echo "boot timeout after ${el}s" >&2; exit 1; }
  sleep 5
done
echo "boot_completed after $(( $(date +%s) - t0 ))s (cold start incl. emulator launch) on $SERIAL"
