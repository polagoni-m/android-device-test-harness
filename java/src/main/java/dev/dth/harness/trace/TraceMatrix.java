package dev.dth.harness.trace;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Requirements trace matrix: which executed tests verify which requirement, and the
 * resulting verdict per requirement. Pure (no I/O) so it is unit tested directly.
 *
 * <p>Verdict rules: FAIL if any linked test failed or aborted; PASS if at least one linked
 * test passed and none failed; NOT RUN if linked tests exist but all were skipped or were
 * not executed in the collected runs; NOT COVERED if no test references the requirement.
 * Links of tests that were not executed (e.g. the e2e suite in a unit-only run) come from
 * the compiled test classes ({@link TraceReport#declaredLinks}) as {@code NOT_EXECUTED}.
 */
public final class TraceMatrix {

    public enum Status { PASSED, FAILED, ABORTED, SKIPPED, NOT_EXECUTED }

    public enum Verdict { PASS, FAIL, NOT_RUN, NOT_COVERED }

    /** One row of {@code requirements.csv}. */
    public record Req(String id, String title, String method) {
    }

    /** One executed test linked to one requirement (one row of a results-*.csv file). */
    public record Execution(String requirementId, String testId, Status status, long durationMs, String suite) {
    }

    public record Row(Req requirement, List<Execution> executions, Verdict verdict) {
        public Row {
            executions = List.copyOf(executions);
        }
    }

    private final List<Row> rows;
    private final Set<String> unknownIds;

    private TraceMatrix(List<Row> rows, Set<String> unknownIds) {
        this.rows = List.copyOf(rows);
        this.unknownIds = Set.copyOf(unknownIds);
    }

    public static TraceMatrix build(List<Req> requirements, List<Execution> executions) {
        return build(requirements, executions, List.of());
    }

    /**
     * As {@link #build(List, List)}, plus {@code declared}: links found in the test code
     * (status {@code NOT_EXECUTED}). A declared link is kept only if that test did not run,
     * so a requirement whose tests exist but were not executed is NOT RUN, not NOT COVERED.
     */
    public static TraceMatrix build(List<Req> requirements, List<Execution> executions, List<Execution> declared) {
        Set<String> executed = new java.util.HashSet<>();
        for (Execution e : executions) {
            executed.add(e.requirementId() + "\n" + e.testId());
        }
        List<Execution> all = new ArrayList<>(executions);
        for (Execution d : declared) {
            if (executed.add(d.requirementId() + "\n" + d.testId())) {
                all.add(d);
            }
        }
        executions = all;
        Map<String, Req> byId = new LinkedHashMap<>();
        for (Req r : requirements) {
            if (byId.put(r.id(), r) != null) {
                throw new IllegalArgumentException("duplicate requirement id " + r.id());
            }
        }
        Map<String, List<Execution>> linked = new LinkedHashMap<>();
        Set<String> unknown = new TreeSet<>();
        for (Execution e : executions) {
            if (!byId.containsKey(e.requirementId())) {
                unknown.add(e.requirementId());
                continue;
            }
            linked.computeIfAbsent(e.requirementId(), k -> new ArrayList<>()).add(e);
        }
        List<Row> rows = new ArrayList<>();
        for (Req r : byId.values()) {
            List<Execution> ex = linked.getOrDefault(r.id(), List.of());
            rows.add(new Row(r, ex, verdict(ex)));
        }
        return new TraceMatrix(rows, unknown);
    }

    static Verdict verdict(List<Execution> ex) {
        if (ex.isEmpty()) {
            return Verdict.NOT_COVERED;
        }
        boolean anyPass = false;
        for (Execution e : ex) {
            if (e.status() == Status.FAILED || e.status() == Status.ABORTED) {
                return Verdict.FAIL;
            }
            anyPass |= e.status() == Status.PASSED;
        }
        return anyPass ? Verdict.PASS : Verdict.NOT_RUN;
    }

    public List<Row> rows() {
        return rows;
    }

    /** Requirement IDs referenced by tests but missing from the requirements list. */
    public Set<String> unknownIds() {
        return unknownIds;
    }

    public Map<Verdict, Integer> summary() {
        Map<Verdict, Integer> m = new LinkedHashMap<>();
        for (Verdict v : Verdict.values()) {
            m.put(v, 0);
        }
        rows.forEach(r -> m.merge(r.verdict(), 1, Integer::sum));
        return m;
    }

    public String toCsv() {
        StringBuilder sb = new StringBuilder("requirement,title,method,verdict,tests,passed,failed,skipped\n");
        for (Row r : rows) {
            Set<String> tests = new LinkedHashSet<>();
            int pass = 0;
            int fail = 0;
            int skip = 0;
            for (Execution e : r.executions()) {
                tests.add(e.suite() + ":" + e.testId());
                switch (e.status()) {
                    case PASSED -> pass++;
                    case FAILED, ABORTED -> fail++;
                    case SKIPPED -> skip++;
                    case NOT_EXECUTED -> { }
                    default -> throw new IllegalStateException();
                }
            }
            sb.append(Csv.line(List.of(r.requirement().id(), r.requirement().title(), r.requirement().method(),
                    label(r.verdict()), String.join(" ", tests), String.valueOf(pass), String.valueOf(fail),
                    String.valueOf(skip)))).append('\n');
        }
        return sb.toString();
    }

    public String toMarkdown(String heading) {
        StringBuilder sb = new StringBuilder("# ").append(heading).append("\n\n");
        Map<Verdict, Integer> s = summary();
        sb.append(String.format(Locale.ROOT, "%d requirements: %d PASS, %d FAIL, %d NOT RUN, %d NOT COVERED.%n%n",
                rows.size(), s.get(Verdict.PASS), s.get(Verdict.FAIL), s.get(Verdict.NOT_RUN),
                s.get(Verdict.NOT_COVERED)));
        sb.append("| requirement | title | method | verdict | test cases (suite: class#method -> status) |\n");
        sb.append("|---|---|---|---|---|\n");
        for (Row r : rows) {
            List<String> cells = new ArrayList<>();
            for (Execution e : r.executions()) {
                cells.add(String.format(Locale.ROOT, "%s: `%s` -> %s", e.suite(), e.testId(), e.status()));
            }
            sb.append("| ").append(r.requirement().id())
                    .append(" | ").append(r.requirement().title().replace("|", "\\|"))
                    .append(" | ").append(r.requirement().method())
                    .append(" | **").append(label(r.verdict())).append("**")
                    .append(" | ").append(cells.isEmpty() ? "-" : String.join("<br>", cells))
                    .append(" |\n");
        }
        if (!unknownIds.isEmpty()) {
            sb.append("\nTests reference unknown requirement IDs: ").append(String.join(", ", unknownIds)).append('\n');
        }
        return sb.toString();
    }

    static String label(Verdict v) {
        return v.name().replace('_', ' ');
    }
}
