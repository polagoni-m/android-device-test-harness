package dev.dth.harness.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import dev.dth.harness.trace.Requirement;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ScrubberTest {

    private final Scrubber s = new Scrubber("/home/alice", "alice", "devbox");

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
        "/home/alice/ws/app/build/dth-probe.apk     | ~/ws/app/build/dth-probe.apk",
        "alice@devbox:~$ ./gradlew test             | user@host:~$ ./gradlew test",
        "<testsuite hostname=\"devbox\" tests=\"3\"> | <testsuite hostname=\"host\" tests=\"3\">",
        "devboxes are not the host                  | devboxes are not the host",
        "nothing to hide                            | nothing to hide",
    })
    @Requirement("DTH-ART-001")
    void hostIdentifiersAreReplaced(String in, String expected) {
        assertEquals(expected, s.scrub(in));
    }

    @Test
    @Requirement("DTH-ART-001")
    void otherUsersHomeUnderSameNameIsScrubbed() {
        Scrubber other = new Scrubber("/root", "alice", "x");
        assertEquals("~/ws", other.scrub("/home/alice/ws"));
    }

    @Test
    @Requirement("DTH-ART-001")
    void thisHostScrubberRemovesTheRealHome() {
        String home = System.getProperty("user.home");
        assertFalse(Scrubber.forThisHost().scrub("path " + home + "/x").contains(home));
    }
}
