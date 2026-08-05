package dev.mouradski.flare4j.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.util.Arrays;

import org.bouncycastle.asn1.ASN1Encodable;
import org.bouncycastle.asn1.ASN1Integer;
import org.bouncycastle.asn1.DERSequence;
import org.bouncycastle.asn1.sec.SECObjectIdentifiers;
import org.bouncycastle.asn1.x509.AlgorithmIdentifier;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.web3j.crypto.Credentials;
import org.web3j.crypto.ECDSASignature;
import org.web3j.crypto.ECKeyPair;
import org.web3j.crypto.Keys;
import org.web3j.crypto.RawTransaction;
import org.web3j.crypto.Sign;
import org.web3j.crypto.SignedRawTransaction;
import org.web3j.crypto.TransactionDecoder;
import org.web3j.utils.Numeric;

/**
 * The remote signing base class, exercised against a simulated backend.
 *
 * <p>No vault, no KMS, no network. The backend here is a locally generated key that returns only
 * {@code (r, s)} — exactly what a real one gives back, and exactly what makes the two traps this
 * class exists for reachable.
 */
class RemoteSignerTest {

    private static final BigInteger CURVE_ORDER = Sign.CURVE_PARAMS.getN();

    private static Credentials ephemeral() {
        try {
            return Credentials.create(Keys.createEcKeyPair());
        } catch (Exception e) {
            throw new IllegalStateException("could not generate a throwaway key", e);
        }
    }

    private static RawTransaction sampleTransaction() {
        return RawTransaction.createTransaction(
                114L,
                BigInteger.valueOf(7),
                BigInteger.valueOf(21_000),
                "0x000000000000000000000000000000000000dead",
                BigInteger.valueOf(1),
                "0x",
                BigInteger.valueOf(150_000_000_000L),
                BigInteger.valueOf(1_150_000_000_000L));
    }

    /** A backend that behaves like a well-mannered HSM: returns (r, s) and nothing else. */
    private static class SimulatedBackend extends RemoteSecp256k1Signer {
        private final ECKeyPair keyPair;
        private final boolean forceUpperHalfS;
        private final String claimedAddress;

        SimulatedBackend(Credentials credentials, boolean forceUpperHalfS, String claimedAddress) {
            this.keyPair = credentials.getEcKeyPair();
            this.forceUpperHalfS = forceUpperHalfS;
            this.claimedAddress = claimedAddress;
        }

        @Override
        public String address() {
            return claimedAddress;
        }

        @Override
        protected BigInteger[] signHash(byte[] hash32) {
            assertEquals(32, hash32.length, "the backend must always receive a 32-byte digest");
            ECDSASignature signature = keyPair.sign(hash32);
            BigInteger s = forceUpperHalfS ? CURVE_ORDER.subtract(signature.s) : signature.s;
            return new BigInteger[] {signature.r, s};
        }
    }

    @Test
    @DisplayName("a remote signature is byte-identical to a locally signed one")
    void parityWithLocalSigning() {
        // The decisive test. web3j signs deterministically, so if the recovery id is recovered
        // correctly the two paths must produce exactly the same bytes. Any mistake in v, in the
        // encoding or in the digest shows up as a difference here.
        Credentials credentials = ephemeral();
        FlareSigner local = CredentialsSigner.of(credentials);
        FlareSigner remote = new SimulatedBackend(credentials, false, credentials.getAddress());

        assertArrayEquals(
                local.sign(sampleTransaction(), 114L),
                remote.sign(sampleTransaction(), 114L),
                "a key held remotely must produce the same transaction as one held locally");
    }

    @Test
    @DisplayName("an upper-half s is normalised, and the recovery id flipped with it")
    void upperHalfSIsHandled() throws Exception {
        // The trap that matters most, because it fails quietly. (r, s) and (r, n - s) are both
        // valid ECDSA; Ethereum rejects the upper form since EIP-2. Normalising s without flipping
        // the recovery bit yields a signature that passes every superficial check and recovers to
        // the wrong address.
        Credentials credentials = ephemeral();
        FlareSigner remote = new SimulatedBackend(credentials, true, credentials.getAddress());

        byte[] signed = remote.sign(sampleTransaction(), 114L);
        SignedRawTransaction decoded = (SignedRawTransaction) TransactionDecoder.decode(Numeric.toHexString(signed));

        assertEquals(credentials.getAddress().toLowerCase(), decoded.getFrom().toLowerCase());
    }

