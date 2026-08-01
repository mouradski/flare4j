package dev.mouradski.flare4j.core;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class NetworkTest {

    @Test
    @DisplayName("chain ids match the values published by Flare")
    void chainIds() {
        assertAll(
                () -> assertEquals(14, Network.FLARE.chainId()),
                () -> assertEquals(19, Network.SONGBIRD.chainId()),
                () -> assertEquals(114, Network.COSTON2.chainId()),
                () -> assertEquals(16, Network.COSTON.chainId()));
    }

    @ParameterizedTest
    @EnumSource(Network.class)
    @DisplayName("every network resolves back from its own chain id")
    void fromChainIdRoundTrip(Network network) {
        assertEquals(network, Network.fromChainId(network.chainId()));
    }

    @Test
    @DisplayName("an unknown chain id fails with a message listing the known ones")
    void unknownChainId() {
        Flare4jException e = assertThrows(Flare4jException.class, () -> Network.fromChainId(1));
        assertTrue(e.getMessage().contains("not a Flare network"));
        assertTrue(e.getMessage().contains("FLARE=14"));
    }

    @Test
    @DisplayName("only Coston and Coston2 are testnets")
    void testnetFlag() {
        assertAll(
                () -> assertTrue(Network.COSTON2.isTestnet()),
                () -> assertTrue(Network.COSTON.isTestnet()),
                () -> assertFalse(Network.FLARE.isTestnet()),
                () -> assertFalse(Network.SONGBIRD.isTestnet()));
    }

    @ParameterizedTest
    @EnumSource(Network.class)
    @DisplayName("endpoints are well formed")
    void endpoints(Network network) {
        assertAll(
                () -> assertTrue(network.rpcUrl().startsWith("https://")),
                () -> assertTrue(network.wsUrl().startsWith("wss://")),
                () -> assertTrue(network.explorerUrl().startsWith("https://")),
                () -> assertFalse(network.nativeSymbol().isBlank()));
    }
}
