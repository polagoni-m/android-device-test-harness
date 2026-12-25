# android-device-test-harness

![pytest device suite on the Android Emulator: 18 passed](docs/media/demo.gif)

*pytest black-box device suite driving the Android Emulator over ADB (app lifecycle and crash capture, battery HAL, input, kernel probes, network toggles, sensors): 18 passed (replay of the committed log `results/atd-api34-tcg/pytest-functional.log`, sped up; emulator, not a physical device)*

A small embedded-style test harness that drives an Android device programmatically
over ADB and runs **black-box** tests against it: it only uses what a host can see
through `adb` (shell, `am`, `pm`, `dumpsys`, `cmd`, `svc`, `settings`, `input`,
logcat, tombstones, `/proc`, sysfs) plus, on the emulator, the emulator console
(`adb emu ...`) to inject sensor and battery state below the framework.

All results in this repository were recorded on the **Android Emulator (AVD)**
using stock SDK system images (no custom AOSP build), on a host **without KVM**,
so the emulator ran **without hardware acceleration**, using software CPU emulation
(QEMU TCG, `-accel off`). Timings below are
therefore much slower than an accelerated emulator and are only meaningful
relative to each other. See [Limits](#limits).

## Recorded results

Environment (`results/atd-api34-tcg/device_info.txt`, `metrics-functional.json`):
Android Emulator 37.3.10, AVD `dth_atd34` (`pixel_5` device profile), image `system-images;android-34;aosp_atd;x86_64`
(Android 14, `userdebug`, `ro.hardware=ranchu`, kernel `6.1.23-android14-4`),
`-accel off` (software CPU emulation), `DTH_TIMEOUT_SCALE=4`.

| what | result | source |
|---|---|---|
| unit tests (FakeAdb, no device) | 56 passed | `scripts/run_unit_tests.sh` (also CI) |
| functional black-box suite | **18 passed**, 0 failed, 366.8 s | `results/atd-api34-tcg/pytest-functional.log`, `junit-functional.xml` |
| boot-to-ready + reboot soak (separate, earlier session on the same AVD) | **2 passed**, 925.6 s | `results/atd-api34-tcg/pytest-reboot.log`, `junit-reboot.xml` |
| `adb reboot` -> adb back / `sys.boot_completed` / PM+AM ready | 77.4 s / 214.5 s / 219.8 s | `metrics-reboot.json` (`boot`) |
| kernel start -> `boot_progress_start` -> `enable_screen` | 67.1 s -> 200.5 s (events log, ms since kernel start) | `metrics-reboot.json` (`boot.boot_progress_ms`) |
| reboot soak, 3 cycles: `boot_completed` | 173.3 / 179.5 / 183.5 s, 0 system_server crashes in the crash log buffer | `soak.csv`, `metrics-reboot.json` (`soak`) |
| probe cold launch (`am start -W` TotalTime) | 3641 ms | `metrics-functional.json` (`app`) |
| airplane mode off -> default network back, 3 cycles | 19.3 / 22.2 / 31.8 s (median 22.2 s) | `metrics-functional.json` (`network.airplane`) |
| Wi-Fi off -> default network moves to netId 105; Wi-Fi on -> Wi-Fi reports enabled and a default network is present | 5.1 s | `metrics-functional.json` (`network.wifi`) |
| `adb emu power capacity N` -> sysfs + BatteryService both = N | 1.0-1.4 s (N = 37, 5, 100) | `metrics-functional.json` (`battery.hal_propagation_s`) |
| `dumpsys battery set level 15` | framework shows 15, sysfs stays 100 | `metrics-functional.json` (`battery.framework_override`) |
| `adb emu sensor set acceleration` -> value seen in app (+-0.05) | 1.2 / 1.5 / 5.0 s for 3 vectors | `metrics-functional.json` (`sensors`) |
| `kill -SEGV` on the app | debuggerd report + zygote reap; `tombstone_00` written | `metrics-functional.json` (`crash.native`) |
| taps / key events verified in the app | 3 / 3 | `metrics-functional.json` (`input`) |
| system_server restarted during functional session | no | `metrics-functional.json` |
| re-run on a freshly booted emulator, after the fixes below | **18 passed**, 0 failed, 629.7 s; cold launch 8013 ms; airplane recovery median 15.3 s; Wi-Fi enabled with a default network 8.7 s; battery 6.1-8.3 s; accelerometer 1.0-4.0 s; tombstone not written (tombstoned notify failed) | `results/atd-api34-tcg-verify/` |

### Failures the harness caught (and how they were isolated)

1. **First functional run: 16 passed, 2 failed** (`results/atd-api34-tcg/run1-functional/`).
   Both input tests timed out. Their repro bundles (`run1-functional/repro/*/window_focus.txt`)
   show input focus held by `Application Not Responding: com.android.fakesystemapp`
   (the ATD image's stand-in home app, which had ANR'd during the slow boot), so
   injected taps and keys never reached the probe. Fixes: the harness sets
   `hide_error_dialogs`, waits until the probe owns focus, and closes a foreign ANR
   dialog if one has it; `focused_window()` also had to skip the `mCurrentFocus=null`
   line `dumpsys window` prints for another display section. The second run passed 18/18.
   Same run: crash_dump logged `failed to notify tombstoned of completion` and no
   tombstone file appeared (`run1-functional/metrics-functional.json`,
   `tombstoned_notify_failed: true`); the native-crash test therefore asserts
   debuggerd's logcat report and zygote's reap, and only reports the tombstone file.
2. **Re-run on a freshly booted emulator: 16 passed, 2 failed, then 17/1, then 18/18**
   (not committed except the final run, `results/atd-api34-tcg-verify/`). Causes:
   `com.android.phone` ANR'd shortly after boot and the cold-launch test counted
   every process's crashes (now only the probe's); debuggerd's `pid:` line sat 14
   lines below its header because other processes logged in between, past the
   parser's fixed 11-line window (the parser now follows the report's own lines);
   and the first launch after install exceeded the `am start -W` wait
   (`Status: timeout`), so the probe fixture now does one unmeasured warm-up launch.
   Timings vary several-fold between sessions under software emulation (battery
   propagation 1.0-1.4 s vs 6.1-8.3 s); compare only within one run.
