package dev.dth.harness.adb;

import static dev.dth.harness.adb.FakeExecutor.TIMEOUT;
import static dev.dth.harness.adb.FakeExecutor.fail;
import static dev.dth.harness.adb.FakeExecutor.ok;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.dth.harness.trace.Requirement;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class AdbRunnerTest {

    private FakeExecutor fake;
    private final List<Duration> sleeps = new ArrayList<>();

    @BeforeEach
    void setUp() {
        fake = new FakeExecutor();
        sleeps.clear();
    }

    private AdbRunner runner(int retries, double scale) {
        return AdbRunner.builder().serial("emulator-5554").adbPath("adb").executor(fake).retries(retries)
                .retryDelay(Duration.ofMillis(250)).timeoutScale(scale).sleeper(sleeps::add).build();
    }

    private AdbRunner runner() {
        return runner(2, 1.0);
    }

    private static List<String> args(String cmd) {
        return Arrays.asList(cmd.split(" "));
    }

    @Test
    @Requirement("DTH-ADB-004")
    void serialIsPassedAndHistoryRecorded() throws Exception {
        fake.on("^shell getprop ro.product.model$", ok("sdk_gphone64\n"));
        AdbRunner r = runner();
        AdbRunner.Result res = r.run("shell", "getprop", "ro.product.model");
        assertTrue(res.ok());
        assertEquals("sdk_gphone64", res.stdout().strip());
        assertEquals(List.of("adb", "-s", "emulator-5554"), fake.calls.get(0).subList(0, 3));
        assertEquals(1, r.history().size());
        assertEquals(List.of("shell", "getprop", "ro.product.model"), r.history().get(0).argv());
        assertEquals(0, r.history().get(0).returnCode());
    }

    @ParameterizedTest(name = "default 30 s x scale {0} -> {1} ms")
    @CsvSource({"1, 30000", "4, 120000", "0.5, 15000", "0.01, 3000"})
    @Requirement("DTH-ADB-001")
    void everyCallIsBoundedByTheScaledTimeout(double scale, long expectedMs) throws Exception {
        fake.on("^shell true$", ok(""));
        runner(0, scale).run("shell", "true");
        assertEquals(Duration.ofMillis(expectedMs), fake.timeouts.get(0));
    }

    @Test
    @Requirement("DTH-ADB-002")
    void timeoutIsRetriedThenSucceeds() throws Exception {
        fake.on("^shell echo hi$", TIMEOUT, ok("hi\n"));
        AdbRunner r = runner();
        assertEquals("hi\n", r.run("shell", "echo", "hi").stdout());
        assertEquals(2, fake.calls.size());
        assertNull(r.history().get(0).returnCode());
        assertEquals(2, r.history().get(1).attempt());
        assertEquals(List.of(Duration.ofMillis(250)), sleeps);
    }

    @Test
    @Requirement({"DTH-ADB-001", "DTH-ADB-002"})
    void timeoutExhaustsRetries() {
        fake.on("^shell sleep", TIMEOUT);
        AdbRunner r = runner(1, 1.0);
        AdbTimeoutException e = assertThrows(AdbTimeoutException.class,
                () -> r.run(args("shell sleep 100"), Duration.ofSeconds(2), true));
        assertTrue(e.getMessage().contains("adb -s \"$SERIAL\" shell sleep 100"), e.getMessage());
        assertEquals(2, fake.calls.size());
    }

    @ParameterizedTest
    @ValueSource(strings = {"error: device offline", "adb: device 'emulator-5554' not found",
        "error: no devices/emulators found", "error: closed", "adb: protocol fault (couldn't read status)"})
    @Requirement("DTH-ADB-002")
    void transientTransportErrorIsRetriedForIdempotentCommands(String stderr) throws Exception {
        fake.on("^shell true$", fail(1, stderr), ok(""));
        assertTrue(runner().run("shell", "true").ok());
        assertEquals(2, fake.calls.size());
    }

    @Test
    @Requirement("DTH-ADB-002")
    void realCommandFailureIsNotRetried() {
        fake.on("^shell false$", fail(1, "some real failure"));
        AdbException e = assertThrows(AdbException.class, () -> runner().run("shell", "false"));
        assertEquals(1, fake.calls.size());
        assertEquals(1, e.result().returnCode());
    }

    @Test
    @Requirement("DTH-ADB-002")
    void uncheckedFailureReturnsResult() throws Exception {
        fake.on("^shell false$", fail(1, "nope"));
        AdbRunner.Result r = runner().run(args("shell false"), null, false);
        assertFalse(r.ok());
        assertEquals("nope", r.stderr());
    }

    @ParameterizedTest(name = "{0} -> idempotent={1}")
    @CsvSource(delimiter = '|', value = {
        "shell getprop ro.hardware       | true",
        "shell dumpsys -t 10 battery     | true",
        "shell input tap 540 1200        | false",
        "shell input keyevent 29         | false",
        "shell am start -W -n a/.B       | false",
        "shell am broadcast -a X         | false",
        "shell am force-stop a           | true",
        "shell kill -SEGV 4400           | false",
        "shell pm clear dev.dth.probe    | false",
        "shell pm list packages          | true",
        "install -r -t -g probe.apk      | false",
        "reboot                          | false",
        "root                            | false",
        "emu kill                        | false",
        "emu sensor set acceleration 1:2:3 | true",
        "logcat -d                       | true",
    })
    @Requirement("DTH-ADB-003")
    void idempotencyClassification(String cmd, boolean expected) {
        assertEquals(expected, AdbRunner.isIdempotent(args(cmd)));
    }

    @Test
    @Requirement("DTH-ADB-003")
    void sideEffectingCommandIsNotRetriedAfterTimeout() {
        fake.on("^shell input tap", TIMEOUT, ok(""));
        assertThrows(AdbTimeoutException.class, () -> runner().run("shell", "input", "tap", "1", "2"));
        assertEquals(1, fake.calls.size(), "a retried tap could be delivered twice");
    }

    @Test
    @Requirement("DTH-ADB-003")
    void sideEffectingCommandIsNotRetriedAfterMidCommandDrop() {
        fake.on("^install", fail(1, "error: closed"), ok("Success"));
        assertThrows(AdbException.class, () -> runner().run("install", "-r", "probe.apk"));
        assertEquals(1, fake.calls.size());
    }

    @ParameterizedTest
    @ValueSource(strings = {"adb: device 'emulator-5554' not found", "error: device offline"})
    @Requirement("DTH-ADB-003")
    void deviceMissingMeansTheCommandNeverStarted(String stderr) {
        assertTrue(AdbRunner.isTransient(stderr, false));
        assertFalse(AdbRunner.isTransient("error: closed", false));
    }

    @Test
    @Requirement("DTH-ADB-003")
    void sideEffectingCommandIsRetriedIfItNeverStarted() throws Exception {
        fake.on("^shell input keyevent", fail(1, "error: device offline"), ok(""));
        assertTrue(runner().run("shell", "input", "keyevent", "29").ok());
        assertEquals(2, fake.calls.size());
    }

    @Test
    @Requirement("DTH-ADB-004")
    void displayIsReplayable() {
        AdbRunner r = runner();
        assertEquals("adb -s \"$SERIAL\" shell 'echo it'\"'\"'s' ok",
                r.display(List.of("shell", "echo it's", "ok")));
    }

    @ParameterizedTest(name = "\"{0}\" -> {1}")
    @CsvSource(delimiter = '|', value = {"4 | 4.0", "1.5 | 1.5", "0 | 0.1", "abc | 1.0", "' ' | 1.0", "NaN | 1.0"})
    @Requirement("DTH-ADB-001")
    void timeoutScaleParsing(String raw, double expected) {
        assertEquals(expected, TimeoutScale.parse(raw));
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    @Requirement({"DTH-ADB-001", "DTH-ADB-004"})
    void processExecutorKillsAHungProcess() throws Exception {
        AdbRunner r = AdbRunner.builder().adbPath("sleep").retries(0).timeoutScale(1.0).build();
        long t0 = System.nanoTime();
        assertThrows(AdbTimeoutException.class, () -> r.run(List.of("30"), Duration.ofMillis(300), true));
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 10_000, "should return soon after the timeout");
        assertNull(r.history().get(0).returnCode());
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    @Requirement("DTH-ADB-004")
    void processExecutorCapturesOutput() throws Exception {
        AdbRunner r = AdbRunner.builder().adbPath("sh").retries(0).timeoutScale(1.0).build();
        AdbRunner.Result res = r.run(List.of("-c", "echo out; echo err >&2; exit 3"), Duration.ofSeconds(10), false);
        assertEquals(3, res.returnCode());
        assertEquals("out\n", res.stdout());
        assertEquals("err\n", res.stderr());
    }
}
