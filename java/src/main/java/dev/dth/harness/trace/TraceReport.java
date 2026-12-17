package dev.dth.harness.trace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * {@code TraceReport <requirements.csv> <trace-dir>}: reads every {@code results-*.csv} the
 * trace listener wrote into trace-dir and writes {@code trace-matrix.md} and
 * {@code trace-matrix.csv} next to them. Exits 2 if a test names an unknown requirement.
 */
public final class TraceReport {

    private TraceReport() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 2) {
            System.err.println("usage: TraceReport <requirements.csv> <trace-dir>");
            System.exit(64);
        }
        Path dir = Path.of(args[1]);
        Files.createDirectories(dir);
        TraceMatrix m = TraceMatrix.build(readRequirements(Path.of(args[0])), readExecutions(dir));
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

    public static final String EXECUTIONS_HEADER = "requirement,test,status,duration_ms,suite";
}
