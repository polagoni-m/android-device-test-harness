# Design notes

These notes summarise how the harness is put together, the few quantitative rules the code applies and where each
headline number comes from. The full result tables, failure write-ups and run instructions are in the
[README](../README.md); the Java test plan is in [`java/TEST_PLAN.md`](../java/TEST_PLAN.md).

## What it does

`dth` drives an Android device over ADB and runs black-box tests that use only what a host can see through `adb`
(shell, `am`, `pm`, `dumpsys`, `settings`, `input`, logcat, tombstones, `/proc`, sysfs), plus the emulator console
(`adb emu`) to inject sensor and battery state below the framework. Every recorded result is from the Android
Emulator (AVD) with the stock `aosp_atd` Android 14 x86_64 image, run with software CPU emulation (QEMU TCG,
`-accel off`) because KVM was not available; no physical device was used. A Python package does the work, a probe
app (Java, built without Gradle) reports what it receives, and a Java 17 / JUnit 5 / Appium layer repeats the core
flows and adds a requirements trace matrix. Failing tests write replayable repro bundles.

## How it works

```mermaid
flowchart LR
    subgraph Host
        T[tests/device/*.py<br/>pytest fixtures in conftest.py]
        D[dth/device.py<br/>AndroidDevice]
        A[dth/adb.py<br/>AdbRunner: timeouts, retries, history]
        P[dth/parsers.py<br/>getprop, dumpsys, crashes, boot_progress]
        R[dth/repro.py<br/>repro bundle]
        S[dth/scrub.py]
        J[java/<br/>JUnit 5 + Appium + trace matrix]
    end
    subgraph Emulator["Android Emulator (AVD, TCG)"]
        FW[framework services<br/>AM, PM, Connectivity, Battery, Input]
        HAL[goldfish/ranchu HALs<br/>sensors, health]
        K[kernel: /proc, sysfs]
        APP[probe app<br/>app/src/.../MainActivity.java]
    end
    T --> D --> A -->|adb| FW & K & APP
    A -->|adb emu| HAL
    D --> P
    T -- failure hook --> R --> S --> OUT[results/&lt;run&gt;/repro/]
    J -->|Appium UiAutomator2| APP
    J --> TM[trace-matrix.md/csv]
```

Stages:

1. **Transport.** [`dth/adb.py`](../dth/adb.py) wraps every adb call (`AdbRunner.run`) with a scaled timeout,
   classifies failures as transient or not (`is_transient`), decides whether a command is safe to repeat
   (`is_idempotent`) and records each call for replay.
2. **Device API.** [`dth/device.py`](../dth/device.py) builds the operations the tests need: boot and reboot timing
   (`reboot`, `wait_for_boot`), install and launch, logcat, input injection, battery (framework override vs emulator
   console), airplane mode and Wi-Fi, focus handling and dialog dismissal, and `prepare_for_testing` /
   `restore_settings`.
3. **Parsing.** [`dth/parsers.py`](../dth/parsers.py) holds pure functions for `getprop`, `dumpsys battery` and
   `connectivity`, `am start -W`, Java, native and ANR crash reports in logcat, tombstone headers and
   `boot_progress_*` events; [`dth/logcat.py`](../dth/logcat.py) handles logcat streams.
4. **Tests.** [`tests/device/`](../tests/device/) holds the black-box suite (lifecycle, input, network, battery,
   sensors, kernel probe, boot); [`tests/unit/`](../tests/unit/) runs the same code against
   [`dth/fake.py`](../dth/fake.py), a scripted adb, so CI needs no device.
5. **Repro bundles.** On failure, the pytest hook calls [`dth/repro.py`](../dth/repro.py), which writes `repro.sh`
   from the recorded command history plus device snapshots; [`dth/scrub.py`](../dth/scrub.py) strips host paths,
   user and hostname before anything is saved.
6. **Java layer.** [`java/src/main/java/dev/dth/harness/`](../java/src/main/java/dev/dth/harness/) ports the runner
   and parsers; the e2e suite in
   [`java/src/test/java/dev/dth/harness/e2e/`](../java/src/test/java/dev/dth/harness/e2e/) uses Appium with a page
   object; `TraceListener` and `TraceMatrix` map test outcomes onto
   [`java/requirements.csv`](../java/requirements.csv).
