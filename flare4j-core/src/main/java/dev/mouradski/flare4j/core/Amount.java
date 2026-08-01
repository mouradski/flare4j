package dev.mouradski.flare4j.core;

import java.math.BigDecimal;
import java.math.BigInteger;

/**
 * Conversions between raw on-chain integers and decimal amounts.
 *
 * <p>Everything here goes through {@link BigDecimal}. {@code double} is never used and must never
 * be introduced: a price feed or a token balance silently losing precision is the kind of bug that
 * surfaces only once real value is at stake.
 */
public final class Amount {

    /** Native tokens (FLR, SGB, C2FLR, CFLR) and WNat all use 18 decimals. */
    public static final int NATIVE_DECIMALS = 18;

    private Amount() {
    }

    /** Converts a native amount (e.g. {@code 1.5} FLR) to wei. */
    public static BigInteger toWei(BigDecimal nativeAmount) {
        requireNonNull(nativeAmount, "nativeAmount");
        return nativeAmount.movePointRight(NATIVE_DECIMALS).toBigIntegerExact();
    }

    /** Converts wei to a native amount. */
    public static BigDecimal fromWei(BigInteger wei) {
        requireNonNull(wei, "wei");
        return new BigDecimal(wei).movePointLeft(NATIVE_DECIMALS);
    }

    /**
     * Scales a raw on-chain value by its declared number of decimals.
     *
     * <p>This is the conversion FTSO feed values need: a feed returns {@code (value, decimals)} and
     * the caller wants a decimal number. Exact, no rounding.
     *
     * @param value    raw integer value as returned by the contract
     * @param decimals number of decimals the feed declares; may be negative for very large values
     */
    public static BigDecimal scaled(BigInteger value, int decimals) {
        requireNonNull(value, "value");
        return new BigDecimal(value).movePointLeft(decimals);
    }

    private static void requireNonNull(Object o, String name) {
        if (o == null) {
            throw new Flare4jException(name + " must not be null");
        }
    }
}
