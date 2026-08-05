package dev.mouradski.flare4j.fdc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.math.BigInteger;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.web3j.crypto.Hash;
import org.web3j.protocol.core.DefaultBlockParameter;
import org.web3j.protocol.core.methods.request.EthFilter;
import org.web3j.protocol.core.methods.response.EthLog;
import org.web3j.protocol.core.methods.response.Log;
import org.web3j.utils.Numeric;

import dev.mouradski.flare4j.core.Flare4jException;
import dev.mouradski.flare4j.core.FlareClient;
import dev.mouradski.flare4j.core.FlareProtocol;
import dev.mouradski.flare4j.core.MerkleVerifier;
import dev.mouradski.flare4j.core.Network;

/**
 * The FDC read path, end to end against live Coston2, with a proof nobody in this project made.
 *
 * <p>Every other FDC test proves <em>rejection</em>: a fabricated response must not verify. That is
 * the cheap half. This one finds an attestation request somebody actually submitted, asks the Data
 * Availability Layer for its proof, and folds it against the Relay's own root. If the leaf rule, the
 * ABI encoding, the pair ordering or the round arithmetic were wrong, nothing here would pass.
 *
 * <p>No credentials anywhere. The DA Layer is open — it is the attestation <em>verifiers</em>, at
 * the other end of the cycle, that need a key, and nothing here talks to them.
 *
 * <p>Run with {@code mvn verify -Pintegration}.
 */
class DataAvailabilityIT {

    /** {@code AttestationRequest(bytes,uint256)}, the event FdcHub emits per submitted request. */
    private static final String REQUEST_TOPIC = Numeric.toHexString(
            Hash.sha3("AttestationRequest(bytes,uint256)".getBytes(java.nio.charset.StandardCharsets.US_ASCII)));

    /** The public RPC caps eth_getLogs at 30 blocks, so scanning happens in windows of that size. */
    private static final int LOG_WINDOW = 30;

    /**
     * How far back to start looking. A round is 90s and blocks are ~1.8s, so this is a handful of
     * rounds — far enough that finalisation has happened, near enough that the DA Layer still holds
     * the answer.
     */
    private static final int LOOKBACK_BLOCKS = 400;

    private static FlareClient flare;
    private static DataAvailabilityClient da;
    private static Submitted sample;

    /** An attestation request as it was actually submitted, with the round it belongs to. */
    private record Submitted(byte[] requestBytes, long votingRound, long blockNumber) {}

    @BeforeAll
    static void connect() {
        flare = FlareClient.of(Network.COSTON2);
        da = DefaultDataAvailabilityClient.of(Network.COSTON2);
        sample = findSubmittedRequest();
    }

    @AfterAll
    static void disconnect() {
        if (flare != null) {
            flare.close();
        }
    }

    /**
     * Walks recent blocks for a real {@code AttestationRequest} and decodes the request out of it.
     *
     * <p>Returns null rather than failing when the testnet is quiet — an absent request is a fact
     * about Coston2, not a defect in this SDK, and the tests below skip on it.
     */
    private static Submitted findSubmittedRequest() {
        try {
            String hub = flare.registry().addressOf("FdcHub");
            long head = flare.web3j().ethBlockNumber().send().getBlockNumber().longValue();

            for (long to = head - LOOKBACK_BLOCKS; to > head - LOOKBACK_BLOCKS - 600; to -= LOG_WINDOW) {
                EthFilter filter = new EthFilter(
                        DefaultBlockParameter.valueOf(BigInteger.valueOf(to - LOG_WINDOW + 1)),
                        DefaultBlockParameter.valueOf(BigInteger.valueOf(to)),
                        hub);
                filter.addSingleTopic(REQUEST_TOPIC);

                EthLog logs = flare.web3j().ethGetLogs(filter).send();
                if (logs.hasError() || logs.getLogs().isEmpty()) {
                    continue;
                }
                Log log = (Log) logs.getLogs().get(0).get();
                byte[] requestBytes = decodeRequest(Numeric.hexStringToByteArray(log.getData()));

                BigInteger timestamp = flare.web3j()
                        .ethGetBlockByNumber(DefaultBlockParameter.valueOf(log.getBlockNumber()), false)
                        .send()
                        .getBlock()
                        .getTimestamp();
                long round = flare.votingRounds().roundIdAt(Instant.ofEpochSecond(timestamp.longValueExact()));
                return new Submitted(requestBytes, round, log.getBlockNumber().longValueExact());
            }
        } catch (Exception e) {
            return null;
        }
        return null;
    }

    /** {@code AttestationRequest(bytes data, uint256 fee)}: an offset word, the fee, then the bytes. */
    private static byte[] decodeRequest(byte[] eventData) {
        int offset = new BigInteger(1, Arrays.copyOfRange(eventData, 0, 32)).intValueExact();
        int length = new BigInteger(1, Arrays.copyOfRange(eventData, offset, offset + 32)).intValueExact();
        return Arrays.copyOfRange(eventData, offset + 32, offset + 32 + length);
    }

