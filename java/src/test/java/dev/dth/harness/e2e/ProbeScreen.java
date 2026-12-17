package dev.dth.harness.e2e;

import io.appium.java_client.android.AndroidDriver;
import io.appium.java_client.android.nativekey.AndroidKey;
import io.appium.java_client.android.nativekey.KeyEvent;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.openqa.selenium.By;
import org.openqa.selenium.Dimension;
import org.openqa.selenium.Rectangle;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.interactions.PointerInput;
import org.openqa.selenium.interactions.Sequence;
import org.openqa.selenium.support.ui.ExpectedConditions;
import org.openqa.selenium.support.ui.WebDriverWait;

/**
 * Page object for the probe app's only screen (a full-screen TextView "DTH probe").
 * Tests talk to the app only through this class; locators and gestures live here.
 */
final class ProbeScreen {

    static final String LABEL_TEXT = "DTH probe";
    private static final By LABEL = By.xpath("//android.widget.TextView[@text='" + LABEL_TEXT + "']");

    private final AndroidDriver driver;
    private final Duration wait;

    ProbeScreen(AndroidDriver driver, Duration wait) {
        this.driver = driver;
        this.wait = wait;
    }

    /**
     * (Re)start the probe in a mode (idle, sensor, crash): force-stops it first, then starts
     * the activity with the {@code mode} string extra, like the Python harness's
     * {@code am start -n dev.dth.probe/.MainActivity --es mode ...}.
     */
    ProbeScreen launch(String mode) {
        driver.executeScript("mobile: startActivity", Map.of(
                "component", E2eConfig.PACKAGE + "/" + E2eConfig.ACTIVITY,
                "extras", List.of(List.of("s", "mode", mode)),
                "stop", true,
                "wait", true));
        return this;
    }

    /** Explicit wait until the label is visible; returns it. */
    WebElement waitUntilShown() {
        return new WebDriverWait(driver, wait, Duration.ofMillis(500))
                .withMessage("probe screen ('" + LABEL_TEXT + "') to be visible")
                .until(ExpectedConditions.visibilityOfElementLocated(LABEL));
    }

    String labelText() {
        return driver.findElement(LABEL).getText();
    }

    Rectangle labelBounds() {
        return driver.findElement(LABEL).getRect();
    }

    void tapLabel() {
        driver.findElement(LABEL).click();
    }

    Dimension screenSize() {
        return driver.manage().window().getSize();
    }

    /** W3C pointer tap at absolute screen coordinates. */
    void tapAt(int x, int y) {
        PointerInput finger = new PointerInput(PointerInput.Kind.TOUCH, "finger");
        Sequence tap = new Sequence(finger, 1)
                .addAction(finger.createPointerMove(Duration.ZERO, PointerInput.Origin.viewport(), x, y))
                .addAction(finger.createPointerDown(PointerInput.MouseButton.LEFT.asArg()))
                .addAction(finger.createPointerUp(PointerInput.MouseButton.LEFT.asArg()));
        driver.perform(List.of(tap));
    }

    void pressKeys(AndroidKey... keys) {
        for (AndroidKey k : keys) {
            driver.pressKey(new KeyEvent(k));
        }
    }

    String currentActivity() {
        return driver.currentActivity();
    }
}
