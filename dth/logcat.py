"""Background logcat capture to a file for the lifetime of a test."""

from __future__ import annotations

import subprocess
from collections.abc import Iterable
from pathlib import Path

from .adb import AdbRunner


class LogcatCapture:
    """Context manager: stream `adb logcat -v threadtime` into `path`.

    The stream survives across a reboot only until adb drops the transport;
    for reboot tests the harness re-dumps the buffers after boot instead.
    """

    def __init__(
        self,
        runner: AdbRunner,
        path: "str | Path",
        buffers: Iterable[str] = ("main", "system", "crash", "events"),
    ):
        self.runner = runner
        self.path = Path(path)
        self.buffers = tuple(buffers)
        self.proc: subprocess.Popen | None = None
        self._fh = None

    def start(self) -> "LogcatCapture":
        self.path.parent.mkdir(parents=True, exist_ok=True)
        self._fh = open(self.path, "wb")
        args = ["logcat", "-v", "threadtime"]
        for b in self.buffers:
            args += ["-b", b]
        self.proc = self.runner.popen(*args, stdout=self._fh)
        return self

    def stop(self, timeout: float = 5.0) -> Path:
        if self.proc and self.proc.poll() is None:
            self.proc.terminate()
            try:
                self.proc.wait(timeout=timeout)
            except subprocess.TimeoutExpired:
                self.proc.kill()
                self.proc.wait(timeout=timeout)
        if self._fh:
            self._fh.close()
            self._fh = None
        return self.path

    def text(self) -> str:
        return self.path.read_text(errors="replace") if self.path.exists() else ""

    def __enter__(self) -> "LogcatCapture":
        return self.start()

    def __exit__(self, *exc) -> None:
        self.stop()
