package dev.mouradski.flare4j.fdc;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.web3j.crypto.Hash;

import dev.mouradski.flare4j.core.Flare4jException;

/**
 * Leaf computation and the static/dynamic encoding guard, on synthetic responses.
 *
 * <p>Synthetic responses, so these pin the encoding rules rather than a producer's output. A real
 * proof from the DA Layer is folded against the live Relay root in {@code DataAvailabilityIT} —
 * which needs no credentials, contrary to what this file used to say.
 */
class FdcProofTest {

    private static String word(long v) {
        return String.format("%064x", v);
    }

    private static String hexOf(byte[] b) {
        return java.util.HexFormat.of().formatHex(b);
    }

    /** A statically sized response: no leading offset word, votingRound in word[2]. */
    private static byte[] staticResponse(AttestationType type, long round, int totalWords) {
        StringBuilder sb = new StringBuilder();
        sb.append(hexOf(type.id()));
        sb.append(hexOf(SourceId.TEST_XRP.id()));
        sb.append(word(round));
        sb.append(word(1_700_000_000L)); // lowestUsedTimestamp
        for (int i = 4; i < totalWords; i++) {
            sb.append(word(i));
        }
        return java.util.HexFormat.of().parseHex(sb.toString());
    }

    /** A dynamically sized response: leading 0x20 offset word, votingRound in word[3]. */
    private static byte[] dynamicResponse(AttestationType type, long round, int totalWords) {
        StringBuilder sb = new StringBuilder();
        sb.append(word(0x20));
        sb.append(hexOf(type.id()));
        sb.append(hexOf(SourceId.TEST_ETH.id()));
        sb.append(word(round));
        sb.append(word(1_700_000_000L));
        for (int i = 5; i < totalWords; i++) {
            sb.append(word(i));
        }
        return java.util.HexFormat.of().parseHex(sb.toString());
    }

    @Test
    @DisplayName("the leaf is a single keccak of the encoded response")
    void leafIsSingleKeccak() {
        // Not OpenZeppelin's StandardMerkleTree, which hashes twice. No domain prefix either.
        byte[] response = dynamicResponse(AttestationType.EVM_TRANSACTION, 1_413_233L, 24);
        FdcProof proof = new FdcProof(AttestationType.EVM_TRANSACTION, response, List.of());

        assertArrayEquals(Hash.sha3(response), proof.leaf());
        assertNotEquals(hexOf(Hash.sha3(Hash.sha3(response))), hexOf(proof.leaf()));
    }

    @Test
    @DisplayName("votingRound sits one word later in a dynamic response")
    void votingRoundOffsetDependsOnShape() {
        // The whole reason the static/dynamic split is carried on the enum.
        FdcProof dynamic = new FdcProof(
                AttestationType.EVM_TRANSACTION,
                dynamicResponse(AttestationType.EVM_TRANSACTION, 1_413_233L, 24),
                List.of());
        FdcProof stat = new FdcProof(
                AttestationType.PAYMENT, staticResponse(AttestationType.PAYMENT, 1_413_233L, 10), List.of());

        assertEquals(1_413_233L, dynamic.votingRound());
        assertEquals(1_413_233L, stat.votingRound());
    }

    @Test
    @DisplayName("a static response wrongly carrying an offset word is refused")
    void staticWithOffsetWordRefused() {
        // Prefixing a static response changes the leaf completely, so every proof would fail — but
        // silently, at verification time, with nothing pointing at the cause.
        byte[] wrong = dynamicResponse(AttestationType.PAYMENT, 1L, 10);
        Flare4jException e =
                assertThrows(Flare4jException.class, () -> new FdcProof(AttestationType.PAYMENT, wrong, List.of()));
        assertTrue(e.getMessage().contains("statically sized"));
    }

    @Test
    @DisplayName("a dynamic response missing its offset word is refused")
    void dynamicWithoutOffsetWordRefused() {
        byte[] wrong = staticResponse(AttestationType.EVM_TRANSACTION, 1L, 10);
        Flare4jException e = assertThrows(
                Flare4jException.class, () -> new FdcProof(AttestationType.EVM_TRANSACTION, wrong, List.of()));
        assertTrue(e.getMessage().contains("dynamically sized"));
    }

    @Test
    @DisplayName("the two shapes produce different leaves for otherwise identical data")
    void shapesDiverge() {
        byte[] withOffset = dynamicResponse(AttestationType.EVM_TRANSACTION, 5L, 10);
        byte[] withoutOffset = java.util.Arrays.copyOfRange(withOffset, 32, withOffset.length);
        assertNotEquals(hexOf(Hash.sha3(withOffset)), hexOf(Hash.sha3(withoutOffset)));
    }

    @Test
    @DisplayName("a response shorter than 128 bytes is refused")
    void tooShortRefused() {
        // Domain separation by size: an internal Merkle node hashes exactly 64 bytes, and nothing
        // in a proof binds a hash to its depth. Without this floor an internal node could be
        // passed off as a leaf and would verify.
        byte[] short64 = new byte[64];
        System.arraycopy(AttestationType.PAYMENT.id(), 0, short64, 0, 32);

        Flare4jException e =
                assertThrows(Flare4jException.class, () -> new FdcProof(AttestationType.PAYMENT, short64, List.of()));
        assertTrue(e.getMessage().contains("128"));
    }