    @Test
    @DisplayName("the normalised signature is the same one a local signer would produce")
    void normalisationConverges() {
        // Both halves describe the same signature, so once normalised they must coincide with what
        // local signing gives — web3j canonicalises too.
        Credentials credentials = ephemeral();
        FlareSigner local = CredentialsSigner.of(credentials);
        FlareSigner upperHalf = new SimulatedBackend(credentials, true, credentials.getAddress());

        assertArrayEquals(local.sign(sampleTransaction(), 114L), upperHalf.sign(sampleTransaction(), 114L));
    }

    @Test
    @DisplayName("isUpperHalf answers what the class documents")
    void upperHalfDetection() {
        BigInteger half = CURVE_ORDER.shiftRight(1);
        assertFalse(RemoteSecp256k1Signer.isUpperHalf(BigInteger.ONE));
        assertFalse(RemoteSecp256k1Signer.isUpperHalf(half));
        assertTrue(RemoteSecp256k1Signer.isUpperHalf(half.add(BigInteger.ONE)));
        assertTrue(RemoteSecp256k1Signer.isUpperHalf(CURVE_ORDER.subtract(BigInteger.ONE)));
    }

    @Test
    @DisplayName("a backend signing with a different key than the signer claims is caught")
    void mismatchedKeyIsCaught() {
        // The realistic misconfiguration: the vault path points at a key that is not the one the
        // address belongs to. Without the recovery check this would produce a transaction that
        // debits a stranger, or is simply rejected with no explanation.
        Credentials signingKey = ephemeral();
        Credentials otherAccount = ephemeral();
        FlareSigner confused = new SimulatedBackend(signingKey, false, otherAccount.getAddress());

        Flare4jException e = assertThrows(Flare4jException.class, () -> confused.sign(sampleTransaction(), 114L));
        assertTrue(e.getMessage().contains("does not recover to"));
        assertTrue(e.getMessage().contains("Nothing was broadcast"));
    }

    /**
     * {@code r} is read as the x coordinate of a curve point, and about half of all values are not
     * on secp256k1. Bouncy Castle answers those by throwing rather than returning null, so both
     * halves of that coin have to be pinned — otherwise the test passes or fails depending on the
     * key it happened to generate.
     */
    private static RemoteSecp256k1Signer backendReturning(BigInteger r, BigInteger s, String address) {
        return new RemoteSecp256k1Signer() {
            @Override
            public String address() {
                return address;
            }

            @Override
            protected BigInteger[] signHash(byte[] hash32) {
                return new BigInteger[] {r, s};
            }
        };
    }

    @Test
    @DisplayName("an r that is not even on the curve is refused in this SDK's own terms")
    void offCurveRIsRefusedCleanly() {
        // x = 5 has no y on secp256k1: 5^3 + 7 is a quadratic non-residue mod p. Recovery cannot be
        // attempted at all, and the caller must still be told what happened and that nothing went
        // out — not handed "Invalid point compression" from a curve library three layers down.
        Credentials credentials = ephemeral();
        FlareSigner offCurve =
                backendReturning(BigInteger.valueOf(5), BigInteger.valueOf(42), credentials.getAddress());

        Flare4jException e = assertThrows(Flare4jException.class, () -> offCurve.sign(sampleTransaction(), 114L));
        assertTrue(e.getMessage().contains("Nothing was broadcast"));
    }

    @Test
    @DisplayName("an r that is on the curve but belongs to another key is refused too")
    void onCurveButWrongKeyIsRefused() {
        // x = 1 is a real point, so recovery succeeds and returns a public key — just not the one
        // claimed. This is the other half of the coin, and it must fail the same way.
        Credentials credentials = ephemeral();
        FlareSigner wrong = backendReturning(BigInteger.ONE, BigInteger.valueOf(42), credentials.getAddress());

        Flare4jException e = assertThrows(Flare4jException.class, () -> wrong.sign(sampleTransaction(), 114L));
        assertTrue(e.getMessage().contains("does not recover to"));
    }

