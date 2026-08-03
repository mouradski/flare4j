package dev.mouradski.flare4j.fdc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import dev.mouradski.flare4j.core.Flare4jException;
import dev.mouradski.flare4j.core.FlareClient;
import dev.mouradski.flare4j.core.FlareProtocol;
import dev.mouradski.flare4j.core.Network;
import dev.mouradski.flare4j.core.RoundStatus;
import dev.mouradski.flare4j.core.UnsignedCall;

/**
 * FDC reads against the live Coston2 network.
 *
 * <p>Run with {@code mvn verify -Pintegration}.
 */
class FdcClientIT {

    private static FlareClient flare;
    private static FdcClient fdc;

    @BeforeAll
    static void connect() {
        flare = FlareClient.of(Network.COSTON2);
        fdc = DefaultFdcClient.of(flare);
    }

    @AfterAll
    static void disconnect() {
        if (flare != null) {
            flare.close();
        }
    }

    @Test
    @DisplayName("the fee is readable offline from the type and source alone")
    void feeFromTypeAndSource() {
        // The whole submission flow needs a verifier key — except this. The contract keys the fee
        // on the first 64 bytes of a request, which are just the two identifiers.
        assertEquals(
                Optional.of(BigInteger.valueOf(1000)),
                fdc.requestFee(AttestationType.EVM_TRANSACTION, SourceId.TEST_ETH));
    }

    @Test
    @DisplayName("fees are not uniform, so none of them may be hardcoded")
    void feesVary() {
        // Most pairs cost 1000 wei on Coston2 and this one costs a million times more. Mainnet is
        // different again, and the values have changed over time.
        Optional<BigInteger> expensive = fdc.requestFee(AttestationType.WEB2_JSON, SourceId.of("testIgnite"));
        assertTrue(expensive.isPresent());
        assertEquals(new BigInteger("1000000000000000000"), expensive.get());

        Optional<BigInteger> ordinary = fdc.requestFee(AttestationType.WEB2_JSON, SourceId.PUBLIC_WEB2);
        assertEquals(Optional.of(BigInteger.valueOf(1000)), ordinary);
    }

    @Test
    @DisplayName("an unsupported pair reads as empty rather than as free")
    void unsupportedPairIsEmpty() {
        // Zero is the contract's own way of saying unsupported, so empty is the faithful mapping.
        // Reporting it as a fee of zero would suggest the request is free rather than impossible.
        assertEquals(Optional.empty(), fdc.requestFee(AttestationType.EVM_TRANSACTION, SourceId.TEST_XRP));
        assertEquals(Optional.empty(), fdc.requestFee(AttestationType.PAYMENT, SourceId.of("neverAnActualSource")));
    }

    @Test
    @DisplayName("only the first 64 bytes of a request decide the fee")
    void feeIgnoresTrailingRequestData() {
        byte[] prefixOnly = DefaultFdcClient.requestPrefix(AttestationType.EVM_TRANSACTION, SourceId.TEST_ETH);
        byte[] padded = new byte[224];
        System.arraycopy(prefixOnly, 0, padded, 0, 64);

        assertEquals(fdc.requestFee(prefixOnly), fdc.requestFee(padded));
        assertEquals(Optional.of(BigInteger.valueOf(1000)), fdc.requestFee(padded));
    }

    @Test
    @DisplayName("a request shorter than 64 bytes is refused locally")
    void shortRequestRefused() {
        assertThrows(Flare4jException.class, () -> fdc.requestFee(new byte[63]));
        assertThrows(Flare4jException.class, () -> fdc.requestFee((byte[]) null));
    }

    @Test
    @DisplayName("a submission is assembled but never signed")
    void prepareSubmission() {
        byte[] request = new byte[96];
        System.arraycopy(
                DefaultFdcClient.requestPrefix(AttestationType.EVM_TRANSACTION, SourceId.TEST_ETH), 0, request, 0, 64);

        UnsignedCall tx = fdc.prepareSubmission(request);

        assertEquals(flare.registry().fdcHub(), tx.to());
        assertEquals(BigInteger.valueOf(1000), tx.valueWei());
        // requestAttestation(bytes) — the selector is the first four bytes of the calldata.
        assertTrue(tx.dataHex().startsWith("0x"));
        assertTrue(tx.data().length > 64, "calldata should carry the request");
    }

    @Test
    @DisplayName("preparing a submission for an unsupported pair fails early")
    void prepareSubmissionRefusesUnsupportedPair() {
        byte[] request = new byte[64];
        System.arraycopy(
                DefaultFdcClient.requestPrefix(AttestationType.EVM_TRANSACTION, SourceId.TEST_XRP), 0, request, 0, 64);

        // Better to refuse here than to hand back a transaction the chain will reject.
        Flare4jException e = assertThrows(Flare4jException.class, () -> fdc.prepareSubmission(request));
        assertTrue(e.getMessage().contains("not supported"));
    }

    @Test
    @DisplayName("the current round agrees with what the Relay itself computes")
    void currentRoundAgreesWithChain() {
        long local = fdc.currentRound();
        long fromChain = flare.relay()
                .votingRoundIdAt(flare.votingRounds().headBlockTime().getEpochSecond());
        // Allow one round of slack: the head block can advance between the two calls.
        assertTrue(Math.abs(local - fromChain) <= 1, "local " + local + " vs chain " + fromChain);
    }

    @Test
    @DisplayName("a future round is FUTURE, and a recent finalised one is FINALIZED")
    void roundStatuses() {
        long head = fdc.currentRound();
        assertEquals(RoundStatus.FUTURE, fdc.roundStatus(head + 10_000));

        // FDC has gaps, so search rather than assume any single recent round carries a root.
        boolean sawFinalized = false;
        for (long r = head - 4; r > head - 30 && !sawFinalized; r--) {
            sawFinalized = fdc.roundStatus(r) == RoundStatus.FINALIZED;
        }
        assertTrue(sawFinalized, "no finalised FDC round found in the last 30");
    }

    @Test
    @DisplayName("a long-past round with no root reads as ABSENT, not as pending")
    void permanentGapsAreAbsentNotPending() {
        // The distinction that keeps a poller from hanging forever on a round that will never
        // carry a root.
        assertEquals(RoundStatus.ABSENT, fdc.roundStatus(1));
    }

    @Test
    @DisplayName("verification against a round with no root returns false rather than throwing")
    void verifyWithoutRootIsFalse() {
        byte[] response = new byte[160];
        System.arraycopy(AttestationType.PAYMENT.id(), 0, response, 0, 32);
        System.arraycopy(SourceId.TEST_XRP.id(), 0, response, 32, 32);
        // votingRound = 1, a round with no FDC root.
        response[95] = 1;

        FdcProof proof = new FdcProof(AttestationType.PAYMENT, response, List.of());
        assertEquals(1L, proof.votingRound());
        assertFalse(fdc.verify(proof), "a round with no root must not verify anything");
    }

    @Test
    @DisplayName("FDC roots come from protocol 200, distinct from FTSO")
    void protocolIsolation() {
        long head = fdc.currentRound();
        for (long r = head - 4; r > head - 30; r--) {
            var viaFdc = fdc.merkleRoot(r);
            var viaRelay = flare.relay().merkleRoot(FlareProtocol.FDC, r);
            if (viaFdc.isPresent()) {
                assertEquals(
                        java.util.HexFormat.of().formatHex(viaRelay.orElseThrow()),
                        java.util.HexFormat.of().formatHex(viaFdc.get()));
                return;
            }
        }
        throw new AssertionError("no finalised FDC round found in the last 30");
    }
}
