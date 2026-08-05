package dev.mouradski.flare4j.kms.gcp;

import java.math.BigInteger;
import java.util.Base64;

import com.google.cloud.kms.v1.CryptoKeyVersion.CryptoKeyVersionAlgorithm;
import com.google.cloud.kms.v1.Digest;
import com.google.cloud.kms.v1.KeyManagementServiceClient;
import com.google.cloud.kms.v1.PublicKey;
import com.google.protobuf.ByteString;

import dev.mouradski.flare4j.core.Flare4jException;
import dev.mouradski.flare4j.core.RemoteSecp256k1Signer;

/**
 * Signs with a key held in Google Cloud KMS. The private key never leaves the service.
 *
 * <pre>{@code
 * FlareSigner signer = GcpKmsSigner.of(
 *         KeyManagementServiceClient.create(),
 *         "projects/p/locations/l/keyRings/r/cryptoKeys/k/cryptoKeyVersions/1");
 * }</pre>
 *
 * <p>The key version must use {@code EC_SIGN_SECP256K1_SHA256}, checked once at construction. A
 * P-256 key signs perfectly well and produces signatures no Ethereum chain can recover an address
 * from, so finding out on the first transaction is the wrong moment.
 *
 * <h2>How this differs from AWS KMS</h2>
 *
 * <p><b>Google already normalises {@code s}.</b> Its documentation is explicit: secp256k1 keys
 * "generate signatures in the 'normalized' form only (also known as the 'lower-S form')". AWS KMS
 * does not, and returns whichever half the signature landed in. The base class handles both without
 * being told which backend it is talking to — it normalises when needed and does nothing when not.
 * Between them, the two providers exercise both sides of that branch.
 *
 * <p><b>The public key arrives as PEM, not DER.</b> {@code GetPublicKey} answers with an armoured
 * text block where AWS hands back the {@code SubjectPublicKeyInfo} bytes directly. The armour is
 * stripped and the body decoded below; feeding the PEM text to a DER parser is the mistake this
 * class exists to make once, here, instead of in every caller.
 *
 * <h2>The digest field says SHA-256, and the digest is keccak-256</h2>
 *
 * <p>Not a mismatch to fix. ECDSA signs a 32-byte scalar and does not care how it was produced;
 * {@code Digest.sha256} is simply the field this algorithm reads. The consequence is that Google's
 * own verification would never validate these signatures — verification belongs to
 * {@code ecrecover}, which is what the base class checks against on every signature.
 */
public final class GcpKmsSigner extends RemoteSecp256k1Signer {

    private static final String PEM_BEGIN = "-----BEGIN PUBLIC KEY-----";
    private static final String PEM_END = "-----END PUBLIC KEY-----";

    /**
     * The two operations this adapter needs from Cloud KMS.
     *
     * <p>{@link KeyManagementServiceClient} is a concrete class whose methods are all {@code final},
     * so it can be neither implemented nor subclassed. Without this seam the adapter would only be
     * testable against a real Google Cloud project, which in practice means it would not be tested
     * at all. {@link #of(KeyManagementServiceClient, String)} wraps the real client in three lines.
     */
    public interface KeyOperations {

        /** The public half of a key version, including its algorithm and PEM-armoured material. */
        PublicKey publicKey(String keyVersionName);

        /** Signs a 32-byte digest, returning the DER signature Cloud KMS produced. */
        byte[] signDigest(String keyVersionName, byte[] digest32);
    }

    private final KeyOperations operations;
    private final String keyVersionName;
    private final String address;

    private GcpKmsSigner(KeyOperations operations, String keyVersionName, String address) {
        this.operations = operations;
        this.keyVersionName = keyVersionName;
        this.address = address;
    }

    /**
     * Binds to a key version through a client the caller configured.
     *
     * @param client credentials, endpoint and retry settings are the caller's
     * @param keyVersionName the full resource name, ending in {@code /cryptoKeyVersions/<n>}
     */
    public static GcpKmsSigner of(KeyManagementServiceClient client, String keyVersionName) {
        if (client == null) {
            throw new Flare4jException("client must not be null");
        }
        return of(
                new KeyOperations() {
                    @Override
                    public PublicKey publicKey(String name) {
                        return client.getPublicKey(name);
                    }

                    @Override
                    public byte[] signDigest(String name, byte[] digest32) {
                        return client.asymmetricSign(
                                        name,
                                        Digest.newBuilder()
                                                .setSha256(ByteString.copyFrom(digest32))
                                                .build())
                                .getSignature()
                                .toByteArray();
                    }
                },
                keyVersionName);
    }

    /** Binds through a custom transport — a proxy, a different auth path, or a test. */
    public static GcpKmsSigner of(KeyOperations operations, String keyVersionName) {
        if (operations == null) {
            throw new Flare4jException("operations must not be null");
        }
        if (keyVersionName == null || keyVersionName.isBlank()) {
            throw new Flare4jException("keyVersionName must not be blank");
        }

        PublicKey key = operations.publicKey(keyVersionName);
        if (key == null) {
            throw new Flare4jException("Cloud KMS returned no public key for " + keyVersionName);
        }
        if (key.getAlgorithm() != CryptoKeyVersionAlgorithm.EC_SIGN_SECP256K1_SHA256) {
            throw new Flare4jException("Cloud KMS key version " + keyVersionName + " uses " + key.getAlgorithm()
                    + ", but Flare needs EC_SIGN_SECP256K1_SHA256. A P-256 key signs perfectly well and "
                    + "produces signatures no Ethereum chain can recover an address from.");
        }

        return new GcpKmsSigner(operations, keyVersionName, addressFromDerPublicKey(derFromPem(key.getPem())));
    }

    @Override
    public String address() {
        return address;
    }

    @Override
    protected BigInteger[] signHash(byte[] hash32) {
        byte[] signature = operations.signDigest(keyVersionName, hash32);
        return decodeDerSignature(signature);
    }

    /** The key version this signer uses. */
    public String keyVersionName() {
        return keyVersionName;
    }

    /**
     * Strips PEM armour and decodes the body.
     *
     * <p>Deliberately strict about the markers. A PEM carrying a private key, a certificate or an
     * EC parameters block would base64-decode into something a DER parser accepts far enough to
     * produce a wrong answer rather than an error.
     */
    private static byte[] derFromPem(String pem) {
        if (pem == null || pem.isBlank()) {
            throw new Flare4jException("Cloud KMS returned an empty public key");
        }
        int begin = pem.indexOf(PEM_BEGIN);
        int end = pem.indexOf(PEM_END);
        if (begin < 0 || end < 0 || end < begin) {
            throw new Flare4jException("Cloud KMS returned something that is not a PUBLIC KEY PEM block");
        }
        String body = pem.substring(begin + PEM_BEGIN.length(), end).replaceAll("\\s", "");
        try {
            return Base64.getDecoder().decode(body);
        } catch (IllegalArgumentException e) {
            throw new Flare4jException("The body of the public key PEM is not valid base64", e);
        }
    }
}
