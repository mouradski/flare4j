package dev.mouradski.flare4j.core;

import java.math.BigInteger;
import java.util.List;

/**
 * Everything an account has delegated.
 *
 * <p>Flare caps an account at a small number of simultaneous delegates, so this list is short.
 *
 * @param mode how the delegation is expressed
 * @param delegations one entry per delegate, in the order the contract returned them
 */
public record DelegationInfo(DelegationMode mode, List<Delegation> delegations) {

    public DelegationInfo {
        if (mode == null) {
            throw new IllegalArgumentException("mode must not be null");
        }
        delegations = delegations == null ? List.of() : List.copyOf(delegations);
    }

    public static DelegationInfo none() {
        return new DelegationInfo(DelegationMode.NOT_SET, List.of());
    }

    public boolean isDelegating() {
        return !delegations.isEmpty();
    }

    /**
     * Total share delegated, in basis points.
     *
     * <p>Only meaningful for {@link DelegationMode#PERCENTAGE}; under {@link DelegationMode#AMOUNT}
     * the figures are token amounts rather than shares, and summing them as bips is nonsense.
     */
    public BigInteger totalBips() {
        if (mode != DelegationMode.PERCENTAGE) {
            throw new Flare4jException("totalBips() only makes sense for PERCENTAGE delegation, "
                    + "this account uses " + mode + " — under AMOUNT mode the figures are token "
                    + "amounts, not shares.");
        }
        return delegations.stream().map(Delegation::bips).reduce(BigInteger.ZERO, BigInteger::add);
    }
}
