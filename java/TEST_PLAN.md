# Java layer: test plan and test report

The structure is modeled on the way regulated medical-device software teams write up
verification: requirement IDs, a test plan that links each requirement to a test level, a
trace matrix built from the test runs, and a test report with the recorded results. This
project does **not** claim compliance with IEC 62304 or any other standard. It is a
portfolio harness. There is no risk analysis, no software safety classification, no
formal review or sign-off, and no configuration-managed release.

## 1. Scope

* **Harness logic (unit level).** This is the Java port of the harness's parsers
  (`dth/parsers.py`), its bounded adb client (`dth/adb.py`) and its artifact scrubber
  (`dth/scrub.py`), plus the traceability tooling and the failure-artifact hook.
* **Probe app as the device under test (system level, e2e).** This is `app/` (`dev.dth.probe`)
  on the Android Emulator, driven through Appium 4 with the UiAutomator2 driver. The flows
  are the same ones the Python black-box suite drives with raw adb: launch, tap, key
  events, accelerometer, battery and crash.

Out of scope: physical devices, the Python suite's kernel, network and reboot checks
(they stay Python-only), and performance budgets.

## 2. Requirements

The requirements are listed in [`requirements.csv`](requirements.csv) (id, title,
verification method). There are 24 in total: 18 verified by unit tests and 6 by e2e tests.

| prefix | area |
|---|---|
| DTH-LOG | crash / ANR detection in logcat |
| DTH-PRS | parsing of getprop, dumpsys, am, events log, probe log lines |
| DTH-ADB | bounded adb execution and retry policy |
| DTH-ART | artifacts: host scrubbing, failure evidence |
| DTH-TRC | the trace matrix itself |
| DTH-APP | probe app behaviour on the emulator |

## 3. Test design

| level | where | how it runs | environment |
|---|---|---|---|
| unit | `src/test/java/dev/dth/harness/{parse,adb,util,trace,junit}` | `./gradlew test` (tag `e2e` excluded) | any JDK 17+; CI (`java-unit` job, Temurin 17) |
| e2e | `src/test/java/dev/dth/harness/e2e` (`@Tag("e2e")`) | `scripts/run_e2e.sh` -> `./gradlew e2eTest` | booted emulator + Appium server; local only |

* **Fixtures.** The tests use captured adb output in `src/test/resources/fixtures/`. Some
  also read outputs that the Python harness recorded on the emulator under `results/`
  (the repro-demo `logcat_crash.txt`, plus `getprop.txt` and `window_focus.txt` from the
  first functional run). This means the Java parsers are checked against real device text
  as well as hand-written samples.
* **Parameterized tests.** These use `@CsvSource`, `@ValueSource`, `@MethodSource` and
  `@NullAndEmptySource` for the input/expected tables: idempotency classification,
  transport errors, timeout scaling, tap points, accelerometer vectors and battery levels.
* **Fakes.** `FakeExecutor` scripts adb responses (including timeouts) so the retry rules
  can be tested without a device. It plays the same role as `dth/fake.py` in the Python layer.
* **E2E design.**
  * Page object: `ProbeScreen` holds the locators, the W3C pointer taps and the key presses.
  * Explicit waits: `WebDriverWait` for the UI and a `FluentWait` over logcat in `DeviceLog`.
    There are no sleeps.
  * One session per class: starting the UiAutomator2 server is the slow step under software
    emulation, so the tests in a class share one session.
  * Relaunches: each test restarts the probe in the mode it needs with
    `mobile: startActivity` (`stop: true`, string extra `mode`).
  * Verification: the probe's own `DTH_PROBE` log lines, parsed with the Java parsers.
  * Ordering: the crash test runs last because it leaves the app dead.
* **Failure evidence.** The `FailureArtifacts` extension saves `screenshot.png`, `logcat.txt`,
  `page-source.xml` and `failure.txt` when an e2e test fails. Text files are scrubbed of
  host identifiers. If one capture fails, the others are still saved.

## 4. Traceability

* `@Requirement("DTH-...")` on a test method or class links it to requirement IDs.
* `junit/TraceListener` is a JUnit Platform `TestExecutionListener` registered through
  `META-INF/services`. It records each linked test's outcome per Gradle task in
  `build/trace/results-{unit,e2e}.csv`. Parameterized invocations are folded into their
  method, so any failed invocation fails the method. A failed assumption counts as skipped.
