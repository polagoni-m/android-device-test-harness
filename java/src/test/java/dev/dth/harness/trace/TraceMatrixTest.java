package dev.dth.harness.trace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.dth.harness.trace.TraceMatrix.Execution;
import dev.dth.harness.trace.TraceMatrix.Req;
import dev.dth.harness.trace.TraceMatrix.Status;
import dev.dth.harness.trace.TraceMatrix.Verdict;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

@Requirement("DTH-TRC-001")
class TraceMatrixTest {

    private static Execution ex(String req, Status s) {
        return new Execution(req, "T#" + s.name().toLowerCase(), s, 5, "unit");
    }

    static Stream<Arguments> verdicts() {
        return Stream.of(
                Arguments.of(List.of(), Verdict.NOT_COVERED),
                Arguments.of(List.of(Status.PASSED), Verdict.PASS),
                Arguments.of(List.of(Status.PASSED, Status.SKIPPED), Verdict.PASS),
                Arguments.of(List.of(Status.SKIPPED), Verdict.NOT_RUN),
                Arguments.of(List.of(Status.PASSED, Status.FAILED), Verdict.FAIL),
                Arguments.of(List.of(Status.ABORTED, Status.PASSED), Verdict.FAIL));
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @MethodSource("verdicts")
    void verdictRules(List<Status> statuses, Verdict expected) {
        List<Execution> ex = statuses.stream().map(s -> ex("R-1", s)).toList();
        assertEquals(expected, TraceMatrix.verdict(ex));
    }

    @Test
    void matrixListsEveryRequirementAndFlagsUnknownIds() {
        List<Req> reqs = List.of(new Req("R-1", "first", "unit"), new Req("R-2", "second, with comma", "e2e"));
        TraceMatrix m = TraceMatrix.build(reqs, List.of(ex("R-1", Status.PASSED), ex("R-9", Status.PASSED)));
        assertEquals(List.of("R-1", "R-2"), m.rows().stream().map(r -> r.requirement().id()).toList());
        assertEquals(Verdict.PASS, m.rows().get(0).verdict());
        assertEquals(Verdict.NOT_COVERED, m.rows().get(1).verdict());
        assertEquals(java.util.Set.of("R-9"), m.unknownIds());
        assertEquals(1, m.summary().get(Verdict.NOT_COVERED));
        String md = m.toMarkdown("T");
        assertTrue(md.contains("| R-2 | second, with comma | e2e | **NOT COVERED** | - |"), md);
        assertTrue(md.contains("unknown requirement IDs: R-9"), md);
        String csv = m.toCsv();
        assertTrue(csv.contains("R-2,\"second, with comma\",e2e,NOT COVERED,,0,0,0"), csv);
    }

    @Test
    void duplicateRequirementIdsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> TraceMatrix.build(
                List.of(new Req("R-1", "a", "unit"), new Req("R-1", "b", "unit")), List.of()));
    }

    @Test
    void csvRoundTrip() {
        List<String> fields = List.of("a", "b,c", "say \"hi\"", "");
        assertEquals(fields, Csv.parseLine(Csv.line(fields)));
        assertThrows(IllegalArgumentException.class, () -> Csv.parseLine("\"open"));
    }

    @Test
    void requirementsFileOfThisProjectParses() throws IOException {
        Path csv = Path.of(System.getProperty("dth.repoRoot", "..")).resolve("java/requirements.csv");
        List<Req> reqs = TraceReport.readRequirements(csv);
        assertTrue(reqs.size() >= 20, "requirements: " + reqs.size());
        assertTrue(reqs.stream().allMatch(r -> r.id().matches("DTH-[A-Z0-9]+-\\d{3}")), reqs::toString);
        assertTrue(reqs.stream().allMatch(r -> r.method().equals("unit") || r.method().equals("e2e")), reqs::toString);
    }

    @Test
    void reportWritesMarkdownAndCsvFromListenerFiles(@TempDir Path dir) throws IOException {
        Path reqs = dir.resolve("req.csv");
        Files.writeString(reqs, "# comment\nid,title,method\nR-1,one,unit\nR-2,two,e2e\n");
        Files.writeString(dir.resolve("results-unit.csv"),
                TraceReport.EXECUTIONS_HEADER + "\nR-1,A#b,PASSED,12,unit\n");
        Files.writeString(dir.resolve("results-e2e.csv"),
                TraceReport.EXECUTIONS_HEADER + "\nR-2,E#f,FAILED,900,e2e\n");
        TraceReport.main(new String[] {reqs.toString(), dir.toString()});
        String md = Files.readString(dir.resolve("trace-matrix.md"));
        assertTrue(md.contains("2 requirements: 1 PASS, 1 FAIL, 0 NOT RUN, 0 NOT COVERED."), md);
        assertTrue(md.contains("e2e: `E#f` -> FAILED"), md);
        assertTrue(Files.readString(dir.resolve("trace-matrix.csv")).startsWith("requirement,title,method,verdict"));
    }

    @Test
    void declaredButNotExecutedTestsMakeTheRequirementNotRun() {
        List<Req> reqs = List.of(new Req("R-1", "one", "unit"), new Req("R-2", "two", "e2e"),
                new Req("R-3", "three", "e2e"));
        Execution ran = new Execution("R-1", "A#b", Status.PASSED, 3, "unit");
        List<Execution> declared = List.of(
                new Execution("R-1", "A#b", Status.NOT_EXECUTED, 0, "declared"),
                new Execution("R-2", "E#f", Status.NOT_EXECUTED, 0, "declared"));
        TraceMatrix m = TraceMatrix.build(reqs, List.of(ran), declared);
        assertEquals(List.of(Verdict.PASS, Verdict.NOT_RUN, Verdict.NOT_COVERED),
                m.rows().stream().map(TraceMatrix.Row::verdict).toList());
        assertEquals(List.of(ran), m.rows().get(0).executions(), "a test that ran is not also listed as declared");
        assertTrue(m.toCsv().contains("R-2,two,e2e,NOT RUN,declared:E#f,0,0,0"), m.toCsv());
    }

    @Test
    void declaredLinksAreReadFromTheCompiledTests() throws Exception {
        Path testClasses = Path.of(TraceMatrixTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        List<Execution> d = TraceReport.declaredLinks(testClasses);
        assertTrue(d.stream().allMatch(e -> e.status() == Status.NOT_EXECUTED), d::toString);
        // method-level, on the e2e suite that a unit run does not execute
        assertTrue(d.contains(new Execution("DTH-APP-004", "ProbeAppE2eTest#crashModeCrashIsInLogcatAndAppLeavesForeground",
                Status.NOT_EXECUTED, 0, "declared")), d::toString);
        // class-level annotation applies to each test method of the class
        assertTrue(d.contains(new Execution("DTH-TRC-001", "TraceMatrixTest#verdictRules",
                Status.NOT_EXECUTED, 0, "declared")), d::toString);
        // tests without @Requirement are not linked
        assertFalse(d.stream().anyMatch(e -> e.testId().endsWith("#demoFailureArtifacts")), d::toString);
    }

    @Test
    void listenerFoldsParameterizedInvocations() {
        assertEquals(Status.FAILED, dev.dth.harness.junit.TraceListener.worse(Status.PASSED, Status.FAILED));
        assertEquals(Status.PASSED, dev.dth.harness.junit.TraceListener.worse(Status.SKIPPED, Status.PASSED));
        assertEquals(Status.SKIPPED, dev.dth.harness.junit.TraceListener.worse(null, Status.SKIPPED));
    }
}
