package dev.dth.harness.junit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.dth.harness.trace.Requirement;
import dev.dth.harness.util.Scrubber;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@Requirement("DTH-ART-002")
class FailureArtifactsTest {

    private final FailureArtifacts fa = new FailureArtifacts(new Scrubber("/home/alice", "alice", "devbox"), null);

    @Test
    void writesScreenshotLogcatPageSourceAndScrubbedFailure(@TempDir Path dir) throws Exception {
        byte[] png = {(byte) 0x89, 'P', 'N', 'G'};
        FailureArtifacts.Source src = new FailureArtifacts.Source() {
            @Override
            public byte[] screenshotPng() {
                return png;
            }

            @Override
            public String logcat() {
                return "I DTH_PROBE: STARTED mode=idle\nopened /home/alice/x\n";
            }

            @Override
            public String pageSource() {
                return "<hierarchy><node text=\"DTH probe\"/></hierarchy>";
            }
        };
        List<String> files = fa.write(dir, src, new AssertionError("expected TOUCH on devbox"));
        assertEquals(List.of("screenshot.png", "logcat.txt", "page-source.xml", "failure.txt"), files);
        assertArrayEquals(png, Files.readAllBytes(dir.resolve("screenshot.png")));
        assertTrue(Files.readString(dir.resolve("logcat.txt")).contains("opened ~/x"));
        String failure = Files.readString(dir.resolve("failure.txt"));
        assertTrue(failure.contains("expected TOUCH on host"), failure);
    }

    @Test
    void oneCaptureFailingDoesNotStopTheOthers(@TempDir Path dir) throws Exception {
        FailureArtifacts.Source src = new FailureArtifacts.Source() {
            @Override
            public byte[] screenshotPng() throws Exception {
                throw new IllegalStateException("session is gone");
            }

            @Override
            public String logcat() {
                return "log";
            }

            @Override
            public String pageSource() throws Exception {
                throw new IllegalStateException("no page source");
            }
        };
        List<String> files = fa.write(dir, src, new RuntimeException("boom"));
        assertEquals(List.of("logcat.txt", "failure.txt"), files);
        String failure = Files.readString(dir.resolve("failure.txt"));
        assertTrue(failure.contains("screenshot: java.lang.IllegalStateException: session is gone"), failure);
        assertTrue(failure.contains("page source: java.lang.IllegalStateException: no page source"), failure);
    }
}