    @Test
    @DisplayName("r and s returned the wrong way round are caught rather than broadcast")
    void swappedComponentsAreCaught() {
        Credentials credentials = ephemeral();
        RemoteSecp256k1Signer swapped = new RemoteSecp256k1Signer() {
            @Override
            public String address() {
                return credentials.getAddress();
            }

            @Override
            protected BigInteger[] signHash(byte[] hash32) {
                ECDSASignature signature = credentials.getEcKeyPair().sign(hash32);
                return new BigInteger[] {signature.s, signature.r};
            }
        };
        assertThrows(Flare4jException.class, () -> swapped.sign(sampleTransaction(), 114L));
    }

    @Test
    @DisplayName("a malformed answer from the backend is refused")
    void malformedBackendAnswers() {
        Credentials credentials = ephemeral();
        for (BigInteger[] answer : new BigInteger[][] {
            null,
            new BigInteger[] {BigInteger.ONE},
            new BigInteger[] {null, BigInteger.ONE},
            new BigInteger[] {BigInteger.ZERO, BigInteger.ONE},
            new BigInteger[] {BigInteger.ONE, CURVE_ORDER}
        }) {
            RemoteSecp256k1Signer broken = new RemoteSecp256k1Signer() {
                @Override
                public String address() {
                    return credentials.getAddress();
                }

                @Override
                protected BigInteger[] signHash(byte[] hash32) {
                    return answer;
                }
            };
            assertThrows(
                    Flare4jException.class,
                    () -> broken.sign(sampleTransaction(), 114L),
                    "expected refusal for " + Arrays.toString(answer));
        }
    }

    @Test
    @DisplayName("a 64-byte concatenation splits into r and s")
    void rawSignatureSplitting() {
        // Several backends return the two halves glued together rather than as numbers.
        byte[] raw = new byte[64];
        raw[31] = 5;
        raw[63] = 9;
        BigInteger[] split = RemoteSecp256k1Signer.splitRawSignature(raw);
        assertEquals(BigInteger.valueOf(5), split[0]);
        assertEquals(BigInteger.valueOf(9), split[1]);

        assertThrows(Flare4jException.class, () -> RemoteSecp256k1Signer.splitRawSignature(new byte[63]));
        assertThrows(Flare4jException.class, () -> RemoteSecp256k1Signer.splitRawSignature(null));
    }

    @Test
    @DisplayName("an invalid claimed address is refused before the backend is called")
    void invalidClaimedAddress() {
        Credentials credentials = ephemeral();
        FlareSigner bad = new SimulatedBackend(credentials, false, "not-an-address");
        assertThrows(Flare4jException.class, () -> bad.sign(sampleTransaction(), 114L));
    }

    @Test
    @DisplayName("printing a remote signer reveals only the public address")
    void toStringRevealsNothingElse() {
        Credentials credentials = ephemeral();
        FlareSigner remote = new SimulatedBackend(credentials, false, credentials.getAddress());
        String printed = remote.toString();

        assertTrue(printed.contains(credentials.getAddress()));
        assertFalse(printed.contains(credentials.getEcKeyPair().getPrivateKey().toString()));
        assertFalse(printed.contains(credentials.getEcKeyPair().getPrivateKey().toString(16)));
    }

    @Test
    @DisplayName("the transaction still binds its chain id when signed remotely")
    void chainIdSurvivesRemoteSigning() throws Exception {
        Credentials credentials = ephemeral();
        FlareSigner remote = new SimulatedBackend(credentials, false, credentials.getAddress());

        byte[] signed = remote.sign(sampleTransaction(), 114L);
        SignedRawTransaction decoded = (SignedRawTransaction) TransactionDecoder.decode(Numeric.toHexString(signed));
        var body = (org.web3j.crypto.transaction.type.Transaction1559) decoded.getTransaction();

        assertEquals(114L, body.getChainId());
    }

