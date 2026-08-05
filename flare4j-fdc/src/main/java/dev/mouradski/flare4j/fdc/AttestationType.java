package dev.mouradski.flare4j.fdc;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;

import dev.mouradski.flare4j.core.Flare4jException;

/**
 * The attestation types FDC serves.
 *
 * <p>An identifier is the type's name in ASCII, padded with zeros <em>on the right</em> to 32
 * bytes. It is not a hash: {@code keccak256("EVMTransaction")} is a different value and resolves to
 * nothing on chain. Reconstructed locally for all ten names with zero divergence against the
 * indexed event topics.
 *
 * <p>Third-party write-ups quoting numeric ids such as {@code 0x08} for {@code XRPPayment} are
 * wrong: all four padding variants revert with {@code Type and source combination not supported},
 * and the verified implementation source contains exactly nine {@code bytes32} literals, all ASCII.
 *
 * <p>{@link #hasStaticResponse()} is the other thing this enum carries, and it is not cosmetic —
 * see {@link FdcProof} for why getting it wrong breaks five of the nine types.
 */
public enum AttestationType {
    ADDRESS_VALIDITY("AddressValidity", false, "0xf34ef587"),
    BALANCE_DECREASING_TRANSACTION("BalanceDecreasingTransaction", true, "0x6ec659c7"),
    CONFIRMED_BLOCK_HEIGHT_EXISTS("ConfirmedBlockHeightExists", true, "0x5e30ebfb"),
    EVM_TRANSACTION("EVMTransaction", false, "0x58fbe9e1"),
    PAYMENT("Payment", true, "0xa7a37975"),
    REFERENCED_PAYMENT_NONEXISTENCE("ReferencedPaymentNonexistence", true, "0xd5772751"),
    WEB2_JSON("Web2Json", false, "0x0aa05fe3"),
    XRP_PAYMENT("XRPPayment", false, "0x6a34a7cd"),
    XRP_PAYMENT_NONEXISTENCE("XRPPaymentNonexistence", true, "0x5c3c8e79");

    private final String typeName;
    private final boolean staticResponse;
    private final byte[] id;
    private final String verifySelector;

    AttestationType(String typeName, boolean staticResponse, String verifySelector) {
        this.typeName = typeName;
        this.staticResponse = staticResponse;
        this.id = Bytes32Names.encode(typeName);
        this.verifySelector = verifySelector;
    }

    /** The exact on-chain name. Case is significant. */
    public String typeName() {
        return typeName;
    }

    /** The 32-byte identifier, defensively copied. */
    public byte[] id() {
        return id.clone();
    }

    public String idHex() {
        return "0x" + HexFormat.of().formatHex(id);
    }

    /**
     * Whether this type's {@code Response} struct is statically sized.
     *
     * <p>Five are, four are not, and the distinction changes the bytes that get hashed:
     * {@code abi.encode} prefixes a dynamic struct with a {@code 0x20} offset word and a static one
     * with nothing. Prefixing a static response by mistake changes the leaf entirely, so every
     * proof of those five types would fail.
     */
    public boolean hasStaticResponse() {
        return staticResponse;
    }

    /**
     * Selector of this type's {@code verify*} method on {@code FdcVerification}.
     *
     * <p>Read off the deployed implementation on Coston2 and confirmed twice: each appears as a
     * real {@code PUSH4 … EQ … JUMPI} entry in the dispatcher, and each answered {@code true} for a
     * genuine Data Availability Layer proof.
     *
     * <p>Hardcoded rather than derived, because deriving it means writing out a deeply nested tuple
     * signature by hand — {@code verifyEVMTransaction} alone is nine levels of parentheses — and a
     * single wrong word there produces a selector that simply does not dispatch. The signatures are
     * in {@code DECISIONS.md}; the selectors are what the chain actually answers to.
     */
    public String verifySelector() {
        return verifySelector;
    }

    /** Looks a type up by its exact on-chain name. */
    public static AttestationType byName(String name) {
        return Arrays.stream(values())
                .filter(t -> t.typeName.equals(name))
                .findFirst()
                .orElseThrow(() -> new Flare4jException("Unknown attestation type '" + name
                        + "'. Names are case-sensitive; known types are "
                        + Arrays.stream(values()).map(AttestationType::typeName).toList()));
    }

    /** Decodes an identifier read from chain back into a type. */
    public static AttestationType byId(byte[] id) {
        if (id == null || id.length != 32) {
            throw new Flare4jException("An attestation type id is exactly 32 bytes");
        }
        return Arrays.stream(values())
                .filter(t -> Arrays.equals(t.id, id))
                .findFirst()
                .orElseThrow(() -> new Flare4jException(
                        "Unrecognised attestation type id 0x" + HexFormat.of().formatHex(id)));
    }

    /** Shared ASCII-to-bytes32 encoding, used for both type names and source ids. */
    static final class Bytes32Names {

        private Bytes32Names() {}

        static byte[] encode(String name) {
            if (name == null || name.isEmpty()) {
                throw new Flare4jException("name must not be empty");
            }
            byte[] ascii = name.getBytes(StandardCharsets.US_ASCII);
            if (ascii.length > 32) {
                throw new Flare4jException("'" + name + "' is " + ascii.length + " bytes and does not fit in 32");
            }
            for (byte b : ascii) {
                if (b <= 0) {
                    throw new Flare4jException("'" + name + "' must be printable ASCII");
                }
            }
            byte[] out = new byte[32];
            System.arraycopy(ascii, 0, out, 0, ascii.length); // padding on the RIGHT
            return out;
        }
    }
}
