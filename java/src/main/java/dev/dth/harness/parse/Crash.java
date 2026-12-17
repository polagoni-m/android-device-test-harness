package dev.dth.harness.parse;

import java.util.List;

/**
 * One crash found in logcat.
 *
 * @param kind    JAVA, NATIVE or ANR
 * @param process process name, or "?" when the report did not name it
 * @param pid     pid, or {@code null} when the report did not contain one
 * @param signal  signal name for native crashes (e.g. SIGSEGV), else {@code null}
 * @param summary exception / signal / ANR line
 * @param lines   the logcat lines the crash was read from (for reports)
 */
public record Crash(Kind kind, String process, Integer pid, String signal, String summary, List<String> lines) {

    public enum Kind { JAVA, NATIVE, ANR }

    public Crash {
        lines = List.copyOf(lines);
    }
}
