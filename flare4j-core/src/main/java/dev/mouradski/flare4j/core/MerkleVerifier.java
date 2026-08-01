package dev.mouradski.flare4j.core;

import java.util.Arrays;
import java.util.List;

import org.web3j.crypto.Hash;

/**
 * Verifies a Merkle proof the way Flare's contracts do.
 *
 * <p>The convention is sorted pairs, OpenZeppelin style: an internal node is
 * {@code keccak256(min(a,b) || max(a,b))} over the raw 64 bytes, and the leaf is
 * <strong>not</strong> re-hashed. This is not a guess. The library embedded in the verified source
 * of FdcVerification is OpenZeppelin MerkleProof v5.0.0, the offchain Go side sorts identically,
 * and the shape of the data settles it on its own: a proof is a bare {@code bytes32[]} with no
 * direction bits, flags or indices anywhere, so an unsorted convention could not be expressed even
 * in principle.
 *
 * <h2>The trap this class exists to avoid</h2>
 *
 * <p>Java bytes are signed, and {@link Arrays#compare(byte[], byte[])} compares them as such.
 * Against unsigned ordering it disagrees on roughly 47% of random keccak pairs — so a verifier
 * using it computes the wrong root about half the time, silently and unreproducibly. This class
 * uses {@link Arrays#compareUnsigned(byte[], byte[])}, and a dedicated test pins the difference.
 *
 * <h2>Second-preimage forgery is real here</h2>
 *
 * <p>Passing an internal node as the leaf makes verification succeed — measured true against the
 * deployed contract, and the upstream Go package documents it as the caller's problem. Nothing in
 * the proof binds a hash to its depth.
 *
 * <p>The defence is domain separation by size: an FDC leaf hashes at least 128 bytes of structured
 * ABI data while an internal node hashes exactly 64. That is enforced one layer up, where leaves
 * are built — never here. Do not hand this class a hash of unknown provenance and treat a
 * {@code true} as proof of membership.
 */
public final class MerkleVerifier {

    private static final byte[] ZERO = new byte[32];

    private MerkleVerifier() {}

    /**
     * Combines two nodes the way the contract does.
     *
     * <p>Ordering is unsigned. The proof carries no side information, so the contract reorders by
     * comparing the hashes themselves — which is exactly why the comparison has to match.
     */
    public static byte[] hashPair(byte[] a, byte[] b) {
        require32(a, "left");
        require32(b, "right");
        byte[] joined = new byte[64];
        if (Arrays.compareUnsigned(a, b) <= 0) {
            System.arraycopy(a, 0, joined, 0, 32);
            System.arraycopy(b, 0, joined, 32, 32);
        } else {
            System.arraycopy(b, 0, joined, 0, 32);
            System.arraycopy(a, 0, joined, 32, 32);
        }
        return Hash.sha3(joined);
    }

    /**
     * Folds a proof from a leaf up to the root it implies.
     *
     * <p>An empty proof returns the leaf unchanged. That is correct — a single-attestation round
     * has a one-leaf tree whose root <em>is</em> the leaf — but it also means this method alone
     * proves nothing. Use {@link #verify} which guards the degenerate cases.
     */
    public static byte[] processProof(byte[] leaf, List<byte[]> proof) {
        require32(leaf, "leaf");
        if (proof == null) {
            throw new Flare4jException("proof must not be null; use an empty list for a single-leaf tree");
        }
        byte[] current = leaf.clone();
        for (byte[] sibling : proof) {
            require32(sibling, "proof element");
            current = hashPair(current, sibling);
        }
        return current;
    }

    /**
     * Whether a leaf belongs to the tree with this root.
     *
     * <p>A zero root or a zero leaf is rejected outright rather than compared. Without that guard,
     * an empty proof against an unpublished round reduces to {@code 0 == 0} and every proof
     * verifies — which is precisely how the Relay's own {@code verify} can be made to return true
     * for a round that has no root at all.
     *
     * @param proof siblings ordered leaf-to-root; empty is valid and means a single-leaf tree
     */
    public static boolean verify(byte[] leaf, List<byte[]> proof, byte[] root) {
        require32(root, "root");
        if (Arrays.equals(root, ZERO)) {
            throw new Flare4jException("Refusing to verify against a zero root. An unpublished round reads as "
                    + "thirty-two zero bytes, and verifying against it would accept any proof.");
        }
        require32(leaf, "leaf");
        if (Arrays.equals(leaf, ZERO)) {
            throw new Flare4jException("Refusing to verify a zero leaf");
        }
        return Arrays.equals(processProof(leaf, proof), root);
    }

    private static void require32(byte[] value, String label) {
        if (value == null) {
            throw new Flare4jException(label + " must not be null");
        }
        if (value.length != 32) {
            throw new Flare4jException(label + " must be exactly 32 bytes, got " + value.length);
        }
    }
}
