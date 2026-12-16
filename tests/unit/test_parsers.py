from dth import parsers

GETPROP = """\
[ro.build.version.sdk]: [34]
[ro.hardware]: [ranchu]
[ro.empty]: []
[persist.sys.timezone]: [America/New_York]
garbage line
"""

BATTERY = """\
Current Battery Service state:
  (UPDATES STOPPED -- use 'reset' to restart)
  AC powered: false
  USB powered: false
  Wireless powered: false
  Max charging current: 0
  status: 3
  health: 2
  present: true
  level: 15
  scale: 100
  voltage: 5000
  temperature: 250
  technology: Li-ion
"""

AM_START = """\
Starting: Intent { cmp=dev.dth.probe/.MainActivity (has extras) }
Status: ok
LaunchState: COLD
Activity: dev.dth.probe/.MainActivity
TotalTime: 412
WaitTime: 420
Complete
"""

JAVA_CRASH = """\
12-15 10:00:00.120  4321  4321 I DTH_PROBE: STARTED mode=crash pid=4321
12-15 10:00:00.123  4321  4321 E AndroidRuntime: FATAL EXCEPTION: main
12-15 10:00:00.123  4321  4321 E AndroidRuntime: Process: dev.dth.probe, PID: 4321
12-15 10:00:00.123  4321  4321 E AndroidRuntime: java.lang.IllegalStateException: DTH_PROBE intentional crash
12-15 10:00:00.123  4321  4321 E AndroidRuntime: \tat dev.dth.probe.MainActivity$Crasher.run(MainActivity.java:60)
"""

NATIVE_CRASH = """\
12-15 10:01:00.000  5000  5000 F DEBUG   : *** *** *** *** *** *** *** *** *** *** *** *** *** *** *** ***
12-15 10:01:00.000  5000  5000 F DEBUG   : Build fingerprint: 'generic/sdk/emu64x:14/UE1A/1:userdebug/test-keys'
12-15 10:01:00.000  5000  5000 F DEBUG   : Revision: '0'
12-15 10:01:00.000  5000  5000 F DEBUG   : ABI: 'x86_64'
12-15 10:01:00.000  5000  5000 F DEBUG   : pid: 4400, tid: 4400, name: dev.dth.probe  >>> dev.dth.probe <<<
12-15 10:01:00.000  5000  5000 F DEBUG   : signal 11 (SIGSEGV), code 0 (SI_USER from pid 4500, uid 0), fault addr --------
"""

ANR = "12-15 10:02:00.000  600  700 E ActivityManager: ANR in dev.dth.probe (dev.dth.probe/.MainActivity)\n"

EVENTS = """\
12-15 09:59:01.000   400   400 I boot_progress_start: 5120
12-15 09:59:03.000   600   600 I boot_progress_system_run: 7001
12-15 09:59:04.000   600   600 I boot_progress_pms_start: 7300
12-15 09:59:09.000   600   600 I boot_progress_ams_ready: 12950
12-15 09:59:12.000   600   650 I boot_progress_enable_screen: 15880
12-15 09:59:12.100   300   300 I sf_stop_bootanim: 16010
"""


def test_getprop():
    p = parsers.parse_getprop(GETPROP)
    assert p["ro.build.version.sdk"] == "34"
    assert p["ro.empty"] == ""
    assert len(p) == 4


def test_battery():
    b = parsers.parse_dumpsys_battery(BATTERY)
    assert b["level"] == 15 and b["AC powered"] is False and b["present"] is True
    assert b["updates_stopped"] is True
    assert b["technology"] == "Li-ion"
    assert (
        parsers.parse_dumpsys_battery("Current Battery Service state:\n  level: 100\n")["updates_stopped"]
        is False
    )


def test_am_start():
    a = parsers.parse_am_start(AM_START)
    assert a == {
        "Status": "ok",
        "LaunchState": "COLD",
        "Activity": "dev.dth.probe/.MainActivity",
        "TotalTime": 412,
        "WaitTime": 420,
    }
    assert parsers.parse_am_start("Error: Activity class does not exist.")["Status"] == "error"


def test_java_crash():
    (c,) = parsers.find_crashes(JAVA_CRASH)
    assert c.kind == "java" and c.process == "dev.dth.probe" and c.pid == 4321
    assert c.summary.startswith("java.lang.IllegalStateException")


def test_native_crash():
    (c,) = parsers.find_crashes(NATIVE_CRASH)
    assert c.kind == "native" and c.pid == 4400 and c.process == "dev.dth.probe"
    assert c.signal == "SIGSEGV"


