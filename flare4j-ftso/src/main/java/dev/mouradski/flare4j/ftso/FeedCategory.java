package dev.mouradski.flare4j.ftso;

import dev.mouradski.flare4j.core.Flare4jException;

/**
 * The leading byte of a feed id.
 *
 * <p>Note that {@link #CUSTOM} is {@code 0x21}, not {@code 0x05} — some third-party write-ups get
 * this wrong.
 */
public enum FeedCategory {
    CRYPTO((byte) 0x01),
    FOREX((byte) 0x02),
    COMMODITY((byte) 0x03),
    STOCK((byte) 0x04),

    /**
     * Custom feeds. The 20 bytes following this marker are a hash of the asset string, not ASCII,
     * and the derivation is not publicly specified. flare4j therefore cannot build a custom feed id
     * from a name, and reading one goes through a separate {@code IICustomFeed} contract.
     */
    CUSTOM((byte) 0x21);

    private final byte value;

    FeedCategory(byte value) {
        this.value = value;
    }

    public byte value() {
        return value;
    }

    public static FeedCategory fromValue(byte value) {
        for (FeedCategory c : values()) {
            if (c.value == value) {
                return c;
            }
        }
        throw new Flare4jException(String.format("Unknown feed category 0x%02x", value));
    }
}
