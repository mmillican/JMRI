package jmri.jmrit.railops.api;

import java.time.Duration;
import java.util.Random;

/**
 * Exponential backoff with full jitter for retryable failures
 * ({@link ApiException#isRetryable()}). Never used for auth failures.
 * <p>
 * Attempt {@code n} (from 0) waits a random time in
 * {@code [0, min(cap, base * 2^n)]}. The jitter keeps many installations from
 * retrying in step after an outage.
 */
public final class Backoff {

    public static final Duration DEFAULT_BASE = Duration.ofSeconds(15);
    public static final Duration DEFAULT_CAP = Duration.ofMinutes(15);

    private final long _baseMillis;
    private final long _capMillis;
    private final Random _random;

    public Backoff() {
        this(DEFAULT_BASE, DEFAULT_CAP, new Random());
    }

    public Backoff(Duration base, Duration cap, Random random) {
        if (base.isNegative() || base.isZero() || cap.compareTo(base) < 0) {
            throw new IllegalArgumentException("need 0 < base <= cap");
        }
        _baseMillis = base.toMillis();
        _capMillis = cap.toMillis();
        _random = random;
    }

    /**
     * @param attempt how many retries have already failed, from 0
     * @return how long to wait before the next try
     */
    public Duration delay(int attempt) {
        return Duration.ofMillis((long) (_random.nextDouble() * ceiling(attempt)));
    }

    /**
     * @param attempt how many retries have already failed, from 0
     * @return the longest delay {@link #delay(int)} can return for this attempt
     */
    public long ceiling(int attempt) {
        int shift = Math.max(0, Math.min(attempt, 30));
        long ceiling = _baseMillis << shift;
        return (ceiling <= 0 || ceiling > _capMillis) ? _capMillis : ceiling;
    }
}
