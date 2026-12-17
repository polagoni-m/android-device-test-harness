package dev.dth.harness.junit;

import dev.dth.harness.util.Scrubber;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.extension.AfterTestExecutionCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/**
 * JUnit 5 extension: when a test fails, asks the test instance (a {@link Source}) for a
 * screenshot, logcat and the UI hierarchy and writes them under
 * {@code <dth.artifacts>/<TestClass>/<method>/}, together with {@code failure.txt}.
 * Text artifacts are scrubbed of host identifiers. One capture failing (e.g. the session
 * is gone) does not stop the others; what failed is listed in {@code failure.txt}.
 */
public final class FailureArtifacts implements AfterTestExecutionCallback {

    /** What a test class can provide when one of its tests fails. */
    public interface Source {
        byte[] screenshotPng() throws Exception;

        String logcat() throws Exception;

        String pageSource() throws Exception;
    }

    private final Scrubber scrubber;
    private final Path rootOverride;

    public FailureArtifacts() {
        this(Scrubber.forThisHost(), null);
    }

    FailureArtifacts(Scrubber scrubber, Path root) {
        this.scrubber = scrubber;
        this.rootOverride = root;
    }

    @Override
    public void afterTestExecution(ExtensionContext ctx) throws Exception {
        Optional<Throwable> failure = ctx.getExecutionException();
        Optional<Object> instance = ctx.getTestInstance();
        if (failure.isEmpty() || instance.isEmpty() || !(instance.get() instanceof Source src)) {
            return;
        }
        Path root = rootOverride != null ? rootOverride
                : Path.of(System.getProperty("dth.artifacts", "build/e2e-artifacts"));
        String method = ctx.getRequiredTestMethod().getName();
        if (ctx.getUniqueId().contains("test-template-invocation")) { // parameterized: one dir per invocation
            method += "_" + ctx.getDisplayName().replaceAll("[^A-Za-z0-9.-]+", "_");
        }
        Path dir = root.resolve(ctx.getRequiredTestClass().getSimpleName()).resolve(method);
        write(dir, src, failure.get());
    }

    /** Writes the artifact set; returns the names of the files written. */
    List<String> write(Path dir, Source src, Throwable failure) throws IOException {
        Files.createDirectories(dir);
        List<String> written = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        try {
            Files.write(dir.resolve("screenshot.png"), src.screenshotPng());
            written.add("screenshot.png");
        } catch (Exception e) {
            problems.add("screenshot: " + e);
        }
        try {
            Files.writeString(dir.resolve("logcat.txt"), scrubber.scrub(src.logcat()), StandardCharsets.UTF_8);
            written.add("logcat.txt");
        } catch (Exception e) {
            problems.add("logcat: " + e);
        }
        try {
            Files.writeString(dir.resolve("page-source.xml"), scrubber.scrub(src.pageSource()),
                    StandardCharsets.UTF_8);
            written.add("page-source.xml");
        } catch (Exception e) {
            problems.add("page source: " + e);
        }
        StringWriter sw = new StringWriter();
        failure.printStackTrace(new PrintWriter(sw));
        StringBuilder text = new StringBuilder(sw.toString());
        if (!problems.isEmpty()) {
            text.append("\ncapture problems:\n");
            problems.forEach(p -> text.append("  ").append(p).append('\n'));
        }
        Files.writeString(dir.resolve("failure.txt"), scrubber.scrub(text.toString()), StandardCharsets.UTF_8);
        written.add("failure.txt");
        return written;
    }
}