3. **system_server watchdog restart from `dumpsys meminfo`** on the stock
   `android-34;default` image (`results/finding-watchdog-meminfo/ANALYSIS.txt`):
   a subsequent `adb install` failed with `Can't find service: package`; logcat,
   the events log and the dropbox watchdog trace showed the ActivityManager handler
   blocked for 99 s behind `dumpApplicationMemoryUsage`. The harness stopped using
   `dumpsys meminfo` and bounds every dump with `dumpsys -t`. That image was then
   replaced by the lighter `aosp_atd` image, which booted and ran reliably under TCG.

### Repro bundle example

`results/atd-api34-tcg/repro-demo/` is the output of the intentionally failing
`test_repro_demo.py` (`DTH_DEMO=1`): `repro.sh` with the exact command sequence,
`logcat_crash.txt` with the `FATAL EXCEPTION`, dumpsys snapshots, window focus,
`dmesg_tail.txt` and `manifest.json`.

## Layout

```
dth/                 Python package (no runtime dependencies)
  adb.py             AdbRunner: every adb call bounded by a timeout; retries transport
                     failures and timeouts, but never re-sends a side-effecting command
                     (input, am start, install, reboot) that may already have run;
                     records each command for replay
  device.py          AndroidDevice: shell/getprop/dumpsys, install/launch, logcat,
                     input injection, reboot + boot timing, battery, airplane/Wi-Fi,
                     emulator console (sensor, power)
  parsers.py         pure parsers: getprop, dumpsys battery/connectivity, am start -W,
                     Java/native/ANR crashes in logcat, tombstone headers, boot_progress
  repro.py           repro bundles (replayable repro.sh + device snapshot)
  fake.py            FakeAdb: scripted adb for unit tests / CI
  scrub.py           strips host paths / user / hostname from artifacts
  cli.py             python -m dth {info,bundle,repro,boot-time}
app/                 probe app (Java, no AndroidX), built without Gradle
scripts/             setup_sdk.sh, start_emulator.sh, stop_emulator.sh,
                     build_probe_apk.sh, run_unit_tests.sh, run_device_tests.sh
tests/unit/          FakeAdb-driven unit tests (run in CI)
tests/device/        black-box tests against an attached emulator (run locally)
java/                Java 17 / JUnit 5 / Appium layer (Gradle wrapper), see below
results/             recorded outputs of local emulator runs
```

