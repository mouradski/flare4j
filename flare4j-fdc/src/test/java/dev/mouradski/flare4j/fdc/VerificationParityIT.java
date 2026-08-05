package dev.mouradski.flare4j.fdc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import dev.mouradski.flare4j.core.ContractCallException;
import dev.mouradski.flare4j.core.FlareClient;
import dev.mouradski.flare4j.core.Network;

/**
 * Local verification and the deployed contract must always reach the same verdict.
 *
 * <p>This is the point of the whole FDC read path. Two independent implementations of the same
 * question — flare4j folding the proof in Java, and {@code FdcVerification} folding it in Solidity —
 * run over real, finalised attestations. Agreement is the assertion; a disagreement is a bug here,
 * never a fact about the chain.
 *
 * <p>Real data of every shape the testnet produces, not one hand-built sample. That matters because
 * the two halves of the encoding are opposites and both fail silently: the leaf is hashed over the
 * response <em>including</em> the leading {@code 0x20} offset word that a dynamic struct carries,
 * while the calldata must have that same word <em>removed</em>. A test that only ever saw static
 * types would pass with either rule.
 *
 * <p>Run with {@code mvn verify -Pintegration}.
 */
class VerificationParityIT {

    /** How many recent rounds to sweep. Rounds are 90s, and FDC rounds have permanent gaps. */
    private static final int ROUNDS_TO_SWEEP = 14;

    /** Skip the newest few: a round that has not finalised carries a zero root and proves nothing. */
    private static final int FINALISATION_LAG = 4;

    private static FlareClient flare;
    private static FdcClient fdc;
    private static DataAvailabilityClient da;
    private static List<FdcProof> proofs;

    @BeforeAll
    static void connect() {
        flare = FlareClient.of(Network.COSTON2);
        fdc = DefaultFdcClient.of(flare);
        da = DefaultDataAvailabilityClient.of(Network.COSTON2);

        long head = flare.votingRounds().currentRoundId() - FINALISATION_LAG;

        // One proof per type, not every proof in every round. The encoding matrix has exactly two
        // shapes and nine types; a hundred ConfirmedBlockHeightExists proofs cover no more of it
        // than one does, and each on-chain check is a round trip the public RPC rate-limits.
        Map<AttestationType, FdcProof> byType = new EnumMap<>(AttestationType.class);
        for (long round = head; round > head - ROUNDS_TO_SWEEP; round--) {
            da.proofsInRound(round).forEach(p -> byType.putIfAbsent(p.type(), p));
        }
        proofs = List.copyOf(byType.values());
    }

    @AfterAll
    static void disconnect() {
        if (flare != null) {
            flare.close();
        }
    }

    @Test
    @DisplayName("every real proof verifies both locally and on chain, and the two agree")
    void localAndOnChainAgreeOnRealProofs() {
        assumeTrue(!proofs.isEmpty(), "no finalised FDC attestation in the swept rounds");

        List<String> disagreements = new ArrayList<>();
        for (FdcProof proof : proofs) {
            boolean local = fdc.verify(proof);
            boolean onChain = fdc.verifyOnChain(proof);
            if (local != onChain || !local) {
                disagreements.add(
                        proof.type() + " round " + proof.votingRound() + ": local=" + local + " onChain=" + onChain);
            }
        }
        assertTrue(disagreements.isEmpty(), "a genuine proof must verify both ways: " + disagreements);
    }

    @Test
    @DisplayName("the sweep actually covered dynamic types, not just static ones")
    void coverageIncludesBothEncodings() {
        assumeTrue(!proofs.isEmpty(), "no finalised FDC attestation in the swept rounds");

        Set<AttestationType> seen = EnumSet.noneOf(AttestationType.class);
        proofs.forEach(p -> seen.add(p.type()));

        boolean anyStatic = seen.stream().anyMatch(AttestationType::hasStaticResponse);
        boolean anyDynamic = seen.stream().anyMatch(t -> !t.hasStaticResponse());

        // Without this the suite could go green while only ever exercising one of the two encodings,
        // which is exactly the blind spot that lets the offset-word rules be wrong in one direction.
        assertTrue(anyStatic, "swept " + seen + " — no statically encoded type among them");
        assertTrue(anyDynamic, "swept " + seen + " — no dynamically encoded type among them");
    }

