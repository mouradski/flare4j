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
 * {@link #asBigDecimal()} rather than doing the scaling themselves. {@code decimals} is a signed
 * {@code int8} on chain and is stored signed here — observed values on Coston2 range from 2 (BTC)
 * to 11 (SHIB), so hardcoding a scale is always wrong.
 *
 * <h2>What {@code lastUpdatedBlockTime} is, and what it is not</h2>
 *
 * <p>It is the timestamp of the <em>block</em> in which the feed was last written. It is
 * <strong>not</strong> the age of the price.
 *
 * <p>Measured on Coston2: this value is identical across all 63 feeds read in the same block, and
 * it tracks the chain clock rather than the price. FLR/USD was observed pinned at {@code 619004}
 * across four consecutive calls spanning roughly 20 seconds while this timestamp advanced by 18
 * seconds.
 *
 * <p>So a staleness guard built on it would report every feed as perfectly fresh forever, including
 * a frozen one — a false sense of safety, which is worse than no guard at all. That is why this
 * record deliberately exposes no {@code age()} or {@code isOlderThan()} method. Detecting a stuck
 * feed requires comparing values across two readings; that is a different mechanism and is not
 * solved here.
 *
 * @param feedId               the feed this value was read for
 * @param value                raw integer value as returned on chain
 * @param decimals             signed number of decimals declared by the feed
 * @param lastUpdatedBlockTime timestamp of the block in which the feed was last written
 */
public record FeedValue(String feedId, BigInteger value, int decimals, Instant lastUpdatedBlockTime) {

    public FeedValue {
        if (feedId == null || feedId.isBlank()) {
            throw new IllegalArgumentException("feedId must not be blank");
        }
        if (value == null) {
            throw new IllegalArgumentException("value must not be null");
        }
        if (lastUpdatedBlockTime == null) {
            throw new IllegalArgumentException("lastUpdatedBlockTime must not be null");
        }
    }

    /** The price as an exact decimal number. Never a {@code double}. */
    public BigDecimal asBigDecimal() {
        return Amount.scaled(value, decimals);
    }

    /**
     * How far the block clock of the last feed write sits behind the local clock.
     *
     * <p>Read the class documentation before using this. It detects an RPC node lagging behind the
     * chain; it does <strong>not</strong> detect a feed whose price has stopped moving. A large
     * value means the endpoint is behind. A small value means nothing at all about price freshness.
     */
    public Duration blockTimeLag() {
        return Duration.between(lastUpdatedBlockTime, Instant.now());
    }
}