def test_anr_and_mixed():
    cs = parsers.find_crashes(JAVA_CRASH + NATIVE_CRASH + ANR)
    assert [c.kind for c in cs] == ["java", "native", "anr"]
    assert cs[2].process == "dev.dth.probe"


def test_system_server_crash():
    log = "12-15 10:00:00.000   600   600 E AndroidRuntime: *** FATAL EXCEPTION IN SYSTEM PROCESS: main\n"
    (c,) = parsers.find_crashes(log)
    assert c.kind == "java" and c.process == "system_server"


def test_no_crash_in_clean_log():
    assert parsers.find_crashes("12-15 10:00:00.000  1  1 I init: ok\n") == []


def test_tombstone():
    t = parsers.parse_tombstone(NATIVE_CRASH)
    assert t["pid"] == 4400 and t["signal"] == "SIGSEGV" and t["signo"] == 11
    assert t["fingerprint"].startswith("generic/sdk")


def test_boot_progress_sorted():
    s = parsers.parse_boot_progress(EVENTS)
    assert list(s)[0] == "boot_progress_start"
    assert s["boot_progress_enable_screen"] == 15880
    assert list(s.values()) == sorted(s.values())


def test_default_network():
    assert parsers.parse_default_network("foo\nActive default network: 100\nbar") == "100"
    assert parsers.parse_default_network("Active default network: none") is None
    assert parsers.parse_default_network("") is None


def test_sensor_and_probe_events():
    log = (
        "I DTH_PROBE: SENSOR accel x=0.000 y=9.810 z=-0.500\n"
        "I DTH_PROBE: TOUCH x=540 y=1170\nI DTH_PROBE: KEY code=46\n"
    )
    assert parsers.parse_sensor_log(log) == [(0.0, 9.81, -0.5)]
    assert parsers.parse_probe_events(log, "TOUCH") == [{"x": 540, "y": 1170}]
    assert parsers.parse_probe_events(log, "KEY") == [{"code": 46}]


def test_focus_skips_null_display_sections():
    out = (
        "  mCurrentFocus=null\n"
        "  mCurrentFocus=Window{d72ead9 u0 Application Not Responding: com.android.fakesystemapp}\n"
    )
    assert parsers.parse_focus(out).endswith("com.android.fakesystemapp}")
    assert parsers.parse_focus("  mCurrentFocus=null\n") == ""


def test_meminfo_and_sysfs():
    assert parsers.parse_meminfo_kb("MemTotal:        2014152 kB\nMemFree:  1 kB\n") == {
        "MemTotal": 2014152,
        "MemFree": 1,
    }
    assert parsers.parse_sysfs_int("37\n") == 37
    assert parsers.parse_sysfs_int("cat: no such file") is None


def test_native_crash_with_interleaved_lines():
    """Other processes log between debuggerd's lines; the pid line can be far below the header."""
    dbg = "12-15 18:55:25.000  2683  2683 F DEBUG   : "
    other = "12-15 18:55:25.000   551   574 I DropBoxManagerService: add tag=x\n"
    text = (
        dbg
        + "*** *** *** *** *** *** *** *** *** *** *** *** *** *** *** ***\n"
        + other * 4
        + dbg
        + "Build fingerprint: 'x'\n"
        + dbg
        + "Revision: '0'\n"
        + dbg
        + "ABI: 'x86_64'\n"
        + other * 3
        + dbg
        + "Timestamp: 2026-12-15\n"
        + dbg
        + "Process uptime: 17s\n"
        + dbg
        + "Cmdline: dev.dth.probe\n"
        + dbg
        + "pid: 2606, tid: 2606, name: dev.dth.probe  >>> dev.dth.probe <<<\n"
        + dbg
        + "uid: 10108\n"
        + dbg
        + "signal 11 (SIGSEGV), code 0 (SI_USER from pid 2667, uid 0), fault addr --------\n"
    )
    (c,) = parsers.find_crashes(text)
    assert (c.kind, c.pid, c.process, c.signal) == ("native", 2606, "dev.dth.probe", "SIGSEGV")


def test_native_crash_does_not_borrow_next_report():
    dbg = "12-15 10:00:00.000  2683  2683 F DEBUG   : "
    text = (
        dbg
        + "*** *** *** *** *** *** *** *** *** *** *** *** *** *** *** ***\n"
        + dbg
        + "ABI: 'x86_64'\n"
        + dbg
        + "*** *** *** *** *** *** *** *** *** *** *** *** *** *** *** ***\n"
        + dbg
        + "pid: 7, tid: 7, name: b  >>> b <<<\n"
        + dbg
        + "signal 6 (SIGABRT), code -1\n"
    )
    first, second = parsers.find_crashes(text)
    assert first.pid is None and second.pid == 7 and second.signal == "SIGABRT"
