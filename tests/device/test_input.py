"""Input injection (`input tap` / `input keyevent`) verified end to end in the app."""

from dth import parsers
from dth.device import wait_until

PROBE_ONLY = ("DTH_PROBE:I", "*:S")


def _wait_events(device, kind, n, timeout):
    got: list = []

    def enough() -> bool:
        got[:] = parsers.parse_probe_events(device.logcat_dump(filterspec=PROBE_ONLY), kind)
        return len(got) >= n

    wait_until(enough, timeout, interval=0.5, what=f"{n} {kind} event(s) in app log")
    return got


def _wait_probe_focused(device, timeout):
    """Input goes to the focused window; make sure that is the probe, not a system dialog."""

    def focused() -> bool:
        if "dev.dth.probe" in device.focused_window():
            return True
        device.dismiss_error_dialog()
        return False

    wait_until(focused, timeout, interval=1.0, what="probe window to have input focus")


def test_tap_reaches_app_at_injected_coordinates(device, launch, metrics, scale):
    launch("idle")
    device.wait_for_log(r"DTH_PROBE.*STARTED", timeout=60 * scale)
    _wait_probe_focused(device, 60 * scale)
    w, h = device.screen_size()
    points = [(w // 2, h // 2), (w // 4, h // 3), (3 * w // 4, 2 * h // 3)]
    for x, y in points:
        device.tap(x, y)
    touches = _wait_events(device, "TOUCH", len(points), 60 * scale)
    assert len(touches) == len(points), touches
    for (x, y), t in zip(points, touches, strict=True):
        assert abs(t["x"] - x) <= 2 and abs(t["y"] - y) <= 2, (x, y, t)
    metrics.setdefault("input", {})["taps_verified"] = len(points)
    metrics["input"]["screen"] = f"{w}x{h}"


def test_keyevents_reach_app(device, launch, metrics, scale):
    launch("idle")
    device.wait_for_log(r"DTH_PROBE.*STARTED", timeout=60 * scale)
    _wait_probe_focused(device, 60 * scale)
    codes = [29, 30, 31]  # KEYCODE_A, B, C
    for c in codes:
        device.keyevent(c)
    got = [e["code"] for e in _wait_events(device, "KEY", len(codes), 60 * scale)]
    assert got == codes
    metrics.setdefault("input", {})["keys_verified"] = len(codes)