## Black-box tests

| file | what it checks | layer(s) exercised |
|---|---|---|
| `test_app_lifecycle.py` | install, cold launch (`am start -W`), pid in app log = `pidof`; Java crash found in logcat crash buffer + dropbox and process gone; `kill -SEGV` (as root) is reported by debuggerd (`DEBUG` tag: pid, SIGSEGV) and reaped by zygote; the tombstone file is recorded when tombstoned persists it | app, ActivityManager, debuggerd/tombstoned |
| `test_input.py` | `input tap` at 3 points arrives in the app within 2 px; `input keyevent` codes arrive in order | InputManager -> app |
| `test_network.py` | airplane mode on -> no default network; off -> default network returns (N cycles, timed); Wi-Fi off/on | ConnectivityService, Wi-Fi |
| `test_battery.py` | `dumpsys battery set` changes the framework value but **not** sysfs; `adb emu power capacity` changes sysfs **and** BatteryService (timed); AC plug/unplug | framework vs. kernel power_supply / health HAL |
| `test_sensors.py` | `adb emu sensor set acceleration x:y:z` values arrive in the app's `SensorEventListener` (+-0.05), and sensorservice lists the app's connection | emulator -> sensors HAL -> sensorservice -> app |
| `test_kernel_probe.py` | `/proc/version` vs `uname -r`; ro.* props are read-only; `/proc/meminfo` MemTotal vs `free` (sysinfo(2)) within 1 %; SELinux enforcing; dmesg (root); health + sensors HALs registered with servicemanager / hwservicemanager | kernel, init/property service, servicemanager |
| `test_boot.py` | reboot -> adb back -> `sys.boot_completed` -> PM/AM answering, with `boot_progress_*` stages in order; reboot-loop soak (N cycles, no system_server crash in the crash log buffer) | whole stack |

`test_repro_demo.py` is an intentionally failing test (only with `DTH_DEMO=1`) used to
show what a repro bundle looks like.

## Repro bundles

When a device test fails, a pytest hook writes `results/<run>/repro/<test>-<time>/`:

* `repro.sh` - the exact adb command sequence that test issued, replayable with
  `SERIAL=emulator-5554 ./repro.sh` (polling loops are collapsed to one line with a count). Install the probe app first
  (`adb install app/build/dth-probe.apk`): the suite installs it once per session, before the
  recorded commands,
* `commands.json` - same sequence with return codes and durations,
* `failure.txt`, `getprop.txt`, `logcat_all.txt`, `logcat_crash.txt`,
  `dumpsys_{battery,connectivity,activity,sensorservice,power}.txt`, `window_focus.txt`,
  `tombstones.txt`, `uptime_and_kernel.txt`, `dmesg_tail.txt` (root only),
* `bugreport.zip` with `DTH_BUGREPORT=1` (not committed; large).

Re-run one test and bundle it even if it passes:

```
python -m dth repro tests/device/test_battery.py::test_framework_override_does_not_touch_hal
python -m dth bundle --name stuck-ui      # snapshot the device right now
```

## Running it

On Windows, clone with `git clone -c core.longpaths=true`: some committed result paths are more than 150
characters long.

```
DTH_IMAGE="system-images;android-34;aosp_atd;x86_64" DTH_AVD=dth_atd34 \
  scripts/setup_sdk.sh               # cmdline-tools, emulator, platform-tools, image, AVD
python3 -m venv .venv && .venv/bin/pip install -e '.[dev]'
scripts/build_probe_apk.sh           # app/build/dth-probe.apk (debug key generated locally)
DTH_AVD=dth_atd34 scripts/start_emulator.sh   # headless; waits for boot_completed
scripts/run_unit_tests.sh            # ruff + FakeAdb unit tests (what CI runs)
scripts/run_device_tests.sh my-run   # black-box suite -> results/my-run/
scripts/stop_emulator.sh
```

