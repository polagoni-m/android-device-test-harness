package dev.dth.harness.adb;

import java.time.Duration;
import java.util.List;

/** Runs one process to completion. Injectable so unit tests can script adb without a device. */
@FunctionalInterface
public interface Executor {

    Output execute(List<String> argv, Duration timeout) throws TimeoutException, InterruptedException;

    record Output(int returnCode, String stdout, String stderr) {
    }

    /** The process did not finish within the timeout (and was killed). */
    final class TimeoutException extends Exception {
        public TimeoutException(String message) {
            super(message);
        }
    }
}
