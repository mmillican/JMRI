package jmri.jmrit.railops.api;

import java.time.Duration;
import java.util.Random;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class BackoffTest {

    @Test
    public void ceilingDoublesUpToCap() {
        Backoff b = new Backoff(Duration.ofSeconds(15), Duration.ofMinutes(15), new Random(1));

        assertEquals(15_000, b.ceiling(0));
        assertEquals(30_000, b.ceiling(1));
        assertEquals(480_000, b.ceiling(5));
        assertEquals(900_000, b.ceiling(6), "capped at 15 minutes");
        assertEquals(900_000, b.ceiling(1000), "large attempts do not overflow");
    }

    @Test
    public void delayIsWithinCeiling() {
        Backoff b = new Backoff(Duration.ofSeconds(15), Duration.ofMinutes(15), new Random(42));

        for (int attempt = 0; attempt < 20; attempt++) {
            for (int i = 0; i < 50; i++) {
                long d = b.delay(attempt).toMillis();
                assertTrue(d >= 0 && d <= b.ceiling(attempt), "attempt " + attempt + " gave " + d);
            }
        }
    }

    @Test
    public void rejectsBadConfiguration() {
        assertThrows(IllegalArgumentException.class,
                () -> new Backoff(Duration.ZERO, Duration.ofMinutes(1), new Random()));
        assertThrows(IllegalArgumentException.class,
                () -> new Backoff(Duration.ofMinutes(2), Duration.ofMinutes(1), new Random()));
    }
}
