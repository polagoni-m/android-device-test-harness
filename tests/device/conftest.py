"""Fixtures for black-box tests against an attached device (the Android Emulator).

Environment:
  DTH_SERIAL          adb serial (default: first device in `adb devices`)
  DTH_PROBE_APK       probe APK path (default: app/build/dth-probe.apk)
  DTH_RESULTS         run output directory (default: results/latest)
  DTH_TIMEOUT_SCALE   multiply boot / recovery budgets (slow hosts, software CPU emulation)
  DTH_REPRO_ALWAYS=1  write a repro bundle even for passing tests
  DTH_BUGREPORT=1     include a full `adb bugreport` in repro bundles
"""

from __future__ import annotations

import json
import os
import subprocess
import time
from pathlib import Path

import pytest

from dth.adb import AdbRunner, find_adb
from dth.device import AndroidDevice, timeout_scale
from dth.repro import create_bundle

ROOT = Path(__file__).resolve().parents[2]
RESULTS = Path(os.environ.get("DTH_RESULTS", ROOT / "results" / "latest"))
PROBE_PKG = "dev.dth.probe"
PROBE_ACTIVITY = f"{PROBE_PKG}/.MainActivity"


def _pick_serial() -> str | None:
    s = os.environ.get("DTH_SERIAL") or os.environ.get("ANDROID_SERIAL")
    if s:
        return s
    try:
        out = subprocess.run([find_adb(), "devices"], capture_output=True, text=True, timeout=20).stdout
    except (OSError, subprocess.TimeoutExpired):
        return None
    for line in out.splitlines()[1:]:
        parts = line.split()
        if len(parts) >= 2 and parts[1] == "device":
            return parts[0]
    return None


def pytest_collection_modifyitems(config, items):
    for item in items:
        if "tests/device" in str(item.fspath):
            item.add_marker(pytest.mark.device)


@pytest.fixture(scope="session")
def scale() -> float:
    return timeout_scale()


@pytest.fixture(scope="session")
def device(request, scale) -> AndroidDevice:
    serial = _pick_serial()
    if not serial:
        pytest.skip("no adb device / emulator attached")
    dev = AndroidDevice(AdbRunner(serial=serial, default_timeout=30))
    dev.wait_for_boot(timeout=600 * scale)
    dev.has_root = dev.try_root(timeout=60 * scale)
    old_settings = dev.prepare_for_testing()
    dev.wake_and_unlock()
    dev.session_system_server_pid = dev.system_server_pid()
    request.session._dth_device = dev
    yield dev
    try:  # leave the device's settings as we found them
        dev.restore_settings(old_settings)
    except Exception as e:  # device gone (e.g. mid-reboot); report, don't fail the session
        print(f"dth: could not restore device settings: {e}")


@pytest.fixture(scope="session")
def results_dir() -> Path:
    RESULTS.mkdir(parents=True, exist_ok=True)
    return RESULTS


@pytest.fixture(scope="session")
def metrics():
    """Session-wide dict of measured numbers; written to results/<run>/metrics.json."""
    data: dict = {"started": time.strftime("%Y-%m-%dT%H:%M:%S"), "timeout_scale": timeout_scale()}
    yield data
    RESULTS.mkdir(parents=True, exist_ok=True)
    data["finished"] = time.strftime("%Y-%m-%dT%H:%M:%S")
    (RESULTS / "metrics.json").write_text(json.dumps(data, indent=1, sort_keys=True))


@pytest.fixture(scope="session", autouse=True)
def _framework_restart_watch(request, metrics):
    """Record whether system_server restarted during a functional session (pid change)."""
    yield
    dev = request.session.__dict__.get("_dth_device")
    rebooting = any(i.get_closest_marker("reboot") for i in request.session.items)
    if dev is not None and not rebooting and getattr(dev, "session_system_server_pid", None) is not None:
        try:
            now = dev.system_server_pid()
        except Exception:
            now = None
        metrics["system_server_restarted_during_session"] = now != dev.session_system_server_pid


@pytest.fixture(scope="session")
def device_info(device, metrics) -> dict:
    p = device.getprops()
    info = {
        k: p.get(k, "")
        for k in (
            "ro.build.fingerprint",
            "ro.build.type",
            "ro.build.version.sdk",
            "ro.build.version.release",
            "ro.product.model",
            "ro.product.cpu.abi",
            "ro.hardware",
        )
    }
    info["kernel"] = device.shell("uname -r").strip()
    info["adb_root"] = device.has_root
    metrics["device"] = info
    return info


@pytest.fixture(scope="session")
def probe_apk() -> str:
    apk = Path(os.environ.get("DTH_PROBE_APK", ROOT / "app" / "build" / "dth-probe.apk"))
    if not apk.exists():
        pytest.skip(f"probe APK not built ({apk}); run scripts/build_probe_apk.sh")
    return str(apk)


@pytest.fixture(scope="session")
def probe(device, probe_apk, metrics, scale):
    t0 = time.monotonic()
    device.install(probe_apk, timeout=300)
    metrics.setdefault("app", {})["install_s"] = round(time.monotonic() - t0, 2)
    assert device.is_installed(PROBE_PKG)
    # One unmeasured launch first: the first start after an install also pays for
    # one-time package setup, which under software emulation can exceed the
    # `am start -W` wait (Status: timeout). Measured launches are still cold
    # process starts (force-stop before each).
    device.start_activity(PROBE_ACTIVITY, {"mode": "idle"}, wait=True, timeout=120)
    device.force_stop(PROBE_PKG)
    yield PROBE_PKG
    device.uninstall(PROBE_PKG)


@pytest.fixture
def launch(device, probe, scale):
    """launch(mode) -> parsed `am start -W` result, with a clean logcat and a fresh process."""

    def _launch(mode: str = "idle", wait: bool = True) -> dict:
        device.force_stop(PROBE_PKG)
        device.logcat_clear()
        device.wake_and_unlock()
        return device.start_activity(PROBE_ACTIVITY, {"mode": mode}, wait=wait, timeout=120)

    yield _launch
    device.force_stop(PROBE_PKG)


@pytest.fixture
def need_root(device):
    if not getattr(device, "has_root", False):
        pytest.skip("adb root not available on this image")


@pytest.fixture(autouse=True)
def _command_mark(request):
    """Remember where this test's adb commands start, for the repro bundle."""
    if "device" in request.fixturenames:
        dev = request.getfixturevalue("device")
        request.node._dth_mark = dev.adb.mark()
    yield


@pytest.hookimpl(hookwrapper=True)
def pytest_runtest_makereport(item, call):
    outcome = yield
    rep = outcome.get_result()
    if rep.when != "call":
        return
    dev = item.funcargs.get("device") if hasattr(item, "funcargs") else None
    if dev is None or not hasattr(item, "_dth_mark"):
        return
    if rep.failed or os.environ.get("DTH_REPRO_ALWAYS") == "1":
        out = Path(os.environ.get("DTH_REPRO_DIR", RESULTS / "repro"))
        try:
            d = create_bundle(
                dev,
                out,
                item.nodeid,
                dev.adb.since(item._dth_mark),
                rep.longreprtext if rep.failed else "passed",
                include_bugreport=os.environ.get("DTH_BUGREPORT") == "1",
            )
            rep.sections.append(("dth repro bundle", str(d)))
            rel = d.relative_to(ROOT) if d.is_relative_to(ROOT) else d
            rep.user_properties.append(("repro_bundle", str(rel)))
        except Exception as e:  # never let bundling mask the real failure
            rep.sections.append(("dth repro bundle", f"bundle failed: {e}"))