    @Test
    @DisplayName("a response that is not a whole number of words is refused")
    void ragedLengthRefused() {
        byte[] ragged = new byte[130];
        System.arraycopy(AttestationType.PAYMENT.id(), 0, ragged, 0, 32);
        assertThrows(Flare4jException.class, () -> new FdcProof(AttestationType.PAYMENT, ragged, List.of()));
    }

    @Test
    @DisplayName("the declared type is read back and can be compared to the expected one")
    void declaredType() {
        FdcProof stat =
                new FdcProof(AttestationType.PAYMENT, staticResponse(AttestationType.PAYMENT, 7L, 10), List.of());
        assertEquals(AttestationType.PAYMENT, stat.declaredType());

        FdcProof dyn =
                new FdcProof(AttestationType.WEB2_JSON, dynamicResponse(AttestationType.WEB2_JSON, 7L, 10), List.of());
        assertEquals(AttestationType.WEB2_JSON, dyn.declaredType());
    }

    @Test
    @DisplayName("a response declaring a different type than claimed is detectable")
    void mismatchedTypeIsDetectable() {
        // The contract checks the declared type alongside the proof; the local verifier must too,
        // or a proof from one type could be presented as another.
        byte[] response = staticResponse(AttestationType.PAYMENT, 7L, 10);
        FdcProof proof = new FdcProof(AttestationType.CONFIRMED_BLOCK_HEIGHT_EXISTS, response, List.of());
        assertNotEquals(proof.type(), proof.declaredType());
    }

    @Test
    @DisplayName("an empty proof is valid input — a single-attestation round has one")
    void emptyProofAccepted() {
        FdcProof proof =
                new FdcProof(AttestationType.PAYMENT, staticResponse(AttestationType.PAYMENT, 1L, 10), List.of());
        assertTrue(proof.merkleProof().isEmpty());
    }

    @Test
    @DisplayName("proof elements must be 32 bytes, and the inputs are copied")
    void proofValidationAndCopying() {
        byte[] response = staticResponse(AttestationType.PAYMENT, 1L, 10);
        assertThrows(
                Flare4jException.class, () -> new FdcProof(AttestationType.PAYMENT, response, List.of(new byte[16])));

        FdcProof proof = new FdcProof(AttestationType.PAYMENT, response, List.of());
        response[100] ^= 0xff;
        assertNotEquals(hexOf(response), hexOf(proof.responseBytes()));
    }

    @Test
    @DisplayName("the response cannot be changed through the accessor")
    void responseBytesAreCopiedOnTheWayOut() {
        // leaf() is exactly what gets folded against a Merkle root. If the bytes behind it can be
        // reached, a proof can be verified and then changed — the audit layer checks one thing and
        // passes on another.
        FdcProof proof = new FdcProof(
                AttestationType.CONFIRMED_BLOCK_HEIGHT_EXISTS,
                staticResponse(AttestationType.CONFIRMED_BLOCK_HEIGHT_EXISTS, 1_413_233L, 10),
                List.of(new byte[32]));
        String before = proof.leafHex();

        proof.responseBytes()[0] ^= 0x01;

        assertEquals(before, proof.leafHex(), "mutating what responseBytes() returns must not reach the proof");
    }

    @Test
    @DisplayName("the siblings cannot be changed through the accessor")
    void merkleProofIsDeepCopiedOnTheWayOut() {
        // List.copyOf freezes the list, not the arrays in it. An immutable list of mutable arrays
        // is not an immutable proof.
        byte[] sibling = new byte[32];
        sibling[7] = 0x42;
        FdcProof proof = new FdcProof(
                AttestationType.CONFIRMED_BLOCK_HEIGHT_EXISTS,
                staticResponse(AttestationType.CONFIRMED_BLOCK_HEIGHT_EXISTS, 1L, 10),
                List.of(sibling));

        proof.merkleProof().get(0)[7] ^= 0x01;

        assertEquals(0x42, proof.merkleProof().get(0)[7], "mutating a returned sibling must not reach the proof");
    }

    @Test
    @DisplayName("the caller keeps no handle on what they passed in")
    void inputsAreCopiedOnTheWayIn() {
        byte[] response = staticResponse(AttestationType.CONFIRMED_BLOCK_HEIGHT_EXISTS, 1L, 10);
        byte[] sibling = new byte[32];
        List<byte[]> siblings = new java.util.ArrayList<>(List.of(sibling));

        FdcProof proof = new FdcProof(AttestationType.CONFIRMED_BLOCK_HEIGHT_EXISTS, response, siblings);
        String before = proof.leafHex();

        response[0] ^= 0x01;
        sibling[0] ^= 0x01;
        siblings.clear();

        assertEquals(before, proof.leafHex());
        assertEquals(1, proof.merkleProof().size(), "clearing the caller's list must not empty the proof");
        assertEquals(0, proof.merkleProof().get(0)[0], "mutating the caller's sibling must not reach the proof");
    }
}
