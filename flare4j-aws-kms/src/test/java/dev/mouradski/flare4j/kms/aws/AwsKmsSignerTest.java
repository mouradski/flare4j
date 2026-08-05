package dev.mouradski.flare4j.kms.aws;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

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
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.services.kms.KmsClient;
import software.amazon.awssdk.services.kms.model.GetPublicKeyRequest;
import software.amazon.awssdk.services.kms.model.GetPublicKeyResponse;
import software.amazon.awssdk.services.kms.model.KeySpec;
import software.amazon.awssdk.services.kms.model.KeyUsageType;
import software.amazon.awssdk.services.kms.model.MessageType;
import software.amazon.awssdk.services.kms.model.SignRequest;
import software.amazon.awssdk.services.kms.model.SignResponse;
import software.amazon.awssdk.services.kms.model.SigningAlgorithmSpec;

import dev.mouradski.flare4j.core.CredentialsSigner;
import dev.mouradski.flare4j.core.Flare4jException;
import dev.mouradski.flare4j.core.FlareSigner;

/**
 * The AWS KMS adapter, driven by a KMS that is not AWS.
 *
 * <p>{@code KmsClient} is an interface, so the service can be stood in for by a locally generated
 * key that answers exactly as the real one does: a DER {@code SubjectPublicKeyInfo} from
 * {@code GetPublicKey}, and a DER signature from {@code Sign}. No account, no credentials, no
 * network — and no part of the adapter is stubbed out, only the service behind it.
 *
 * <p>The assertion that matters is the same one used for every signer here: the bytes must be
 * indistinguishable from signing with a local key.
 */
class AwsKmsSignerTest {

    private static final BigInteger CURVE_ORDER = Sign.CURVE_PARAMS.getN();

    /** A KMS that holds one locally generated key and behaves like the documented service. */
    private static final class FakeKms implements KmsClient {
        private final Credentials credentials;
        private final KeySpec keySpec;
        private final KeyUsageType keyUsage;
        private final boolean forceUpperHalfS;
        private final List<SignRequest> signRequests = new ArrayList<>();

        FakeKms(Credentials credentials) {
            this(credentials, KeySpec.ECC_SECG_P256_K1, KeyUsageType.SIGN_VERIFY, false);
        }

        FakeKms(Credentials credentials, KeySpec keySpec, KeyUsageType keyUsage, boolean forceUpperHalfS) {
            this.credentials = credentials;
            this.keySpec = keySpec;
            this.keyUsage = keyUsage;
            this.forceUpperHalfS = forceUpperHalfS;
        }

        @Override
        public GetPublicKeyResponse getPublicKey(GetPublicKeyRequest request) {
            return GetPublicKeyResponse.builder()
                    .keyId(request.keyId())
                    .keySpec(keySpec)
                    .keyUsage(keyUsage)
                    .publicKey(SdkBytes.fromByteArray(spki(credentials)))
                    .build();
        }

        @Override
        public SignResponse sign(SignRequest request) {
            signRequests.add(request);
            ECDSASignature signature =
                    credentials.getEcKeyPair().sign(request.message().asByteArray());
            // KMS does not normalise s. Forcing the upper half reproduces the half of real
            // signatures that arrive that way.
            BigInteger s = forceUpperHalfS ? CURVE_ORDER.subtract(signature.s) : signature.s;
            return SignResponse.builder()
                    .signature(SdkBytes.fromByteArray(der(signature.r, s)))
                    .build();
        }

        @Override
        public String serviceName() {
            return "kms";
        }

        @Override
        public void close() {}
    }

