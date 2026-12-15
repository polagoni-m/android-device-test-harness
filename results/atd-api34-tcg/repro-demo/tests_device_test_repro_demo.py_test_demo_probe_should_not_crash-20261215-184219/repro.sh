#!/usr/bin/env bash
# Replay of the adb command sequence issued by: tests/device/test_repro_demo.py::test_demo_probe_should_not_crash
# Usage: SERIAL=emulator-5554 ./repro.sh
set -u
SERIAL="${SERIAL:-emulator-5554}"

adb -s "$SERIAL" shell 'am force-stop dev.dth.probe'  # rc=0, 2.53s
adb -s "$SERIAL" logcat -b main -b system -b crash -b events -c  # rc=0, 1.25s
adb -s "$SERIAL" shell 'input keyevent KEYCODE_WAKEUP'  # rc=0, 2.30s
adb -s "$SERIAL" shell 'wm dismiss-keyguard'  # rc=0, 1.85s
adb -s "$SERIAL" shell 'input keyevent KEYCODE_MENU'  # rc=0, 1.37s
adb -s "$SERIAL" shell 'am start -W -n dev.dth.probe/.MainActivity --es mode crash'  # rc=0, 12.26s
adb -s "$SERIAL" logcat -d -v threadtime -b crash  # rc=0, 1.39s
adb -s "$SERIAL" logcat -d -v threadtime -b main -b system -b crash  # rc=0, 1.46s
