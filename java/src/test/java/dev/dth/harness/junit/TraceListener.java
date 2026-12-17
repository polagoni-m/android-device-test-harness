package dev.dth.harness.junit;

import dev.dth.harness.trace.Csv;
import dev.dth.harness.trace.Requirement;
import dev.dth.harness.trace.TraceMatrix.Status;
import dev.dth.harness.trace.TraceReport;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;

/**
 * Records, for every executed test method carrying {@link Requirement}, its requirement IDs
 * and outcome, and writes them to {@code -Ddth.trace.file} (one CSV per Gradle test task).
 * Registered through {@code META-INF/services}; {@code TraceReport} merges the files into
 * the trace matrix. Parameterized invocations are folded into their method: any failed
 * invocation fails the method. Aborted tests (failed assumptions) count as skipped.
 */
public final class TraceListener implements TestExecutionListener {

    private record Key(String requirement, String test) {
    }

    private static final class Agg {
        Status status;
        long durationMs;
    }

    private final Map<String, Long> started = new ConcurrentHashMap<>();
    private final Map<Key, Agg> results = new LinkedHashMap<>();

    @Override
    public void executionStarted(TestIdentifier id) {
        started.put(id.getUniqueId(), System.nanoTime());
    }

    @Override
    public void executionSkipped(TestIdentifier id, String reason) {
        record(id, Status.SKIPPED, 0);
    }

    @Override
    public void executionFinished(TestIdentifier id, TestExecutionResult result) {
        Long t0 = started.remove(id.getUniqueId());
        long ms = t0 == null ? 0 : (System.nanoTime() - t0) / 1_000_000;
        Status s = switch (result.getStatus()) {
            case SUCCESSFUL -> Status.PASSED;
            case FAILED -> Status.FAILED;
            case ABORTED -> Status.SKIPPED;
        };
        record(id, s, ms);
    }

    private synchronized void record(TestIdentifier id, Status status, long ms) {
        if (!id.isTest() || id.getSource().isEmpty() || !(id.getSource().get() instanceof MethodSource src)) {
            return;
        }
        Method m;
        try {
            m = src.getJavaMethod();
        } catch (RuntimeException e) {
            return;
        }
        Set<String> reqs = new LinkedHashSet<>();
        Requirement onClass = m.getDeclaringClass().getAnnotation(Requirement.class);
        if (onClass != null) {
            reqs.addAll(List.of(onClass.value()));
        }
        Requirement onMethod = m.getAnnotation(Requirement.class);
        if (onMethod != null) {
            reqs.addAll(List.of(onMethod.value()));
        }
        String test = m.getDeclaringClass().getSimpleName() + "#" + m.getName();
        for (String r : reqs) {
            Agg a = results.computeIfAbsent(new Key(r, test), k -> new Agg());
            a.status = worse(a.status, status);
            a.durationMs += ms;
        }
    }

    /** Folds parameterized invocations: FAILED beats PASSED beats SKIPPED. */
    public static Status worse(Status current, Status next) {
        if (current == null) {
            return next;
        }
        if (current == Status.FAILED || next == Status.FAILED) {
            return Status.FAILED;
        }
        if (current == Status.PASSED || next == Status.PASSED) {
            return Status.PASSED;
        }
        return Status.SKIPPED;
    }

    @Override
    public synchronized void testPlanExecutionFinished(TestPlan plan) {
        String file = System.getProperty("dth.trace.file");
        if (file == null || results.isEmpty()) {
            return;
        }
        Path out = Path.of(file);
        String suite = out.getFileName().toString().replaceFirst("^results-", "").replaceFirst("\\.csv$", "");
        List<String> lines = new ArrayList<>();
        lines.add(TraceReport.EXECUTIONS_HEADER);
        results.forEach((k, a) -> lines.add(Csv.line(List.of(
                k.requirement(), k.test(), a.status.name(), String.valueOf(a.durationMs), suite))));
        try {
            Files.createDirectories(out.getParent());
            Files.write(out, lines, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
