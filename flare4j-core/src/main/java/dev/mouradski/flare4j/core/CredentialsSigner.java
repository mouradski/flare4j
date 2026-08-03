package dev.mouradski.flare4j.core;

import org.web3j.crypto.Credentials;
import org.web3j.crypto.RawTransaction;
import org.web3j.crypto.TransactionEncoder;

/**
 * Signs with a web3j {@code Credentials} the caller already holds.
 *
 * <p>The only signer flare4j ships, and it takes an unlocked {@code Credentials} rather than any
 * form of key material. How that object came to exist is the caller's business: a keystore file
 * they decrypted, a KMS, a vault. flare4j never learns the key and never persists anything.
 *
 * <pre>{@code
 * Credentials credentials = WalletUtils.loadCredentials(passphrase, keystoreFile);
 * FlareSigner signer = CredentialsSigner.of(credentials);
 * }</pre>
 *
 * <p>There is no {@code CredentialsSigner.fromPrivateKey(String)} and there will not be. If you
 * find yourself wanting one, the key is about to end up somewhere it should not — a properties
 * file, a container environment, a log line.
 */
public final class CredentialsSigner implements FlareSigner {

    private final Credentials credentials;

    private CredentialsSigner(Credentials credentials) {
        this.credentials = credentials;
    }

    public static FlareSigner of(Credentials credentials) {
        if (credentials == null) {
            throw new Flare4jException("credentials must not be null");
        }
        return new CredentialsSigner(credentials);
    }

    @Override
    public String address() {
        return credentials.getAddress();
    }

    @Override
    public byte[] sign(RawTransaction transaction, long chainId) {
        if (transaction == null) {
            throw new Flare4jException("transaction must not be null");
        }
        // An EIP-1559 transaction carries its own chain id, so web3j takes it from there. The
        // parameter stays in the interface for implementations that build legacy transactions and
        // need it for EIP-155.
        return TransactionEncoder.signMessage(transaction, credentials);
    }

    /**
     * Deliberately says nothing about the key.
     *
     * <p>Records and value objects get printed in logs and exception messages without anyone
     * intending it. The address is public information; nothing else here is.
     */
    @Override
    public String toString() {
        return "CredentialsSigner(" + address() + ")";
    }
}
