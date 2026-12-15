"""Sensor HAL path: emulator console -> goldfish sensor HAL -> sensorservice -> app."""

import time

import pytest

from dth import parsers
from dth.device import wait_until

VECTORS = [(0.0, 9.81, 0.0), (9.81, 0.0, 0.0), (1.5, -2.25, 9.0)]
TOL = 0.05


@pytest.mark.emulator_only
def test_accelerometer_values_reach_app(device, launch, metrics, scale):
    if not device.is_emulator():
        pytest.skip("needs the emulator console")
    launch("sensor")
    log = device.wait_for_log(r"SENSOR_(REGISTERED|MISSING)", timeout=60 * scale)
    assert "SENSOR_MISSING" not in log, "no accelerometer exposed by the sensor HAL"

    latencies = {}
    for vec in VECTORS:
        device.shell("logcat -c")
        t0 = time.monotonic()
        device.set_sensor("acceleration", *vec)

        def matched(vec=vec) -> bool:
            samples = parsers.parse_sensor_log(device.logcat_dump(filterspec=("DTH_PROBE:I", "*:S")))
            return any(all(abs(a - b) <= TOL for a, b in zip(s, vec, strict=True)) for s in samples)

        wait_until(matched, 60 * scale, interval=0.5, what=f"accel sample {vec}")
        latencies[str(vec)] = round(time.monotonic() - t0, 2)

    dump = device.dumpsys("sensorservice")
    assert "dev.dth.probe" in dump, "sensorservice should list the probe's active connection"
    metrics.setdefault("sensors", {})["accel_set_to_app_s"] = latencies


def test_sensorservice_lists_core_sensors(device, metrics):
    dump = device.dumpsys("sensorservice")
    have = {name: (name.lower() in dump.lower()) for name in ("Accelerometer", "Gyroscope", "Magnetic")}
    assert have["Accelerometer"]
    metrics.setdefault("sensors", {})["listed"] = have
