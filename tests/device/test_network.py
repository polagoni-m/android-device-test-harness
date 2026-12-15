"""Airplane-mode and Wi-Fi toggles: the default network must go away and come back."""

import os
import statistics

import pytest

from dth.device import DeviceTimeout, wait_until

CYCLES = int(os.environ.get("DTH_NET_CYCLES", "3"))


@pytest.fixture
def online(device, scale):
    """Precondition: a default network exists; always leave airplane mode off and Wi-Fi on."""
    device.airplane_mode(False)
    device.wifi(True)
    try:
        wait_until(lambda: device.default_network() is not None, 30 * scale, what="default network")
    except DeviceTimeout:
        if not device.is_emulator():
            raise
        # A fresh AVD may not have joined the emulator's virtual AP yet; save + join it once.
        device.wifi_connect("AndroidWifi")
        wait_until(lambda: device.default_network() is not None, 120 * scale, what="default network")
    yield
    device.airplane_mode(False)
    device.wifi(True)


def test_airplane_mode_toggle_recovers(device, online, metrics, scale):
    down_s, up_s = [], []
    for _ in range(CYCLES):
        device.airplane_mode(True)
        down_s.append(
            wait_until(
                lambda: device.airplane_mode_on() and device.default_network() is None,
                60 * scale,
                interval=0.5,
                what="network down in airplane mode",
            )
        )
        device.airplane_mode(False)
        up_s.append(
            wait_until(
                lambda: (not device.airplane_mode_on()) and device.default_network() is not None,
                120 * scale,
                interval=0.5,
                what="default network to return",
            )
        )
    metrics.setdefault("network", {})["airplane"] = {
        "cycles": CYCLES,
        "down_s": [round(x, 2) for x in down_s],
        "recover_s": [round(x, 2) for x in up_s],
        "recover_median_s": round(statistics.median(up_s), 2),
        "recover_max_s": round(max(up_s), 2),
    }


def test_wifi_toggle_reports_state(device, online, metrics, scale):
    device.wifi(False)
    wait_until(
        lambda: "Wifi is disabled" in device.shell("cmd wifi status"), 60 * scale, what="wifi disabled"
    )
    fallback = device.default_network()  # cellular (emulated modem) may take over
    device.wifi(True)
    up = wait_until(
        lambda: "Wifi is enabled" in device.shell("cmd wifi status") and device.default_network() is not None,
        120 * scale,
        interval=0.5,
        what="wifi enabled + default network",
    )
    metrics.setdefault("network", {})["wifi"] = {
        "default_network_while_wifi_off": fallback,
        "recover_s": round(up, 2),
    }