    private static Credentials ephemeral() {
        try {
            return Credentials.create(Keys.createEcKeyPair());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] spki(Credentials credentials) {
        try {
            byte[] point = new byte[65];
            point[0] = 0x04;
            System.arraycopy(Numeric.toBytesPadded(credentials.getEcKeyPair().getPublicKey(), 64), 0, point, 1, 64);
            return new SubjectPublicKeyInfo(
                            new AlgorithmIdentifier(X9ObjectIdentifiers.id_ecPublicKey, SECObjectIdentifiers.secp256k1),
                            point)
                    .getEncoded();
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
    @DisplayName("a KMS-held key signs exactly as a local one would")
    void parityWithLocalSigning() {
        Credentials credentials = ephemeral();
        FlareSigner kms = AwsKmsSigner.of(new FakeKms(credentials), "alias/flare");

        assertArrayEquals(
                CredentialsSigner.of(credentials).sign(sampleTransaction(), 114L),
                kms.sign(sampleTransaction(), 114L),
                "a key in KMS must produce the same transaction as one held locally");
    }

    @Test
    @DisplayName("an upper-half s from KMS still lands on the right address")
    void upperHalfSFromKms() {
        // KMS does not normalise s, so roughly half of real signatures arrive in the upper half.
        // This forces that case rather than waiting for it.
        Credentials credentials = ephemeral();
        FlareSigner kms = AwsKmsSigner.of(
                new FakeKms(credentials, KeySpec.ECC_SECG_P256_K1, KeyUsageType.SIGN_VERIFY, true), "alias/flare");

        assertArrayEquals(
                CredentialsSigner.of(credentials).sign(sampleTransaction(), 114L), kms.sign(sampleTransaction(), 114L));
    }

    @Test
    @DisplayName("the address is derived from the key, not configured")
    void addressComesFromKms() {
        Credentials credentials = ephemeral();
        AwsKmsSigner kms = AwsKmsSigner.of(new FakeKms(credentials), "alias/flare");

        assertEquals(credentials.getAddress().toLowerCase(), kms.address().toLowerCase());
        assertEquals("alias/flare", kms.keyId());
    }

    @Test
    @DisplayName("the digest is sent as DIGEST, never hashed a second time")
    void digestIsNotRehashed() {
        // Sending a digest as RAW makes KMS sign the hash of the hash. The signature is valid, the
        // recovered address is a stranger, and nothing about the call looks wrong.
        Credentials credentials = ephemeral();
        FakeKms fake = new FakeKms(credentials);
        AwsKmsSigner.of(fake, "alias/flare").sign(sampleTransaction(), 114L);

        assertEquals(1, fake.signRequests.size());
        SignRequest request = fake.signRequests.get(0);
        assertEquals(MessageType.DIGEST, request.messageType());
        assertEquals(SigningAlgorithmSpec.ECDSA_SHA_256, request.signingAlgorithm());
        assertEquals(32, request.message().asByteArray().length);
    }

    @Test
    @DisplayName("a key on the wrong curve is refused at construction, not at the first payment")
    void wrongCurveIsRefusedUpFront() {
        // An alias pointing at a NIST P-256 key looks entirely healthy. It signs, and produces
        // signatures no Ethereum chain can recover an address from.
        Credentials credentials = ephemeral();
        FakeKms p256 = new FakeKms(credentials, KeySpec.ECC_NIST_P256, KeyUsageType.SIGN_VERIFY, false);

        Flare4jException e = assertThrows(Flare4jException.class, () -> AwsKmsSigner.of(p256, "alias/wrong"));
        assertTrue(e.getMessage().contains("ECC_SECG_P256K1"));
    }

    @Test
    @DisplayName("a key that cannot sign is refused too")
    void wrongUsageIsRefused() {
        Credentials credentials = ephemeral();
        FakeKms encryptOnly = new FakeKms(credentials, KeySpec.ECC_SECG_P256_K1, KeyUsageType.ENCRYPT_DECRYPT, false);

        Flare4jException e = assertThrows(Flare4jException.class, () -> AwsKmsSigner.of(encryptOnly, "alias/wrong"));
        assertTrue(e.getMessage().contains("SIGN_VERIFY"));
    }

    @Test
    @DisplayName("arguments are checked before any call is billed")
    void argumentsAreChecked() {
        Credentials credentials = ephemeral();
        assertThrows(Flare4jException.class, () -> AwsKmsSigner.of(null, "alias/flare"));
        assertThrows(Flare4jException.class, () -> AwsKmsSigner.of(new FakeKms(credentials), null));
        assertThrows(Flare4jException.class, () -> AwsKmsSigner.of(new FakeKms(credentials), "  "));
    }

    @Test
    @DisplayName("printing the signer reveals only the public address")
    void toStringSaysNothingElse() {
        Credentials credentials = ephemeral();
        AwsKmsSigner kms = AwsKmsSigner.of(new FakeKms(credentials), "alias/flare-treasury");
        String printed = kms.toString();

        assertTrue(printed.contains(credentials.getAddress()));
        // The key id is not secret, but it is an infrastructure detail that has no business in
        // every log line that happens to print a signer.
        assertFalse(printed.contains("alias/flare-treasury"));
        assertFalse(printed.contains(credentials.getEcKeyPair().getPrivateKey().toString(16)));
    }
}
