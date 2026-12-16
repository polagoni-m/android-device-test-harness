"""Pure text parsers for adb / dumpsys / logcat output.

Kept free of any I/O so they can be unit tested against captured output.
"""

from __future__ import annotations

import re
from dataclasses import dataclass, field

_GETPROP_RE = re.compile(r"^\[(?P<k>[^\]]+)\]:\s*\[(?P<v>.*)\]\s*$")


def parse_getprop(text: str) -> dict[str, str]:
    props: dict[str, str] = {}
    for line in text.splitlines():
        m = _GETPROP_RE.match(line.strip())
        if m:
            props[m["k"]] = m["v"]
    return props


def _coerce(v: str):
    s = v.strip()
    if s in ("true", "false"):
        return s == "true"
    if re.fullmatch(r"-?\d+", s):
        return int(s)
    return s


def parse_dumpsys_battery(text: str) -> dict:
    """`dumpsys battery` -> {'level': 15, 'AC powered': False, ..., 'updates_stopped': bool}."""
    out: dict = {"updates_stopped": "UPDATES STOPPED" in text}
    for line in text.splitlines():
        if ":" not in line or line.strip().startswith("Current Battery"):
            continue
        k, _, v = line.strip().partition(":")
        if k and not k.startswith("("):
            out[k.strip()] = _coerce(v)
    return out


def parse_am_start(text: str) -> dict:
    """`am start -W` -> {'Status': 'ok', 'TotalTime': 345, 'LaunchState': 'COLD', ...}."""
    out: dict = {}
    for line in text.splitlines():
        k, sep, v = line.strip().partition(":")
        if sep and k in ("Status", "LaunchState", "Activity", "TotalTime", "WaitTime", "ThisTime"):
            out[k] = _coerce(v)
    if "Error" in text and "Status" not in out:
        out["Status"] = "error"
    return out


@dataclass
class Crash:
    kind: str  # "java" | "native" | "anr"
    process: str
    pid: int | None = None
    signal: str | None = None
    summary: str = ""
    lines: list[str] = field(default_factory=list)


_LOGCAT_MSG_RE = re.compile(
    r"^\d\d-\d\d\s+[\d:.]+\s+(?P<pid>\d+)\s+\d+\s+[VDIWEF]\s+(?P<tag>[^:]*?)\s*:\s?(?P<msg>.*)$"
)
_DEBUG_HEADER = "*** *** ***"
# How far past a debuggerd header to look for its pid / signal lines. Other
# processes' lines interleave with the report, so count only the report's own lines.
_NATIVE_REPORT_LINES = 40
_NATIVE_SCAN_LIMIT = 2000


def _msg(line: str) -> tuple[str, str]:
    m = _LOGCAT_MSG_RE.match(line)
    if m:
        return m["tag"].strip(), m["msg"]
    return "", line


def _writer_pid(line: str) -> str | None:
    m = _LOGCAT_MSG_RE.match(line)
    return m["pid"] if m else None


def _native_report(lines: list[str], start: int) -> list[str]:
    """Lines of the debuggerd report whose header is lines[start], skipping lines
    other processes logged in between; stops at the next report header."""
    writer = _writer_pid(lines[start])
    report = [lines[start]]
    for nxt in lines[start + 1 : start + 1 + _NATIVE_SCAN_LIMIT]:
        tag, m2 = _msg(nxt)
        if tag != "DEBUG" or (writer is not None and _writer_pid(nxt) != writer):
            continue
        if m2.startswith(_DEBUG_HEADER):
            break
        report.append(nxt)
        if len(report) > _NATIVE_REPORT_LINES:
            break
    return report


