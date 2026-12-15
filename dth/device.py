"""High-level Android device abstraction over :class:`dth.adb.AdbRunner`.

Everything here is black-box: it only uses what `adb` exposes to a host
(shell, package manager, activity manager, dumpsys, logcat, settings, svc,
cmd, input, and on the emulator the `adb emu` console).
"""

from __future__ import annotations

import os
import re
import shlex
import time
from collections.abc import Callable, Iterable
from dataclasses import dataclass

from . import parsers
from .adb import AdbError, AdbRunner, AdbTimeout


class DeviceTimeout(TimeoutError):
    pass


def timeout_scale() -> float:
    """DTH_TIMEOUT_SCALE stretches boot/recovery budgets on slow hosts."""
    try:
        return max(0.1, float(os.environ.get("DTH_TIMEOUT_SCALE", "1")))
    except ValueError:
        return 1.0


def wait_until(
    predicate: Callable[[], bool],
    timeout: float,
    interval: float = 1.0,
    what: str = "condition",
    clock: Callable[[], float] = time.monotonic,
    sleep: Callable[[float], None] = time.sleep,
) -> float:
    """Poll `predicate` until true; return elapsed seconds or raise DeviceTimeout."""
    start = clock()
    while True:
        try:
            if predicate():
                return clock() - start
        except (AdbError, AdbTimeout):
            pass  # transport errors while polling are expected (e.g. mid-reboot)
        if clock() - start > timeout:
            raise DeviceTimeout(f"timed out after {timeout:.0f}s waiting for {what}")
        sleep(interval)


@dataclass
class BootTiming:
    to_adb_s: float  # `adb reboot` -> new boot visible over adb (boot_id changed)
    to_boot_completed_s: float  # -> sys.boot_completed=1
    to_ready_s: float  # -> package manager + activity manager answer
    boot_progress_ms: dict  # boot_progress_* events (ms since kernel start)


