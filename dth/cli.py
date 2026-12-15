"""`python -m dth` command line.

python -m dth info                       # device summary as JSON
python -m dth bundle --name stuck-ui     # snapshot the device now
python -m dth repro tests/device/test_x.py::test_y [--bugreport]
                                         # re-run one test; bundle on failure
python -m dth boot-time --cycles 3       # reboot N times, print timings
"""

from __future__ import annotations

import argparse
import dataclasses
import json
import os
import subprocess
import sys
from pathlib import Path

from .adb import AdbRunner
from .device import AndroidDevice
from .repro import create_bundle


def connect(serial: "str | None") -> AndroidDevice:
    serial = serial or os.environ.get("DTH_SERIAL") or os.environ.get("ANDROID_SERIAL")
    return AndroidDevice(AdbRunner(serial=serial))


def cmd_info(dev: AndroidDevice, _a) -> int:
    props = dev.getprops()
    keys = [
        "ro.product.model",
        "ro.build.fingerprint",
        "ro.build.type",
        "ro.build.version.sdk",
        "ro.build.version.release",
        "ro.hardware",
        "ro.kernel.qemu",
        "ro.boot.qemu",
        "ro.product.cpu.abi",
        "sys.boot_completed",
    ]
    info = {k: props.get(k, "") for k in keys}
    info["kernel"] = dev.shell("uname -a").strip()
    info["uptime_s"] = dev.uptime_s()
    print(json.dumps(info, indent=2))
    return 0


def cmd_bundle(dev: AndroidDevice, a) -> int:
    d = create_bundle(dev, a.out, a.name, dev.adb.since(0), "manual snapshot", include_bugreport=a.bugreport)
    print(d)
    return 0


def cmd_repro(_dev, a) -> int:
    env = dict(os.environ)
    env["DTH_REPRO_ALWAYS"] = "1"
    if a.bugreport:
        env["DTH_BUGREPORT"] = "1"
    env["DTH_REPRO_DIR"] = a.out
    cmd = [sys.executable, "-m", "pytest", a.nodeid, "-p", "no:cacheprovider", "-q"]
    print("+", " ".join(cmd))
    rc = subprocess.call(cmd, env=env)
    print(f"pytest rc={rc}; bundles under {a.out}/")
    return rc


def cmd_boot_time(dev: AndroidDevice, a) -> int:
    rows = []
    for i in range(a.cycles):
        t = dev.reboot()
        rows.append(dataclasses.asdict(t))
        print(
            f"cycle {i + 1}: adb={t.to_adb_s:.1f}s boot_completed={t.to_boot_completed_s:.1f}s "
            f"ready={t.to_ready_s:.1f}s",
            flush=True,
        )
    if a.json:
        Path(a.json).write_text(json.dumps(rows, indent=1))
    return 0


def main(argv=None) -> int:
    p = argparse.ArgumentParser(prog="dth")
    p.add_argument("-s", "--serial")
    sub = p.add_subparsers(dest="cmd", required=True)
    sub.add_parser("info")
    b = sub.add_parser("bundle")
    b.add_argument("--name", default="manual")
    b.add_argument("--out", default="results/repro")
    b.add_argument("--bugreport", action="store_true")
    r = sub.add_parser("repro")
    r.add_argument("nodeid")
    r.add_argument("--out", default="results/repro")
    r.add_argument("--bugreport", action="store_true")
    bt = sub.add_parser("boot-time")
    bt.add_argument("--cycles", type=int, default=1)
    bt.add_argument("--json")
    a = p.parse_args(argv)
    dev = None if a.cmd == "repro" else connect(a.serial)
    return {"info": cmd_info, "bundle": cmd_bundle, "repro": cmd_repro, "boot-time": cmd_boot_time}[a.cmd](
        dev, a
    )


if __name__ == "__main__":
    sys.exit(main())
