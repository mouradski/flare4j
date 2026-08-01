package dev.mouradski.flare4j.fdc;

/**
 * Reads attestation rounds from the Flare Data Connector and verifies their Merkle proofs.
 *
 * <p>Scope is deliberately read-side only. Submitting an attestation request is a signed
 * transaction and is not part of this interface: that needs an explicit key-management design.
 *
 * <p>Implementation lands in issue FLARE-19. The exact encoding of each attestation type
 * (EVMTransaction, Web2Json, Payment, AddressValidity, XRPPaymentNonexistence) is intricate enough
 * that it should be written against the specification, not from memory.
 */
public interface FdcClient {

    /** Voting round currently open. One round lasts 90 seconds. */
    long currentVotingRound();

    /** Whether a round has been finalised and its Merkle root published. */
    boolean isRoundFinalised(long votingRound);
}