def find_crashes(logcat_text: str) -> list[Crash]:
    """Detect Java crashes, native crashes (debuggerd) and ANRs in threadtime logcat."""
    crashes: list[Crash] = []
    lines = logcat_text.splitlines()
    for i, line in enumerate(lines):
        tag, msg = _msg(line)
        if tag == "AndroidRuntime" and "FATAL EXCEPTION" in msg:
            sysproc = "IN SYSTEM PROCESS" in msg
            c = Crash(kind="java", process="system_server" if sysproc else "?")
            for nxt in lines[i + 1 : i + 6]:
                t2, m2 = _msg(nxt)
                if t2 != "AndroidRuntime":
                    continue
                pm = re.match(r"Process: (?P<p>[^,]+), PID: (?P<pid>\d+)", m2)
                if pm:
                    c.process, c.pid = pm["p"], int(pm["pid"])
                elif not c.summary and re.match(r"[\w.$]+(Exception|Error)", m2):
                    c.summary = m2.strip()
            c.lines = lines[i : i + 12]
            crashes.append(c)
        elif tag == "DEBUG" and msg.startswith(_DEBUG_HEADER):
            c = Crash(kind="native", process="?")
            report = _native_report(lines, i)
            for nxt in report[1:]:
                _, m2 = _msg(nxt)
                pm = re.search(r"pid: (?P<pid>\d+), tid: \d+, name: .*>>> (?P<p>.+?) <<<", m2)
                if pm:
                    c.process, c.pid = pm["p"], int(pm["pid"])
                sm = re.search(r"signal (?P<n>\d+) \((?P<s>SIG\w+)\)", m2)
                if sm and not c.signal:
                    c.signal = sm["s"]
                    c.summary = m2.strip()
            c.lines = report[:12]
            crashes.append(c)
        elif tag == "ActivityManager" and msg.startswith("ANR in "):
            proc = msg[len("ANR in ") :].split(" ")[0]
            crashes.append(Crash(kind="anr", process=proc, summary=msg.strip(), lines=[line]))
    return crashes


def parse_tombstone(text: str) -> dict:
    """Header fields of a text tombstone: pid, process, signal."""
    out: dict = {}
    pm = re.search(r"pid: (\d+), tid: \d+, name: .*>>> (.+?) <<<", text)
    if pm:
        out["pid"], out["process"] = int(pm.group(1)), pm.group(2)
    sm = re.search(r"signal (\d+) \((SIG\w+)\)", text)
    if sm:
        out["signo"], out["signal"] = int(sm.group(1)), sm.group(2)
    fm = re.search(r"Build fingerprint: '([^']*)'", text)
    if fm:
        out["fingerprint"] = fm.group(1)
    return out


_BOOT_RE = re.compile(r"\b(boot_progress_\w+|sf_stop_bootanim|wm_boot_animation_done): (\d+)")


def parse_boot_progress(events_text: str) -> dict[str, int]:
    """`logcat -b events` -> {stage: ms since kernel start}. Last occurrence wins."""
    stages: dict[str, int] = {}
    for m in _BOOT_RE.finditer(events_text):
        stages[m.group(1)] = int(m.group(2))
    return dict(sorted(stages.items(), key=lambda kv: kv[1]))


def parse_default_network(connectivity_dump: str) -> str | None:
    """`dumpsys connectivity` -> netId of the default network, or None."""
    m = re.search(r"Active default network:\s*(\S+)", connectivity_dump)
    if not m or m.group(1).lower() == "none":
        return None
    return m.group(1)


_SENSOR_RE = re.compile(r"SENSOR accel x=(?P<x>-?[\d.]+) y=(?P<y>-?[\d.]+) z=(?P<z>-?[\d.]+)")


def parse_sensor_log(text: str) -> list[tuple[float, float, float]]:
    return [(float(m["x"]), float(m["y"]), float(m["z"])) for m in _SENSOR_RE.finditer(text)]


def parse_probe_events(text: str, kind: str) -> list[dict]:
    """Probe app lines like 'TOUCH x=540 y=1200' or 'KEY code=66' -> list of dicts."""
    out = []
    for m in re.finditer(rf"\b{kind} ((?:\w+=-?[\w.]+\s?)+)", text):
        fields = dict(kv.split("=", 1) for kv in m.group(1).split())
        out.append({k: _coerce(v) for k, v in fields.items()})
    return out


def parse_focus(dumpsys_window: str) -> str:
    for m in re.finditer(r"mCurrentFocus=(.*)", dumpsys_window):
        val = m.group(1).strip()
        if val and val != "null":
            return val
    return ""


def parse_sysfs_int(text: str) -> int | None:
    s = text.strip()
    return int(s) if re.fullmatch(r"-?\d+", s) else None


def parse_meminfo_kb(text: str) -> dict[str, int]:
    out = {}
    for line in text.splitlines():
        m = re.match(r"(\w+):\s+(\d+) kB", line.strip())
        if m:
            out[m.group(1)] = int(m.group(2))
    return out