class AndroidDevice:
    def __init__(self, runner: AdbRunner, sleep: Callable[[float], None] = time.sleep):
        self.adb = runner
        self.sleep = sleep
        self.has_root = False  # set by try_root(); adbd drops root again after a reboot

    @property
    def serial(self) -> str | None:
        return self.adb.serial

    # -- basic shell / props -------------------------------------------------
    def shell(self, cmd: str, timeout: float | None = None, check: bool = True) -> str:
        return self.adb.run("shell", cmd, timeout=timeout, check=check).stdout

    def shell_rc(self, cmd: str, timeout: float | None = None) -> tuple[int, str]:
        r = self.adb.run("shell", cmd, timeout=timeout, check=False)
        return r.returncode, r.stdout + r.stderr

    def getprop(self, name: str, timeout: float = 10.0, retries: int | None = None) -> str:
        return self.adb.run("shell", "getprop", name, timeout=timeout, retries=retries).stdout.strip()

    def getprops(self) -> dict[str, str]:
        return parsers.parse_getprop(self.shell("getprop"))

    def state(self) -> str:
        r = self.adb.run("get-state", timeout=5, retries=0, check=False)
        return r.stdout.strip() if r.ok else "unknown"

    def dumpsys(self, service: str, *args: str, timeout: float = 30.0) -> str:
        # `-t` raises dumpsys' own per-service limit (10 s by default), which slow
        # hosts exceed; the adb-side timeout stays a little longer than that.
        t = int(timeout * self.adb.timeout_scale)
        return self.adb.run("shell", "dumpsys", "-t", str(t), service, *args, timeout=timeout + 15).stdout

    def settings_get(self, namespace: str, key: str) -> str:
        return self.shell(f"settings get {namespace} {key}").strip()

    def uptime_s(self) -> float:
        return float(self.shell("cat /proc/uptime").split()[0])

    def boot_id(self) -> str:
        return self.shell("cat /proc/sys/kernel/random/boot_id", timeout=5).strip()

    # -- root ----------------------------------------------------------------
    def is_root(self) -> bool:
        return self.shell("id -u", check=False).strip() == "0"

    def try_root(self, timeout: float = 30.0) -> bool:
        """`adb root` (works on userdebug/eng emulator images, not on user builds)."""
        self.has_root = False
        if self.is_root():
            self.has_root = True
            return True
        r = self.adb.run("root", timeout=timeout, check=False)
        if "cannot run as root" in (r.stdout + r.stderr):
            return False
        self.adb.run("wait-for-device", timeout=timeout)
        try:
            wait_until(self.is_root, timeout=timeout, interval=1.0, what="adbd as root", sleep=self.sleep)
        except DeviceTimeout:
            return False
        self.has_root = True
        return True

    # -- boot ----------------------------------------------------------------
    def boot_completed(self) -> bool:
        return self.getprop("sys.boot_completed", timeout=5, retries=0) == "1"

    def services_ready(self) -> bool:
        pm = self.adb.run("shell", "pm path android", timeout=10, retries=0, check=False)
        am = self.adb.run("shell", "service check activity", timeout=10, retries=0, check=False)
        return pm.ok and "package:" in pm.stdout and ": found" in am.stdout

    def system_server_pid(self) -> int | None:
        """Changes when the framework soft-restarts (e.g. after a Watchdog kill)."""
        return self.pidof("system_server")

    def wait_for_boot(self, timeout: float | None = None) -> float:
        timeout = timeout if timeout is not None else 300 * timeout_scale()
        t0 = time.monotonic()
        self.adb.run("wait-for-device", timeout=timeout, retries=0)
        wait_until(
            lambda: self.boot_completed() and self.services_ready(),
            timeout=timeout - (time.monotonic() - t0),
            interval=2.0,
            what="boot completed",
            sleep=self.sleep,
        )
        return time.monotonic() - t0

    def reboot(self, timeout: float | None = None) -> BootTiming:
        """Reboot and time each phase from the host's point of view."""
        timeout = timeout if timeout is not None else 300 * timeout_scale()
        old = self.boot_id()
        t0 = time.monotonic()
        self.adb.run("reboot", timeout=30, retries=0, check=False)

        def new_boot_visible() -> bool:
            return self.state() == "device" and self.boot_id() != old

        def left() -> float:  # one budget for the whole reboot, not one per phase
            return max(0.0, timeout - (time.monotonic() - t0))

        wait_until(new_boot_visible, left(), interval=1.0, what="device back after reboot", sleep=self.sleep)
        t_adb = time.monotonic() - t0
        wait_until(self.boot_completed, left(), interval=1.0, what="sys.boot_completed", sleep=self.sleep)
        t_bc = time.monotonic() - t0
        wait_until(self.services_ready, left(), interval=1.0, what="pm/am ready", sleep=self.sleep)
        t_ready = time.monotonic() - t0
        events = self.adb.run("logcat", "-b", "events", "-d", timeout=30, check=False).stdout
        return BootTiming(t_adb, t_bc, t_ready, parsers.parse_boot_progress(events))

    # -- test-device setup --------------------------------------------------
    TEST_SETTINGS = (
        # skip the package verifier for adb installs (it times out on slow hosts)
        ("global", "verifier_verify_adb_installs", "0"),
        # no animations: less CPU, deterministic UI timing
        ("global", "window_animation_scale", "0"),
        ("global", "transition_animation_scale", "0"),
        ("global", "animator_duration_scale", "0"),
        # never let an ANR / crash dialog of some other app steal input focus
        ("global", "hide_error_dialogs", "1"),
    )

    def prepare_for_testing(self) -> dict:
        """Apply standard test-device settings; return the previous values."""
        old = {}
        for ns, key, value in self.TEST_SETTINGS:
            old[key] = self.settings_get(ns, key)
            self.shell(f"settings put {ns} {key} {value}")
        self.shell("svc power stayon true", check=False)
        return old

    def restore_settings(self, old: dict) -> None:
        """Undo :meth:`prepare_for_testing` (keys that were unset are deleted again)."""
        for ns, key, _ in self.TEST_SETTINGS:
            if key not in old:
                continue
            if old[key] in ("", "null"):
                self.shell(f"settings delete {ns} {key}", check=False)
            else:
                self.shell(f"settings put {ns} {key} {shlex.quote(old[key])}", check=False)
        self.shell("svc power stayon false", check=False)

    # -- packages / activities ----------------------------------------------
    def install(self, apk: str, timeout: float = 120.0) -> None:
        r = self.adb.run("install", "-r", "-t", "-g", apk, timeout=timeout)
        if "Success" not in r.stdout:
            raise AdbError(f"install failed: {r.stdout.strip()}", r)

    def uninstall(self, package: str) -> bool:
        r = self.adb.run("uninstall", package, timeout=60, check=False)
        return "Success" in r.stdout

    def is_installed(self, package: str) -> bool:
        out = self.shell(f"pm list packages {shlex.quote(package)}")
        return f"package:{package}" in out.split()

    def start_activity(
        self, component: str, extras: dict | None = None, wait: bool = True, timeout: float = 60.0
    ) -> dict:
        cmd = ["am", "start"] + (["-W"] if wait else []) + ["-n", component]
        for k, v in (extras or {}).items():
            cmd += ["--es", k, str(v)]
        out = self.adb.run("shell", shlex.join(cmd), timeout=timeout).stdout
        return parsers.parse_am_start(out)

    def force_stop(self, package: str) -> None:
        self.shell(f"am force-stop {shlex.quote(package)}")

    def pidof(self, process: str) -> int | None:
        rc, out = self.shell_rc(f"pidof {shlex.quote(process)}")
        pids = [int(p) for p in out.split() if p.isdigit()]
        return pids[0] if rc == 0 and pids else None

    def top_activity(self) -> str:
        out = self.dumpsys("activity", "activities")
        m = re.search(r"(?:mResumedActivity|topResumedActivity)[:=].*?\{\S+ \S+ (\S+)", out)
        return m.group(1) if m else ""

    # -- logcat --------------------------------------------------------------
    def logcat_clear(self, buffers: Iterable[str] = ("main", "system", "crash", "events")) -> None:
        args = ["logcat"]
        for b in buffers:
            args += ["-b", b]
        self.adb.run(*args, "-c", timeout=15)

    def logcat_dump(
        self,
        buffers: Iterable[str] = ("main", "system", "crash"),
        filterspec: Iterable[str] = (),
        timeout: float = 30.0,
    ) -> str:
        args = ["logcat", "-d", "-v", "threadtime"]
        for b in buffers:
            args += ["-b", b]
        return self.adb.run(*args, *filterspec, timeout=timeout).stdout

    def wait_for_log(
        self,
        pattern: str,
        timeout: float = 30.0,
        buffers: Iterable[str] = ("main", "system", "crash"),
        filterspec: Iterable[str] = (),
    ) -> str:
        """Poll logcat until `pattern` (regex) appears; return the full dump."""
        rx = re.compile(pattern)
        holder = {"text": ""}

        def seen() -> bool:
            holder["text"] = self.logcat_dump(buffers, filterspec)
            return bool(rx.search(holder["text"]))

        wait_until(seen, timeout, interval=1.0, what=f"logcat /{pattern}/", sleep=self.sleep)
        return holder["text"]

    def crashes(self) -> list[parsers.Crash]:
        return parsers.find_crashes(self.logcat_dump(("main", "system", "crash")))

    def tombstones(self) -> list[str]:
        rc, out = self.shell_rc("ls /data/tombstones")
        if rc != 0:
            return []
        return sorted(n for n in out.split() if n.startswith("tombstone_") and not n.endswith(".pb"))

    def tombstone_mtimes(self) -> dict[str, int]:
        """{name: mtime}; slots are reused (tombstone_00..31), so compare mtimes, not names."""
        rc, out = self.shell_rc("stat -c '%Y %n' /data/tombstones/tombstone_[0-9][0-9]")
        res = {}
        for line in out.splitlines():
            parts = line.split()
            if rc == 0 and len(parts) == 2 and parts[0].isdigit():
                res[parts[1].rsplit("/", 1)[-1]] = int(parts[0])
        return res

    # -- files ---------------------------------------------------------------
    def push(self, local: str, remote: str, timeout: float = 120.0) -> None:
        self.adb.run("push", local, remote, timeout=timeout)

    def pull(self, remote: str, local: str, timeout: float = 120.0) -> None:
        self.adb.run("pull", remote, local, timeout=timeout)

    # -- input ---------------------------------------------------------------
    def wake_and_unlock(self) -> None:
        self.shell("input keyevent KEYCODE_WAKEUP")
        self.shell("wm dismiss-keyguard", check=False)
        self.shell("input keyevent KEYCODE_MENU", check=False)

    def focused_window(self) -> str:
        """Window that owns input focus. `dumpsys window` prints mCurrentFocus once per
        display section; the first one can be `null`, so take the first non-null."""
        out = self.shell("dumpsys window | grep -E 'mCurrentFocus='", check=False)
        return parsers.parse_focus(out)

    def dismiss_error_dialog(self) -> bool:
        """If an 'Application Not Responding' / crash dialog has focus, close it."""
        focus = self.focused_window()
        m = re.search(r"(?:Application Not Responding|Application Error): (\S+?)\}", focus)
        if not m:
            return False
        self.force_stop(m.group(1))
        self.keyevent("KEYCODE_BACK")
        return True

    def tap(self, x: int, y: int) -> None:
        self.shell(f"input tap {int(x)} {int(y)}")

    def keyevent(self, code: "int | str") -> None:
        self.shell(f"input keyevent {code}")

    def text(self, s: str) -> None:
        self.shell("input text " + shlex.quote(s.replace(" ", "%s")))

    def screen_size(self) -> tuple[int, int]:
        out = self.shell("wm size")
        m = re.findall(r"(\d+)x(\d+)", out)
        w, h = m[-1]  # override size wins if present
        return int(w), int(h)

    # -- power / battery -----------------------------------------------------
    def battery(self) -> dict:
        return parsers.parse_dumpsys_battery(self.dumpsys("battery"))

    def battery_set(
        self, level: int | None = None, ac: bool | None = None, status: int | None = None
    ) -> None:
        """Framework-level override (BatteryService); the HAL keeps its own values."""
        if ac is not None:
            self.shell(f"dumpsys battery set ac {1 if ac else 0}")
        if status is not None:
            self.shell(f"dumpsys battery set status {int(status)}")
        if level is not None:
            self.shell(f"dumpsys battery set level {int(level)}")

    def battery_reset(self) -> None:
        self.shell("dumpsys battery reset")

    def sysfs_battery_capacity(self) -> int | None:
        rc, out = self.shell_rc("cat /sys/class/power_supply/battery/capacity")
        return parsers.parse_sysfs_int(out) if rc == 0 else None

    # -- connectivity --------------------------------------------------------
    def airplane_mode(self, enable: bool) -> None:
        self.shell(f"cmd connectivity airplane-mode {'enable' if enable else 'disable'}")

    def airplane_mode_on(self) -> bool:
        return self.settings_get("global", "airplane_mode_on") == "1"

    def wifi(self, enable: bool) -> None:
        self.shell(f"svc wifi {'enable' if enable else 'disable'}")

    def data(self, enable: bool) -> None:
        self.shell(f"svc data {'enable' if enable else 'disable'}")

    def wifi_connect(self, ssid: str, security: str = "open") -> None:
        """Save + join a network (the emulator's virtual AP is "AndroidWifi", open)."""
        self.shell(f"cmd wifi connect-network {shlex.quote(ssid)} {security}")

    def default_network(self) -> str | None:
        return parsers.parse_default_network(self.dumpsys("connectivity"))

    def ping(self, host: str, count: int = 1, wait_s: int = 2) -> bool:
        rc, _ = self.shell_rc(f"ping -c {count} -W {wait_s} {shlex.quote(host)}")
        return rc == 0

    # -- emulator console (`adb emu ...`) -----------------------------------
    def is_emulator(self) -> bool:
        return (
            self.getprop("ro.kernel.qemu") == "1"
            or self.getprop("ro.boot.qemu") == "1"
            or (self.serial or "").startswith("emulator-")
        )

    def emu(self, *args: str, timeout: float = 15.0) -> str:
        r = self.adb.run("emu", *args, timeout=timeout)
        if re.search(r"^KO\b", r.stdout, re.M):
            raise AdbError(f"emulator console rejected: {' '.join(args)}: {r.stdout.strip()}", r)
        return r.stdout

    def set_sensor(self, name: str, *values: float) -> None:
        self.emu("sensor", "set", name, ":".join(f"{v:g}" for v in values))

    def emu_power_capacity(self, percent: int) -> None:
        self.emu("power", "capacity", str(int(percent)))
