package dev.mouradski.flare4j.core;

/**
 * No Merkle root is published for this protocol and round.
 *
 * <p>The Relay does not revert when asked about a round it knows nothing about — a round still in
 * progress, one far in the future, or an unknown protocol id all come back as thirty-two zero
 * bytes, in a perfectly well-formed response. Treating that as a real root would mean verifying
 * proofs against nothing and accepting every one of them, so it is raised here instead.
 */
public class RoundNotFinalizedException extends Flare4jException {

    private final FlareProtocol protocol;
    private final long roundId;

    public RoundNotFinalizedException(FlareProtocol protocol, long roundId) {
        super("No " + protocol + " Merkle root is published for voting round " + roundId
                + ". The round may still be open, may lie in the future, or may never have been "
                + "finalised. Check isFinalized() before reading a root.");
        this.protocol = protocol;
        this.roundId = roundId;
    }

    public FlareProtocol protocol() {
        return protocol;
    }

    public long roundId() {
        return roundId;
    }
}
