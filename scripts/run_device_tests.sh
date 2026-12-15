#!/usr/bin/env bash
# Run the black-box suite against an attached device/emulator and record everything
# under results/<run-name>/: pytest log, JUnit XML, metrics.json, soak.csv, repro bundles.
#
#   scripts/run_device_tests.sh [run-name] [extra pytest args]
#   DTH_SOAK_CYCLES=5 DTH_TIMEOUT_SCALE=1 DTH_SKIP_REBOOT=0
set -uo pipefail
cd "$(dirname "$0")/.."
RUN="${1:-latest}"; shift || true
OUT="results/$RUN"
mkdir -p "$OUT"
export DTH_RESULTS="$PWD/$OUT"
PY="${PYTHON:-python3}"
[[ -x .venv/bin/python ]] && PY=.venv/bin/python

[[ -f app/build/dth-probe.apk ]] || scripts/build_probe_apk.sh

{
  echo "# run: $RUN"
  echo "# started: $(date -u +%Y-%m-%dT%H:%M:%SZ)"
  echo "# DTH_TIMEOUT_SCALE=${DTH_TIMEOUT_SCALE:-1} DTH_SOAK_CYCLES=${DTH_SOAK_CYCLES:-5} DTH_NET_CYCLES=${DTH_NET_CYCLES:-3}"
  "$PY" -m dth info 2>&1 || true
} | tee "$OUT/device_info.txt"

# 1) functional tests (no reboot), 2) reboot / soak tests last
"$PY" -m pytest tests/device -m "not reboot and not demo" -v -rA \
  --junitxml="$OUT/junit-functional.xml" -o junit_family=xunit2 "$@" 2>&1 | tee "$OUT/pytest-functional.log"
rc1=${PIPESTATUS[0]}
[[ -f "$OUT/metrics.json" ]] && mv "$OUT/metrics.json" "$OUT/metrics-functional.json"
rc2=0
if [[ "${DTH_SKIP_REBOOT:-0}" != "1" ]]; then
  "$PY" -m pytest tests/device -m "reboot" -v -rA \
    --junitxml="$OUT/junit-reboot.xml" -o junit_family=xunit2 "$@" 2>&1 | tee "$OUT/pytest-reboot.log"
  rc2=${PIPESTATUS[0]}
  [[ -f "$OUT/metrics.json" ]] && mv "$OUT/metrics.json" "$OUT/metrics-reboot.json"
fi

"$PY" -m dth.scrub "$OUT"
echo "functional rc=$rc1 reboot rc=$rc2; results in $OUT"
exit $(( rc1 != 0 || rc2 != 0 ))
