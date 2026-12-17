package dev.dth.harness;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Test fixtures: captured adb output under src/test/resources/fixtures, and recorded emulator results. */
public final class Fixtures {

    private Fixtures() {
    }

    public static String load(String name) {
        try (InputStream in = Fixtures.class.getResourceAsStream("/fixtures/" + name)) {
            if (in == null) {
                throw new IllegalArgumentException("no fixture " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Repository root (set by Gradle as dth.repoRoot; falls back to the parent of the working dir). */
    public static Path repoRoot() {
        String p = System.getProperty("dth.repoRoot");
        return p != null ? Path.of(p) : Path.of("").toAbsolutePath().getParent();
    }

    /** A file under results/ recorded by the Python harness on the Android Emulator. */
    public static String recorded(String relative) {
        try {
            return Files.readString(repoRoot().resolve("results").resolve(relative), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** First directory under results/&lt;parent&gt; whose name starts with prefix. */
    public static String recordedIn(String parent, String dirPrefix, String file) {
        Path base = repoRoot().resolve("results").resolve(parent);
        try (var s = Files.list(base)) {
            Path dir = s.filter(p -> p.getFileName().toString().startsWith(dirPrefix)).sorted().findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("no " + dirPrefix + "* under " + base));
            return Files.readString(dir.resolve(file), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
