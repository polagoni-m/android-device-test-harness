"""Repro bundles: everything needed to look at (and replay) a failure.

A bundle is a directory with

* ``repro.sh``      - the exact adb command sequence the test issued, replayable
                      against any device via ``SERIAL=... ./repro.sh``
                      (consecutive identical polling calls are collapsed);
* ``commands.json`` - the same sequence with return codes and durations;
* ``failure.txt``   - the test id and assertion / exception text;
* device snapshot   - getprop, logcat (all buffers), crash buffer, selected
                      dumpsys services, tombstone listing, dmesg tail (if root);
* ``bugreport.zip`` - optional, full `adb bugreport` (slow: tens of seconds+);
* ``manifest.json`` - file list with sizes and per-artifact collection errors.
"""

from __future__ import annotations

import json
import os
import re
import shlex
import time
from collections.abc import Iterable
from pathlib import Path

from .adb import AdbError, CommandRecord
from .device import AndroidDevice
from .scrub import scrub_text

SNAPSHOT_DUMPSYS = ("battery", "connectivity", "activity activities", "sensorservice", "power")


def safe_name(nodeid: str) -> str:
    return re.sub(r"[^A-Za-z0-9_.-]+", "_", nodeid).strip("_")[:120]


def collapse(records: Iterable[CommandRecord]) -> list[tuple[CommandRecord, int]]:
    """Merge consecutive identical commands (polling loops) into (record, count)."""
    out: list[tuple[CommandRecord, int]] = []
    for rec in records:
        if out and out[-1][0].argv == rec.argv:
            out[-1] = (out[-1][0], out[-1][1] + 1)
        else:
            out.append((rec, 1))
    return out


def _sh_arg(arg: str) -> str:
    """Quote one argument; a path under the home directory becomes "$HOME"/...
    so it still expands after the artifact scrubber has removed the home path
    (a quoted '~/...' would not)."""
    home = os.path.expanduser("~")
    if home not in ("", "/") and (arg == home or arg.startswith(home + "/")):
        rest = arg[len(home) + 1 :]
        return '"$HOME"' + ("/" + shlex.quote(rest) if rest else "")
    return shlex.quote(arg)


def render_script(records: Iterable[CommandRecord], nodeid: str) -> str:
    lines = [
        "#!/usr/bin/env bash",
        f"# Replay of the adb command sequence issued by: {nodeid}",
        "# Usage: SERIAL=emulator-5554 ./repro.sh",
        "set -u",
        'SERIAL="${SERIAL:-emulator-5554}"',
        "",
    ]
    for rec, n in collapse(records):
        cmd = 'adb -s "$SERIAL" ' + " ".join(_sh_arg(a) for a in rec.argv)
        status = "timeout" if rec.returncode is None else f"rc={rec.returncode}"
        if rec.argv[:1] == ["logcat"] and rec.returncode is None and rec.duration_s == 0.0:
            cmd += " &  # streaming capture"
            status = "background"
        note = f"  # {status}, {rec.duration_s:.2f}s"
        if n > 1:
            note += f", polled {n}x"
        lines.append(cmd + note)
    return "\n".join(lines) + "\n"


def _write(path: Path, text: str) -> int:
    path.write_text(scrub_text(text))
    return path.stat().st_size


def create_bundle(
    device: AndroidDevice,
    out_root: "str | Path",
    nodeid: str,
    commands: list[CommandRecord],
    failure_text: str = "",
    include_bugreport: bool = False,
    extra_files: dict[str, "str | Path"] | None = None,
) -> Path:
    stamp = time.strftime("%Y%m%d-%H%M%S")
    d = Path(out_root) / f"{safe_name(nodeid)}-{stamp}"
    d.mkdir(parents=True, exist_ok=True)
    manifest: dict = {"nodeid": nodeid, "created": stamp, "serial": device.serial, "files": {}, "errors": {}}

    # Snapshot commands are recorded too, but must not pollute the replay script.
    mark = device.adb.mark()
    cmds = [c for c in commands]
    manifest["files"]["repro.sh"] = _write(d / "repro.sh", render_script(cmds, nodeid))
    (d / "repro.sh").chmod(0o755)
    manifest["files"]["commands.json"] = _write(
        d / "commands.json", json.dumps([c.to_dict() for c in cmds], indent=1)
    )
    manifest["files"]["failure.txt"] = _write(d / "failure.txt", f"{nodeid}\n\n{failure_text}\n")

    def grab(name: str, fn) -> None:
        try:
            manifest["files"][name] = _write(d / name, fn())
        except (AdbError, OSError, ValueError) as e:  # collect what we can
            manifest["errors"][name] = str(e)[:500]

    grab("getprop.txt", lambda: device.shell("getprop"))
    grab("logcat_all.txt", lambda: device.logcat_dump(("main", "system", "crash", "events")))
    grab("logcat_crash.txt", lambda: device.logcat_dump(("crash",)))
    for svc in SNAPSHOT_DUMPSYS:
        parts = svc.split()
        grab(f"dumpsys_{parts[0]}.txt", lambda parts=parts: device.dumpsys(*parts))
    grab(
        "window_focus.txt",
        lambda: device.shell("dumpsys window | grep -E 'mCurrentFocus|mFocusedApp'", check=False),
    )
    grab("tombstones.txt", lambda: device.shell("ls -l /data/tombstones", check=False))
    grab("uptime_and_kernel.txt", lambda: device.shell("cat /proc/uptime /proc/version"))
    if device.is_root():
        grab("dmesg_tail.txt", lambda: device.shell("dmesg | tail -n 300", check=False))

    if include_bugreport:
        try:
            device.adb.run("bugreport", str(d / "bugreport.zip"), timeout=900, retries=0)
            manifest["files"]["bugreport.zip"] = (d / "bugreport.zip").stat().st_size
        except (AdbError, OSError) as e:
            manifest["errors"]["bugreport.zip"] = str(e)[:500]

    for name, src in (extra_files or {}).items():
        p = Path(src)
        if p.exists():
            manifest["files"][name] = _write(d / name, p.read_text(errors="replace"))

    manifest["snapshot_commands"] = len(device.adb.since(mark))
    (d / "manifest.json").write_text(json.dumps(manifest, indent=1))
    return d
