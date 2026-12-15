#!/usr/bin/env bash
# Replay of the adb command sequence issued by: tests/device/test_input.py::test_tap_reaches_app_at_injected_coordinates
# Usage: SERIAL=emulator-5554 ./repro.sh
set -u
SERIAL="${SERIAL:-emulator-5554}"

adb -s "$SERIAL" shell 'am force-stop dev.dth.probe'  # rc=0, 2.82s
adb -s "$SERIAL" logcat -b main -b system -b crash -b events -c  # rc=0, 1.50s
adb -s "$SERIAL" shell 'input keyevent KEYCODE_WAKEUP'  # rc=0, 2.86s
adb -s "$SERIAL" shell 'wm dismiss-keyguard'  # rc=0, 2.36s
adb -s "$SERIAL" shell 'input keyevent KEYCODE_MENU'  # rc=0, 3.14s
adb -s "$SERIAL" shell 'am start -W -n dev.dth.probe/.MainActivity --es mode idle'  # rc=0, 15.21s
adb -s "$SERIAL" logcat -d -v threadtime -b main -b system -b crash  # rc=0, 2.31s
adb -s "$SERIAL" shell 'dumpsys window | grep -E '"'"'mCurrentFocus='"'"''  # rc=0, 3.40s, polled 90x