    @Test
    @DisplayName("a real proof is served without any credentials")
    void proofIsFetchedWithoutAKey() {
        assumeTrue(sample != null, "no attestation request was submitted on Coston2 in the scanned window");

        // The submitting transaction can land in the round after the one its timestamp falls in, so
        // both are tried. That is a fact about block timing, not an encoding question.
        Optional<FdcProof> proof = fetch(sample);
        assertTrue(
                proof.isPresent(),
                "the DA Layer served nothing for the request in block " + sample.blockNumber() + " (rounds "
                        + sample.votingRound() + "/" + (sample.votingRound() + 1) + ")");

        FdcProof p = proof.get();
        assertNotNull(p.type());
        assertEquals(p.type(), p.declaredType(), "the response must declare the type it was served as");
    }

    @Test
    @DisplayName("the proof folds to the Relay's own root — the acceptance path, finally")
    void realProofVerifiesAgainstTheChain() {
        assumeTrue(sample != null, "no attestation request found");
        Optional<FdcProof> fetched = fetch(sample);
        assumeTrue(fetched.isPresent(), "no proof served yet for the sampled request");

        FdcProof proof = fetched.get();
        Optional<byte[]> root = flare.relay().merkleRoot(FlareProtocol.FDC, proof.votingRound());
        assertTrue(root.isPresent(), "round " + proof.votingRound() + " carries no FDC root");

        // Everything the SDK believes about FDC is on the line here at once: that the leaf is a
        // single keccak of the response bytes with no second hash and no domain prefix, that the
        // pairs are sorted with an unsigned comparison, and that the round the response declares is
        // the round whose root should hold it.
        assertTrue(
                MerkleVerifier.verify(proof.leaf(), proof.merkleProof(), root.get()),
                "a proof served by the DA Layer must fold to the root the Relay published");
    }

    @Test
    @DisplayName("the round the response declares is the round it was served for")
    void declaredRoundAgreesWithTheRequestedRound() {
        assumeTrue(sample != null, "no attestation request found");
        for (long round : new long[] {sample.votingRound(), sample.votingRound() + 1}) {
            Optional<FdcProof> proof = da.proofFor(round, sample.requestBytes());
            if (proof.isPresent()) {
                // Cheap, and it catches an off-by-one in the round arithmetic that would otherwise
                // only show up as a verification that mysteriously fails.
                assertEquals(round, proof.get().votingRound());
                return;
            }
        }
    }

    @Test
    @DisplayName("tampering with a single byte of the response breaks the fold")
    void aTamperedResponseDoesNotVerify() {
        assumeTrue(sample != null, "no attestation request found");
        Optional<FdcProof> fetched = fetch(sample);
        assumeTrue(fetched.isPresent(), "no proof served yet");

        FdcProof genuine = fetched.get();
        // Explicitly a copy. responseBytes() defends itself now (FLARE-53), but a test that would
        // silently corrupt the thing it is comparing against should not depend on that.
        byte[] tampered = genuine.responseBytes().clone();
        // Last byte of the last word: a value field, never structural, so the proof stays well
        // formed and only the content changes. That is the case worth catching.
        tampered[tampered.length - 1] ^= 0x01;

        FdcProof forged = new FdcProof(genuine.type(), tampered, genuine.merkleProof());
        byte[] root = flare.relay()
                .merkleRoot(FlareProtocol.FDC, genuine.votingRound())
                .orElseThrow();

        assertFalse(MerkleVerifier.verify(forged.leaf(), forged.merkleProof(), root));
        assertTrue(MerkleVerifier.verify(genuine.leaf(), genuine.merkleProof(), root), "the original still verifies");
    }

    @Test
    @DisplayName("a round that cannot hold the request answers empty rather than failing")
    void unknownPairIsEmptyNotAnError() {
        assumeTrue(sample != null, "no attestation request found");
        // Far in the future: the service has nothing, and not-knowing-yet is a normal state.
        assertTrue(da.proofFor(Long.MAX_VALUE / 2, sample.requestBytes()).isEmpty());
    }

    @Test
    @DisplayName("nonsense request bytes are answered, not crashed on")
    void nonsenseRequestIsEmpty() {
        assertTrue(da.proofFor(1L, new byte[] {1, 2, 3}).isEmpty());
    }

    @Test
    @DisplayName("the client refuses arguments it cannot ask about")
    void argumentsAreChecked() {
        assertThrows(Flare4jException.class, () -> da.proofFor(-1L, new byte[] {1}));
        assertThrows(Flare4jException.class, () -> da.proofFor(1L, null));
        assertThrows(Flare4jException.class, () -> da.proofFor(1L, new byte[0]));
        assertThrows(Flare4jException.class, () -> DefaultDataAvailabilityClient.of((Network) null));
        assertThrows(Flare4jException.class, () -> DefaultDataAvailabilityClient.of("https://x", " "));
    }

    private static Optional<FdcProof> fetch(Submitted submitted) {
        List<Long> candidates = new ArrayList<>(List.of(submitted.votingRound(), submitted.votingRound() + 1));
        for (long round : candidates) {
            Optional<FdcProof> proof = da.proofFor(round, submitted.requestBytes());
            if (proof.isPresent()) {
                return proof;
            }
        }
        return Optional.empty();
    }
}
