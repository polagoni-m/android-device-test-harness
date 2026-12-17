#!/usr/bin/env bash
# Run the Appium (UiAutomator2) e2e suite against a booted emulator and build the
# trace matrix. Starts an Appium server for the run and stops it afterwards.
#
#   java/scripts/run_e2e.sh [extra gradle args]
#   APPIUM=/path/to/appium   Appium 2+/3+/4 CLI with the uiautomator2 driver installed
#   APPIUM_PORT=4723  DTH_SERIAL=emulator-5554  DTH_TIMEOUT_SCALE=4 (software emulation)
#
# Needs: a booted emulator (scripts/start_emulator.sh), app/build/dth-probe.apk
# (scripts/build_probe_apk.sh), ANDROID_HOME, a JDK 17+.
set -uo pipefail
cd "$(dirname "$0")/.."
ROOT="$(cd .. && pwd)"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/android-sdk}" ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/android-sdk}}"
APPIUM="${APPIUM:-appium}"
PORT="${APPIUM_PORT:-4723}"
SERIAL="${DTH_SERIAL:-emulator-5554}"
LOG="build/appium.log"
mkdir -p build

command -v "$APPIUM" >/dev/null || { echo "appium not found (set APPIUM=)" >&2; exit 2; }
[[ -f "$ROOT/app/build/dth-probe.apk" ]] || "$ROOT/scripts/build_probe_apk.sh"
bc=$("$ANDROID_HOME/platform-tools/adb" -s "$SERIAL" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')
[[ "$bc" == "1" ]] || { echo "$SERIAL is not booted (scripts/start_emulator.sh)" >&2; exit 2; }

"$APPIUM" server --address 127.0.0.1 --port "$PORT" --log-no-colors --log-timestamp >"$LOG" 2>&1 &
APPIUM_PID=$!
trap 'kill $APPIUM_PID 2>/dev/null; wait $APPIUM_PID 2>/dev/null' EXIT
for _ in $(seq 60); do
  curl -fsS "http://127.0.0.1:$PORT/status" >/dev/null 2>&1 && break
  kill -0 $APPIUM_PID 2>/dev/null || { echo "appium exited:"; tail -20 "$LOG"; exit 1; }
  sleep 1
done
echo "appium $("$APPIUM" -v) on :$PORT (pid $APPIUM_PID), log java/$LOG"

./gradlew --no-daemon e2eTest \
  -Ddth.appium.url="http://127.0.0.1:$PORT" -Ddth.serial="$SERIAL" \
  -Ddth.timeoutScale="${DTH_TIMEOUT_SCALE:-1}" "$@"
rc=$?
./gradlew --no-daemon -q traceMatrix || true
echo "e2eTest rc=$rc; JUnit XML in java/build/test-results/e2eTest, trace matrix in java/build/trace/"
exit $rc
