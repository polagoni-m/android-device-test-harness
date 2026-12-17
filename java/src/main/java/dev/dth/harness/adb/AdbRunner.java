package dev.dth.harness.adb;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Bounded adb client, a Java port of {@code dth/adb.py}'s {@code AdbRunner}.
 *
 * <ul>
 *   <li>every call is bounded by a timeout (scaled by {@code timeoutScale} for slow hosts);</li>
 *   <li>only transport failures and timeouts are retried, never a command that ran and
 *       returned non-zero;</li>
 *   <li>a side-effecting command ({@code input}, {@code am start}, {@code install}, ...) is
 *       retried only if it provably never reached the device;</li>
 *   <li>every attempt is appended to {@link #history()} so a failure can be replayed.</li>
 * </ul>
 */
public final class AdbRunner {

    /** Fragments meaning the command never reached the device: safe to retry anything. */
    static final List<String> NOT_STARTED_MARKERS = List.of(
            "device offline", "no devices/emulators found", "device not found",
            "device still authorizing", "cannot connect to daemon", "failed to get feature set");
    /** ... plus drops mid-command: the command may have run; retry only idempotent ones. */
    static final List<String> TRANSIENT_MARKERS;
    /**
     * Current adb names the serial: {@code adb: device 'emulator-5554' not found}, which the
     * fixed marker "device not found" (older adb) does not match.
     */
    private static final Pattern DEVICE_NOT_FOUND = Pattern.compile("device '[^']*' not found");

    static {
        List<String> t = new ArrayList<>(NOT_STARTED_MARKERS);
        t.addAll(List.of("error: closed", "protocol fault", "connection reset"));
        TRANSIENT_MARKERS = List.copyOf(t);
    }

    private static final Set<String> NON_IDEMPOTENT_VERBS = Set.of(
            "install", "install-multiple", "uninstall", "reboot", "root", "unroot", "bugreport", "sideload");
    private static final Pattern NON_IDEMPOTENT_SHELL = Pattern.compile(
            "^\\s*(?:input\\b|am\\s+(?:start|start-activity|broadcast|crash|kill)\\b|kill\\b|"
                    + "reboot\\b|pm\\s+(?:install|uninstall|clear)\\b|monkey\\b)");

    /** Sleeps between retries; injectable so unit tests do not wait. */
    @FunctionalInterface
    public interface Sleeper {
        void sleep(Duration d) throws InterruptedException;
    }

    private final String serial;
    private final String adbPath;
    private final Duration defaultTimeout;
    private final int retries;
    private final Duration retryDelay;
    private final double timeoutScale;
    private final Executor executor;
    private final Sleeper sleeper;
    private final List<CommandRecord> history = new ArrayList<>();

    private AdbRunner(Builder b) {
        this.serial = b.serial;
        this.adbPath = b.adbPath;
        this.defaultTimeout = b.defaultTimeout;
        this.retries = b.retries;
        this.retryDelay = b.retryDelay;
        this.timeoutScale = Math.max(0.1, b.timeoutScale);
        this.executor = b.executor;
        this.sleeper = b.sleeper;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static boolean isTransient(String text, boolean idempotent) {
        String low = text.toLowerCase(Locale.ROOT);
        return DEVICE_NOT_FOUND.matcher(low).find()
                || (idempotent ? TRANSIENT_MARKERS : NOT_STARTED_MARKERS).stream().anyMatch(low::contains);
    }

    /** False for adb calls that change device state each time they run. */
    public static boolean isIdempotent(List<String> args) {
        if (args.isEmpty()) {
            return true;
        }
        String verb = args.get(0);
        if (NON_IDEMPOTENT_VERBS.contains(verb)) {
            return false;
        }
        if (verb.equals("emu")) {
            return !(args.size() > 1 && args.get(1).equals("kill"));
        }
        if (verb.equals("shell")) {
            return !NON_IDEMPOTENT_SHELL.matcher(String.join(" ", args.subList(1, args.size()))).find();
        }
        return true;
    }

    public List<String> baseArgv() {
        List<String> argv = new ArrayList<>();
        argv.add(adbPath);
        if (serial != null) {
            argv.add("-s");
            argv.add(serial);
        }
        return argv;
    }

    /** Replayable form: {@code adb -s "$SERIAL" shell ...}. */
    public String display(List<String> args) {
        String prefix = serial != null ? "adb -s \"$SERIAL\"" : "adb";
        return prefix + " " + args.stream().map(AdbRunner::shellQuote).collect(Collectors.joining(" "));
    }

    static String shellQuote(String s) {
        if (!s.isEmpty() && s.matches("[\\w@%+=:,./-]+")) {
            return s;
        }
        return "'" + s.replace("'", "'\"'\"'") + "'";
    }

    public Result run(String... args) throws InterruptedException {
        return run(List.of(args), null, true);
    }

    /**
     * Run one adb command.
     *
     * @param timeout {@code null} for the default; multiplied by the timeout scale
     * @param check   throw {@link AdbException} on a non-zero exit status
     */
    public Result run(List<String> args, Duration timeout, boolean check) throws InterruptedException {
        List<String> argl = List.copyOf(args);
        Duration effective = scale(timeout == null ? defaultTimeout : timeout);
        boolean idempotent = isIdempotent(argl);
        List<String> argv = new ArrayList<>(baseArgv());
        argv.addAll(argl);
        AdbException last = null;

        for (int attempt = 1; attempt <= retries + 1; attempt++) {
            long t0 = System.currentTimeMillis();
            long m0 = System.nanoTime();
            Executor.Output out;
            try {
                out = executor.execute(argv, effective);
            } catch (Executor.TimeoutException e) {
                history.add(new CommandRecord(t0, argl, null, elapsed(m0), attempt));
                last = new AdbTimeoutException(
                        "timeout after " + effective.toSeconds() + "s: " + display(argl));
                if (idempotent && attempt <= retries) {
                    sleeper.sleep(retryDelay);
                    continue;
                }
                throw last;
            }
            Duration dur = elapsed(m0);
            history.add(new CommandRecord(t0, argl, out.returnCode(), dur, attempt));
            Result result = new Result(argv, out.returnCode(), out.stdout(), out.stderr(), dur, attempt);
            if (out.returnCode() != 0 && isTransient(out.stderr() + out.stdout(), idempotent) && attempt <= retries) {
                last = new AdbException("transient adb failure: " + firstNonBlank(out).strip(), result);
                sleeper.sleep(retryDelay);
                continue;
            }
            if (check && out.returnCode() != 0) {
                String detail = firstNonBlank(out).strip();
                throw new AdbException("rc=" + out.returnCode() + ": " + display(argl) + "\n"
                        + detail.substring(0, Math.min(2000, detail.length())), result);
            }
            return result;
        }
        throw last;
    }

    private static String firstNonBlank(Executor.Output o) {
        return o.stderr().isBlank() ? o.stdout() : o.stderr();
    }

    private Duration scale(Duration d) {
        return Duration.ofMillis(Math.round(d.toMillis() * timeoutScale));
    }

    private static Duration elapsed(long m0) {
        return Duration.ofNanos(System.nanoTime() - m0);
    }

    public List<CommandRecord> history() {
        return Collections.unmodifiableList(history);
    }

    public String serial() {
        return serial;
    }

    /** Outcome of one adb command. */
    public record Result(List<String> argv, int returnCode, String stdout, String stderr, Duration duration,
                         int attempts) {
        public Result {
            argv = List.copyOf(argv);
        }

        public boolean ok() {
            return returnCode == 0;
        }
    }

    /** One attempt, as recorded for replay. {@code returnCode} is null on timeout. */
    public record CommandRecord(long startedAtMillis, List<String> argv, Integer returnCode, Duration duration,
                                int attempt) {
        public CommandRecord {
            argv = List.copyOf(argv);
        }
    }

    public static final class Builder {
        private String serial;
        private String adbPath = "adb";
        private Duration defaultTimeout = Duration.ofSeconds(30);
        private int retries = 2;
        private Duration retryDelay = Duration.ofSeconds(1);
        private double timeoutScale = TimeoutScale.fromEnvironment();
        private Executor executor = new ProcessExecutor();
        private Sleeper sleeper = d -> Thread.sleep(d.toMillis());

        public Builder serial(String v) {
            serial = v;
            return this;
        }

        public Builder adbPath(String v) {
            adbPath = v;
            return this;
        }

        public Builder defaultTimeout(Duration v) {
            defaultTimeout = v;
            return this;
        }

        public Builder retries(int v) {
            if (v < 0) {
                throw new IllegalArgumentException("retries must be >= 0");
            }
            retries = v;
            return this;
        }

        public Builder retryDelay(Duration v) {
            retryDelay = v;
            return this;
        }

        public Builder timeoutScale(double v) {
            timeoutScale = v;
            return this;
        }

        public Builder executor(Executor v) {
            executor = v;
            return this;
        }

        public Builder sleeper(Sleeper v) {
            sleeper = v;
            return this;
        }

        public AdbRunner build() {
            return new AdbRunner(this);
        }
    }
}
