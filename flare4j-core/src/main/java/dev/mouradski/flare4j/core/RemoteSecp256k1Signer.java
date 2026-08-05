package dev.mouradski.flare4j.core;

import java.math.BigInteger;
import java.util.Arrays;

import org.bouncycastle.asn1.ASN1Integer;
import org.bouncycastle.asn1.ASN1Sequence;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.web3j.crypto.ECDSASignature;
import org.web3j.crypto.Hash;
import org.web3j.crypto.Keys;
import org.web3j.crypto.RawTransaction;
import org.web3j.crypto.Sign;
import org.web3j.crypto.TransactionEncoder;
import org.web3j.utils.Numeric;

/**
 * Base for signers whose key lives somewhere else — a vault, a KMS, an HSM, a custody provider.
 *
 * <p>Extend it and implement {@link #signHash(byte[])}: hand the backend a 32-byte digest, return
 * the {@code (r, s)} it produces. Everything Ethereum-specific is handled here, so an adapter is
 * usually a few lines of HTTP.
 *
 * <pre>{@code
 * public final class VaultSigner extends RemoteSecp256k1Signer {
 *     protected BigInteger[] signHash(byte[] hash32) {
 *         // POST the digest to the vault, parse r and s out of the answer
 *     }
 * }
 * }</pre>
 *
 * <h2>Why this class exists</h2>
 *
 * <p>Wiring a vault is the easy part. What breaks silently is the gap between what a general
 * signing backend returns and what Ethereum needs, and it breaks the same way for every backend.
 *
 * <p><b>The recovery id is missing.</b> An ECDSA signature is {@code (r, s)}; Ethereum needs
 * {@code (r, s, v)}, where {@code v} says which of two candidate public keys the signature belongs
 * to. A general backend has no reason to know about Ethereum and does not return it. It has to be
 * found by trying both and keeping the one that recovers to the address the signer claims — which
 * is what {@link #address()} is for. Skip this and the signature recovers to a stranger: the
 * transaction is rejected, or debits an account nobody intended.
 *
 * <p><b>The {@code s} value may be in the upper half.</b> Since EIP-2, Ethereum only accepts
 * signatures whose {@code s} lies in the lower half of the curve order, because {@code (r, s)} and
 * {@code (r, n - s)} are both valid and would otherwise give one transaction two hashes. HSMs and
 * KMS commonly return the upper-half form, which is perfectly valid ECDSA. Normalising it means
 * replacing {@code s} with {@code n - s} <em>and flipping the recovery bit at the same time</em>.
 * Doing only the first half is the nastier bug of the two: the signature looks well formed, passes
 * every length and range check, and recovers to the wrong address.
 *
 * <p>Both are handled below, and a test forces the upper-half case rather than waiting for a
 * backend to produce one.
 */
public abstract class RemoteSecp256k1Signer implements FlareSigner {

    /** Order of the secp256k1 curve. */
    private static final BigInteger CURVE_ORDER = Sign.CURVE_PARAMS.getN();

    private static final BigInteger HALF_CURVE_ORDER = CURVE_ORDER.shiftRight(1);

    /**
     * Signs a 32-byte digest with the key this signer represents.
     *
     * <p>The backend does not need to know anything about Ethereum: no recovery id, no
     * normalisation, no encoding. Return {@code (r, s)} exactly as produced.
     *
     * @param hash32 the digest to sign, always exactly 32 bytes
     * @return a two-element array, {@code r} first then {@code s}
     */
    protected abstract BigInteger[] signHash(byte[] hash32);

    @Override
    public final byte[] sign(RawTransaction transaction, long chainId) {
        if (transaction == null) {
            throw new Flare4jException("transaction must not be null");
        }
        byte[] encoded = TransactionEncoder.encode(transaction);
        byte[] hash = Hash.sha3(encoded);

        BigInteger[] rs = signHash(hash);
        if (rs == null || rs.length != 2 || rs[0] == null || rs[1] == null) {
            throw new Flare4jException("The backend must return exactly two values, r and s");
        }
        BigInteger r = rs[0];
        BigInteger s = rs[1];
        requireInRange(r, "r");
        requireInRange(s, "s");

        // EIP-2. Flipping s without flipping the recovery id produces a signature that recovers to
        // the wrong address while looking perfectly valid, so the two are done together below.
        boolean normalised = s.compareTo(HALF_CURVE_ORDER) > 0;
        if (normalised) {
            s = CURVE_ORDER.subtract(s);
        }

        Sign.SignatureData signature = withRecoveryId(new ECDSASignature(r, s), hash);
        return TransactionEncoder.encode(transaction, signature);
    }

    /**
     * Finds the recovery id by trying both candidates and keeping the one that recovers to
     * {@link #address()}.
     *
     * <p>Deterministic and cheap: at most two elliptic curve operations. There is no way to skip
     * it, because the backend genuinely does not have the information.
     */
    private Sign.SignatureData withRecoveryId(ECDSASignature signature, byte[] hash) {
        String expected = normalise(address());
        for (int recId = 0; recId < 2; recId++) {
            BigInteger publicKey;
            try {
                publicKey = Sign.recoverFromSignature(recId, signature, hash);
            } catch (RuntimeException e) {
                // r is treated as the x coordinate of a curve point. Roughly half of all values are
                // not on secp256k1 at all, and Bouncy Castle answers those by throwing "Invalid
                // point compression" rather than returning null. A backend that returned nonsense
                // must still be refused in this class's own terms, not in Bouncy Castle's.
                continue;
            }
            if (publicKey == null) {
                continue;
            }
            if (normalise("0x" + Keys.getAddress(publicKey)).equals(expected)) {
                // web3j's own signing path emits recId + 27; matching it keeps the encoding
                // identical to a locally signed transaction.
                return new Sign.SignatureData(
                        (byte) (recId + 27),
                        Numeric.toBytesPadded(signature.r, 32),
                        Numeric.toBytesPadded(signature.s, 32));
            }
        }
        throw new Flare4jException("The signature does not recover to " + address() + ". Either the backend signed "
                + "with a different key than this signer claims, or it returned r and s in the wrong order. "
                + "Nothing was broadcast.");
    }

