package dev.dth.harness.adb;

/** An adb command did not finish within its (scaled) timeout. */
public class AdbTimeoutException extends AdbException {

    public AdbTimeoutException(String message) {
        super(message, null);
    }
}
