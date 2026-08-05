package dev.mouradski.flare4j.fdc;

import java.util.HexFormat;
import java.util.List;

/**
 * Builds the calldata for {@code FdcVerification.verify*}, straight from the bytes the Data
 * Availability Layer returned.
 *
 * <h2>The trap this exists to contain</h2>
 *
 * <p>The same response bytes are treated in <em>opposite</em> ways in the two places they are used,
 * and both are silent when wrong.
 *
 * <p><b>Hashing.</b> The Merkle leaf is {@code keccak256} of the response exactly as served,
 * including the leading {@code 0x20} offset word that {@code abi.encode} puts in front of a
 * dynamic struct. Strip it and the leaf is different, the fold misses the root, and the failure
 * looks like a network or finalisation problem. Measured on all four dynamic types: with the word,
 * the fold reproduces the Relay root; without it, it does not.
 *
 * <p><b>Calling.</b> The argument is {@code Proof = (bytes32[] merkleProof, Response data)}, and
 * that enclosing tuple supplies its own offsets. A dynamic response's leading {@code 0x20} must
 * therefore be <em>removed</em> before its body goes into the tail. Leave it in and the call
 * reverts with no reason data — measured, on AddressValidity and Web2Json.
 *
 * <p>So: keep the word to hash, drop it to call. Nothing about the bytes says which is wanted,
 * which is why this is one place rather than nine.
 *
 * <h2>Why no typed structs</h2>
 *
 * <p>Nothing here knows what any response <em>contains</em>. A static response is inlined verbatim
 * into the tuple head and a dynamic one goes in the tail; that is the whole difference, and it is
 * driven entirely by {@link AttestationType#hasStaticResponse()}. Reproducing nine nested Solidity
 * struct layouts in Java would buy nothing and could only introduce disagreement with the encoding
 * the DA Layer already performed.
 */
final class ProofCalldata {

    private static final int WORD = 32;

    private ProofCalldata() {}

    /** Encodes {@code verify<Type>(Proof)} for a proof, ready to pass to {@code eth_call}. */
    static String encode(FdcProof proof) {
        byte[] response = proof.responseBytes();
        List<byte[]> siblings = proof.merkleProof();

        StringBuilder hex = new StringBuilder();
        hex.append(proof.type().verifySelector());

        // One argument, a tuple with a dynamic member, so it is itself dynamic: an offset first.
        hex.append(word(WORD));

        String array = word(siblings.size())
                + siblings.stream().map(s -> HexFormat.of().formatHex(s)).reduce("", String::concat);

        if (proof.type().hasStaticResponse()) {
            // Head: the offset to merkleProof, then the response inlined word for word.
            hex.append(word(WORD + response.length));
            hex.append(HexFormat.of().formatHex(response));
            hex.append(array);
        } else {
            // Head: two offsets. The response body follows the array in the tail, with the leading
            // 0x20 dropped — the tuple already said where the body is.
            byte[] body = new byte[response.length - WORD];
            System.arraycopy(response, WORD, body, 0, body.length);

            hex.append(word(2 * WORD));
            hex.append(word(2 * WORD + WORD + (long) siblings.size() * WORD));
            hex.append(array);
            hex.append(HexFormat.of().formatHex(body));
        }
        return hex.toString();
    }

    private static String word(long value) {
        return String.format("%064x", value);
    }
}
