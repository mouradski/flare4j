package dev.mouradski.flare4j.core;

import org.web3j.crypto.RawTransaction;

/**
 * Signs transactions on behalf of one account.
 *
 * <h2>flare4j never sees a key</h2>
 *
 * <p>There is deliberately no method here that takes key material, and no implementation shipped
 * that reads a key from a file, an environment variable or a configuration property. That pattern
 * is how keys end up in logs, stack traces and heap dumps, and a library that offers it is
 * providing the weapon.
 *
 * <p>flare4j ships exactly one implementation, {@link CredentialsSigner}, which wraps a web3j
 * {@code Credentials} the caller already holds — typically unlocked from a keystore, a KMS or a
 * vault by code the caller owns. Everything else is yours to implement: a hardware wallet, AWS or
 * GCP KMS, a custody provider. The contract is narrow on purpose so those are easy to write.
 *
 * <h2>Implementing this</h2>
 *
 * <p>An implementation receives a fully formed transaction and returns the signed RLP bytes. It is
 * free to display, log or refuse the transaction first — a hardware wallet will show it to a human,
 * and a policy engine may reject it. Returning anything other than a valid signature over exactly
 * the transaction handed in will simply produce a transaction the network rejects.
 */
public interface FlareSigner {

    /**
     * The account this signer signs for.
     *
     * <p>Used to read the nonce and to estimate gas, so it must be the address the signature will
     * actually recover to. flare4j does <em>not</em> check that the account can pay — nothing here
     * reads a balance, and a call whose value exceeds it is signed and rejected by the network.
     */
    String address();

    /**
     * Signs a transaction and returns the RLP-encoded result, ready to broadcast.
     *
     * @param transaction the transaction to sign, already carrying its chain id for EIP-1559
     * @param chainId passed separately so legacy implementations can apply EIP-155 replay
     *     protection; it always matches the connected network
     */
    byte[] sign(RawTransaction transaction, long chainId);
}
