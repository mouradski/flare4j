package dev.mouradski.flare4j.ftso;

import java.math.BigInteger;
import java.util.Optional;

import dev.mouradski.flare4j.core.Flare4jException;

/**
 * Reading this feed would cost money, so flare4j refuses rather than pay silently.
 *
 * <p>The FTSO read methods are {@code payable}, and the fee is enforced inside the EVM rather than
 * at the RPC layer — an {@code eth_call} executes that check like any other. Every feed is
 * configured at zero fee today, but the protocol's default fee is one wei and cannot be set to
 * zero, so a category that is not explicitly configured would become chargeable.
 *
 * <p>Paying from an SDK has to be a deliberate decision by the developer, never a side effect of
 * calling something named {@code getFeed}. flare4j therefore stops here.
 */
public class FeeRequiredException extends Flare4jException {

    private final BigInteger feeWei;

    public FeeRequiredException(FeedId feedId, BigInteger feeWei) {
        super("Reading feed " + feedId + " requires a fee"
                + (feeWei == null || feeWei.signum() < 0
                        ? " (amount could not be read back)"
                        : " of " + feeWei + " wei")
                + ". flare4j is read-only and will not send a paying transaction on your behalf. "
                + "Check the amount with calculateFee() and handle the payment explicitly if you intend to.");
        this.feeWei = feeWei;
    }

    /** The fee in wei, or empty when it could not be read back while handling the failure. */
    public Optional<BigInteger> feeWei() {
        return feeWei == null || feeWei.signum() < 0 ? Optional.empty() : Optional.of(feeWei);
    }
}