7. **Scripts.** [`scripts/`](../scripts/) sets up the SDK and AVD, builds the probe APK, starts and stops the
   emulator, and runs the unit and device suites.

## Key equations

This is a test harness; there are no physical models. The quantitative rules the code applies are:

**Scaled timeouts** ([`dth/adb.py`](../dth/adb.py), `AdbRunner.run`; [`dth/device.py`](../dth/device.py),
`timeout_scale`). With $s$ = `DTH_TIMEOUT_SCALE`:

$$t_{\text{call}} = t_{\text{base}} \cdot \max(0.1,\ s)$$

The recorded runs used $s = 4$. Boot waits default to $300\,s$ seconds.

**Retry rule** (`AdbRunner.run`, `is_transient`, `is_idempotent`). A call is attempted at most $1 + n_r$ times
($n_r = 2$ by default). Attempt $k$ is repeated only if

$$k \le n_r \ \wedge\ \big(\text{idempotent} \wedge \text{transient}(e)\ \ \vee\ \ \neg\text{idempotent} \wedge \text{not-started}(e)\big)$$

where "not-started" is the subset of transient markers that prove the command never reached the device (device
offline, not found, still authorizing, daemon not reachable). A timeout is retried only for idempotent calls.

**Reboot phases** (`AndroidDevice.reboot`). With one budget $T$ for the whole reboot, each phase waits for at most
$T - (t - t_0)$, and the reported times are measured from the `adb reboot` call at $t_0$:

$$t_{\text{adb}} \le t_{\text{boot\_completed}} \le t_{\text{ready}}$$

where "adb back" means `boot_id` changed, and "ready" means package and activity manager answer.

**Boot stages** ([`dth/parsers.py`](../dth/parsers.py), `parse_boot_progress`): each `boot_progress_*` event is
mapped to its value in ms since kernel start; the last occurrence wins and stages are sorted by time.

**Acceptance tolerances** in the device tests: a tap must land within 2 px in each axis
([`tests/device/test_input.py`](../tests/device/test_input.py)); an injected acceleration vector must match each
component within 0.05 ([`tests/device/test_sensors.py`](../tests/device/test_sensors.py)); `/proc/meminfo` MemTotal
and `free` must agree within 1 % ([`tests/device/test_kernel_probe.py`](../tests/device/test_kernel_probe.py)).

## Design choices

- **Black-box through adb over instrumentation inside the app**, so the same checks apply to any build that exposes
  adb, and the harness can see framework, kernel and HAL layers separately (for example `dumpsys battery set` changes
  the framework value but not sysfs, while `adb emu power capacity` changes both).
- **Never re-sending side-effecting commands that may already have run over blanket retries**: `input`, `am start`,
  `install`, `reboot` and similar are retried only when the error proves they never started, so a retry cannot
  double-tap or double-install. A unit test caught that current adb words the error as
  `device '<serial>' not found`, which the old marker did not match; both wordings are now recognised.
- **One time budget per reboot over one per phase**, so a slow first phase cannot silently extend the total wait.
- **Replayable `repro.sh` from recorded history over free-form logs**, so a failure can be re-run with
  `SERIAL=... ./repro.sh`; polling loops are collapsed to one line with a count.
- **Test-device settings with restore over relying on defaults**: the package verifier, animations and error
  dialogs are turned off for the session and put back afterwards, because on the slow emulator the verifier timed
  out installs and a foreign ANR dialog stole input focus in the first run.
- **`dumpsys -t` bounds and no `dumpsys meminfo`**, after a `dumpsys meminfo` call blocked the ActivityManager
  handler for 99 s and triggered a system_server watchdog restart on the `android-34;default` image
  ([`results/finding-watchdog-meminfo/ANALYSIS.txt`](../results/finding-watchdog-meminfo/ANALYSIS.txt)).
- **A FakeAdb for CI over booting an emulator in CI**, because the device suite needs a long-running emulator; CI
  runs lint, unit tests, a collect-only pass over the device suite, the probe APK build and the Java unit tests.
- **Requirement IDs on tests with a generated trace matrix**, modelled on how regulated test teams link tests to
  requirements. This is not a compliance claim.

## Limits and assumptions

- Android Emulator only, stock `aosp_atd` image, no AOSP source build and no physical device. The HAL checks exercise
  the emulator's goldfish/ranchu HALs fed by the emulator console; they show the data path, not the behaviour of any
  product's sensors or battery.
