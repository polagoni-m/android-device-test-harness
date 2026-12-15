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
    assert device.crashes() == []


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
    dropbox = device.shell("dumpsys dropbox --print data_app_crash", timeout=60)
    assert PKG in dropbox
    metrics.setdefault("crash", {})["java"] = {"pid": c.pid, "summary": c.summary}


@pytest.mark.root
def test_native_crash_produces_tombstone(device, launch, need_root, metrics, scale):
    """SIGSEGV the app process; debuggerd must write a tombstone naming it."""
    launch("idle")
    device.wait_for_log(r"DTH_PROBE.*STARTED", timeout=60 * scale)
    pid = device.pidof(PKG)
    assert pid
    before = device.tombstone_mtimes()
    device.shell(f"kill -SEGV {pid}")

    new: list[str] = []

    def tombstone_written() -> bool:
        now = device.tombstone_mtimes()
        new[:] = sorted(n for n, t in now.items() if before.get(n) != t)
        return bool(new)

    wait_until(tombstone_written, 90 * scale, interval=2, what="new tombstone")
    hdr = {}
    for name in new:
        hdr = parsers.parse_tombstone(device.shell(f"cat /data/tombstones/{name}", timeout=60))
        if hdr.get("pid") == pid:
            break
    assert hdr.get("pid") == pid, hdr
    assert hdr.get("process") == PKG and hdr.get("signal") == "SIGSEGV"
    # the same crash is visible in logcat via the DEBUG tag (crash buffer)
    log = device.wait_for_log(r">>> dev\.dth\.probe <<<", timeout=60 * scale, buffers=("crash", "main"))
    native = [c for c in parsers.find_crashes(log) if c.kind == "native" and c.pid == pid]
    assert native and native[0].signal == "SIGSEGV"
    metrics.setdefault("crash", {})["native"] = {"pid": pid, "tombstone": new[-1], "signal": hdr["signal"]}


def test_reinstall_keeps_package_and_clears_crash(device, probe, probe_apk, launch, scale):
    device.install(probe_apk, timeout=300)
    assert device.is_installed(PKG)
    r = launch("idle")
    assert r.get("Status") == "ok"
    device.wait_for_log(r"DTH_PROBE.*STARTED mode=idle", timeout=60 * scale)
    assert [c for c in device.crashes() if c.process == PKG] == []
