"""Thin, bounded wrapper around the `adb` binary.

Every call goes through :meth:`AdbRunner.run`, which

* bounds the call with a timeout (no adb call can hang a test run),
* retries only *transport* failures (device offline, adb server restart, ...)
  and timeouts, never a command that ran and returned a non-zero status; a
  command with side effects (``input``, ``am start``, ``install``, ``reboot``, ...)
  is not retried after a timeout or a mid-command drop, because it may already
  have taken effect on the device,
* appends a :class:`CommandRecord` to ``history`` so a failing test can be
  replayed later from the exact command sequence (see :mod:`dth.repro`).

The process executor is injectable, so unit tests drive the whole stack with
a scripted fake instead of a device (see :mod:`dth.fake`).
"""

from __future__ import annotations

import os
import re
import shlex
import shutil
import subprocess
import time
from collections.abc import Callable, Sequence
from dataclasses import dataclass

# (argv, timeout_s, stdin) -> (returncode, stdout, stderr); raises subprocess.TimeoutExpired
Executor = Callable[[Sequence[str], float, str | None], "tuple[int, str, str]"]

# stderr/stdout fragments meaning the command never reached the device: any
# command, even one with side effects, can be retried after one of these.
NOT_STARTED_MARKERS = (
    "device offline",
    "no devices/emulators found",
    "device not found",
    "device still authorizing",
    "cannot connect to daemon",
    "failed to get feature set",
)
# ... plus fragments meaning the transport dropped mid-command: the command may or
# may not have run, so only idempotent commands are retried after these.
TRANSIENT_MARKERS = NOT_STARTED_MARKERS + (
    "error: closed",
    "protocol fault",
    "connection reset",
)
# Current adb names the serial: "adb: device 'emulator-5554' not found", which the
# fixed marker "device not found" (older adb wording) does not match. Like the fixed
# markers, it means the command never reached the device.
_DEVICE_NOT_FOUND = re.compile(r"device '[^']*' not found")

# adb verbs / shell commands with side effects that must not run twice. A timed-out
# `input tap` may already have been delivered; retrying it would inject a second tap.
_NON_IDEMPOTENT_VERBS = frozenset(
    {"install", "install-multiple", "uninstall", "reboot", "root", "unroot", "bugreport", "sideload"}
)
_NON_IDEMPOTENT_SHELL = re.compile(
    r"^\s*(?:input\b|am\s+(?:start|start-activity|broadcast|crash|kill)\b|kill\b|"
    r"reboot\b|pm\s+(?:install|uninstall|clear)\b|monkey\b)"
)


class AdbError(RuntimeError):
    def __init__(self, message: str, result: "AdbResult | None" = None):
        super().__init__(message)
        self.result = result


class AdbTimeout(AdbError):
    pass


@dataclass
class AdbResult:
    argv: list[str]
    returncode: int
    stdout: str
    stderr: str
    duration_s: float
    attempts: int = 1

    @property
    def ok(self) -> bool:
        return self.returncode == 0


@dataclass
class CommandRecord:
    started_at: float  # time.time()
    argv: list[str]  # adb arguments only (no binary, no -s SERIAL)
    returncode: int | None  # None on timeout / streaming process
    duration_s: float
    attempt: int

    def to_dict(self) -> dict:
        return {
            "started_at": round(self.started_at, 3),
            "argv": self.argv,
            "returncode": self.returncode,
            "duration_s": round(self.duration_s, 3),
            "attempt": self.attempt,
        }


def find_adb() -> str:
    """Locate adb: $ADB, then $ANDROID_HOME/platform-tools, then $PATH."""
    if os.environ.get("ADB"):
        return os.environ["ADB"]
    for var in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        root = os.environ.get(var)
        if root:
            cand = os.path.join(root, "platform-tools", "adb")
            if os.path.exists(cand):
                return cand
    return shutil.which("adb") or "adb"


def subprocess_executor(argv: Sequence[str], timeout: float, stdin: str | None) -> "tuple[int, str, str]":
    proc = subprocess.run(
        list(argv),
        input=stdin,
        capture_output=True,
        text=True,
        errors="replace",
        timeout=timeout,
    )
    return proc.returncode, proc.stdout, proc.stderr


def is_transient(text: str, idempotent: bool = True) -> bool:
    low = text.lower()
    if _DEVICE_NOT_FOUND.search(low):
        return True
    markers = TRANSIENT_MARKERS if idempotent else NOT_STARTED_MARKERS
    return any(m in low for m in markers)


