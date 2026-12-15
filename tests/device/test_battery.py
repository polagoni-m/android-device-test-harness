"""Battery state at two layers.

* `dumpsys battery set ...` overrides the *framework* (BatteryService) only;
  the kernel power_supply node still reports the HAL value.
* `adb emu power capacity N` changes the emulated battery itself, so the value
  must flow kernel sysfs -> health HAL -> BatteryService.

Checking both tells a framework bug apart from a HAL / driver bug.
"""

import pytest

from dth.device import wait_until


@pytest.fixture
def battery_restored(device):
    yield
    device.battery_reset()
    if device.is_emulator():
        device.emu("power", "capacity", "100")
        device.emu("power", "ac", "on")


def test_framework_override_does_not_touch_hal(device, battery_restored, metrics):
    sysfs_before = device.sysfs_battery_capacity()
    target = 15 if sysfs_before != 15 else 16
    device.battery_set(level=target, ac=False)
    b = device.battery()
    assert b["level"] == target
    assert b["AC powered"] is False
    assert b["updates_stopped"] is True
    if sysfs_before is not None:
        assert device.sysfs_battery_capacity() == sysfs_before, "override leaked below the framework"
    device.battery_reset()
    b2 = device.battery()
    assert b2["updates_stopped"] is False
    if sysfs_before is not None:
        assert b2["level"] == sysfs_before
    metrics.setdefault("battery", {})["framework_override"] = {
        "set": target,
        "sysfs_unchanged": sysfs_before,
    }


@pytest.mark.emulator_only
def test_emulated_battery_flows_through_hal(device, battery_restored, metrics, scale):
    if not device.is_emulator():
        pytest.skip("needs the emulator console")
    device.battery_reset()
    results = {}
    for pct in (37, 5, 100):
        device.emu_power_capacity(pct)
        dt = wait_until(
            lambda pct=pct: device.sysfs_battery_capacity() == pct and device.battery()["level"] == pct,
            60 * scale,
            interval=0.5,
            what=f"capacity {pct} in sysfs and BatteryService",
        )
        results[pct] = round(dt, 2)
    device.emu("power", "ac", "off")
    wait_until(lambda: device.battery()["AC powered"] is False, 60 * scale, what="AC unplugged")
    device.emu("power", "ac", "on")
    wait_until(lambda: device.battery()["AC powered"] is True, 60 * scale, what="AC plugged")
    metrics.setdefault("battery", {})["hal_propagation_s"] = results
