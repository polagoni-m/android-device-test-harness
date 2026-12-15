import json
import os

from dth import repro
from dth.adb import CommandRecord
from dth.fake import make_device
from dth.scrub import scrub_text


def rec(*argv, rc=0, d=0.1):
    return CommandRecord(0.0, list(argv), rc, d, 1)


def test_collapse_polling():
    rs = [rec("shell", "getprop", "x"), rec("shell", "getprop", "x"), rec("shell", "ls")]
    out = repro.collapse(rs)
    assert [(r.argv[-1], n) for r, n in out] == [("x", 2), ("ls", 1)]


def test_render_script_is_bash_and_quoted():
    s = repro.render_script(
        [
            rec("shell", "am start -n a/.B"),
            rec("shell", "sleep 9", rc=None),
            CommandRecord(0.0, ["logcat", "-v", "threadtime"], None, 0.0, 1),
            rec("logcat", "-c"),
        ],
        "t::x",
    )
    assert s.startswith("#!/usr/bin/env bash")
    assert "adb -s \"$SERIAL\" shell 'am start -n a/.B'  # rc=0" in s
    assert "# timeout" in s
    assert "logcat -v threadtime &  # streaming capture" in s
    assert "logcat -c  # rc=0" in s


def test_create_bundle_writes_snapshot_and_tolerates_errors(tmp_path):
    dev, fake = make_device()
    fake.on(r"^shell getprop$", (0, "[ro.hardware]: [ranchu]\n", ""))
    fake.on(r"^logcat -d", (0, "12-15 I x: y\n", ""))
    fake.on(r"^shell dumpsys", (0, "dump\n", ""))
    fake.on(r"^shell dumpsys -t \d+ sensorservice", (1, "", "Can't find service: sensorservice"))
    fake.on(r"^shell ls -l /data/tombstones", (0, "", ""))
    fake.on(r"^shell cat /proc/uptime", (0, "12.0 3.0\nLinux version 6.1\n", ""))
    fake.on(r"^shell id -u", (0, "2000\n", ""))
    cmds = [rec("shell", "am start -n a/.B"), rec("shell", "pidof a")]
    d = repro.create_bundle(dev, tmp_path, "tests/device/test_x.py::test_y", cmds, "AssertionError: boom")
    names = {p.name for p in d.iterdir()}
    assert {
        "repro.sh",
        "commands.json",
        "failure.txt",
        "getprop.txt",
        "logcat_all.txt",
        "logcat_crash.txt",
        "dumpsys_battery.txt",
        "manifest.json",
    } <= names
    assert "dmesg_tail.txt" not in names  # not root
    m = json.loads((d / "manifest.json").read_text())
    assert "dumpsys_sensorservice.txt" in m["errors"]
    assert os.access(d / "repro.sh", os.X_OK)
    # snapshot commands must not leak into the replay script
    assert "getprop" not in (d / "repro.sh").read_text()


def test_safe_name():
    assert repro.safe_name("tests/device/test_a.py::test_b[x-1]") == "tests_device_test_a.py_test_b_x-1"


def test_scrub_home():
    home = os.path.expanduser("~")
    assert home not in scrub_text(f"{home}/android-sdk/platform-tools/adb")