def is_idempotent(args: Sequence[str]) -> bool:
    """False for adb calls that change device state each time they run."""
    if not args:
        return True
    verb = args[0]
    if verb in _NON_IDEMPOTENT_VERBS:
        return False
    if verb == "emu":
        return not (len(args) > 1 and args[1] == "kill")
    if verb == "shell":
        return not _NON_IDEMPOTENT_SHELL.match(" ".join(args[1:]))
    return True


class AdbRunner:
    def __init__(
        self,
        serial: str | None = None,
        adb_path: str | None = None,
        default_timeout: float = 30.0,
        retries: int = 2,
        retry_delay: float = 1.0,
        executor: Executor | None = None,
        sleep: Callable[[float], None] = time.sleep,
        timeout_scale: float | None = None,
    ):
        if timeout_scale is None:
            try:
                timeout_scale = float(os.environ.get("DTH_TIMEOUT_SCALE", "1"))
            except ValueError:
                timeout_scale = 1.0
        # Multiplies every per-call timeout: slow hosts (software CPU emulation) need more.
        self.timeout_scale = max(0.1, timeout_scale)
        self.serial = serial
        self.adb_path = adb_path or find_adb()
        self.default_timeout = default_timeout
        self.retries = retries
        self.retry_delay = retry_delay
        self.executor = executor or subprocess_executor
        self.sleep = sleep
        self.history: list[CommandRecord] = []

    # -- argv helpers -------------------------------------------------------
    def base_argv(self) -> list[str]:
        argv = [self.adb_path]
        if self.serial:
            argv += ["-s", self.serial]
        return argv

    def display(self, args: Sequence[str]) -> str:
        """Replayable form: `adb -s "$SERIAL" shell ...`."""
        prefix = 'adb -s "$SERIAL"' if self.serial else "adb"
        return prefix + " " + shlex.join(list(args))

    # -- execution ----------------------------------------------------------
    def run(
        self,
        *args: str,
        timeout: float | None = None,
        retries: int | None = None,
        check: bool = True,
        stdin: str | None = None,
        idempotent: bool | None = None,
    ) -> AdbResult:
        """Run one adb command. `idempotent` defaults to :func:`is_idempotent`; a
        non-idempotent command is retried only if it provably never started."""
        argl = [str(a) for a in args]
        timeout = (self.default_timeout if timeout is None else timeout) * self.timeout_scale
        retries = self.retries if retries is None else retries
        if idempotent is None:
            idempotent = is_idempotent(argl)
        argv = self.base_argv() + argl
        last_err: AdbError | None = None

        for attempt in range(1, retries + 2):
            t0 = time.time()
            m0 = time.monotonic()
            try:
                rc, out, err = self.executor(argv, timeout, stdin)
            except subprocess.TimeoutExpired:
                dur = time.monotonic() - m0
                self.history.append(CommandRecord(t0, argl, None, dur, attempt))
                last_err = AdbTimeout(f"timeout after {timeout:.0f}s: {self.display(argl)}")
                if idempotent and attempt <= retries:
                    self.sleep(self.retry_delay)
                    continue
                raise last_err from None
            dur = time.monotonic() - m0
            self.history.append(CommandRecord(t0, argl, rc, dur, attempt))
            result = AdbResult(argv, rc, out, err, dur, attempt)
            if rc != 0 and is_transient(err + out, idempotent) and attempt <= retries:
                last_err = AdbError(f"transient adb failure: {(err or out).strip()}", result)
                self.sleep(self.retry_delay)
                continue
            if check and rc != 0:
                raise AdbError(f"rc={rc}: {self.display(argl)}\n{(err or out).strip()[:2000]}", result)
            return result
        assert last_err is not None  # the loop always returns or raises
        raise last_err

    def popen(self, *args: str, stdout=None) -> subprocess.Popen:
        """Start a long-running adb process (e.g. streaming logcat)."""
        argl = [str(a) for a in args]
        self.history.append(CommandRecord(time.time(), argl, None, 0.0, 1))
        return subprocess.Popen(
            self.base_argv() + argl,
            stdout=stdout or subprocess.PIPE,
            stderr=subprocess.STDOUT,
        )

    def mark(self) -> int:
        """Index into history; pass to :meth:`since` to get one test's commands."""
        return len(self.history)

    def since(self, mark: int) -> list[CommandRecord]:
        return self.history[mark:]