Knobs: `DTH_SERIAL`, `DTH_TIMEOUT_SCALE` (stretch every timeout on slow hosts),
`DTH_SOAK_CYCLES`, `DTH_NET_CYCLES`, `DTH_BOOT_BUDGET_S`, `DTH_REPRO_ALWAYS`, `DTH_BUGREPORT`.

### No KVM?

`start_emulator.sh` needs read/write access to `/dev/kvm`. Without it,
`DTH_ALLOW_TCG=1` starts the emulator with software CPU emulation
(`-accel off`, `ANDROID_I_WANT_MY_TCG=yes`). That works but is far slower; run the
suite with `DTH_TIMEOUT_SCALE` raised accordingly (the recorded runs used 4). Under
WSL, start the emulator from a process that outlives your shell (the recorded runs
used a `systemd-run --user` unit), otherwise it is killed when the session ends.

`AndroidDevice.prepare_for_testing()` (called by the test fixtures) turns off the
package verifier for adb installs, animations and error dialogs, and keeps the
screen on: on a slow emulator the verifier otherwise times out
(`INSTALL_FAILED_VERIFICATION_FAILURE`). The session fixture puts the previous
values back when the session ends; per-test fixtures reset battery overrides and
airplane mode / Wi-Fi even when the test fails.

## Java / JUnit 5 / Appium layer

`java/` is a Gradle project (wrapper committed, Gradle 9.9.4). Any JDK 17 or newer runs
it, and classes are compiled with `--release 17`. CI uses Temurin 17; the recorded run
used OpenJDK 21. The layer has two parts:

* **Unit tests** (`./gradlew test`, no device). These cover a Java port of the harness
  logic:
  * `LogcatParser` and `DumpsysParser` (Java/native/ANR crashes, getprop, dumpsys
    battery, `am start -W`, focus, boot progress, default network, probe log lines);
  * `AdbRunner`, which bounds every call with a timeout, retries only transport failures,
    and never retries a side-effecting command that may already have run;
  * `Scrubber`, the trace-matrix tooling and the failure-artifact hook.

  The tests use JUnit 5 parameterized tests, nested classes, `@TempDir`, a scripted
  `FakeExecutor` in place of adb, and fixtures. Some fixtures are files the Python suite
  recorded on the emulator under `results/`.
* **E2E suite** (`@Tag("e2e")`, `./gradlew e2eTest`). It uses Appium java-client 11 with
  UiAutomator2 against the probe app on the emulator, and covers the same flows as the
  Python suite: launch, tap at coordinates, key events, accelerometer via
  `mobile: sensorSet`, battery via `mobile: powerCapacity` / `batteryInfo`, and crash mode.
  * `ProbeScreen` is the page object.
  * Waits are explicit (`WebDriverWait`, and a `FluentWait` over logcat).
  * The tests verify the app's own `DTH_PROBE` log lines.
  * A JUnit extension saves screenshot, logcat, page source and the failure when a test
    fails.

**Traceability** is modeled on practice in regulated (e.g. medical-device) test teams.
This is not a claim of IEC 62304 compliance.

* `java/requirements.csv` lists 24 requirement IDs.
* Tests carry `@Requirement("DTH-...")`.
* A JUnit Platform listener records each linked test's outcome.
* `./gradlew traceMatrix` writes `build/trace/trace-matrix.{md,csv}` (PASS / FAIL /
  NOT RUN / NOT COVERED per requirement).

The test plan and report are in [`java/TEST_PLAN.md`](java/TEST_PLAN.md).

```
cd java && ./gradlew test traceMatrix          # unit tests (what CI runs)
APPIUM=/path/to/appium DTH_TIMEOUT_SCALE=4 java/scripts/run_e2e.sh   # emulator booted, Appium + uiautomator2 driver installed
```

The Appium server, Node and Gradle were installed in user space only (outside the repo);
nothing system-wide was changed.

