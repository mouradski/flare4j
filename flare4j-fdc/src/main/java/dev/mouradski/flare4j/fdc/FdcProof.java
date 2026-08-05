package dev.mouradski.flare4j.fdc;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

import org.web3j.crypto.Hash;

import dev.mouradski.flare4j.core.Flare4jException;

/**
 * An attestation response together with the Merkle proof that places it in a round's tree.
 *
 * <p>Built either by {@link DataAvailabilityClient}, which fetches one, or by hand from a proof
 * obtained elsewhere — the two fields that matter are the raw response bytes and the sibling hashes.
 *
 * <h2>Why the response is kept as raw bytes</h2>
 *
 * <p>The leaf is {@code keccak256(abi.encode(response))} and the DA Layer already returns exactly
 * those encoded bytes. Re-encoding them from typed Java fields would mean reproducing, by hand, the
 * distinction between statically and dynamically sized response structs, the offsets of nested
 * {@code bytes}, {@code string} and event arrays, and their padding — for no benefit and a high
 * chance of silent mismatch.
 *
 * <p>That distinction is not hypothetical. {@code abi.encode} prefixes a dynamic struct with a
 * {@code 0x20} offset word and a static one with nothing; five of the nine types are static.
 * Prefixing a static response by mistake yields a completely different leaf, so every proof of
 * those types would fail. This class cross-checks the encoding against the type rather than
 * assuming the caller got it right.
 *
 * @param type the attestation type, which must match the response
 * @param responseBytes the ABI-encoded response, exactly as the DA Layer returned it
 * @param merkleProof sibling hashes ordered leaf-to-root; empty for a single-attestation round
 */
public record FdcProof(AttestationType type, byte[] responseBytes, List<byte[]> merkleProof) {

    /**
     * Shortest possible FDC response. An internal Merkle node hashes exactly 64 bytes, so refusing
     * anything shorter than this is what keeps a node from being passed off as a leaf.
     */
    public static final int MIN_RESPONSE_BYTES = 128;

    private static final int OFFSET_WORD_MARKER = 0x20;

    public FdcProof {
        if (type == null) {
            throw new Flare4jException("type must not be null");
        }
        if (responseBytes == null) {
            throw new Flare4jException("responseBytes must not be null");
        }
        if (responseBytes.length < MIN_RESPONSE_BYTES) {
            // Domain separation by size. Nothing in a Merkle proof binds a hash to its depth, so
            // an internal node passed as a leaf verifies successfully — measured true against the
            // deployed contract. The length floor is the defence.
            throw new Flare4jException("An FDC response is at least " + MIN_RESPONSE_BYTES + " bytes, got "
                    + responseBytes.length + ". Anything shorter cannot be a response, and hashing it "
                    + "would risk passing an internal tree node off as a leaf.");
        }
        if (responseBytes.length % 32 != 0) {
            throw new Flare4jException(
                    "ABI-encoded data is a whole number of 32-byte words, got " + responseBytes.length + " bytes");
        }
        if (merkleProof == null) {
            throw new Flare4jException("merkleProof must not be null; use an empty list for a single-leaf round");
        }
        // Deep, not List.copyOf. That copies the list and keeps the caller's arrays, which leaves
        // them holding a handle to the siblings this proof folds with.
        List<byte[]> siblings = new ArrayList<>(merkleProof.size());
        for (byte[] sibling : merkleProof) {
            if (sibling == null || sibling.length != 32) {
                throw new Flare4jException("every proof element is exactly 32 bytes");
            }
            siblings.add(sibling.clone());
        }
        merkleProof = List.copyOf(siblings);
        responseBytes = responseBytes.clone();
        requireEncodingMatchesType(type, responseBytes);
    }

    /**
     * The encoded response, defensively copied.
     *
     * <p>Overrides the accessor a record would generate, which hands out the field itself. Without
     * this, a proof can be verified and then changed: {@link #leaf()} is exactly what gets folded
     * against a Merkle root, so an audit or policy layer that inspects a proof and passes it on
     * would not be passing on what it inspected.
     */
    @Override
    public byte[] responseBytes() {
        return responseBytes.clone();
    }

    /**
     * The sibling hashes, defensively copied.
     *
     * <p>The list itself is immutable, but that says nothing about the arrays inside it — the same
     * time-of-check-to-time-of-use gap as {@link #responseBytes()}, one level down.
     */
    @Override
    public List<byte[]> merkleProof() {
        List<byte[]> copy = new ArrayList<>(merkleProof.size());
        for (byte[] sibling : merkleProof) {
            copy.add(sibling.clone());
        }
        return List.copyOf(copy);
    }

    /**
     * The Merkle leaf: a plain {@code keccak256} of the encoded response.
     *
     * <p>Single hash, no domain prefix, no double hashing — this is not OpenZeppelin's
     * {@code StandardMerkleTree}, which hashes twice.
     */
    public byte[] leaf() {
        return Hash.sha3(responseBytes);
    }

    public String leafHex() {
        return "0x" + HexFormat.of().formatHex(leaf());
    }

    /** The voting round the response declares, read straight out of the encoded bytes. */
    public long votingRound() {
        int wordIndex = type.hasStaticResponse() ? 2 : 3;
        int offset = wordIndex * 32;
        // uint64 lives in the low 8 bytes of its word.
        long value = 0;
        for (int i = offset + 24; i < offset + 32; i++) {
            value = (value << 8) | (responseBytes[i] & 0xffL);
        }
        return value;
    }

    /** The attestation type the response declares, which must agree with {@link #type()}. */
    public AttestationType declaredType() {
        int offset = type.hasStaticResponse() ? 0 : 32;
        return AttestationType.byId(Arrays.copyOfRange(responseBytes, offset, offset + 32));
    }

    @Override
    public String toString() {
        return type + " round " + votingRound() + " leaf " + leafHex();
    }

    /**
     * Catches a response encoded for the wrong shape before it silently produces a wrong leaf.
     *
     * <p>A dynamic response starts with a {@code 0x20} offset word; a static one starts with its
     * own {@code attestationType}, an ASCII value that can never be {@code 0x20}. The check is
     * therefore decisive in both directions.
     */
    private static void requireEncodingMatchesType(AttestationType type, byte[] bytes) {
        boolean looksDynamic = isOffsetWord(bytes);
        if (type.hasStaticResponse() && looksDynamic) {
            throw new Flare4jException(type + " has a statically sized response, but these bytes begin with a "
                    + "0x20 offset word. Strip the leading word, or the leaf will not match.");
        }
        if (!type.hasStaticResponse() && !looksDynamic) {
            throw new Flare4jException(type + " has a dynamically sized response, which abi.encode prefixes with a "
                    + "0x20 offset word. These bytes do not have one.");
        }
    }

    private static boolean isOffsetWord(byte[] bytes) {
        for (int i = 0; i < 31; i++) {
            if (bytes[i] != 0) {
                return false;
            }
        }
        return (bytes[31] & 0xff) == OFFSET_WORD_MARKER;
    }
}
