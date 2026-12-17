package dev.dth.harness.parse;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.dth.harness.Fixtures;
import dev.dth.harness.trace.Requirement;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class LogcatParserTest {

    @Nested
    @DisplayName("Java crashes")
    class JavaCrashes {

        @Test
        @Requirement("DTH-LOG-001")
        void processPidAndExceptionAreExtracted() {
            List<Crash> cs = LogcatParser.findCrashes(Fixtures.load("java_crash.txt"));
            assertEquals(1, cs.size());
            Crash c = cs.get(0);
            assertAll(
                    () -> assertEquals(Crash.Kind.JAVA, c.kind()),
                    () -> assertEquals("dev.dth.probe", c.process()),
                    () -> assertEquals(4321, c.pid()),
                    () -> assertTrue(c.summary().startsWith("java.lang.IllegalStateException"), c.summary()));
        }

        @Test
        @Requirement("DTH-LOG-001")
        void systemServerCrashIsAttributedToSystemServer() {
            String log = "12-15 10:00:00.000   600   600 E AndroidRuntime: *** FATAL EXCEPTION IN SYSTEM PROCESS: main\n";
            Crash c = LogcatParser.findCrashes(log).get(0);
            assertEquals(Crash.Kind.JAVA, c.kind());
            assertEquals("system_server", c.process());
        }

        @Test
        @Requirement("DTH-LOG-001")
        @DisplayName("recorded emulator logcat (repro-demo bundle) parses to the probe's crash")
        void recordedEmulatorCrashLog() {
            String log = Fixtures.recordedIn("atd-api34-tcg/repro-demo", "tests_device_test_repro_demo", "logcat_crash.txt");
            List<Crash> cs = LogcatParser.findCrashes(log);
            assertTrue(cs.stream().anyMatch(c -> c.kind() == Crash.Kind.JAVA
                    && c.process().equals("dev.dth.probe")
                    && c.summary().contains("DTH_PROBE intentional crash")), cs::toString);
        }
    }

    @Nested
    @DisplayName("native crashes (debuggerd)")
    class NativeCrashes {

        @ParameterizedTest(name = "{0} -> pid {1}, {2}, {3}")
        @CsvSource({
            "native_crash.txt,             4400, dev.dth.probe, SIGSEGV",
            "native_crash_interleaved.txt, 2606, dev.dth.probe, SIGSEGV",
        })
        @Requirement("DTH-LOG-002")
        void pidProcessAndSignal(String fixture, int pid, String process, String signal) {
            List<Crash> cs = LogcatParser.findCrashes(Fixtures.load(fixture));
            assertEquals(1, cs.size(), cs::toString);
            Crash c = cs.get(0);
            assertEquals(Crash.Kind.NATIVE, c.kind());
            assertEquals(pid, c.pid());
            assertEquals(process, c.process());
            assertEquals(signal, c.signal());
        }

        @Test
        @Requirement("DTH-LOG-002")
        void reportDoesNotBorrowTheNextReportsPid() {
            List<Crash> cs = LogcatParser.findCrashes(Fixtures.load("native_two_reports.txt"));
            assertEquals(2, cs.size());
            assertNull(cs.get(0).pid());
            assertEquals(7, cs.get(1).pid());
            assertEquals("SIGABRT", cs.get(1).signal());
        }

        @Test
        @Requirement("DTH-LOG-002")
        void reportIsBoundedToItsOwnLines() {
            String dbg = "12-15 10:00:00.000  2683  2683 F DEBUG   : ";
            StringBuilder sb = new StringBuilder(dbg + "*** *** *** *** ***\n");
            for (int i = 0; i < LogcatParser.NATIVE_REPORT_LINES + 10; i++) {
                sb.append(dbg).append("    #").append(i).append(" pc 0000 /system/lib64/libc.so\n");
            }
            sb.append(dbg).append("pid: 9, tid: 9, name: late  >>> late <<<\n");
            Crash c = LogcatParser.findCrashes(sb.toString()).get(0);
            assertNull(c.pid(), "pid line beyond the report window must not be used");
        }
    }

    @Test
    @Requirement("DTH-LOG-003")
    void anrNamesTheProcess() {
        Crash c = LogcatParser.findCrashes(Fixtures.load("anr.txt")).get(0);
        assertEquals(Crash.Kind.ANR, c.kind());
        assertEquals("dev.dth.probe", c.process());
    }

    @Test
    @Requirement({"DTH-LOG-001", "DTH-LOG-002", "DTH-LOG-003"})
    void mixedLogKeepsOrder() {
        String log = Fixtures.load("java_crash.txt") + Fixtures.load("native_crash.txt") + Fixtures.load("anr.txt");
        assertEquals(List.of(Crash.Kind.JAVA, Crash.Kind.NATIVE, Crash.Kind.ANR),
                LogcatParser.findCrashes(log).stream().map(Crash::kind).toList());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "",
        "12-15 10:00:00.000     1     1 I init    : ok\n",
        "12-15 10:00:00.000   500   500 I AndroidRuntime: VM exiting with result code 0\n",
        "12-15 10:00:00.000   600   700 I ActivityManager: Start proc 4321:dev.dth.probe/u0a108\n",
    })
    @Requirement("DTH-LOG-004")
    void cleanLogsHaveNoCrashes(String log) {
        assertTrue(LogcatParser.findCrashes(log).isEmpty());
    }

    @Test
    @Requirement("DTH-PRS-007")
    void probeEventsAndSensorSamples() {
        String log = Fixtures.load("probe_events.txt");
        assertEquals(List.of(Map.of("x", 540L, "y", 1170L), Map.of("x", 270L, "y", 780L)),
                LogcatParser.probeEvents(log, "TOUCH"));
        assertEquals(List.of(Map.of("code", 46L)), LogcatParser.probeEvents(log, "KEY"));
        List<double[]> s = LogcatParser.sensorSamples(log);
        assertEquals(2, s.size());
        org.junit.jupiter.api.Assertions.assertArrayEquals(new double[] {1.5, -2.25, 9.0}, s.get(1), 1e-9);
    }

    @Test
    @Requirement("DTH-PRS-007")
    void probeEventKindIsValidated() {
        assertThrows(IllegalArgumentException.class, () -> LogcatParser.probeEvents("", "x|.*"));
    }
}
