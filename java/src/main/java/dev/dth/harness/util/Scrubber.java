package dev.dth.harness.util;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Removes host-identifying strings (home directory, user name, host name) from text
 * before it is written into a committed artifact. Port of {@code dth/scrub.py}.
 */
public final class Scrubber {

    private record Rule(Pattern pattern, String replacement) {
    }

    private final List<Rule> rules = new ArrayList<>();

    public Scrubber(String home, String user, String host) {
        if (home != null && !home.isEmpty() && !home.equals("/")) {
            rules.add(new Rule(Pattern.compile(Pattern.quote(home)), "~"));
        }
        if (user != null && !user.isEmpty() && host != null && !host.isEmpty()) {
            rules.add(new Rule(Pattern.compile(Pattern.quote(user + "@" + host)), "user@host"));
        }
        if (host != null && host.length() > 2) {
            rules.add(new Rule(Pattern.compile("\\b" + Pattern.quote(host) + "\\b"), "host"));
        }
        if (user != null && user.length() > 2) {
            rules.add(new Rule(Pattern.compile("/home/" + Pattern.quote(user) + "\\b"), "~"));
        }
    }

    /** Scrubber for the machine this JVM runs on. */
    public static Scrubber forThisHost() {
        String host;
        try {
            host = InetAddress.getLocalHost().getHostName();
        } catch (UnknownHostException e) {
            host = System.getenv().getOrDefault("HOSTNAME", "");
        }
        return new Scrubber(System.getProperty("user.home"), System.getProperty("user.name"), host);
    }

    public String scrub(String text) {
        String out = text;
        for (Rule r : rules) {
            out = r.pattern().matcher(out).replaceAll(Matcher.quoteReplacement(r.replacement()));
        }
        return out;
    }
}
