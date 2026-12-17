package dev.dth.harness.adb;

/**
 * Multiplier for every timeout, shared with the Python harness: {@code DTH_TIMEOUT_SCALE}
 * (environment) or {@code dth.timeoutScale} (system property). Software CPU emulation
 * (no KVM) needs several times the normal budgets.
 */
public final class TimeoutScale {

    private TimeoutScale() {
    }

    public static double fromEnvironment() {
        String v = System.getProperty("dth.timeoutScale");
        if (v == null || v.isBlank()) {
            v = System.getenv("DTH_TIMEOUT_SCALE");
        }
        return parse(v);
    }

    /** Parses a scale; blank or invalid -> 1.0, and never below 0.1. */
    public static double parse(String v) {
        if (v == null || v.isBlank()) {
            return 1.0;
        }
        try {
            double d = Double.parseDouble(v.strip());
            return Double.isFinite(d) ? Math.max(0.1, d) : 1.0;
        } catch (NumberFormatException e) {
            return 1.0;
        }
    }
}