- No KVM: software CPU emulation makes boot and recovery times tens of times slower than an accelerated emulator.
  Timings vary several-fold between sessions (battery propagation 1.0-1.4 s in one run, 6.1-8.3 s in another), so
  compare only within one run.
- Small samples: network recovery and the reboot soak are 3 cycles each from one session.
- Reboots were not always reliable under software emulation: in the re-run session 2 of 3 `adb reboot`s never
  reached `sys.boot_completed`. The recorded 2/2 reboot result is from the original session.
- Root-dependent checks (`dmesg`, tombstones, `kill -SEGV` of the app) need a `userdebug` image.
- On this headless emulator, screenshots come back black; page source is captured instead.
- The Appium e2e suite and the device suite are not run in CI; their results are from local emulator runs.

## Where the numbers come from

| Result | Value | Produced by | Output file |
|---|---|---|---|
| Functional black-box suite | 18 passed, 0 failed, 366.8 s | `scripts/run_device_tests.sh` | [`results/atd-api34-tcg/pytest-functional.log`](../results/atd-api34-tcg/pytest-functional.log), [`results/atd-api34-tcg/junit-functional.xml`](../results/atd-api34-tcg/junit-functional.xml) |
| Boot and reboot soak suite | 2 passed, 925.58 s | `tests/device/test_boot.py` | [`results/atd-api34-tcg/pytest-reboot.log`](../results/atd-api34-tcg/pytest-reboot.log) |
| Reboot: adb back / boot_completed / ready | 77.4 s / 214.5 s / 219.8 s | `AndroidDevice.reboot` | [`results/atd-api34-tcg/metrics-reboot.json`](../results/atd-api34-tcg/metrics-reboot.json) |
| Soak, 3 cycles, boot_completed | 173.27 / 179.49 / 183.45 s | `tests/device/test_boot.py` | [`results/atd-api34-tcg/metrics-reboot.json`](../results/atd-api34-tcg/metrics-reboot.json), [`results/atd-api34-tcg/soak.csv`](../results/atd-api34-tcg/soak.csv) |
| Probe cold launch (`am start -W`) | 3641 ms | `tests/device/test_app_lifecycle.py` | [`results/atd-api34-tcg/metrics-functional.json`](../results/atd-api34-tcg/metrics-functional.json) |
| Airplane mode recovery, 3 cycles | median 22.24 s (max 31.78 s) | `tests/device/test_network.py` | [`results/atd-api34-tcg/metrics-functional.json`](../results/atd-api34-tcg/metrics-functional.json) |
| Wi-Fi off and on, Wi-Fi enabled with a default network | 5.08 s | `tests/device/test_network.py` | [`results/atd-api34-tcg/metrics-functional.json`](../results/atd-api34-tcg/metrics-functional.json) |
| First functional run | 16 passed, 2 failed (input focus held by an ANR dialog) | `scripts/run_device_tests.sh` | [`results/atd-api34-tcg/run1-functional/`](../results/atd-api34-tcg/run1-functional/) |
| Re-run on a fresh emulator | 18 passed, 629.7 s | `scripts/run_device_tests.sh` | [`results/atd-api34-tcg-verify/pytest-functional.log`](../results/atd-api34-tcg-verify/pytest-functional.log) |
| Java unit tests | 105 passed | `./gradlew test` | [`results/java-atd-api34-tcg/junit-unit/`](../results/java-atd-api34-tcg/junit-unit/) |
| Appium e2e suite | 13 passed, 1 skipped | `java/scripts/run_e2e.sh` | [`results/java-atd-api34-tcg/junit-e2e/`](../results/java-atd-api34-tcg/junit-e2e/), [`results/java-atd-api34-tcg/e2e-run.log`](../results/java-atd-api34-tcg/e2e-run.log) |
| Requirements trace matrix | 24 / 24 PASS | `./gradlew traceMatrix` | [`results/java-atd-api34-tcg/trace/trace-matrix.md`](../results/java-atd-api34-tcg/trace/trace-matrix.md) |
| Watchdog finding | ActivityManager handler blocked 99 s | manual analysis of logcat and dropbox | [`results/finding-watchdog-meminfo/ANALYSIS.txt`](../results/finding-watchdog-meminfo/ANALYSIS.txt) |
