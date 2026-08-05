package dev.mouradski.flare4j.kms.gcp;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.util.Base64;

import com.google.cloud.kms.v1.CryptoKeyVersion.CryptoKeyVersionAlgorithm;
import com.google.cloud.kms.v1.PublicKey;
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
import org.web3j.crypto.Keys;
import org.web3j.crypto.RawTransaction;
import org.web3j.crypto.Sign;
import org.web3j.utils.Numeric;

import dev.mouradski.flare4j.core.CredentialsSigner;
import dev.mouradski.flare4j.core.Flare4jException;
import dev.mouradski.flare4j.core.FlareSigner;

/**
 * The Cloud KMS adapter, driven by a KMS that is not Google.
 *
 * <p>{@link GcpKmsSigner.KeyOperations} is the seam that makes this possible: the real
 * {@code KeyManagementServiceClient} is a concrete class with 153 {@code final} methods, so it can
 * be neither implemented nor subclassed. Behind the seam sits a locally generated key answering as
 * the documented service does — a PEM-armoured public key, and a DER signature already in lower-S
 * form.
 */
class GcpKmsSignerTest {

    private static final String KEY = "projects/p/locations/l/keyRings/r/cryptoKeys/k/cryptoKeyVersions/1";
    private static final BigInteger CURVE_ORDER = Sign.CURVE_PARAMS.getN();

    /** A Cloud KMS that holds one locally generated key and answers as the service documents. */
    private record FakeKms(Credentials credentials, CryptoKeyVersionAlgorithm algorithm, String pemOverride)
            implements GcpKmsSigner.KeyOperations {

        FakeKms(Credentials credentials) {
            this(credentials, CryptoKeyVersionAlgorithm.EC_SIGN_SECP256K1_SHA256, null);
        }

        @Override
        public PublicKey publicKey(String keyVersionName) {
            return PublicKey.newBuilder()
                    .setName(keyVersionName)
                    .setAlgorithm(algorithm)
                    .setPem(pemOverride != null ? pemOverride : pem(credentials))
                    .build();
        }

        @Override
        public byte[] signDigest(String keyVersionName, byte[] digest32) {
            if (digest32.length != 32) {
                throw new IllegalArgumentException("expected a 32-byte digest, got " + digest32.length);
            }
            ECDSASignature signature = credentials.getEcKeyPair().sign(digest32);
            // Google normalises to lower-S before returning, unlike AWS.
            BigInteger s = signature.s.compareTo(CURVE_ORDER.shiftRight(1)) > 0
                    ? CURVE_ORDER.subtract(signature.s)
                    : signature.s;
            return der(signature.r, s);
        }
    }

    private static Credentials ephemeral() {
        try {
            return Credentials.create(Keys.createEcKeyPair());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** The public key as Cloud KMS returns it: armoured, wrapped at 64 characters. */
    private static String pem(Credentials credentials) {
        try {
            byte[] point = new byte[65];
            point[0] = 0x04;
            System.arraycopy(Numeric.toBytesPadded(credentials.getEcKeyPair().getPublicKey(), 64), 0, point, 1, 64);
            byte[] der = new SubjectPublicKeyInfo(
                            new AlgorithmIdentifier(X9ObjectIdentifiers.id_ecPublicKey, SECObjectIdentifiers.secp256k1),
                            point)
                    .getEncoded();
            String body = Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(der);
            return "-----BEGIN PUBLIC KEY-----\n" + body + "\n-----END PUBLIC KEY-----\n";
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] der(BigInteger r, BigInteger s) {
        try {
            return new DERSequence(new ASN1Encodable[] {new ASN1Integer(r), new ASN1Integer(s)}).getEncoded();
        } catch (Exception e) {
            throw new IllegalStateException(e);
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

    @Test
    @DisplayName("a Cloud KMS key signs exactly as a local one would")
    void parityWithLocalSigning() {
        Credentials credentials = ephemeral();
        FlareSigner kms = GcpKmsSigner.of(new FakeKms(credentials), KEY);

        assertArrayEquals(
                CredentialsSigner.of(credentials).sign(sampleTransaction(), 114L),
                kms.sign(sampleTransaction(), 114L),
                "a key in Cloud KMS must produce the same transaction as one held locally");
    }

    @Test
    @DisplayName("the PEM armour is stripped and the address derived from what is inside")
    void pemIsDecoded() {
        // The difference from AWS, which returns DER directly. Handing PEM text to a DER parser is
        // the mistake this adapter exists to make once, here.
        Credentials credentials = ephemeral();
        GcpKmsSigner kms = GcpKmsSigner.of(new FakeKms(credentials), KEY);

        assertEquals(credentials.getAddress().toLowerCase(), kms.address().toLowerCase());
        assertEquals(KEY, kms.keyVersionName());
    }

    @Test
    @DisplayName("a PEM that is not a public key block is refused")
    void malformedPemIsRefused() {
        Credentials credentials = ephemeral();
        for (String bad : new String[] {
            "",
            "not a pem at all",
            // Right shape, wrong block: a private key or a certificate would base64-decode into
            // something a DER parser accepts far enough to answer rather than fail.
            "-----BEGIN CERTIFICATE-----\nMIIBIjAN\n-----END CERTIFICATE-----",
            "-----BEGIN PUBLIC KEY-----\n!!!not base64!!!\n-----END PUBLIC KEY-----"
        }) {
            assertThrows(
                    Flare4jException.class,
                    () -> GcpKmsSigner.of(
                            new FakeKms(credentials, CryptoKeyVersionAlgorithm.EC_SIGN_SECP256K1_SHA256, bad), KEY),
                    "expected refusal for: " + bad);
        }
    }

    @Test
    @DisplayName("a key on the wrong curve is refused at construction")
    void wrongAlgorithmIsRefused() {
        Credentials credentials = ephemeral();
        FakeKms p256 = new FakeKms(credentials, CryptoKeyVersionAlgorithm.EC_SIGN_P256_SHA256, null);

        Flare4jException e = assertThrows(Flare4jException.class, () -> GcpKmsSigner.of(p256, KEY));
        assertTrue(e.getMessage().contains("EC_SIGN_SECP256K1_SHA256"));
    }

    @Test
    @DisplayName("arguments are checked before any call is billed")
    void argumentsAreChecked() {
        Credentials credentials = ephemeral();
        assertThrows(
                Flare4jException.class,
                () -> GcpKmsSigner.of((com.google.cloud.kms.v1.KeyManagementServiceClient) null, KEY));
        assertThrows(Flare4jException.class, () -> GcpKmsSigner.of((GcpKmsSigner.KeyOperations) null, KEY));
        assertThrows(Flare4jException.class, () -> GcpKmsSigner.of(new FakeKms(credentials), null));
        assertThrows(Flare4jException.class, () -> GcpKmsSigner.of(new FakeKms(credentials), "  "));
    }

    @Test
    @DisplayName("printing the signer reveals only the public address")
    void toStringSaysNothingElse() {
        Credentials credentials = ephemeral();
        GcpKmsSigner kms = GcpKmsSigner.of(new FakeKms(credentials), KEY);
        String printed = kms.toString();

        assertTrue(printed.contains(credentials.getAddress()));
        assertFalse(printed.contains(KEY));
        assertFalse(printed.contains(credentials.getEcKeyPair().getPrivateKey().toString(16)));
    }
}
