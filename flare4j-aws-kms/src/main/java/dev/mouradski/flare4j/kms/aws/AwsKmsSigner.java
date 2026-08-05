package dev.mouradski.flare4j.kms.aws;

import java.math.BigInteger;

import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.services.kms.KmsClient;
import software.amazon.awssdk.services.kms.model.GetPublicKeyRequest;
import software.amazon.awssdk.services.kms.model.GetPublicKeyResponse;
import software.amazon.awssdk.services.kms.model.KeySpec;
import software.amazon.awssdk.services.kms.model.KeyUsageType;
import software.amazon.awssdk.services.kms.model.MessageType;
import software.amazon.awssdk.services.kms.model.SignRequest;
import software.amazon.awssdk.services.kms.model.SigningAlgorithmSpec;

import dev.mouradski.flare4j.core.Flare4jException;
import dev.mouradski.flare4j.core.RemoteSecp256k1Signer;

/**
 * Signs with a key held in AWS KMS. The private key never leaves the service.
 *
 * <pre>{@code
 * FlareSigner signer = AwsKmsSigner.of(KmsClient.create(), "alias/flare-treasury");
 * FlareTransactor tx = FlareTransactor.using(flare, signer, gasPolicy);
 * }</pre>
 *
 * <p>The key must have spec {@code ECC_SECG_P256K1} and usage {@code SIGN_VERIFY}. Both are checked
 * once at construction, because the alternative is a mistake that only surfaces on the first
 * transaction — and an alias pointing at a NIST P-256 key looks entirely healthy until then.
 *
 * <h2>Two things worth knowing</h2>
 *
 * <p><b>The signing algorithm says SHA-256, and the digest is keccak-256.</b> That is not a
 * mismatch to fix. ECDSA signs a 32-byte scalar and does not care how it was produced;
 * {@code MessageType.DIGEST} tells KMS to sign the bytes as given rather than hash them again. The
 * consequence is that {@code kms:Verify} will never validate these signatures — it would re-derive
 * a SHA-256 digest of the digest. Verification belongs to {@code ecrecover}, which is what the base
 * class checks against on every signature.
 *
 * <p><b>KMS does not normalise {@code s}.</b> It returns whichever half the signature landed in,
 * which is correct ECDSA and unusable as-is on Ethereum since EIP-2. The base class handles it,
 * together with the recovery bit — the two must move together, and doing only the first is the bug
 * that produces a valid-looking signature for the wrong address.
 *
 * <h2>Cost and latency</h2>
 *
 * <p>Every signature is a network round trip and a billed KMS operation. The public key is fetched
 * once at construction and cached; nothing else is.
 */
public final class AwsKmsSigner extends RemoteSecp256k1Signer {

    private final KmsClient kms;
    private final String keyId;
    private final String address;

    private AwsKmsSigner(KmsClient kms, String keyId, String address) {
        this.kms = kms;
        this.keyId = keyId;
        this.address = address;
    }

    /**
     * Binds to a KMS key, verifying up front that it can sign Flare transactions at all.
     *
     * @param kms a client the caller configured — region, credentials and retry policy are theirs
     * @param keyId a key id, key ARN, alias name or alias ARN
     * @throws Flare4jException if the key is not a secp256k1 signing key
     */
    public static AwsKmsSigner of(KmsClient kms, String keyId) {
        if (kms == null) {
            throw new Flare4jException("kms must not be null");
        }
        if (keyId == null || keyId.isBlank()) {
            throw new Flare4jException("keyId must not be blank");
        }

        GetPublicKeyResponse key =
                kms.getPublicKey(GetPublicKeyRequest.builder().keyId(keyId).build());

        if (key.keySpec() != KeySpec.ECC_SECG_P256_K1) {
            throw new Flare4jException("KMS key " + keyId + " has spec " + key.keySpecAsString()
                    + ", but Flare needs ECC_SECG_P256K1. A NIST P-256 key signs perfectly well and "
                    + "produces signatures no Ethereum chain can recover an address from.");
        }
        if (key.keyUsage() != KeyUsageType.SIGN_VERIFY) {
            throw new Flare4jException(
                    "KMS key " + keyId + " has usage " + key.keyUsageAsString() + ", not SIGN_VERIFY");
        }

        return new AwsKmsSigner(
                kms, keyId, addressFromDerPublicKey(key.publicKey().asByteArray()));
    }

    @Override
    public String address() {
        return address;
    }

    @Override
    protected BigInteger[] signHash(byte[] hash32) {
        SdkBytes signature = kms.sign(SignRequest.builder()
                        .keyId(keyId)
                        // DIGEST, so KMS signs these 32 bytes rather than hashing them again. Sending
                        // a digest as RAW would sign the hash of the hash, silently.
                        .messageType(MessageType.DIGEST)
                        .signingAlgorithm(SigningAlgorithmSpec.ECDSA_SHA_256)
                        .message(SdkBytes.fromByteArray(hash32))
                        .build())
                .signature();

        // "a DER-encoded object as defined by ANSI X9.62-2005 and RFC 3279 Section 2.2.3",
        // per the Sign API reference. Its length varies between 70 and 72 bytes.
        return decodeDerSignature(signature.asByteArray());
    }

    /** The KMS key this signer uses. Not a secret — but the private key material never appears here. */
    public String keyId() {
        return keyId;
    }
}