* `./gradlew traceMatrix` merges those files with `requirements.csv` into
  `build/trace/trace-matrix.{md,csv}`. Each requirement gets one of four verdicts:
  * **PASS**: at least one linked test passed and none failed.
  * **FAIL**: any linked test failed.
  * **NOT RUN**: linked tests exist but all were skipped or none were executed. Linked
    tests that did not run are found in the compiled test classes and listed as
    `declared: ... -> NOT_EXECUTED`.
  * **NOT COVERED**: no test references the requirement.

  The task exits non-zero if a test names an ID that is not in `requirements.csv`.
* In CI only the unit suite runs, so the six DTH-APP requirements show as NOT RUN there
  (their e2e tests exist but were not executed). They are verified by the local emulator
  run below.

## 5. Test report (recorded run)

Environment (`results/java-atd-api34-tcg/device_info.txt`):

* Emulator 37.3.10 with AVD `dth_atd34`: `aosp_atd` Android 14 (API 34), userdebug.
* `-accel off`, i.e. software CPU emulation with no KVM, and `DTH_TIMEOUT_SCALE=4`.
* Appium 4.1.0, appium-uiautomator2-driver 10.8.6, Node 24.24.0.
* java-client 11.1.0, JUnit Jupiter 5.14.5, Gradle 9.9.4, OpenJDK 21 (bytecode `--release 17`).

| suite | result | time | evidence |
|---|---|---|---|
| unit (`./gradlew test`) | **105 passed**, 0 failed, 0 skipped (JUnit XML test cases, parameterized invocations counted individually) | 0.56 s summed test time | `results/java-atd-api34-tcg/junit-unit/` |
| e2e (`scripts/run_e2e.sh`) | **13 passed**, 0 failed, 1 skipped (the opt-in demo) | 139.5 s suite time, of which 68.2 s inside test methods; 2 min 40 s wall clock for the whole script | `results/java-atd-api34-tcg/junit-e2e/`, `e2e-run.log` |
| trace matrix | **24 / 24 requirements PASS**, 0 FAIL, 0 NOT RUN, 0 NOT COVERED | | `results/java-atd-api34-tcg/trace/trace-matrix.md` |
| failure-artifact demo (`-Ddth.demo=true`) | 1 failed as intended. Screenshot, page source, logcat and failure were captured | 65 s build | `results/java-atd-api34-tcg/e2e-demo-failure/` |

Per-test e2e times (s):

| test | time |
|---|---|
| launch | 10.9 |
| tap on label | 8.5 |
| taps at 3 points | 5.9 / 8.1 / 5.5 |
| keys A, B, C | 5.5 |
| accelerometer, 3 vectors | 4.2 / 4.4 / 6.0 |
| battery 37 / 5 / 100 % | 0.56 / 0.31 / 0.28 |
| crash | 8.3 |

### Anomalies and notes

1. **adb "device not found" wording (found by a unit test).** The marker list that was
   ported from Python contains `device not found`. Current adb prints
   `adb: device 'emulator-5554' not found`, which that marker does not match. As a result,
   a command sent while the emulator was momentarily missing was not retried. The Java
   client now also matches `device '<serial>' not found`. The same fix was then made in
   the Python `dth/adb.py` (`is_transient`), with a parameterized Python unit test over
   the current and the old wording; the old `device not found` marker is kept for older
   adb versions.
2. **Screenshots are black on this setup.** The demo's `screenshot.png` is a black
   1080x2340 image, and a direct `adb exec-out screencap -p` taken right after was black
   too. The headless emulator under software emulation does not give back a rendered
   frame. `page-source.xml` from the same failure does show the `DTH probe` TextView with
   bounds `[0,290][1080,2340]`. On a KVM host or a physical device the screenshot hook
   would be expected to show the screen; that was not verified here.
3. **Logcat volume.** Appium's logcat capture starts at session creation and includes the
   device's existing buffer, so the full `logcat.txt` was 1.3 MB. Only the last 300 lines
   are committed (`logcat_tail.txt`).
4. The unit run and the e2e run were separate Gradle invocations on the same code. The
   trace matrix merges both results files.
