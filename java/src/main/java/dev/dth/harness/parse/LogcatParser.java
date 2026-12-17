package dev.dth.harness.parse;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure parsers for threadtime logcat text: crashes (Java, native/debuggerd, ANR),
 * and the probe app's DTH_PROBE lines (TOUCH / KEY / SENSOR).
 *
 * <p>Java port of {@code dth/parsers.py}; the behaviour (including the handling of
 * debuggerd reports interleaved with other processes' lines) is kept identical so the
 * two layers agree on what counts as a crash.
 */
public final class LogcatParser {

    private static final Pattern MSG = Pattern.compile(
            "^\\d\\d-\\d\\d\\s+[\\d:.]+\\s+(?<pid>\\d+)\\s+\\d+\\s+[VDIWEF]\\s+(?<tag>[^:]*?)\\s*:\\s?(?<msg>.*)$");
    private static final String DEBUG_HEADER = "*** *** ***";
    /** How many of a debuggerd report's own lines to read past its header. */
    static final int NATIVE_REPORT_LINES = 40;
    /** How far to scan for them; other processes' lines interleave with the report. */
    static final int NATIVE_SCAN_LIMIT = 2000;

    private static final Pattern JAVA_PROCESS = Pattern.compile("Process: (?<p>[^,]+), PID: (?<pid>\\d+)");
    private static final Pattern JAVA_EXCEPTION = Pattern.compile("^[\\w.$]+(Exception|Error).*");
    private static final Pattern NATIVE_PID = Pattern.compile("pid: (?<pid>\\d+), tid: \\d+, name: .*>>> (?<p>.+?) <<<");
    private static final Pattern NATIVE_SIGNAL = Pattern.compile("signal (?<n>\\d+) \\((?<s>SIG\\w+)\\)");
    private static final Pattern SENSOR = Pattern.compile(
            "SENSOR accel x=(?<x>-?[\\d.]+) y=(?<y>-?[\\d.]+) z=(?<z>-?[\\d.]+)");

    private LogcatParser() {
    }

    private record Line(String pid, String tag, String msg) {
    }

    private static Line split(String line) {
        Matcher m = MSG.matcher(line);
        if (m.matches()) {
            return new Line(m.group("pid"), m.group("tag").strip(), m.group("msg"));
        }
        return new Line(null, "", line);
    }

    /** Detect Java crashes, native crashes (debuggerd) and ANRs, in log order. */
    public static List<Crash> findCrashes(String logcat) {
        List<Crash> crashes = new ArrayList<>();
        List<String> lines = logcat.lines().toList();
        for (int i = 0; i < lines.size(); i++) {
            Line l = split(lines.get(i));
            if (l.tag().equals("AndroidRuntime") && l.msg().contains("FATAL EXCEPTION")) {
                crashes.add(javaCrash(lines, i, l.msg().contains("IN SYSTEM PROCESS")));
            } else if (l.tag().equals("DEBUG") && l.msg().startsWith(DEBUG_HEADER)) {
                crashes.add(nativeCrash(lines, i));
            } else if (l.tag().equals("ActivityManager") && l.msg().startsWith("ANR in ")) {
                String proc = l.msg().substring("ANR in ".length()).split(" ", 2)[0];
                crashes.add(new Crash(Crash.Kind.ANR, proc, null, null, l.msg().strip(), List.of(lines.get(i))));
            }
        }
        return crashes;
    }

    private static Crash javaCrash(List<String> lines, int i, boolean systemProcess) {
        String process = systemProcess ? "system_server" : "?";
        Integer pid = null;
        String summary = "";
        for (String next : lines.subList(i + 1, Math.min(lines.size(), i + 6))) {
            Line l = split(next);
            if (!l.tag().equals("AndroidRuntime")) {
                continue;
            }
            Matcher pm = JAVA_PROCESS.matcher(l.msg());
            if (pm.lookingAt()) {
                process = pm.group("p");
                pid = Integer.valueOf(pm.group("pid"));
            } else if (summary.isEmpty() && JAVA_EXCEPTION.matcher(l.msg()).matches()) {
                summary = l.msg().strip();
            }
        }
        return new Crash(Crash.Kind.JAVA, process, pid, null, summary,
                lines.subList(i, Math.min(lines.size(), i + 12)));
    }

    /** The debuggerd report whose header is lines[start], skipping other writers' lines. */
    static List<String> nativeReport(List<String> lines, int start) {
        String writer = split(lines.get(start)).pid();
        List<String> report = new ArrayList<>();
        report.add(lines.get(start));
        int end = Math.min(lines.size(), start + 1 + NATIVE_SCAN_LIMIT);
        for (String next : lines.subList(start + 1, end)) {
            Line l = split(next);
            if (!l.tag().equals("DEBUG") || (writer != null && !writer.equals(l.pid()))) {
                continue;
            }
            if (l.msg().startsWith(DEBUG_HEADER)) {
                break;
            }
            report.add(next);
            if (report.size() > NATIVE_REPORT_LINES) {
                break;
            }
        }
        return report;
    }

    private static Crash nativeCrash(List<String> lines, int i) {
        List<String> report = nativeReport(lines, i);
        String process = "?";
        Integer pid = null;
        String signal = null;
        String summary = "";
        for (String next : report.subList(1, report.size())) {
            String msg = split(next).msg();
            Matcher pm = NATIVE_PID.matcher(msg);
            if (pm.find()) {
                process = pm.group("p");
                pid = Integer.valueOf(pm.group("pid"));
            }
            Matcher sm = NATIVE_SIGNAL.matcher(msg);
            if (signal == null && sm.find()) {
                signal = sm.group("s");
                summary = msg.strip();
            }
        }
        return new Crash(Crash.Kind.NATIVE, process, pid, signal, summary,
                report.subList(0, Math.min(report.size(), 12)));
    }

    /** Accelerometer samples logged by the probe in sensor mode. */
    public static List<double[]> sensorSamples(String text) {
        List<double[]> out = new ArrayList<>();
        Matcher m = SENSOR.matcher(text);
        while (m.find()) {
            out.add(new double[] {
                Double.parseDouble(m.group("x")), Double.parseDouble(m.group("y")), Double.parseDouble(m.group("z"))});
        }
        return out;
    }

    /**
     * Probe lines like {@code TOUCH x=540 y=1200} or {@code KEY code=66} for one kind.
     * Values are coerced like {@link DumpsysParser#coerce(String)}.
     */
    public static List<Map<String, Object>> probeEvents(String text, String kind) {
        if (!kind.matches("[A-Z]+")) {
            throw new IllegalArgumentException("event kind must be upper-case letters: " + kind);
        }
        Pattern p = Pattern.compile("\\b" + kind + " ((?:\\w+=-?[\\w.]+\\s?)+)");
        List<Map<String, Object>> out = new ArrayList<>();
        Matcher m = p.matcher(text);
        while (m.find()) {
            Map<String, Object> fields = new LinkedHashMap<>();
            for (String kv : m.group(1).strip().split("\\s+")) {
                String[] parts = kv.split("=", 2);
                fields.put(parts[0], DumpsysParser.coerce(parts[1]));
            }
            out.add(fields);
        }
        return out;
    }

    /** Short human-readable form used in assertion messages and reports. */
    public static String describe(Crash c) {
        return String.format(Locale.ROOT, "%s crash in %s (pid %s)%s", c.kind(), c.process(), c.pid(),
                c.signal() == null ? "" : " " + c.signal());
    }
}
