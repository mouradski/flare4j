package dev.mouradski.flare4j.core;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Contract resolution against the live Coston2 registry.
 *
 * <p>Run with {@code mvn verify -Pintegration}.
 */
class ContractRegistryIT {

    private static final String ZERO = "0x0000000000000000000000000000000000000000";

    private static FlareClient flare;

    @BeforeAll
    static void connect() {
        flare = FlareClient.of(Network.COSTON2);
    }

    @AfterAll
    static void disconnect() {
        if (flare != null) {
            flare.close();
        }
    }

    @Test
    @DisplayName("the hardcoded registry address holds code")
    void registryHasCode() throws Exception {
        String code = flare.web3j()
                .ethGetCode(ContractRegistry.ADDRESS, org.web3j.protocol.core.DefaultBlockParameterName.LATEST)
                .send()
                .getCode();
        assertNotNull(code);
        assertFalse(code.equals("0x") || code.isBlank(), "registry address should hold contract code");
    }

    @ParameterizedTest
    @ValueSource(strings = {"FtsoV2", "WNat", "FdcHub", "FdcVerification", "Relay", "FtsoFeedIdConverter"})
    @DisplayName("the names flare4j depends on all resolve")
    void coreNamesResolve(String name) {
        String address = flare.registry().addressOf(name);
        assertTrue(address.startsWith("0x"));
        assertEquals(42, address.length());
        assertFalse(ZERO.equalsIgnoreCase(address));
    }

    @Test
    @DisplayName("typed shortcuts agree with the generic lookup")
    void typedShortcutsAgree() {
        ContractRegistry registry = flare.registry();
        assertAll(
                () -> assertEquals(registry.addressOf("FtsoV2"), registry.ftsoV2()),
                () -> assertEquals(registry.addressOf("WNat"), registry.wNat()),
                () -> assertEquals(registry.addressOf("FdcHub"), registry.fdcHub()),
                () -> assertEquals(registry.addressOf("Relay"), registry.relay()));
    }

    @Test
    @DisplayName("getAllContracts agrees with getContractAddressByName for every entry")
    void catalogueAgreesWithIndividualLookups() {
        Map<String, String> all = flare.registry().allContracts();
        assertTrue(all.size() > 40, "expected a populated catalogue, got " + all.size());

        // The strongest available cross-check: two different registry code paths must agree on
        // every single name the chain reports.
        all.forEach(
                (name, expected) -> assertEquals(expected, flare.registry().addressOf(name), "mismatch for " + name));
    }

    @Test
    @DisplayName("batch lookup agrees with individual lookups")
    void batchAgrees() {
        List<String> names = List.of("FtsoV2", "WNat", "Relay");
        Map<String, String> batch = flare.registry().addressesOf(names);
        assertEquals(names.size(), batch.size());
        names.forEach(n -> assertEquals(flare.registry().addressOf(n), batch.get(n)));
    }

    @Test
    @DisplayName("deliberate aliases resolve to the same contract and are both kept")
    void aliasesAreNotCollapsed() {
        ContractRegistry registry = flare.registry();
        // These are versioned interface views of one contract. The cache must keep both names.
        assertEquals(registry.addressOf("FlareSystemsManager"), registry.addressOf("ProtocolsV2"));
        assertEquals(registry.addressOf("RewardManager"), registry.addressOf("RewardsV2"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ftsoV2", "FTSOv2", "FtsoV2 ", " FtsoV2", "ThisNameDoesNotExist", "TestFtsoV2"})
    @DisplayName("a name that is not registered raises instead of returning the zero address")
    void unregisteredNameRaises(String name) {
        // The registry answers address(0) without reverting, and calling address(0) succeeds with
        // empty data — so without this guard the mistake would surface much later as an opaque
        // decoding failure. Note that lookups are neither case-insensitive nor trimmed.
        ContractNotRegisteredException e = assertThrows(
                ContractNotRegisteredException.class, () -> flare.registry().addressOf(name));
        assertEquals(name, e.contractName());
        assertEquals(Network.COSTON2, e.network());
    }

    @Test
    @DisplayName("an empty name is rejected locally, without a round trip")
    void emptyNameRejectedLocally() {
        assertThrows(Flare4jException.class, () -> flare.registry().addressOf(""));
        assertThrows(Flare4jException.class, () -> flare.registry().addressOf(null));
    }
}
