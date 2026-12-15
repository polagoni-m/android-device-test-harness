#!/usr/bin/env bash
# Lint + unit tests (FakeAdb, no device needed). Same steps as CI.
set -euo pipefail
cd "$(dirname "$0")/.."
PY="${PYTHON:-python3}"
[[ -x .venv/bin/python ]] && PY=.venv/bin/python
"$PY" -m ruff check .
"$PY" -m ruff format --check .
"$PY" -m pytest tests/unit -q "$@"