What ran (`results/java-atd-api34-tcg/`, same AVD and image as above, `-accel off`,
`DTH_TIMEOUT_SCALE=4`, Appium 4.1.0 + uiautomator2 driver 10.8.6):

| what | result | source |
|---|---|---|
| Java unit tests | **105 passed**, 0 failed (JUnit XML test cases, parameterized invocations counted), 0.56 s total test time | `junit-unit/` |
| Appium e2e suite on the emulator | **13 passed**, 0 failed, 1 skipped (opt-in demo); 139.5 s suite time (68.2 s inside test methods), 2 min 40 s for the whole script incl. Appium start | `junit-e2e/`, `e2e-run.log` |
| requirements trace matrix | **24 / 24 PASS** | `trace/trace-matrix.md` |
| failure-artifact demo (`-Ddth.demo=true`) | failed as intended; artifacts captured | `e2e-demo-failure/` |

Notes on that run:

* **adb error wording.** A unit test showed that the ported transport-error marker
  `device not found` does not match current adb's `device 'emulator-5554' not found`, so
  that error was not retried. Both the Java client and `dth/adb.py` now also match
  `device '<serial>' not found` (the old wording is still matched), with unit tests for
  both wordings on each side.
* **Black screenshots.** On this headless emulator under software emulation, screenshots
  (Appium's, and `adb exec-out screencap`) come back black. The page source captured with
  the same failure does show the probe's TextView.
* **What CI runs.** For the Java layer, CI runs only the unit tests and the trace matrix
  (`java-unit` job). The Appium e2e suite is not run in CI; its results above are from a
  local emulator run.

## CI

`.github/workflows/ci.yml` (`ubuntu-24.04`): ruff lint + format check, the FakeAdb unit
tests, a collect-only pass over the device suite, `bash -n` on the scripts, and a
separate job that builds the probe APK with the runner's preinstalled SDK, and a
`java-unit` job (Temurin 17, Gradle wrapper) that runs the Java unit tests and builds the
trace matrix. The
emulator suite is **not** run in CI; it is run locally and its outputs are committed
under `results/`.

## Limits

* **Android Emulator (AVD) only.** Nothing here was run on a physical device. The
  "HAL" checks exercise the emulator's goldfish/ranchu HALs, fed by the emulator
  console; they show the data path, not sensor or battery behaviour of any product.
* **No KVM.** `/dev/kvm` exists in this WSL2 environment but the user is not in the
  `kvm` group (changing that needs root), so the emulator ran under software CPU
  emulation. Boot and recovery times are tens of times slower than with KVM and
  should not be compared with published emulator numbers. `DTH_TIMEOUT_SCALE=4`
  stretched all budgets.
* **Stock images, slim build.** `aosp_atd` is Google's prebuilt "automated test
  device" image (no launcher, a fake home app). No AOSP source build was done.
* **Small samples.** Network recovery and the soak are 3 cycles each, from one
  session; they demonstrate the measurement, not a distribution.
* **Root-dependent checks** (`dmesg`, tombstone listing, `kill -SEGV` of an app)
  rely on `adb root`, which works on `userdebug` images only.
* **CI does not boot an emulator.** It runs lint, the FakeAdb unit tests and the APK
  build; the device suite was run locally and its outputs are committed.
* **Reboots are not always reliable under software emulation.** In the
  re-run session (emulator restarted after its process had been killed), 2 of 3
  `adb reboot`s never reached `sys.boot_completed`: zygote restarted every ~5 s,
  `sys.boot.reason` was `reboot,boringssl-self-check-failed`, and odrefresh had
  failed to compile `services.jar` in time. The harness reported a timeout and
  wrote a repro bundle; the one reboot that completed took 138.6 s to
  `boot_completed`. The recorded 2/2 reboot result is from the original session.
* The `results/finding-watchdog-meminfo` evidence comes from the stock
  `android-34;default` image under the same software emulation; it was not
  reproduced on the `aosp_atd` image.

## Docs

- [Design notes](docs/DESIGN_NOTES.md): pipeline, key equations, design choices and where each result comes from.
