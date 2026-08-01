package dev.mouradski.flare4j.core;

/**
 * A contract name did not resolve to a real address.
 *
 * <p>The Flare contract registry never reverts on an unknown name: it returns the zero address,
 * silently, in a perfectly well-formed response. Worse, calling the zero address does not revert
 * either — it succeeds and returns empty data, so the mistake surfaces much later as an opaque ABI
 * decoding failure.
 *
 * <p>flare4j therefore checks for the zero address at resolution time and raises this instead.
 */
public class ContractNotRegisteredException extends Flare4jException {

    private final String contractName;
    private final Network network;

    public ContractNotRegisteredException(String contractName, Network network) {
        super("Contract '" + contractName + "' is not registered on " + network
                + ". Registry lookups are case-sensitive and are not trimmed, so check the exact "
                + "spelling first — 'ftsoV2' and 'FtsoV2 ' both resolve to the zero address, "
                + "as does any unknown name.");
        this.contractName = contractName;
        this.network = network;
    }

    public String contractName() {
        return contractName;
    }

    public Network network() {
        return network;
    }
}
