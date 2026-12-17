package dev.dth.harness.trace;

import java.io.File;
import java.io.IOException;
import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * {@code TraceReport <requirements.csv> <trace-dir> [<test-classes-dir>]}: reads every
 * {@code results-*.csv} the trace listener wrote into trace-dir and writes
 * {@code trace-matrix.md} and {@code trace-matrix.csv} next to them. With a test classes
 * directory (on the classpath), tests that carry {@link Requirement} but did not run are
 * listed as not executed, so their requirements are NOT RUN rather than NOT COVERED.
 * Exits 2 if a test names an unknown requirement.
 */
public final class TraceReport {

    private TraceReport() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 2 && args.length != 3) {
            System.err.println("usage: TraceReport <requirements.csv> <trace-dir> [<test-classes-dir>]");
            System.exit(64);
        }
        Path dir = Path.of(args[1]);
        Files.createDirectories(dir);
        List<TraceMatrix.Execution> declared = args.length == 3 ? declaredLinks(Path.of(args[2])) : List.of();
        TraceMatrix m = TraceMatrix.build(readRequirements(Path.of(args[0])), readExecutions(dir), declared);
        Files.writeString(dir.resolve("trace-matrix.md"), m.toMarkdown("Requirements trace matrix"),
                StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("trace-matrix.csv"), m.toCsv(), StandardCharsets.UTF_8);
        System.out.println("trace matrix: " + m.summary() + " -> " + dir.resolve("trace-matrix.md"));
        if (!m.unknownIds().isEmpty()) {
            System.err.println("unknown requirement IDs referenced by tests: " + m.unknownIds());
            System.exit(2);
        }
    }

    public static List<TraceMatrix.Req> readRequirements(Path csv) throws IOException {
        return parseRequirements(Files.readAllLines(csv, StandardCharsets.UTF_8));
    }

    /** Header {@code id,title,method}; blank lines and lines starting with # are ignored. */
    public static List<TraceMatrix.Req> parseRequirements(List<String> lines) {
        List<TraceMatrix.Req> out = new ArrayList<>();
        boolean header = true;
        for (String line : lines) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            List<String> f = Csv.parseLine(line);
            if (header) {
                if (!f.equals(List.of("id", "title", "method"))) {
                    throw new IllegalArgumentException("requirements header must be id,title,method: " + line);
                }
                header = false;
                continue;
            }
            if (f.size() != 3) {
                throw new IllegalArgumentException("expected 3 fields: " + line);
            }
            out.add(new TraceMatrix.Req(f.get(0).strip(), f.get(1).strip(), f.get(2).strip()));
        }
        return out;
    }

    static List<TraceMatrix.Execution> readExecutions(Path dir) throws IOException {
        List<TraceMatrix.Execution> out = new ArrayList<>();
        try (Stream<Path> files = Files.list(dir)) {
            for (Path p : files.filter(f -> f.getFileName().toString().matches("results-.*\\.csv")).sorted().toList()) {
                out.addAll(parseExecutions(Files.readAllLines(p, StandardCharsets.UTF_8)));
            }
        }
        return out;
    }

    /** Header {@code requirement,test,status,duration_ms,suite} as written by the listener. */
    public static List<TraceMatrix.Execution> parseExecutions(List<String> lines) {
        List<TraceMatrix.Execution> out = new ArrayList<>();
        for (String line : lines.subList(Math.min(1, lines.size()), lines.size())) {
            if (line.isBlank()) {
                continue;
            }
            List<String> f = Csv.parseLine(line);
            out.add(new TraceMatrix.Execution(f.get(0), f.get(1), TraceMatrix.Status.valueOf(f.get(2)),
                    Long.parseLong(f.get(3)), f.get(4)));
        }
        return out;
    }

    private static final Set<String> TEST_ANNOTATIONS = Set.of(
            "org.junit.jupiter.api.Test", "org.junit.jupiter.api.RepeatedTest", "org.junit.jupiter.api.TestFactory",
            "org.junit.jupiter.api.TestTemplate", "org.junit.jupiter.params.ParameterizedTest");

    /**
     * Every JUnit test method under {@code classesDir} that carries {@link Requirement} (on the
     * method or its class), as a {@code NOT_EXECUTED} link with the listener's test ID
     * ({@code SimpleClassName#method}). The classes must be on this program's classpath.
     */
    public static List<TraceMatrix.Execution> declaredLinks(Path classesDir) throws IOException {
        List<TraceMatrix.Execution> out = new ArrayList<>();
        if (!Files.isDirectory(classesDir)) {
            return out;
        }
        List<Path> classFiles;
        try (Stream<Path> files = Files.walk(classesDir)) {
            classFiles = files.filter(p -> p.toString().endsWith(".class")).sorted().toList();
        }
        ClassLoader loader = TraceReport.class.getClassLoader();
        for (Path p : classFiles) {
            String rel = classesDir.relativize(p).toString().replace(File.separatorChar, '.');
            String name = rel.substring(0, rel.length() - ".class".length());
            Class<?> c;
            try {
                c = Class.forName(name, false, loader);
            } catch (ClassNotFoundException | LinkageError e) {
                throw new IllegalStateException("test class " + name + " is not loadable from the classpath", e);
            }
            Requirement onClass = c.getAnnotation(Requirement.class);
            for (Method m : c.getDeclaredMethods()) {
                if (!isTestMethod(m)) {
                    continue;
                }
                Set<String> reqs = new LinkedHashSet<>();
                if (onClass != null) {
                    reqs.addAll(List.of(onClass.value()));
                }
                Requirement onMethod = m.getAnnotation(Requirement.class);
                if (onMethod != null) {
                    reqs.addAll(List.of(onMethod.value()));
                }
                for (String r : reqs) {
                    out.add(new TraceMatrix.Execution(r, c.getSimpleName() + "#" + m.getName(),
                            TraceMatrix.Status.NOT_EXECUTED, 0, "declared"));
                }
            }
        }
        return out;
    }

    private static boolean isTestMethod(Method m) {
        for (Annotation a : m.getAnnotations()) {
            if (TEST_ANNOTATIONS.contains(a.annotationType().getName())) {
                return true;
            }
        }
        return false;
    }

    public static final String EXECUTIONS_HEADER = "requirement,test,status,duration_ms,suite";
}
