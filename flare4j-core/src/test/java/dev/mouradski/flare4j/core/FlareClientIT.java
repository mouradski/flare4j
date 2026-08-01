package dev.mouradski.flare4j.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Integration tests against the live Coston2 testnet.
 *
 * <p>Excluded from the default build. Run with {@code mvn verify -Pintegration}.
 *
 * <p>These are the only tests allowed to touch the network. Everything asserted here is a property
 * of the live chain, not of our own code in isolation — which is exactly why they must never gate a
 * pull request.
 */
class FlareClientIT {

    private static final Network TARGET = Network.COSTON2;

    @Test
    @DisplayName("the public Coston2 endpoint really reports chain id 114")
    void chainIdMatchesTheEnumeratedValue() {
        try (FlareClient flare = FlareClient.of(TARGET)) {
            assertEquals(TARGET.chainId(), flare.chainId());
        }
    }

    @Test
    @DisplayName("verifyChainId accepts a correctly configured client")
    void verifyChainIdPasses() {
        try (FlareClient flare = FlareClient.of(TARGET)) {
            flare.verifyChainId();
        }
    }

    @Test
    @DisplayName("verifyChainId rejects an endpoint that serves a different network")
    void verifyChainIdRejectsMismatch() {
        // The guard that matters: believing you are on mainnet while pointed at a testnet.
        try (FlareClient flare = FlareClient.of(Network.FLARE, TARGET.rpcUrl())) {
            Flare4jException e = assertThrows(Flare4jException.class, flare::verifyChainId);
            assertTrue(e.getMessage().contains("chain id mismatch"));
            assertTrue(e.getMessage().contains(String.valueOf(TARGET.chainId())));
        }
    }

    @Test
    @DisplayName("the chain has produced blocks")
    void blockNumberIsPlausible() {
        try (FlareClient flare = FlareClient.of(TARGET)) {
            BigInteger head = flare.blockNumber();
            assertTrue(head.signum() > 0, "head block should be positive, was " + head);
        }
    }

    @Test
    @DisplayName("an unreachable endpoint surfaces as a Flare4jException, not a raw IOException")
    void unreachableEndpointIsWrapped() {
        try (FlareClient flare = FlareClient.of(TARGET, "https://localhost:1/nowhere")) {
            assertThrows(Flare4jException.class, flare::chainId);
        }
    }
}
