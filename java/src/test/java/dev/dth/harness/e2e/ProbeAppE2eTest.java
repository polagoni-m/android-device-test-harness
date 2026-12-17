package dev.dth.harness.e2e;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.dth.harness.parse.Crash;
import dev.dth.harness.parse.LogcatParser;
import dev.dth.harness.trace.Requirement;

import io.appium.java_client.android.nativekey.AndroidKey;
import io.appium.java_client.appmanagement.ApplicationState;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openqa.selenium.Dimension;
import org.openqa.selenium.Rectangle;

/**
 * Appium + UiAutomator2 suite against the probe app on the Android Emulator: the same
 * flows the Python black-box suite drives with raw adb (launch, tap, key events,
 * accelerometer, battery, crash), here through the WebDriver protocol. Verification is
 * from the app's own DTH_PROBE log lines, parsed with the Java port of the harness parsers.
 * The crash test runs last because it leaves the app dead.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DisplayName("probe app on the Android Emulator (Appium UiAutomator2)")
class ProbeAppE2eTest extends ProbeSessionBase {

    private static final Pattern STARTED = Pattern.compile("DTH_PROBE\\s*:\\s*STARTED mode=(\\w+) pid=(\\d+)");
    private static final double TOL = 0.05;

    private int awaitStarted(String mode) {
        Matcher m = log.await(wait(60), "probe STARTED mode=" + mode + " in logcat", text -> {
            Matcher mm = STARTED.matcher(text);
            return mm.find() && mm.group(1).equals(mode) ? mm : null;
        });
        return Integer.parseInt(m.group(2));
    }

    private List<Map<String, Object>> awaitEvents(String kind, int n) {
        return log.await(wait(60), n + " " + kind + " event(s) in the probe log", text -> {
            List<Map<String, Object>> ev = LogcatParser.probeEvents(text, kind);
            return ev.size() >= n ? ev : null;
        });
    }

    @Test
    @Order(1)
    @Requirement("DTH-APP-001")
    void launchShowsProbeScreen() {
        screen.launch("idle");
        int pid = awaitStarted("idle");
        assertTrue(screen.waitUntilShown().isDisplayed());
        assertEquals(ProbeScreen.LABEL_TEXT, screen.labelText());
        assertTrue(screen.currentActivity().endsWith(E2eConfig.ACTIVITY), screen.currentActivity());
        assertEquals(ApplicationState.RUNNING_IN_FOREGROUND, driver.queryAppState(E2eConfig.PACKAGE));
        assertTrue(pid > 0);
    }

    @Test
    @Order(2)
    @Requirement("DTH-APP-002")
    void tapOnLabelLandsInsideItsBounds() {
        screen.launch("idle");
        awaitStarted("idle");
        screen.waitUntilShown();
        Rectangle r = screen.labelBounds();
        screen.tapLabel();
        Map<String, Object> t = awaitEvents("TOUCH", 1).get(0);
        long x = (Long) t.get("x");
        long y = (Long) t.get("y");
        assertTrue(x >= r.getX() && x <= r.getX() + r.getWidth() && y >= r.getY() && y <= r.getY() + r.getHeight(),
                "touch " + t + " outside label bounds " + r.getX() + "," + r.getY() + " " + r.getWidth() + "x"
                        + r.getHeight());
    }

    @ParameterizedTest(name = "tap at ({0} w, {1} h)")
    @CsvSource({"0.50, 0.50", "0.25, 0.33", "0.75, 0.66"})
    @Order(3)
    @Requirement("DTH-APP-002")
    void tapReachesAppAtInjectedCoordinates(double fx, double fy) {
        screen.launch("idle");
        awaitStarted("idle");
        screen.waitUntilShown();
        Dimension size = screen.screenSize();
        int x = (int) Math.round(size.getWidth() * fx);
        int y = (int) Math.round(size.getHeight() * fy);
        screen.tapAt(x, y);
        Map<String, Object> t = awaitEvents("TOUCH", 1).get(0);
        assertTrue(Math.abs((Long) t.get("x") - x) <= 2 && Math.abs((Long) t.get("y") - y) <= 2,
                "tapped (" + x + "," + y + "), app saw " + t);
    }

    @Test
    @Order(4)
    @Requirement("DTH-APP-003")
    void keyEventsReachAppInOrder() {
        screen.launch("idle");
        awaitStarted("idle");
        screen.waitUntilShown();
        screen.pressKeys(AndroidKey.A, AndroidKey.B, AndroidKey.C);
        List<Long> codes = awaitEvents("KEY", 3).stream().map(e -> (Long) e.get("code")).toList();
        assertEquals(List.of(29L, 30L, 31L), codes.subList(0, 3));
    }

    @ParameterizedTest(name = "accel {0}:{1}:{2}")
    @CsvSource({"0.0, 9.81, 0.0", "9.81, 0.0, 0.0", "1.5, -2.25, 9.0"})
    @Order(5)
    @Requirement("DTH-APP-005")
    void accelerometerValueReachesApp(double x, double y, double z) {
        screen.launch("sensor");
        String reg = log.await(wait(60), "SENSOR_REGISTERED or SENSOR_MISSING",
                text -> text.contains("SENSOR_REGISTERED") || text.contains("SENSOR_MISSING") ? text : null);
        assertTrue(!reg.contains("SENSOR_MISSING"), "no accelerometer exposed by the sensor HAL");
        log.mark();
        driver.executeScript("mobile: sensorSet", Map.of("sensorType", "acceleration", "value", x + ":" + y + ":" + z));
        double[] want = {x, y, z};
        double[] got = log.await(wait(60), "accelerometer sample " + x + ":" + y + ":" + z, text -> {
            for (double[] s : LogcatParser.sensorSamples(text)) {
                if (Math.abs(s[0] - want[0]) <= TOL && Math.abs(s[1] - want[1]) <= TOL && Math.abs(s[2] - want[2]) <= TOL) {
                    return s;
                }
            }
            return null;
        });
        assertEquals(3, got.length);
    }

    @ParameterizedTest(name = "battery {0} %")
    @CsvSource({"37", "5", "100"})
    @Order(6)
    @Requirement("DTH-APP-006")
    void emulatedBatteryLevelIsReported(int percent) {
        driver.executeScript("mobile: powerCapacity", Map.of("percent", percent));
        double level = log.await(wait(60), "batteryInfo level " + percent + " %", ignored -> {
            Object info = driver.executeScript("mobile: batteryInfo");
            Object lv = info instanceof Map<?, ?> m ? m.get("level") : null;
            if (lv instanceof Number n && Math.abs(n.doubleValue() * 100 - percent) < 0.5) {
                return n.doubleValue();
            }
            return null;
        });
        assertEquals(percent / 100.0, level, 0.005);
    }

    @Test
    @Order(50)
    @EnabledIfSystemProperty(named = "dth.demo", matches = "true")
    @DisplayName("demo: intentionally failing check, to show the failure artifacts (only with -Ddth.demo=true)")
    void demoFailureArtifacts() {
        screen.launch("idle");
        screen.waitUntilShown();
        assertEquals("a label the probe does not show", screen.labelText());
    }

    @Test
    @Order(99)
    @Requirement("DTH-APP-004")
    void crashModeCrashIsInLogcatAndAppLeavesForeground() {
        screen.launch("crash");
        int pid = awaitStarted("crash");
        Crash c = log.await(wait(60), "FATAL EXCEPTION of dev.dth.probe in logcat", text -> {
            Optional<Crash> found = LogcatParser.findCrashes(text).stream()
                    .filter(k -> k.kind() == Crash.Kind.JAVA && E2eConfig.PACKAGE.equals(k.process()))
                    .findFirst();
            return found.orElse(null);
        });
        assertEquals(pid, c.pid());
        assertTrue(c.summary().contains("IllegalStateException: DTH_PROBE intentional crash"), c.summary());
        ApplicationState state = log.await(wait(30), "probe to leave the foreground", ignored -> {
            ApplicationState s = driver.queryAppState(E2eConfig.PACKAGE);
            return s == ApplicationState.RUNNING_IN_FOREGROUND ? null : s;
        });
        assertNotEquals(ApplicationState.RUNNING_IN_FOREGROUND, state);
    }
}
