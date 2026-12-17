package dev.dth.harness.e2e;

import dev.dth.harness.junit.FailureArtifacts;

import io.appium.java_client.android.AndroidDriver;
import io.appium.java_client.android.options.UiAutomator2Options;

import java.nio.file.Files;
import java.time.Duration;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openqa.selenium.OutputType;

/**
 * One Appium (UiAutomator2) session per test class: starting the UiAutomator2 server is
 * the slowest step under software emulation, so tests share it and relaunch the probe
 * themselves. On failure {@link FailureArtifacts} saves screenshot, logcat and page source.
 */
@Tag("e2e")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(FailureArtifacts.class)
abstract class ProbeSessionBase implements FailureArtifacts.Source {

    protected AndroidDriver driver;
    protected ProbeScreen screen;
    protected DeviceLog log;

    @BeforeAll
    void startSession() {
        if (!Files.isRegularFile(E2eConfig.apk())) {
            throw new IllegalStateException("probe APK not found at " + E2eConfig.apk()
                    + " - run scripts/build_probe_apk.sh");
        }
        UiAutomator2Options opts = new UiAutomator2Options()
                .setUdid(E2eConfig.serial())
                .setApp(E2eConfig.apk().toString())
                .setAppPackage(E2eConfig.PACKAGE)
                .setAppActivity(E2eConfig.ACTIVITY)
                .setAutoGrantPermissions(true)
                .setDisableWindowAnimation(true)
                .setIgnoreHiddenApiPolicyError(true)
                .setNewCommandTimeout(E2eConfig.scaled(Duration.ofSeconds(120)))
                .setAdbExecTimeout(E2eConfig.scaled(Duration.ofSeconds(30)))
                .setAndroidInstallTimeout(E2eConfig.scaled(Duration.ofSeconds(90)))
                .setUiautomator2ServerInstallTimeout(E2eConfig.scaled(Duration.ofSeconds(60)))
                .setUiautomator2ServerLaunchTimeout(E2eConfig.scaled(Duration.ofSeconds(60)))
                .setAppWaitDuration(E2eConfig.scaled(Duration.ofSeconds(30)));
        driver = new AndroidDriver(E2eConfig.appiumUrl(), opts);
        screen = new ProbeScreen(driver, wait(30));
        log = new DeviceLog(driver);
    }

    @AfterAll
    void endSession() {
        if (driver != null) {
            driver.quit();
        }
    }

    @BeforeEach
    void markLog() {
        log.mark();
    }

    /** Base budget in seconds, stretched by the timeout scale. */
    static Duration wait(int seconds) {
        return E2eConfig.scaled(Duration.ofSeconds(seconds));
    }

    @Override
    public byte[] screenshotPng() {
        return driver.getScreenshotAs(OutputType.BYTES);
    }

    @Override
    public String logcat() {
        return log.everything();
    }

    @Override
    public String pageSource() {
        return driver.getPageSource();
    }
}
