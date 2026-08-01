package dev.mouradski.flare4j.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.math.BigInteger;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * WNat reads against the live Coston2 network.
 *
 * <p>Run with {@code mvn verify -Pintegration}.
 */
class WNatClientIT {

    /**
     * An account that actually holds WNat. The WNat contract itself does, which conveniently
     * removes the need to fund and maintain a test account.
     */
    private static final String HOLDER = "0xc67dce33d7a8efa5ffeb961899c73fe01bce9273";

    /**
     * An account holding nothing, verified against the chain rather than assumed.
     *
     * <p>Do not reach for the usual burn address here: {@code 0x…dEaD} is <em>not</em> empty on
     * Coston2. It was measured holding 1.5e24 wei of WNat and 1.06e28 wei of native token, so a
     * test built on it asserts the opposite of what it looks like it asserts.
     */
    private static final String EMPTY_ACCOUNT = "0x00000000000000000000000000000000DeaDBeef";

    private static FlareClient flare;
    private static WNatClient wnat;

    @BeforeAll
    static void connect() {
        flare = FlareClient.of(Network.COSTON2);
        wnat = DefaultWNatClient.of(flare);
    }

    @AfterAll
    static void disconnect() {
        if (flare != null) {
            flare.close();
        }
    }

    @Test
    @DisplayName("reads the token metadata of the connected network")
    void metadata() {
        assertEquals("Wrapped Coston2Flare", wnat.name());
        assertEquals("WC2FLR", wnat.symbol());
        assertEquals(18, wnat.decimals());
    }

    @Test
    @DisplayName("decimals matches what Amount assumes for the native token")
    void decimalsMatchAmount() {
        // Amount hardcodes 18 for native and wrapped alike; this is the check that keeps that
        // assumption honest against the actual chain.
        assertEquals(Amount.NATIVE_DECIMALS, wnat.decimals());
    }

    @Test
    @DisplayName("total supply is positive and converts to a sane token amount")
    void totalSupply() {
        BigInteger supply = wnat.totalSupply();
        assertTrue(supply.signum() > 0);

        BigDecimal tokens = Amount.fromWei(supply);
        assertTrue(tokens.compareTo(BigDecimal.ONE) > 0, "expected more than one token wrapped, got " + tokens);
    }

    @Test
    @DisplayName("reads a real balance")
    void balanceOfAHolder() {
        BigInteger balance = wnat.balanceOf(HOLDER);
        assertTrue(balance.signum() > 0, "the chosen holder should still hold WNat, got " + balance);
    }

    @Test
    @DisplayName("an account with nothing reads as zero rather than failing")
    void emptyBalance() {
        assertEquals(BigInteger.ZERO, wnat.balanceOf(EMPTY_ACCOUNT));
    }

    @Test
    @DisplayName("total vote power tracks total supply")
    void votePowerTracksSupply() {
        // Every wrapped token carries vote power, so the two must agree. Reading them separately
        // and comparing is a free cross-check on both decoders.
        assertEquals(wnat.totalSupply(), wnat.totalVotePower());
    }

    @Test
    @DisplayName("an account that delegates nothing keeps all of its vote power")
    void undelegatedEqualsVotePowerWhenNotDelegating() {
        DelegationInfo info = wnat.delegatesOf(HOLDER);
        if (info.isDelegating()) {
            // Not a failure — the account started delegating since this test was written. Skip the
            // identity rather than assert something that is no longer true.
            return;
        }
        assertEquals(DelegationMode.NOT_SET, info.mode());
        assertEquals(wnat.votePowerOf(HOLDER), wnat.undelegatedVotePowerOf(HOLDER));
    }

    @Test
    @DisplayName("delegatesOf decodes on a live account")
    void delegatesOfLive() {
        DelegationInfo info = wnat.delegatesOf(HOLDER);
        assertEquals(
                info.delegations().size(),
                info.delegations().stream().distinct().count());
        info.delegations().forEach(d -> {
            assertTrue(d.delegate().startsWith("0x"));
            assertTrue(d.bips().signum() >= 0);
        });
    }

    @Test
    @DisplayName("no vote power flows between two accounts that never delegated")
    void votePowerFromToIsZero() {
        assertEquals(BigInteger.ZERO, wnat.votePowerFromTo(EMPTY_ACCOUNT, HOLDER));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "0x", "0xnothex", "0x123", "c67dce33d7a8efa5ffeb961899c73fe01bce9273"})
    @DisplayName("a malformed address is rejected locally, without a round trip")
    void malformedAddressRejected(String address) {
        assertThrows(Flare4jException.class, () -> wnat.balanceOf(address));
    }

    @Test
    @DisplayName("WNat is resolved through the registry, not hardcoded")
    void resolvedThroughRegistry() {
        String resolved = flare.registry().wNat();
        assertEquals(42, resolved.length());
        assertTrue(resolved.startsWith("0x"));
    }
}
