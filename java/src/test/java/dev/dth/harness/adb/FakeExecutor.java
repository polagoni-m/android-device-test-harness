package dev.dth.harness.adb;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Scripted adb for unit tests (Java counterpart of {@code dth/fake.py}'s FakeAdb).
 * Each rule matches the adb arguments after {@code -s SERIAL} and replays its responses
 * in order (the last one repeats). {@link #TIMEOUT} simulates a hung command.
 */
final class FakeExecutor implements Executor {

    static final Output TIMEOUT = new Output(Integer.MIN_VALUE, "", "");

    private final Map<Pattern, Deque<Output>> rules = new LinkedHashMap<>();
    final List<List<String>> calls = new ArrayList<>();
    final List<Duration> timeouts = new ArrayList<>();

    FakeExecutor on(String regex, Output... responses) {
        rules.put(Pattern.compile(regex), new ArrayDeque<>(List.of(responses)));
        return this;
    }

    static Output ok(String stdout) {
        return new Output(0, stdout, "");
    }

    static Output fail(int rc, String stderr) {
        return new Output(rc, "", stderr);
    }

    @Override
    public Output execute(List<String> argv, Duration timeout) throws TimeoutException {
        calls.add(List.copyOf(argv));
        timeouts.add(timeout);
        int skip = argv.size() > 2 && argv.get(1).equals("-s") ? 3 : 1;
        String cmd = String.join(" ", argv.subList(skip, argv.size()));
        for (Map.Entry<Pattern, Deque<Output>> r : rules.entrySet()) {
            if (r.getKey().matcher(cmd).find()) {
                Deque<Output> q = r.getValue();
                Output o = q.size() > 1 ? q.pollFirst() : q.peekFirst();
                if (o == TIMEOUT) {
                    throw new TimeoutException("fake timeout: " + cmd);
                }
                return o;
            }
        }
        return new Output(1, "", "FakeExecutor: no rule for '" + cmd + "'");
    }
}
