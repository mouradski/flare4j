package dev.mouradski.flare4j.core;

import java.math.BigInteger;

/** How an account has chosen to delegate its vote power. */
public enum DelegationMode {

    /** Nothing delegated. The account keeps its full vote power. */
    NOT_SET(0),

    /** Delegated as a share of the balance, in basis points. This is what FTSO delegation uses. */
    PERCENTAGE(1),

    /** Delegated as explicit amounts rather than shares. */
    AMOUNT(2);

    private final int value;

    DelegationMode(int value) {
        this.value = value;
    }

    public int value() {
        return value;
    }

    /**
     * Maps the raw on-chain value.
     *
     * @throws Flare4jException on an unknown mode — that means the protocol grew one and this SDK
     *     is out of date, which is worth surfacing rather than guessing at
     */
    public static DelegationMode fromValue(BigInteger raw) {
        if (raw == null) {
            throw new Flare4jException("delegation mode must not be null");
        }
        for (DelegationMode m : values()) {
            if (raw.intValue() == m.value && raw.bitLength() < 32) {
                return m;
            }
        }
        throw new Flare4jException("Unknown delegation mode " + raw
                + ". flare4j knows 0 (not set), 1 (percentage) and 2 (amount); the protocol may have "
                + "added another.");
    }
}
