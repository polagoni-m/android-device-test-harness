package dev.dth.harness.e2e;

import io.appium.java_client.android.AndroidDriver;

import java.time.Duration;
import java.util.function.Function;

import org.openqa.selenium.logging.LogEntry;
import org.openqa.selenium.support.ui.FluentWait;

/**
 * Device logcat as seen through the Appium session ({@code logs().get("logcat")} returns
 * entries collected since the previous call). Everything read is kept, so a test can
 * wait for lines and the failure hook can still save the whole log.
 */
final class DeviceLog {

    private final AndroidDriver driver;
    private final StringBuilder all = new StringBuilder();
    private int markOffset;

    DeviceLog(AndroidDriver driver) {
        this.driver = driver;
    }

    /** Pull new entries from the session into the buffer. */
    synchronized String poll() {
        for (LogEntry e : driver.manage().logs().get("logcat")) {
            all.append(e.getMessage()).append('\n');
        }
        return all.toString();
    }

    /** Start a new window: {@link #sinceMark()} and {@link #await} only see lines after this. */
    synchronized void mark() {
        poll();
        markOffset = all.length();
    }

    synchronized String sinceMark() {
        poll();
        return all.substring(markOffset);
    }

    synchronized String everything() {
        poll();
        return all.toString();
    }

    /**
     * Explicit wait on the log: polls every 500 ms until {@code condition} returns a
     * non-null, non-false value for the text since the mark, or the timeout expires.
     */
    <T> T await(Duration timeout, String what, Function<String, T> condition) {
        return new FluentWait<>(this)
                .withTimeout(timeout)
                .pollingEvery(Duration.ofMillis(500))
                .withMessage(what)
                .until(log -> condition.apply(log.sinceMark()));
    }
}
