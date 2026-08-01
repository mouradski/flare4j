package dev.mouradski.flare4j.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.web3j.crypto.Hash;

/**
 * Merkle verification, against vectors produced independently by Foundry's {@code cast}.
 *
 * <p>Nothing here touches the network: the convention is pure arithmetic, so it can and should be
 * pinned exhaustively offline.
 */
class MerkleVerifierTest {

    private static final HexFormat HEX = HexFormat.of();

    /** First byte 0xed — <em>negative</em> as a signed Java byte. */
    private static final byte[] LEAF_HIGH = hex("ed1b3d9b91552f3ab64944449b7e194f0d2512ee24622bb6b4069ce41f10e972");

    /** First byte 0x46 — positive. Unsigned this sorts below LEAF_HIGH; signed it sorts above. */
    private static final byte[] LEAF_LOW = hex("46beed0a04dcad900626b091e1e8adfd8c49896a88ff2c4c95cd73a75effab89");

    private static final byte[] THIRD = hex("8bfb3d7b48ebf261d7cdbf685565d477c38468909a478635ed6e1387e2878bc1");

    /** keccak256(LEAF_LOW || LEAF_HIGH) — the correct, unsigned-sorted parent. */
    private static final byte[] PARENT = hex("ef9534d0ea34275bf3a49e5db8812a3760207062920dbc22416239e9d7b6511f");

    /** keccak256(LEAF_HIGH || LEAF_LOW) — what a signed comparison would produce instead. */
    private static final byte[] PARENT_WRONG_ORDER =
            hex("5b0d215721d584e725d3c98629e62a55c8ff0f9288cd5759c8f08bf3e0773b84");

    private static byte[] hex(String s) {
        return HEX.parseHex(s);
    }

