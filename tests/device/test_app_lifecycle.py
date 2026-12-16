"""Install / launch / crash detection, observed only through adb."""

import re

import pytest

from dth import parsers
from dth.device import wait_until

PKG = "dev.dth.probe"


def test_install_and_cold_launch(device, launch, metrics, scale):
    r = launch("idle")
    assert r.get("Status") == "ok", r
    log = device.wait_for_log(r"DTH_PROBE.*STARTED mode=idle", timeout=60 * scale)
    pid = device.pidof(PKG)
    assert pid is not None
    m = re.search(r"STARTED mode=idle pid=(\d+)", log)
    assert m and int(m.group(1)) == pid, "pid in app log must match pidof"
    metrics.setdefault("app", {})["cold_launch_total_ms"] = r.get("TotalTime")
    metrics["app"]["launch_state"] = r.get("LaunchState")
    # Only the probe's own crashes count: right after a cold boot under software
    # emulation, system apps (e.g. com.android.phone) can ANR on their own.
    assert [c for c in device.crashes() if c.process == PKG] == []


def test_java_crash_is_detected(device, launch, metrics, scale):
    launch("crash")
    log = device.wait_for_log(r"FATAL EXCEPTION", timeout=60 * scale, buffers=("crash",))
    crashes = [c for c in parsers.find_crashes(log) if c.process == PKG]
    assert len(crashes) == 1, crashes
    c = crashes[0]
    assert c.kind == "java"
    assert c.summary.startswith("java.lang.IllegalStateException: DTH_PROBE intentional crash")
    # the process must be gone, and the framework must have filed the crash in dropbox
    wait_until(lambda: device.pidof(PKG) is None, 30 * scale, what="crashed process to exit")
    dropbox = device.dumpsys("dropbox", "--print", "data_app_crash", timeout=60)
    assert PKG in dropbox
    metrics.setdefault("crash", {})["java"] = {"pid": c.pid, "summary": c.summary}


@pytest.mark.root
def test_native_crash_detected(device, launch, need_root, metrics, scale):
    """SIGSEGV the app process; debuggerd must report it and the process must die.

    The tombstone file is checked too, but only reported: with software CPU
    emulation crash_dump can take long enough that tombstoned drops the dump
    ("failed to notify tombstoned of completion"), see README.
    """
    launch("idle")
    device.wait_for_log(r"DTH_PROBE.*STARTED", timeout=60 * scale)
    pid = device.pidof(PKG)
    assert pid
    before = device.tombstone_mtimes()
    device.shell(f"kill -SEGV {pid}")

    # 1) debuggerd's crash report in logcat names our pid and the signal
    log = device.wait_for_log(
        rf"pid: {pid}, tid: \d+, name: .*>>> dev\.dth\.probe <<<[\s\S]*signal 11",
        timeout=120 * scale,
        buffers=("crash", "main", "system"),
    )
    native = [c for c in parsers.find_crashes(log) if c.kind == "native" and c.pid == pid]
    assert native and native[0].signal == "SIGSEGV"
    # 2) zygote reaps it with signal 11, and it is gone
    device.wait_for_log(
        rf"Process {pid} exited due to signal 11", timeout=60 * scale, buffers=("main", "system")
    )
    wait_until(lambda: device.pidof(PKG) != pid, 30 * scale, what="crashed process gone")

    # 3) tombstone file (reported, not asserted)
    hdr: dict = {}
    for name, t in device.tombstone_mtimes().items():
        if before.get(name) != t:
            hdr = parsers.parse_tombstone(device.shell(f"cat /data/tombstones/{name}", timeout=60))
            if hdr.get("pid") == pid:
                hdr["file"] = name
                break
    dropped = "failed to notify tombstoned" in device.logcat_dump(("main", "system", "crash"))
    metrics.setdefault("crash", {})["native"] = {
        "pid": pid,
        "signal": native[0].signal,
        "tombstone_file": hdr.get("file"),
        "tombstoned_notify_failed": dropped,
    }


def test_reinstall_keeps_package_and_clears_crash(device, probe, probe_apk, launch, scale):
    device.install(probe_apk, timeout=300)
    assert device.is_installed(PKG)
    r = launch("idle")
    assert r.get("Status") == "ok"
    device.wait_for_log(r"DTH_PROBE.*STARTED mode=idle", timeout=60 * scale)
    assert [c for c in device.crashes() if c.process == PKG] == []
