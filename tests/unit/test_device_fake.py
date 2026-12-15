"""AndroidDevice behaviour against a scripted FakeAdb (no emulator needed)."""

import pytest

from dth.device import DeviceTimeout, wait_until
from dth.fake import make_device, timeout_exc


def test_getprop_and_boot_completed():
    dev, fake = make_device()
    fake.on(r"shell getprop sys.boot_completed", (0, "1\n", ""))
    assert dev.boot_completed()


def test_reboot_waits_for_new_boot_id_then_ready():
    dev, fake = make_device()
    # boot_id: old value once before reboot, then old (still shutting down), then new
    fake.on(r"boot_id", (0, "aaa\n", ""), (0, "aaa\n", ""), (0, "bbb\n", ""))
    fake.on(r"^reboot$", (0, "", ""))
    fake.on(r"^get-state$", (1, "", "error: device offline"), (0, "device\n", ""))
    fake.on(r"getprop sys.boot_completed", (0, "\n", ""), (0, "1\n", ""))
    fake.on(r"pm path android", (0, "package:/system/framework/framework-res.apk\n", ""))
    fake.on(r"service check activity", (0, "Service activity: found\n", ""))
    fake.on(
        r"^logcat -b events -d$",
        (0, "I boot_progress_start: 5000\nI boot_progress_enable_screen: 15000\n", ""),
    )
    t = dev.reboot(timeout=60)
    assert t.boot_progress_ms == {"boot_progress_start": 5000, "boot_progress_enable_screen": 15000}
    assert t.to_adb_s <= t.to_boot_completed_s <= t.to_ready_s
    cmds = fake.commands()
    assert cmds.index("reboot") < cmds.index("logcat -b events -d")


def test_wait_until_times_out_with_fake_clock():
    now = [0.0]

    def clock():
        return now[0]

    def sleep(s):
        now[0] += s

    with pytest.raises(DeviceTimeout):
        wait_until(lambda: False, timeout=5, interval=1, clock=clock, sleep=sleep)
    assert 5 <= now[0] <= 7


def test_wait_until_swallows_transport_errors():
    dev, fake = make_device(retries=0)
    fake.on(r"getprop sys.boot_completed", timeout_exc(), (0, "1\n", ""))
    assert wait_until(dev.boot_completed, timeout=5, interval=0, sleep=lambda s: None) >= 0


def test_battery_override_commands():
    dev, fake = make_device()
    fake.on(r"dumpsys battery", (0, "", ""))
    dev.battery_set(level=15, ac=False)
    assert fake.commands() == ["shell dumpsys battery set ac 0", "shell dumpsys battery set level 15"]


def test_start_activity_builds_am_command():
    dev, fake = make_device()
    fake.on(r"am start", (0, "Status: ok\nTotalTime: 300\n", ""))
    r = dev.start_activity("dev.dth.probe/.MainActivity", {"mode": "crash"})
    assert r["TotalTime"] == 300
    assert fake.commands()[-1] == "shell am start -W -n dev.dth.probe/.MainActivity --es mode crash"


def test_pidof_absent():
    dev, fake = make_device()
    fake.on(r"pidof", (1, "", ""))
    assert dev.pidof("dev.dth.probe") is None
    fake.on(r"pidof", (0, "4321\n", ""))
    assert dev.pidof("dev.dth.probe") == 4321


def test_emulator_console_ko_raises():
    from dth.adb import AdbError

    dev, fake = make_device()
    fake.on(r"^emu sensor", (0, "KO: bad sensor name\n", ""))
    with pytest.raises(AdbError):
        dev.set_sensor("nope", 1, 2, 3)
    fake.on(r"^emu sensor", (0, "OK\n", ""))
    dev.set_sensor("acceleration", 0, 9.81, 0)
    assert fake.commands()[-1] == "emu sensor set acceleration 0:9.81:0"


def test_install_requires_success():
    from dth.adb import AdbError

    dev, fake = make_device()
    fake.on(r"^install", (0, "Performing Streamed Install\nFailure [INSTALL_FAILED_X]\n", ""))
    with pytest.raises(AdbError):
        dev.install("x.apk")


def test_tombstones_filters_pb_and_handles_no_root():
    dev, fake = make_device()
    fake.on(r"ls /data/tombstones", (0, "tombstone_00\ntombstone_00.pb\ntombstone_01\n", ""))
    assert dev.tombstones() == ["tombstone_00", "tombstone_01"]
    fake.on(r"ls /data/tombstones", (1, "", "ls: /data/tombstones: Permission denied"))
    assert dev.tombstones() == []


def test_prepare_for_testing_disables_adb_verifier():
    dev, fake = make_device()
    fake.on(r"settings get", (0, "1\n", ""))
    fake.on(r"settings put|svc power", (0, "", ""))
    old = dev.prepare_for_testing()
    assert old["verifier_verify_adb_installs"] == "1"
    assert "shell settings put global verifier_verify_adb_installs 0" in fake.commands()


def test_dismiss_error_dialog_stops_owner_and_presses_back():
    dev, fake = make_device()
    fake.on(
        r"dumpsys window",
        (
            0,
            "  mCurrentFocus=null\n  mCurrentFocus=Window{d72 u0 Application Not Responding: com.x.home}\n",
            "",
        ),
    )
    fake.on(r"am force-stop|input keyevent", (0, "", ""))
    assert dev.dismiss_error_dialog()
    assert "shell am force-stop com.x.home" in fake.commands()
    assert fake.commands()[-1] == "shell input keyevent KEYCODE_BACK"


def test_screen_size_prefers_override():
    dev, fake = make_device()
    fake.on(r"wm size", (0, "Physical size: 1080x2340\nOverride size: 720x1560\n", ""))
    assert dev.screen_size() == (720, 1560)