    /** A DER signature, encoded the way AWS KMS, GCP KMS and PKCS#11 HSMs return one. */
    private static byte[] der(BigInteger r, BigInteger s) {
        try {
            return new DERSequence(new ASN1Encodable[] {new ASN1Integer(r), new ASN1Integer(s)}).getEncoded();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** A SubjectPublicKeyInfo, the shape a KMS hands back from GetPublicKey. */
    private static byte[] spki(Credentials credentials) {
        try {
            byte[] point = new byte[65];
            point[0] = 0x04;
            byte[] xy = Numeric.toBytesPadded(credentials.getEcKeyPair().getPublicKey(), 64);
            System.arraycopy(xy, 0, point, 1, 64);
            return new SubjectPublicKeyInfo(
                            new AlgorithmIdentifier(X9ObjectIdentifiers.id_ecPublicKey, SECObjectIdentifiers.secp256k1),
                            point)
                    .getEncoded();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("a DER-returning backend signs identically to a local key")
    void derBackendMatchesLocalSigning() {
        // The whole KMS path in one assertion. A backend that answers with DER and a public key,
        // exactly as AWS and GCP do, must produce byte-identical output to signing locally.
        Credentials credentials = ephemeral();
        RemoteSecp256k1Signer kmsLike = new RemoteSecp256k1Signer() {
            @Override
            public String address() {
                return addressFromDerPublicKey(spki(credentials));
            }

            @Override
            protected BigInteger[] signHash(byte[] hash32) {
                ECDSASignature signature = credentials.getEcKeyPair().sign(hash32);
                return decodeDerSignature(der(signature.r, signature.s));
            }
        };

        assertEquals(credentials.getAddress().toLowerCase(), kmsLike.address().toLowerCase());
        assertArrayEquals(
                CredentialsSigner.of(credentials).sign(sampleTransaction(), 114L),
                kmsLike.sign(sampleTransaction(), 114L));
    }

    @Test
    @DisplayName("DER components keep their value whatever their encoded length")
    void derLengthVaries() {
        // A DER INTEGER drops leading zero bytes and gains one back when the high bit is set, so a
        // secp256k1 signature is 70 to 72 bytes. Slicing r out at a fixed offset works most of the
        // time and silently produces a wrong signature the rest — the worst possible failure rate.
        BigInteger small = BigInteger.valueOf(1);
        BigInteger highBit = new BigInteger("ff".repeat(32), 16).shiftRight(1).add(BigInteger.ONE);

        assertArrayEquals(new BigInteger[] {small, small}, RemoteSecp256k1Signer.decodeDerSignature(der(small, small)));
        assertArrayEquals(
                new BigInteger[] {highBit, small}, RemoteSecp256k1Signer.decodeDerSignature(der(highBit, small)));
        assertTrue(der(highBit, highBit).length > der(small, small).length);
    }

    @Test
    @DisplayName("a malformed DER signature is refused rather than misread")
    void malformedDerIsRefused() {
        for (byte[] bad : new byte[][] {
            null,
            new byte[0],
            new byte[] {0x01, 0x02, 0x03},
            // A SEQUENCE of one INTEGER: structurally valid DER, wrong shape for a signature.
            derOf(new ASN1Integer(BigInteger.ONE))
        }) {
            assertThrows(Flare4jException.class, () -> RemoteSecp256k1Signer.decodeDerSignature(bad));
        }
    }

    private static byte[] derOf(ASN1Encodable... elements) {
        try {
            return new DERSequence(elements).getEncoded();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("the address is derived from the key, never configured beside it")
    void addressComesFromThePublicKey() {
        Credentials credentials = ephemeral();
        assertEquals(
                credentials.getAddress().toLowerCase(),
                RemoteSecp256k1Signer.addressFromDerPublicKey(spki(credentials)).toLowerCase());
    }

    @Test
    @DisplayName("a public key that is not an uncompressed secp256k1 point is refused")
    void nonUncompressedPublicKeyIsRefused() {
        Credentials credentials = ephemeral();
        byte[] valid = spki(credentials);

        // Flip the 0x04 marker: a compressed point, or another curve, would land here.
        byte[] compressedMarker = valid.clone();
        compressedMarker[compressedMarker.length - 65] = 0x02;

        assertThrows(Flare4jException.class, () -> RemoteSecp256k1Signer.addressFromDerPublicKey(compressedMarker));
        assertThrows(Flare4jException.class, () -> RemoteSecp256k1Signer.addressFromDerPublicKey(null));
        assertThrows(Flare4jException.class, () -> RemoteSecp256k1Signer.addressFromDerPublicKey(new byte[0]));
        assertThrows(Flare4jException.class, () -> RemoteSecp256k1Signer.addressFromDerPublicKey(new byte[] {1, 2, 3}));
    }
}