    private static void requireInRange(BigInteger value, String label) {
        if (value.signum() <= 0 || value.compareTo(CURVE_ORDER) >= 0) {
            throw new Flare4jException(label + " is outside the valid range for secp256k1");
        }
    }

    private static String normalise(String address) {
        if (address == null || !address.matches("0x[0-9a-fA-F]{40}")) {
            throw new Flare4jException("The signer reports an invalid address: " + address);
        }
        return address.toLowerCase();
    }

    /** Whether a backend's {@code s} would need normalising. Exposed for adapters that want to log it. */
    protected static boolean isUpperHalf(BigInteger s) {
        return s != null && s.compareTo(HALF_CURVE_ORDER) > 0;
    }

    /**
     * Deliberately says nothing that could identify the key beyond its public address.
     *
     * <p>A remote signer usually holds an endpoint URL and a key name, both of which end up in log
     * lines and exception messages if a subclass lets a record's default {@code toString} through.
     */
    @Override
    public String toString() {
        return getClass().getSimpleName() + "(" + address() + ")";
    }

    /**
     * Decodes a DER signature into {@code (r, s)}.
     *
     * <p>The format most backends return. AWS KMS states it outright — "a DER-encoded object as
     * defined by ANSI X9.62-2005 and RFC 3279 Section 2.2.3" — and GCP KMS and PKCS#11 HSMs answer
     * the same way. A DER signature is a {@code SEQUENCE} of two {@code INTEGER}s, which is why the
     * length varies between 70 and 72 bytes: each component drops leading zero bytes, and gains one
     * back when its high bit is set.
     *
     * <p>That variable length is the reason not to slice this by offset. Reading {@code r} as a
     * fixed 32 bytes from position 4 works most of the time and produces a wrong signature the rest,
     * which is the worst possible failure rate.
     */
    protected static BigInteger[] decodeDerSignature(byte[] der) {
        if (der == null || der.length == 0) {
            throw new Flare4jException("The backend returned no signature");
        }
        ASN1Sequence sequence;
        try {
            sequence = ASN1Sequence.getInstance(der);
        } catch (RuntimeException e) {
            throw new Flare4jException("The backend's signature is not valid DER", e);
        }
        if (sequence == null || sequence.size() != 2) {
            throw new Flare4jException("A DER ECDSA signature is a SEQUENCE of exactly two INTEGERs, got "
                    + (sequence == null ? "nothing" : sequence.size() + " element(s)"));
        }
        try {
            return new BigInteger[] {
                ASN1Integer.getInstance(sequence.getObjectAt(0)).getValue(),
                ASN1Integer.getInstance(sequence.getObjectAt(1)).getValue()
            };
        } catch (RuntimeException e) {
            throw new Flare4jException("The two elements of the backend's DER signature are not INTEGERs", e);
        }
    }

    /**
     * Derives the Ethereum address from a DER {@code SubjectPublicKeyInfo}.
     *
     * <p>What a KMS hands back when asked for the public half of a key — AWS {@code GetPublicKey},
     * GCP {@code getPublicKey} after PEM decoding. The address is the last 20 bytes of the
     * {@code keccak256} of the 64-byte uncompressed point, with the {@code 0x04} prefix byte
     * excluded from the hash.
     *
     * <p>Worth deriving rather than configuring. An address typed into a config file next to a key
     * id is a chance for the two to disagree, and {@link #sign} would then refuse every
     * transaction — correctly, but for a reason that looks like a backend fault.
     */
    protected static String addressFromDerPublicKey(byte[] subjectPublicKeyInfo) {
        if (subjectPublicKeyInfo == null || subjectPublicKeyInfo.length == 0) {
            throw new Flare4jException("The backend returned no public key");
        }
        byte[] point;
        try {
            point = SubjectPublicKeyInfo.getInstance(subjectPublicKeyInfo)
                    .getPublicKeyData()
                    .getBytes();
        } catch (RuntimeException e) {
            throw new Flare4jException("The backend's public key is not a valid SubjectPublicKeyInfo", e);
        }
        if (point.length != 65 || point[0] != 0x04) {
            throw new Flare4jException("Expected a 65-byte uncompressed secp256k1 point beginning with 0x04, got "
                    + point.length + " bytes beginning with 0x"
                    + String.format("%02x", point.length == 0 ? 0 : point[0])
                    + ". A compressed point or a different curve would land here.");
        }
        return "0x" + Keys.getAddress(new BigInteger(1, Arrays.copyOfRange(point, 1, 65)));
    }

    /** Utility for adapters whose backend returns a 64-byte concatenation rather than two integers. */
    protected static BigInteger[] splitRawSignature(byte[] rawSixtyFour) {
        if (rawSixtyFour == null || rawSixtyFour.length != 64) {
            throw new Flare4jException("A raw secp256k1 signature is exactly 64 bytes, got "
                    + (rawSixtyFour == null ? "null" : rawSixtyFour.length));
        }
        return new BigInteger[] {
            new BigInteger(1, Arrays.copyOfRange(rawSixtyFour, 0, 32)),
            new BigInteger(1, Arrays.copyOfRange(rawSixtyFour, 32, 64))
        };
    }
}
