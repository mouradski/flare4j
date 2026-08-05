package dev.mouradski.flare4j.fdc;

import java.math.BigInteger;
import java.util.Optional;

import dev.mouradski.flare4j.core.RoundStatus;
import dev.mouradski.flare4j.core.UnsignedCall;

/**
 * Reads the Flare Data Connector.
 *
 * <h2>What this covers, and what it deliberately does not</h2>
 *
 * <p>flare4j <strong>consumes</strong> an attestation proof; it does not obtain one. Fetching a
 * proof means calling the Data Availability Layer, which requires an API key, and building a
 * submittable request means calling the verifier service, which requires another. Submitting the
 * request is then a signed transaction carrying value.
 *
 * <p>What remains is more than it sounds, and all of it works with no credentials at all: round
 * arithmetic, finalisation, Merkle roots, the request fee — which is computable from the first 64
 * bytes of a request alone — and full local verification of a proof the caller supplies.
 *
 * <p>Verify locally first. It costs nothing, needs no RPC round trip and can be tested
 * exhaustively. The on-chain {@code verify*} methods check the same root and are useful only as a
 * parity check.
 */
public interface FdcClient {

    /** The voting round in progress, according to the chain's clock. */
    long currentRound();

    /**
     * Whether a round has a published Merkle root, and if not, why.
     *
     * <p>Worth reading before waiting on a round: FDC rounds have permanent gaps, and one of those
     * will never finalise no matter how long you poll.
     */
    RoundStatus roundStatus(long votingRound);

    /** The FDC Merkle root of a round, when one was published. */
    Optional<byte[]> merkleRoot(long votingRound);

    /**
     * What an attestation of this type and source costs to request, in wei.
     *
     * <p>Computable offline from the type and source alone — no verifier needed. Empty means the
     * combination is not supported on this network.
     *
     * <p>Never assume a value: fees differ per pair, per network, and change over time. On Coston2
     * most pairs cost 1000 wei while {@code Web2Json/testIgnite} costs 1e18.
     */
    Optional<BigInteger> requestFee(AttestationType type, SourceId source);

    /**
     * The fee for a request the caller already holds in full.
     *
     * <p>Only the first 64 bytes are read, so trailing request data is irrelevant.
     */
    Optional<BigInteger> requestFee(byte[] abiEncodedRequest);

    /**
     * Assembles the transaction that would submit a request — target, calldata and fee — without
     * signing it.
     *
     * <p>This is how far a read-only SDK can go, and it is further than it might seem. flare4j
     * resolves the FdcHub, encodes the call and reads the exact fee the contract will demand. What
     * it cannot do is produce the request bytes in the first place — those embed a message
     * integrity code computed over the attestation response, which only the verifier service can
     * generate — nor sign and broadcast the result.
     *
     * @param abiEncodedRequest the request bytes obtained from a verifier
     * @throws dev.mouradski.flare4j.core.Flare4jException if the type and source pair is not
     *     supported on this network, in which case the submission would be rejected on chain
     */
    UnsignedCall prepareSubmission(byte[] abiEncodedRequest);

    /**
     * Verifies a proof against the round's published root, without a network round trip beyond
     * reading that root.
     *
     * <p>Checks three things, all of them necessary: that the round has a root at all, that the
     * response's declared attestation type matches the one claimed, and that the Merkle proof
     * folds to the root.
     */
    boolean verify(FdcProof proof);

    /**
     * Asks the deployed {@code FdcVerification} contract whether this proof holds.
     *
     * <p>The counterpart to {@link #verify(FdcProof)}, which folds the proof locally. Both answer
     * the same question and must always agree; a disagreement is a bug in this SDK, not a fact
     * about the chain, which is what makes running them side by side worth the round trip.
     *
     * <p>Prefer the local one for anything hot. This exists to settle disputes, to check the SDK
     * against the contract, and for callers who want the chain's own word before acting on a proof.
     *
     * <p><b>{@code false} carries no diagnosis.</b> The contract returns it for a wrong leaf, a
     * wrong type id, a round that has not finalised and a proof from another round alike — it never
     * reverts to explain. When it does revert, the calldata was malformed, and that is this SDK's
     * fault rather than the caller's: it is raised rather than folded into {@code false}.
     */
    boolean verifyOnChain(FdcProof proof);
}
