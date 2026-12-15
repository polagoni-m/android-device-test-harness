"""Remove host-identifying strings (home paths, user, hostname) from artifacts."""

from __future__ import annotations

import getpass
import os
import re
import socket
import sys
from pathlib import Path


def _patterns() -> list[tuple[re.Pattern, str]]:
    pats: list[tuple[re.Pattern, str]] = []
    home = os.path.expanduser("~")
    if home and home != "/":
        pats.append((re.compile(re.escape(home)), "~"))
    try:
        user = getpass.getuser()
    except Exception:  # pragma: no cover - no passwd entry
        user = ""
    host = socket.gethostname()
    if user and host:
        pats.append((re.compile(re.escape(f"{user}@{host}")), "user@host"))
    if host and len(host) > 2:
        pats.append((re.compile(rf"\b{re.escape(host)}\b"), "host"))
    if user and len(user) > 2:
        pats.append((re.compile(rf"/home/{re.escape(user)}\b"), "~"))
    return pats


def scrub_text(text: str) -> str:
    for rx, repl in _patterns():
        text = rx.sub(repl, text)
    return text


def scrub_tree(root: "str | Path", suffixes=(".txt", ".log", ".xml", ".json", ".sh", ".md", ".csv")) -> int:
    n = 0
    for p in Path(root).rglob("*"):
        if p.is_file() and p.suffix in suffixes:
            old = p.read_text(errors="replace")
            new = scrub_text(old)
            if new != old:
                p.write_text(new)
                n += 1
    return n


if __name__ == "__main__":  # python -m dth.scrub results/
    for arg in sys.argv[1:]:
        print(f"{arg}: scrubbed {scrub_tree(arg)} file(s)")
