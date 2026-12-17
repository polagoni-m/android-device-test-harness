package dev.dth.harness.parse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.dth.harness.Fixtures;
import dev.dth.harness.trace.Requirement;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;

class DumpsysParserTest {

    @Test
    @Requirement("DTH-PRS-001")
    void getprop() {
        Map<String, String> p = DumpsysParser.getprop(Fixtures.load("getprop.txt"));
        assertEquals("34", p.get("ro.build.version.sdk"));
        assertEquals("", p.get("ro.empty"));
        assertEquals(4, p.size());
    }

    @Test
    @Requirement("DTH-PRS-001")
    void recordedEmulatorGetprop() {
        Map<String, String> p = DumpsysParser.getprop(
                Fixtures.recordedIn("atd-api34-tcg/run1-functional/repro", "tests_device_test_input.py_test_tap", "getprop.txt"));
        assertEquals("34", p.get("ro.build.version.sdk"));
        assertEquals("ranchu", p.get("ro.hardware"));
        assertTrue(p.size() > 500, "a full getprop dump has hundreds of properties, got " + p.size());
    }

    @Test
    @Requirement("DTH-PRS-002")
    void battery() {
        Map<String, Object> b = DumpsysParser.battery(Fixtures.load("battery.txt"));
        assertEquals(15L, b.get("level"));
        assertEquals(false, b.get("AC powered"));
        assertEquals(true, b.get("present"));
        assertEquals(true, b.get("updates_stopped"));
        assertEquals("Li-ion", b.get("technology"));
        assertEquals(false, DumpsysParser.battery("Current Battery Service state:\n  level: 100\n").get("updates_stopped"));
    }

    @ParameterizedTest(name = "\"{0}\" -> {1}")
    @CsvSource(delimiter = '|', value = {
        "true      | java.lang.Boolean",
        "false     | java.lang.Boolean",
        "42        | java.lang.Long",
        "-7        | java.lang.Long",
        "Li-ion    | java.lang.String",
        "4.2       | java.lang.String",
    })
    @Requirement("DTH-PRS-002")
    void coerceTypes(String raw, String type) {
        assertEquals(type, DumpsysParser.coerce(raw).getClass().getName());
    }

    @Test
    @Requirement("DTH-PRS-003")
    void amStart() {
        assertEquals(Map.of("Status", "ok", "LaunchState", "COLD", "Activity", "dev.dth.probe/.MainActivity",
                "TotalTime", 412L, "WaitTime", 420L), DumpsysParser.amStart(Fixtures.load("am_start.txt")));
        assertEquals("error", DumpsysParser.amStart("Error: Activity class does not exist.").get("Status"));
    }

    static Stream<Arguments> focusCases() {
        return Stream.of(
                Arguments.of("fixture with an ANR dialog", Fixtures.load("dumpsys_window_anr.txt"),
                        "Window{d72ead9 u0 Application Not Responding: com.android.fakesystemapp}"),
                Arguments.of("recorded emulator window_focus.txt",
                        Fixtures.recordedIn("atd-api34-tcg/run1-functional/repro", "tests_device_test_input.py_test_tap",
                                "window_focus.txt"),
                        "Window{d72ead9 u0 Application Not Responding: com.android.fakesystemapp}"),
                Arguments.of("only null focus", "  mCurrentFocus=null\n", ""),
                Arguments.of("nothing", "", ""));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("focusCases")
    @Requirement("DTH-PRS-004")
    void focusedWindowSkipsNullDisplaySections(String name, String dump, String expected) {
        assertEquals(expected, DumpsysParser.focusedWindow(dump));
    }

    @Test
    @Requirement("DTH-PRS-005")
    void bootProgressIsSortedByTime() {
        Map<String, Long> s = DumpsysParser.bootProgress(Fixtures.load("events.txt"));
        assertEquals("boot_progress_start", s.keySet().iterator().next());
        assertEquals(15880L, s.get("boot_progress_enable_screen"));
        List<Long> values = new ArrayList<>(s.values());
        List<Long> sorted = new ArrayList<>(values);
        sorted.sort(null);
        assertEquals(sorted, values);
    }

    @Test
    @Requirement("DTH-PRS-005")
    void bootProgressLastOccurrenceWins() {
        Map<String, Long> s = DumpsysParser.bootProgress(
                "I boot_progress_start: 9000\nI boot_progress_start: 100\nI boot_progress_pms_start: 500\n");
        assertEquals(List.of("boot_progress_start", "boot_progress_pms_start"), List.copyOf(s.keySet()));
        assertEquals(100L, s.get("boot_progress_start"));
    }

    @ParameterizedTest(name = "\"{0}\" -> {1}")
    @CsvSource(delimiter = '|', value = {
        "foo\\nActive default network: 100\\nbar | 100",
        "Active default network: none           | ",
        "Active default network: NONE           | ",
        "no such line                           | ",
    })
    @Requirement("DTH-PRS-006")
    void defaultNetwork(String dump, String expected) {
        assertEquals(Optional.ofNullable(expected), DumpsysParser.defaultNetwork(dump.replace("\\n", "\n")));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @Requirement("DTH-PRS-006")
    void defaultNetworkOfEmptyDump(String dump) {
        assertEquals(Optional.empty(), DumpsysParser.defaultNetwork(dump == null ? "" : dump));
    }

    @Test
    @Requirement("DTH-PRS-001")
    void meminfoAndSysfs() {
        assertEquals(Map.of("MemTotal", 2014152L, "MemFree", 1L),
                DumpsysParser.meminfoKb("MemTotal:        2014152 kB\nMemFree:  1 kB\n"));
        assertEquals(OptionalInt.of(37), DumpsysParser.sysfsInt("37\n"));
        assertEquals(OptionalInt.empty(), DumpsysParser.sysfsInt("cat: no such file"));
    }
}
