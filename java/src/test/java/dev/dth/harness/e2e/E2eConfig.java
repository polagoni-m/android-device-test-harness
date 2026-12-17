package dev.dth.harness.e2e;

import dev.dth.harness.adb.TimeoutScale;

import java.net.URI;
import java.net.URL;
import java.nio.file.Path;
import java.time.Duration;

/**
 * E2E settings from system properties (passed through by Gradle):
 * {@code dth.appium.url} (default http://127.0.0.1:4723), {@code dth.serial}
 * (default emulator-5554), {@code dth.apk} (default app/build/dth-probe.apk, built by
 * scripts/build_probe_apk.sh) and {@code dth.timeoutScale} / {@code DTH_TIMEOUT_SCALE}.
 */
final class E2eConfig {

    static final String PACKAGE = "dev.dth.probe";
    static final String ACTIVITY = ".MainActivity";

    private E2eConfig() {
    }

    static URL appiumUrl() {
        try {
            return URI.create(System.getProperty("dth.appium.url", "http://127.0.0.1:4723")).toURL();
        } catch (java.net.MalformedURLException e) {
            throw new IllegalArgumentException(e);
        }
    }

    static String serial() {
        return System.getProperty("dth.serial", "emulator-5554");
    }

    static Path apk() {
        String p = System.getProperty("dth.apk");
        if (p != null) {
            return Path.of(p).toAbsolutePath();
        }
        String root = System.getProperty("dth.repoRoot", "..");
        return Path.of(root, "app", "build", "dth-probe.apk").toAbsolutePath();
    }

    static double scale() {
        return TimeoutScale.fromEnvironment();
    }

    /** A base budget stretched by the timeout scale (software CPU emulation needs several times more). */
    static Duration scaled(Duration base) {
        return Duration.ofMillis(Math.round(base.toMillis() * scale()));
    }
}
