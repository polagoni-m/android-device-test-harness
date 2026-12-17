package dev.dth.harness.parse;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure parsers for getprop / dumpsys / am / events-log output (port of {@code dth/parsers.py}). */
public final class DumpsysParser {

    private static final Pattern GETPROP = Pattern.compile("^\\[(?<k>[^\\]]+)\\]:\\s*\\[(?<v>.*)\\]\\s*$");
    private static final Pattern INT = Pattern.compile("-?\\d+");
    private static final Set<String> AM_KEYS =
            Set.of("Status", "LaunchState", "Activity", "TotalTime", "WaitTime", "ThisTime");
    private static final Pattern BOOT = Pattern.compile(
            "\\b(boot_progress_\\w+|sf_stop_bootanim|wm_boot_animation_done): (\\d+)");
    private static final Pattern DEFAULT_NET = Pattern.compile("Active default network:\\s*(\\S+)");
    private static final Pattern FOCUS = Pattern.compile("mCurrentFocus=(.*)");
    private static final Pattern MEMINFO = Pattern.compile("(\\w+):\\s+(\\d+) kB");

    private DumpsysParser() {
    }

    /** "true"/"false" -> Boolean, integer text -> Long, anything else -> stripped String. */
    public static Object coerce(String v) {
        String s = v.strip();
        if (s.equals("true") || s.equals("false")) {
            return Boolean.valueOf(s);
        }
        if (INT.matcher(s).matches()) {
            return Long.valueOf(s);
        }
        return s;
    }

    public static Map<String, String> getprop(String text) {
        Map<String, String> props = new LinkedHashMap<>();
        for (String line : text.lines().toList()) {
            Matcher m = GETPROP.matcher(line.strip());
            if (m.matches()) {
                props.put(m.group("k"), m.group("v"));
            }
        }
        return props;
    }

    /** {@code dumpsys battery} -> {level=15, AC powered=false, ..., updates_stopped=true}. */
    public static Map<String, Object> battery(String text) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("updates_stopped", text.contains("UPDATES STOPPED"));
        for (String line : text.lines().toList()) {
            String s = line.strip();
            int colon = s.indexOf(':');
            if (colon < 0 || s.startsWith("Current Battery")) {
                continue;
            }
            String k = s.substring(0, colon);
            if (!k.isEmpty() && !k.startsWith("(")) {
                out.put(k.strip(), coerce(s.substring(colon + 1)));
            }
        }
        return out;
    }

    /** {@code am start -W} -> {Status=ok, TotalTime=345, LaunchState=COLD, ...}. */
    public static Map<String, Object> amStart(String text) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String line : text.lines().toList()) {
            String s = line.strip();
            int colon = s.indexOf(':');
            if (colon > 0 && AM_KEYS.contains(s.substring(0, colon))) {
                out.put(s.substring(0, colon), coerce(s.substring(colon + 1)));
            }
        }
        if (text.contains("Error") && !out.containsKey("Status")) {
            out.put("Status", "error");
        }
        return out;
    }

    /** {@code logcat -b events} -> {stage: ms since kernel start}, sorted by time; last occurrence wins. */
    public static Map<String, Long> bootProgress(String events) {
        Map<String, Long> stages = new LinkedHashMap<>();
        Matcher m = BOOT.matcher(events);
        while (m.find()) {
            stages.remove(m.group(1));
            stages.put(m.group(1), Long.valueOf(m.group(2)));
        }
        Map<String, Long> sorted = new LinkedHashMap<>();
        stages.entrySet().stream()
                .sorted(Map.Entry.comparingByValue())
                .forEachOrdered(e -> sorted.put(e.getKey(), e.getValue()));
        return sorted;
    }

    /** netId of the default network in {@code dumpsys connectivity}, if any. */
    public static Optional<String> defaultNetwork(String dump) {
        Matcher m = DEFAULT_NET.matcher(dump);
        if (!m.find() || m.group(1).equalsIgnoreCase("none")) {
            return Optional.empty();
        }
        return Optional.of(m.group(1));
    }

    /** First non-null {@code mCurrentFocus} in {@code dumpsys window} (other displays print "null"). */
    public static String focusedWindow(String dumpsysWindow) {
        Matcher m = FOCUS.matcher(dumpsysWindow);
        while (m.find()) {
            String v = m.group(1).strip();
            if (!v.isEmpty() && !v.equals("null")) {
                return v;
            }
        }
        return "";
    }

    public static OptionalInt sysfsInt(String text) {
        String s = text.strip();
        return INT.matcher(s).matches() ? OptionalInt.of(Integer.parseInt(s)) : OptionalInt.empty();
    }

    public static Map<String, Long> meminfoKb(String text) {
        Map<String, Long> out = new LinkedHashMap<>();
        for (String line : text.lines().toList()) {
            Matcher m = MEMINFO.matcher(line.strip());
            if (m.matches()) {
                out.put(m.group(1), Long.valueOf(m.group(2)));
            }
        }
        return out;
    }
}