    @Test
    @DisplayName("a tampered response is rejected by both, and still identically")
    void bothRejectATamperedResponse() {
        assumeTrue(!proofs.isEmpty(), "no finalised FDC attestation in the swept rounds");

        List<String> disagreements = new ArrayList<>();
        for (FdcProof genuine : proofs) {
            byte[] tampered = genuine.responseBytes();
            // The sourceId word, and specifically its zero padding: a fixed-size field that is pure
            // value, so the response still decodes and only its content differs. Not the last byte,
            // which was the obvious choice and is wrong — on a dynamic response the final word can
            // be a string length. Flipping it there announces content that is not present and the
            // contract reverts on the decode, which is a different question from "does it verify".
            tampered[(genuine.type().hasStaticResponse() ? 1 : 2) * 32 + 31] ^= 0x01;
            FdcProof forged = new FdcProof(genuine.type(), tampered, genuine.merkleProof());

            boolean local = fdc.verify(forged);
            boolean onChain = fdc.verifyOnChain(forged);
            if (local || onChain) {
                disagreements.add(forged.type() + ": local=" + local + " onChain=" + onChain);
            }
        }
        assertTrue(disagreements.isEmpty(), "a tampered response must be refused both ways: " + disagreements);
    }

    @Test
    @DisplayName("a stripped offset word breaks the leaf — the trap, made to fire")
    void strippingTheOffsetWordIsCaught() {
        FdcProof dynamic = proofs.stream()
                .filter(p -> !p.type().hasStaticResponse())
                .findFirst()
                .orElse(null);
        assumeTrue(dynamic != null, "no dynamically encoded attestation in the swept rounds");

        // Removing the leading 0x20 is the plausible mistake: it is what the calldata needs, and it
        // is the opposite of what the leaf needs. FdcProof refuses the shape outright rather than
        // computing a wrong leaf and failing later for reasons that look like a network problem.
        byte[] stripped = new byte[dynamic.responseBytes().length - 32];
        System.arraycopy(dynamic.responseBytes(), 32, stripped, 0, stripped.length);

        assertThrows(
                dev.mouradski.flare4j.core.Flare4jException.class,
                () -> new FdcProof(dynamic.type(), stripped, dynamic.merkleProof()));
    }

    @Test
    @DisplayName("a proof whose siblings are wrong is false, not a revert")
    void wrongSiblingsAnswerFalse() {
        assumeTrue(!proofs.isEmpty(), "no finalised FDC attestation in the swept rounds");
        FdcProof genuine = proofs.get(0);

        List<byte[]> nonsense = List.of(new byte[32]);
        FdcProof forged = new FdcProof(genuine.type(), genuine.responseBytes(), nonsense);

        // The contract answers false rather than reverting; a revert would mean this SDK built bad
        // calldata, and the client raises in that case instead of reporting "not proved".
        assertFalse(fdc.verifyOnChain(forged));
        assertFalse(fdc.verify(forged));
    }

    @Test
    @DisplayName("a mismatched selector is reported as a malformed call, not as false")
    void malformedCalldataIsRaised() {
        assumeTrue(!proofs.isEmpty(), "no finalised FDC attestation in the swept rounds");
        FdcProof genuine = proofs.stream()
                .filter(p -> !p.type().hasStaticResponse())
                .findFirst()
                .orElse(null);
        assumeTrue(genuine != null, "no dynamically encoded attestation in the swept rounds");

        // Same bytes, encoded as though the response were static: the offset word stays inline and
        // the contract cannot decode it. Measured to revert, and that must surface as a fault in
        // this SDK rather than be flattened into "not proved".
        FdcProof mislabelled = new FdcProof(
                AttestationType.CONFIRMED_BLOCK_HEIGHT_EXISTS,
                withTypeWord(genuine.responseBytes(), AttestationType.CONFIRMED_BLOCK_HEIGHT_EXISTS),
                genuine.merkleProof());

        assertThrows(ContractCallException.class, () -> fdc.verifyOnChain(mislabelled));
    }

    /** Rewrites the first word so the bytes pass FdcProof's static/dynamic shape check. */
    private static byte[] withTypeWord(byte[] response, AttestationType type) {
        byte[] copy = response.clone();
        System.arraycopy(type.id(), 0, copy, 0, 32);
        return copy;
    }

    @Test
    @DisplayName("every attestation type the sweep saw declares the type it was served as")
    void declaredTypesAreConsistent() {
        assumeTrue(!proofs.isEmpty(), "no finalised FDC attestation in the swept rounds");
        for (FdcProof proof : proofs) {
            assertEquals(proof.type(), proof.declaredType());
        }
    }
}
