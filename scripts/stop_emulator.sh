#!/usr/bin/env bash
# Stop the emulator started by start_emulator.sh (console `kill`, then the pid as a fallback).
set -uo pipefail
SDK="${ANDROID_HOME:-$HOME/android-sdk}"
PORT="${DTH_PORT:-5554}"
PIDF="/tmp/dth-emulator-$PORT.pid"
timeout 20 "$SDK/platform-tools/adb" -s "emulator-$PORT" emu kill >/dev/null 2>&1 || true
if [[ -f "$PIDF" ]]; then
  pid=$(cat "$PIDF")
  for _ in $(seq 1 30); do kill -0 "$pid" 2>/dev/null || break; sleep 1; done
  kill "$pid" 2>/dev/null || true
  rm -f "$PIDF"
fi
echo "emulator-$PORT stopped"
