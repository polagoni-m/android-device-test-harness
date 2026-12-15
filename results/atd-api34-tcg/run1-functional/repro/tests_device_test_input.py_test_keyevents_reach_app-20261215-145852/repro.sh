#!/usr/bin/env bash
# Replay of the adb command sequence issued by: tests/device/test_input.py::test_keyevents_reach_app
# Usage: SERIAL=emulator-5554 ./repro.sh
set -u
SERIAL="${SERIAL:-emulator-5554}"

adb -s "$SERIAL" shell 'am force-stop dev.dth.probe'  # rc=0, 3.41s
adb -s "$SERIAL" logcat -b main -b system -b crash -b events -c  # rc=0, 1.74s
adb -s "$SERIAL" shell 'input keyevent KEYCODE_WAKEUP'  # rc=0, 2.97s
adb -s "$SERIAL" shell 'wm dismiss-keyguard'  # rc=0, 3.09s
adb -s "$SERIAL" shell 'input keyevent KEYCODE_MENU'  # rc=0, 2.45s
adb -s "$SERIAL" shell 'am start -W -n dev.dth.probe/.MainActivity --es mode idle'  # rc=0, 13.38s
adb -s "$SERIAL" logcat -d -v threadtime -b main -b system -b crash  # rc=0, 1.57s
adb -s "$SERIAL" shell 'dumpsys window | grep -E '"'"'mCurrentFocus='"'"''  # rc=0, 2.38s, polled 58x
