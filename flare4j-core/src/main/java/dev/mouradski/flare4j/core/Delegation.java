package dev.mouradski.flare4j.core;

import java.math.BigDecimal;
import java.math.BigInteger;

/**
 * One delegation of vote power to one address.
 *
 * @param delegate the address receiving the vote power
 * @param bips the share in basis points, where 10000 is the whole balance
 */
public record Delegation(String delegate, BigInteger bips) {

    /** 100% expressed in basis points. */
    public static final BigInteger FULL_BIPS = BigInteger.valueOf(10_000);

    public Delegation {
        if (delegate == null || delegate.isBlank()) {
            throw new IllegalArgumentException("delegate must not be blank");
        }
        if (bips == null || bips.signum() < 0) {
            throw new IllegalArgumentException("bips must not be null or negative");
        }
    }

    /** The share as a percentage, exact. 2500 bips gives 25. */
    public BigDecimal percent() {
        return new BigDecimal(bips).movePointLeft(2);
    }

    @Override
    public String toString() {
        return delegate + " " + percent().stripTrailingZeros().toPlainString() + "%";
    }
}
