package dev.mouradski.flare4j.ftso;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;

import dev.mouradski.flare4j.core.Amount;

/**
 * One reading of an FTSO price feed.
 *
 * <p>The raw {@code value} / {@code decimals} pair is what the contract returns; callers should use
 * {@link #asBigDecimal()} rather than doing the scaling themselves.
 *
 * <p>{@code timestamp} is exposed on purpose: a price with no freshness information is dangerous to
 * act on. Use {@link #age()} to decide whether the reading is still acceptable for your use case.
 *
 * @param feedId    the feed identifier this value was read for
 * @param value     raw integer value as returned on chain
 * @param decimals  number of decimals declared by the feed
 * @param timestamp when the feed was last updated on chain
 */
public record FeedValue(String feedId, BigInteger value, int decimals, Instant timestamp) {

    public FeedValue {
        if (feedId == null || feedId.isBlank()) {
            throw new IllegalArgumentException("feedId must not be blank");
        }
        if (value == null) {
            throw new IllegalArgumentException("value must not be null");
        }
        if (timestamp == null) {
            throw new IllegalArgumentException("timestamp must not be null");
        }
    }

    /** The price as an exact decimal number. */
    public BigDecimal asBigDecimal() {
        return Amount.scaled(value, decimals);
    }

    /** How old this reading is, relative to now. */
    public Duration age() {
        return Duration.between(timestamp, Instant.now());
    }

    /** Convenience check for a staleness threshold chosen by the caller. */
    public boolean isOlderThan(Duration threshold) {
        return age().compareTo(threshold) > 0;
    }
}
