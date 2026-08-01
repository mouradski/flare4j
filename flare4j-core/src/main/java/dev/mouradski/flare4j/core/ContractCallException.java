package dev.mouradski.flare4j.core;

import java.util.Optional;

/**
 * A contract call reverted, and the reason could not be mapped to a more specific exception.
 *
 * <p>{@link #revertReason()} is empty when the node returned no reason data at all. That happens
 * for malformed calldata rather than for a business rejection: the EVM aborts before the contract
 * body runs, so there is nothing to decode. Such failures are genuinely not diagnosable from the
 * response alone, and this exception says so rather than inventing a cause.
 */
public class ContractCallException extends Flare4jException {

    private final String revertReason;

    public ContractCallException(String message) {
        this(message, null);
    }

    public ContractCallException(String message, String revertReason) {
        super(
                revertReason == null
                        ? message + " (the node returned no reason data, which usually means the calldata "
                                + "itself was malformed rather than the call being rejected on its merits)"
                        : message + ": " + revertReason);
        this.revertReason = revertReason;
    }

    /** The decoded {@code Error(string)} payload, when the node returned one. */
    public Optional<String> revertReason() {
        return Optional.ofNullable(revertReason);
    }
}
