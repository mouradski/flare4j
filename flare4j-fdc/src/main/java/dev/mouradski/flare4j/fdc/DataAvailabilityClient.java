package dev.mouradski.flare4j.fdc;

import java.util.Optional;

/**
 * Fetches finalised attestation responses and their Merkle proofs from the Data Availability Layer.
 *
 * <p>The DA Layer sits at the <em>end</em> of the FDC cycle. A request is prepared by a verifier,
 * submitted to the FdcHub, agreed on during a voting round, and only then does this service serve
 * the response and the proof that places it in the round's tree.
 *
 * <p>It is open: a POST with no credentials is answered on all four networks. It is easy to confuse
 * with the attestation <em>verifier</em> servers, which sit at the other end, build the request and
 * its message integrity code, and do require an API key — but nothing here talks to those.
 *
 * <pre>{@code
 * DataAvailabilityClient da = DefaultDataAvailabilityClient.of(Network.COSTON2);
 * Optional<FdcProof> proof = da.proofFor(1416659L, requestBytes);
 * }</pre>
 */
public interface DataAvailabilityClient {

    /**
     * The proof for one attestation request in one voting round.
     *
     * <p>Empty is a normal, expected answer, not an error. It means the DA Layer has nothing to
     * offer for that pair — most often because the round has not been finalised yet, but equally
     * because the request was never submitted, was submitted in a different round, or was rejected
     * by consensus. The service does not distinguish between those, so neither does this.
     *
     * @param votingRoundId the round the request was submitted in
     * @param requestBytes the exact ABI-encoded request, as passed to {@code FdcHub}
     * @throws dev.mouradski.flare4j.core.Flare4jException if the service is unreachable, refuses the
     *     call, or answers with something that is not a proof. Those are failures to be retried or
     *     investigated, and are deliberately not folded into an empty result.
     */
    Optional<FdcProof> proofFor(long votingRoundId, byte[] requestBytes);
}