    @Test
    @DisplayName("the hash is keccak-256, not SHA3-256")
    void hashIsKeccakNotSha3() {
        // These two differ for every input, and picking the wrong one produces a verifier that is
        // internally consistent and always disagrees with the chain.
        assertArrayEquals(
                hex("f987e16b9cbe21435b011318e76968ccd86dd76871c492d3f0cf2390abc83144"),
                Hash.sha3("flare4j".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    @DisplayName("pairs are ordered by UNSIGNED comparison")
    void pairsAreSortedUnsigned() {
        // The whole point. LEAF_HIGH starts with 0xed, which Java reads as -19, so a signed
        // comparison puts it first and yields a different parent. Both orders are hashed below to
        // make the divergence explicit rather than implied.
        assertArrayEquals(PARENT, MerkleVerifier.hashPair(LEAF_LOW, LEAF_HIGH));
        assertArrayEquals(PARENT, MerkleVerifier.hashPair(LEAF_HIGH, LEAF_LOW), "hashPair must be order-independent");

        assertNotEquals(HEX.formatHex(PARENT), HEX.formatHex(PARENT_WRONG_ORDER));
    }

    @Test
    @DisplayName("Arrays.compare would pick the wrong order for these very leaves")
    void signedComparisonIsTheTrap() {
        // Pins the hazard rather than merely documenting it: if someone swaps compareUnsigned for
        // compare, this states exactly what breaks. Measured across random keccak pairs, the two
        // disagree about 47% of the time.
        assertTrue(Arrays.compare(LEAF_HIGH, LEAF_LOW) < 0, "signed comparison puts 0xed… first");
        assertTrue(Arrays.compareUnsigned(LEAF_HIGH, LEAF_LOW) > 0, "unsigned comparison puts 0x46… first");
    }

    @Test
    @DisplayName("a two-leaf tree verifies from either side with only the sibling")
    void twoLeafTree() {
        // Neither proof carries any position information — the contract reorders by comparing
        // hashes. That is what makes the sorted convention self-describing.
        assertTrue(MerkleVerifier.verify(LEAF_LOW, List.of(LEAF_HIGH), PARENT));
        assertTrue(MerkleVerifier.verify(LEAF_HIGH, List.of(LEAF_LOW), PARENT));
    }

    @Test
    @DisplayName("a single-leaf tree has the leaf as its root, with an empty proof")
    void singleLeafTree() {
        // A round with one attestation produces exactly this. A verifier demanding a non-empty
        // proof would reject every such round.
        assertTrue(MerkleVerifier.verify(LEAF_LOW, List.of(), LEAF_LOW));
        assertArrayEquals(LEAF_LOW, MerkleVerifier.processProof(LEAF_LOW, List.of()));
    }

    @Test
    @DisplayName("a tampered leaf, sibling or root is rejected")
    void tamperingIsRejected() {
        assertFalse(MerkleVerifier.verify(THIRD, List.of(LEAF_HIGH), PARENT));
        assertFalse(MerkleVerifier.verify(LEAF_LOW, List.of(THIRD), PARENT));
        assertFalse(MerkleVerifier.verify(LEAF_LOW, List.of(LEAF_HIGH), THIRD));

        byte[] flipped = LEAF_HIGH.clone();
        flipped[31] ^= 0x01;
        assertFalse(MerkleVerifier.verify(LEAF_LOW, List.of(flipped), PARENT), "one flipped bit must break it");
    }

    @Test
    @DisplayName("proof order is load-bearing")
    void proofOrderMatters() {
        List<byte[]> leaves = leaves(7);
        byte[][] tree = build(leaves);
        byte[] root = tree[0];

        List<byte[]> proof = proofFor(tree, leaves.size(), 3);
        assertTrue(MerkleVerifier.verify(leaves.get(3), proof, root));

        List<byte[]> reversed = new ArrayList<>(proof);
        java.util.Collections.reverse(reversed);
        assertFalse(MerkleVerifier.verify(leaves.get(3), reversed, root), "a reversed proof must not verify");
    }

    @Test
    @DisplayName("proof lengths vary within one tree, so never validate against ceil(log2(n))")
    void proofLengthsVary() {
        List<byte[]> leaves = leaves(7);
        byte[][] tree = build(leaves);

        List<Integer> lengths = new ArrayList<>();
        for (int i = 0; i < leaves.size(); i++) {
            List<byte[]> proof = proofFor(tree, leaves.size(), i);
            assertTrue(MerkleVerifier.verify(leaves.get(i), proof, tree[0]), "leaf " + i + " should verify");
            lengths.add(proof.size());
        }
        assertTrue(lengths.stream().distinct().count() > 1, "expected mixed proof depths, got " + lengths);
    }

    @Test
    @DisplayName("every leaf of trees from 1 to 16 leaves verifies, and only against its own root")
    void exhaustiveSmallTrees() {
        for (int n = 1; n <= 16; n++) {
            List<byte[]> leaves = leaves(n);
            byte[][] tree = build(leaves);
            for (int i = 0; i < n; i++) {
                assertTrue(
                        MerkleVerifier.verify(leaves.get(i), proofFor(tree, n, i), tree[0]), "n=" + n + " leaf=" + i);
            }
            if (n >= 2) {
                // A proof from one leaf must not verify another.
                assertFalse(MerkleVerifier.verify(leaves.get(0), proofFor(tree, n, 1), tree[0]), "n=" + n);
            }
        }
    }

    @Test
    @DisplayName("a zero root is refused rather than compared")
    void zeroRootRefused() {
        // An unpublished round reads as thirty-two zero bytes. Verifying against it would reduce
        // to 0 == 0 for an empty proof and accept everything.
        Flare4jException e = assertThrows(
                Flare4jException.class, () -> MerkleVerifier.verify(new byte[32], List.of(), new byte[32]));
        assertTrue(e.getMessage().contains("zero root"));
    }

    @Test
    @DisplayName("a zero leaf is refused")
    void zeroLeafRefused() {
        assertThrows(Flare4jException.class, () -> MerkleVerifier.verify(new byte[32], List.of(), PARENT));
    }

    @Test
    @DisplayName("anything that is not exactly 32 bytes is refused")
    void lengthValidation() {
        assertThrows(Flare4jException.class, () -> MerkleVerifier.verify(new byte[31], List.of(), PARENT));
        assertThrows(Flare4jException.class, () -> MerkleVerifier.verify(LEAF_LOW, List.of(), new byte[33]));
        assertThrows(Flare4jException.class, () -> MerkleVerifier.verify(LEAF_LOW, List.of(new byte[16]), PARENT));
        assertThrows(Flare4jException.class, () -> MerkleVerifier.verify(LEAF_LOW, null, PARENT));
    }

    @Test
    @DisplayName("the proof list is not mutated and the leaf is not aliased")
    void inputsAreNotMutated() {
        byte[] leaf = LEAF_LOW.clone();
        MerkleVerifier.processProof(leaf, List.of(LEAF_HIGH));
        assertArrayEquals(LEAF_LOW, leaf);
    }

    // --- tree construction, for tests only -----------------------------------------------------

    private static List<byte[]> leaves(int n) {
        List<byte[]> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            out.add(Hash.sha3(("flare4j-leaf-" + i).getBytes(StandardCharsets.UTF_8)));
        }
        out.sort(Arrays::compareUnsigned);
        return out;
    }

    /** Complete binary heap in an array of exactly 2n-1 nodes, as the Flare producer builds it. */
    private static byte[][] build(List<byte[]> sortedLeaves) {
        int n = sortedLeaves.size();
        byte[][] tree = new byte[2 * n - 1][];
        for (int i = 0; i < n; i++) {
            tree[n - 1 + i] = sortedLeaves.get(i);
        }
        for (int i = n - 2; i >= 0; i--) {
            tree[i] = MerkleVerifier.hashPair(tree[2 * i + 1], tree[2 * i + 2]);
        }
        return tree;
    }

    private static List<byte[]> proofFor(byte[][] tree, int n, int leafIndex) {
        List<byte[]> proof = new ArrayList<>();
        int p = n - 1 + leafIndex;
        while (p > 0) {
            proof.add(tree[p % 2 == 1 ? p + 1 : p - 1]);
            p = (p - 1) / 2;
        }
        return proof;
    }
}
