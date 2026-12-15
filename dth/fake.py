"""Scripted stand-in for the adb binary, used by the unit tests and CI.

A FakeAdb is an *executor* for :class:`dth.adb.AdbRunner`: it receives the
full argv and answers from a list of (regex, response) rules. A response is
either a tuple (rc, stdout, stderr), a callable returning one, or an
exception instance to raise (e.g. ``subprocess.TimeoutExpired``).
"""

from __future__ import annotations

import re
import subprocess
from collections.abc import Sequence

from .adb import AdbRunner
from .device import AndroidDevice

Response = "tuple | Callable[[list], tuple] | BaseException"


class FakeAdb:
    def __init__(self):
        self.rules: list[tuple[re.Pattern, list[Response], bool]] = []
        self.calls: list[list[str]] = []

    def on(self, pattern: str, *responses: Response, repeat_last: bool = True) -> "FakeAdb":
        """Register responses for commands whose adb args (joined by spaces) match `pattern`.

        Responses are consumed in order; the last one repeats unless repeat_last=False.
        Later registrations take precedence over earlier ones.
        """
        self.rules.insert(0, (re.compile(pattern), list(responses), repeat_last))
        return self

    def __call__(self, argv: Sequence[str], timeout: float, stdin: str | None):
        argv = list(argv)
        self.calls.append(argv)
        args = argv[1:]
        if len(args) >= 2 and args[0] == "-s":
            args = args[2:]
        joined = " ".join(args)
        for rx, responses, repeat_last in self.rules:
            if rx.search(joined):
                if not responses:
                    continue
                resp = responses[0] if (len(responses) == 1 and repeat_last) else responses.pop(0)
                if isinstance(resp, BaseException):
                    raise resp
                if callable(resp):
                    resp = resp(args)
                return resp
        return (1, "", f"FakeAdb: no rule for: {joined}")

    def commands(self) -> list[str]:
        out = []
        for argv in self.calls:
            args = argv[1:]
            if len(args) >= 2 and args[0] == "-s":
                args = args[2:]
            out.append(" ".join(args))
        return out


def timeout_exc(argv: Sequence[str] = ("adb",), t: float = 1.0) -> subprocess.TimeoutExpired:
    return subprocess.TimeoutExpired(list(argv), t)


def make_device(
    fake: FakeAdb | None = None, serial: str = "emulator-5554", retries: int = 2
) -> tuple[AndroidDevice, FakeAdb]:
    fake = fake or FakeAdb()
    runner = AdbRunner(
        serial=serial, adb_path="adb", executor=fake, retries=retries, retry_delay=0.0, sleep=lambda s: None
    )
    return AndroidDevice(runner, sleep=lambda s: None), fake
