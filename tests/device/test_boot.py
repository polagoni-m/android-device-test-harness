"""Boot-to-ready and a reboot-loop soak (marked `reboot`; the run script runs them last)."""

import csv
import dataclasses
import os
import statistics

import pytest

from dth import parsers

BOOT_BUDGET_S = float(os.environ.get("DTH_BOOT_BUDGET_S", "180"))
SOAK_CYCLES = int(os.environ.get("DTH_SOAK_CYCLES", "5"))
STAGES = (
    "boot_progress_start",
    "boot_progress_preload_start",
    "boot_progress_system_run",
    "boot_progress_pms_start",
    "boot_progress_ams_ready",
    "boot_progress_enable_screen",
)


def _reboot(device, scale):
    t = device.reboot(timeout=900 * scale)
    device.try_root(timeout=60 * scale)  # adbd restarts unprivileged after a reboot
    device.wake_and_unlock()
    return t


@pytest.mark.reboot
def test_boot_to_ready(device, metrics, scale):
    t = _reboot(device, scale)
    stages = t.boot_progress_ms
    present = [s for s in STAGES if s in stages]
    assert "boot_progress_start" in present and "boot_progress_enable_screen" in present, stages
    vals = [stages[s] for s in present]
    assert vals == sorted(vals), f"boot stages out of order: {stages}"
    metrics["boot"] = dataclasses.asdict(t)
    assert t.to_boot_completed_s <= BOOT_BUDGET_S * scale


@pytest.mark.reboot
@pytest.mark.soak
def test_reboot_loop_soak(device, metrics, scale, results_dir):
    rows = []
    for i in range(1, SOAK_CYCLES + 1):
        t = _reboot(device, scale)
        crash_log = device.logcat_dump(("crash",))
        system_crashes = [c for c in parsers.find_crashes(crash_log) if c.process == "system_server"]
        rows.append(
            {
                "cycle": i,
                "to_adb_s": round(t.to_adb_s, 2),
                "to_boot_completed_s": round(t.to_boot_completed_s, 2),
                "to_ready_s": round(t.to_ready_s, 2),
                "enable_screen_ms": t.boot_progress_ms.get("boot_progress_enable_screen"),
                "crash_buffer_entries": len(parsers.find_crashes(crash_log)),
                "system_server_crashes": len(system_crashes),
            }
        )
        assert not system_crashes, f"cycle {i}: {system_crashes}"
    with open(results_dir / "soak.csv", "w", newline="") as f:
        w = csv.DictWriter(f, fieldnames=list(rows[0]))
        w.writeheader()
        w.writerows(rows)
    bc = [r["to_boot_completed_s"] for r in rows]
    metrics["soak"] = {
        "cycles": SOAK_CYCLES,
        "boot_completed_min_s": min(bc),
        "boot_completed_median_s": round(statistics.median(bc), 2),
        "boot_completed_max_s": max(bc),
        "all_cycles_booted": len(rows) == SOAK_CYCLES,
    }
    assert max(bc) <= BOOT_BUDGET_S * scale
