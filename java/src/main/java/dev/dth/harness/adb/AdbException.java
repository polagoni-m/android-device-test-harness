package dev.dth.harness.adb;

/** An adb command failed; {@link #result()} is null when it never returned (timeout). */
public class AdbException extends RuntimeException {

    private final transient AdbRunner.Result result;

    public AdbException(String message, AdbRunner.Result result) {
        super(message);
        this.result = result;
    }

    public AdbRunner.Result result() {
        return result;
    }
}
