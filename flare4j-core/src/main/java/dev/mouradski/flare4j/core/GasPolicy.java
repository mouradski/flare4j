package dev.mouradski.flare4j.core;

import java.math.BigInteger;

/**
 * The ceilings a transaction must respect before flare4j will sign it.
 *
 * <p>Mandatory, with no default. A gas estimate that comes back absurd — because the call would
 * revert deep in a loop, because the node is misbehaving, because the contract changed — is the
 * classic way an automated sender empties an account. flare4j refuses to sign rather than find out.
 *
 * <p>Both limits are checked before signing, so a rejection costs nothing at all.
 *
 * <p><b>This bounds fees, not value.</b> It cannot stop an {@link UnsignedCall} that carries the
 * whole balance — how much to send is the caller's decision, and a policy silently capping it would
 * be worse than not having one. If you need a ceiling on value, check {@code call.valueWei()}
 * yourself before handing the call over.
 *
 * @param maxGasLimit the largest gas limit that may be set on a transaction
 * @param maxFeePerGasWei the largest total fee per unit of gas, base plus priority
 */
public record GasPolicy(BigInteger maxGasLimit, BigInteger maxFeePerGasWei) {

    public GasPolicy {
        if (maxGasLimit == null || maxGasLimit.signum() <= 0) {
            throw new Flare4jException("maxGasLimit must be positive");
        }
        if (maxFeePerGasWei == null || maxFeePerGasWei.signum() <= 0) {
            throw new Flare4jException("maxFeePerGasWei must be positive");
        }
    }

    public static GasPolicy of(long maxGasLimit, BigInteger maxFeePerGasWei) {
        return new GasPolicy(BigInteger.valueOf(maxGasLimit), maxFeePerGasWei);
    }

    /**
     * The worst this policy can cost in FEES for a single transaction, in wei.
     *
     * <p>Says nothing about the value a transaction may carry, which this policy does not bound.
     */
    public BigInteger worstCaseFeeWei() {
        return maxGasLimit.multiply(maxFeePerGasWei);
    }
}
