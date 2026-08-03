package dev.mouradski.flare4j.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.math.BigInteger;
import java.time.Duration;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.web3j.crypto.Credentials;
import org.web3j.protocol.core.DefaultBlockParameterName;
import org.web3j.protocol.core.methods.response.TransactionReceipt;

/**
 * Sending real transactions on Coston2.
 *
 * <p><b>Skipped unless you opt in.</b> Set {@code FLARE4J_COSTON2_TEST_KEY} to the private key of a
 * throwaway testnet account and run {@code mvn verify -Pintegration}. Without it every test here
 * reports as skipped, which is why CI stays green.
 *
 * <pre>
 * cast wallet new                                   # generate a throwaway account
 * # fund the address at https://faucet.flare.network/coston2
 * export FLARE4J_COSTON2_TEST_KEY=0x...
 * </pre>
 *
 * <p>Use an account that holds nothing you would miss. It is a testnet, the tokens are free, and a
 * key that has ever touched a terminal history should never hold anything real.
 *
 * <p>Note that the environment variable is read <em>here</em>, by the test harness, and never by
 * the SDK. {@link CredentialsSigner} takes an unlocked {@code Credentials} and nothing else — the
 * rule against reading keys from the environment is about what flare4j ships, not about how a test
 * chooses to obtain a disposable testnet key.
 */
class FlareTransactorIT {

    private static final String KEY_VARIABLE = "FLARE4J_COSTON2_TEST_KEY";

    /** Generous enough for a transfer and a contract call, tight enough to catch a runaway. */
    private static final GasPolicy POLICY = GasPolicy.of(300_000, new BigInteger("5000000000000"));

    private static FlareClient flare;
    private static FlareTransactor transactor;
    private static String address;

    @BeforeAll
    static void connect() {
        String key = System.getenv(KEY_VARIABLE);
        assumeTrue(key != null && !key.isBlank(), KEY_VARIABLE + " is not set, skipping transaction tests");

        flare = FlareClient.of(Network.COSTON2);
        transactor = FlareTransactor.using(flare, CredentialsSigner.of(Credentials.create(key)), POLICY);
        address = transactor.address();
    }

    @AfterAll
    static void disconnect() {
        if (flare != null) {
            flare.close();
        }
    }

    @Test
    @DisplayName("the account is funded, otherwise nothing below can run")
    void accountIsFunded() throws IOException {
        BigInteger balance = flare.web3j()
                .ethGetBalance(address, DefaultBlockParameterName.LATEST)
                .send()
                .getBalance();
        assumeTrue(
                balance.signum() > 0,
                "fund " + address + " at https://faucet.flare.network/coston2 to run these tests");
        assertTrue(balance.signum() > 0);
    }

    @Test
    @DisplayName("sends a native transfer and waits for the receipt")
    void sendNativeTransfer() throws IOException {
        BigInteger balance = flare.web3j()
                .ethGetBalance(address, DefaultBlockParameterName.LATEST)
                .send()
                .getBalance();
        assumeTrue(balance.compareTo(Amount.toWei(new java.math.BigDecimal("0.01"))) > 0, "balance too low");

        // Sends one wei to itself: the smallest possible real transaction, and it cannot lose funds
        // beyond the fee.
        UnsignedCall call = UnsignedCall.transfer(address, BigInteger.ONE);
        TransactionReceipt receipt = transactor.sendAndAwait(call, Duration.ofMinutes(2));

        assertNotNull(receipt.getTransactionHash());
        assertTrue(receipt.isStatusOK());
        assertEquals(address.toLowerCase(), receipt.getFrom().toLowerCase());
        assertEquals(address.toLowerCase(), receipt.getTo().toLowerCase());
    }

    @Test
    @DisplayName("a gas estimate above the policy is refused before anything is signed")
    void policyBlocksBeforeSigning() {
        // The guard that matters. A tiny ceiling makes an ordinary transfer exceed it, and the
        // refusal must happen locally — nothing signed, nothing broadcast, nothing spent.
        FlareTransactor tight = FlareTransactor.using(
                flare,
                CredentialsSigner.of(Credentials.create(System.getenv(KEY_VARIABLE))),
                GasPolicy.of(1, BigInteger.TEN));

        Flare4jException e =
                assertThrows(Flare4jException.class, () -> tight.send(UnsignedCall.transfer(address, BigInteger.ONE)));
        assertTrue(e.getMessage().contains("Nothing was signed"), "the message must say nothing was signed");
    }

    @Test
    @DisplayName("a call that would revert is refused at estimation, not sent and failed")
    void revertingCallRefusedAtEstimation() {
        // Sending a value transfer to a contract that rejects it. The node cannot estimate gas for
        // a call that reverts, so this never reaches the chain and never costs a fee.
        String registry = ContractRegistry.ADDRESS;
        assertThrows(
                Flare4jException.class,
                () -> transactor.send(UnsignedCall.transfer(registry, Amount.toWei(new java.math.BigDecimal("1")))));
    }

    @Test
    @DisplayName("binding a signer to the wrong network is refused at construction")
    void wrongNetworkRefused() {
        // The expensive mistake this guards against: signing for Flare and broadcasting to Coston2.
        // The chain id is part of the signature, so catching it here is both cheap and final.
        try (FlareClient mislabelled = FlareClient.of(Network.FLARE, Network.COSTON2.rpcUrl())) {
            Flare4jException e = assertThrows(
                    Flare4jException.class,
                    () -> FlareTransactor.using(
                            mislabelled,
                            CredentialsSigner.of(Credentials.create(System.getenv(KEY_VARIABLE))),
                            POLICY));
            assertTrue(e.getMessage().contains("chain id mismatch"));
        }
    }
}
