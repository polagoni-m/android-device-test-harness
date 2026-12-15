"""Intentionally failing test that exercises the repro bundler.

Skipped unless DTH_DEMO=1. It launches the probe in crash mode and then
asserts that nothing crashed, so the failure hook writes a bundle with the
exact command sequence, the crash buffer and a device snapshot.
"""

import os

import pytest

from dth.device import DeviceTimeout


@pytest.mark.demo
@pytest.mark.skipif(os.environ.get("DTH_DEMO") != "1", reason="set DTH_DEMO=1 to run the repro demo")
def test_demo_probe_should_not_crash(device, launch, scale):
    launch("crash")
    try:
        device.wait_for_log(r"FATAL EXCEPTION", timeout=30 * scale, buffers=("crash",))
    except DeviceTimeout:
        pass
    crashes = [c for c in device.crashes() if c.process == "dev.dth.probe"]
    assert crashes == [], f"probe crashed: {crashes[0].summary if crashes else ''}"
