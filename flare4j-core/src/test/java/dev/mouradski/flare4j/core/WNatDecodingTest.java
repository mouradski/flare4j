package dev.mouradski.flare4j.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Decoding of {@code delegatesOf}, on synthetic payloads.
 *
 * <p>The populated case is only reachable this way: no delegating account was found on Coston2, and
 * the public RPC caps {@code eth_getLogs} at 30 blocks, so hunting for one would take hundreds of
 * requests. A synthetic payload covers it deterministically instead.
 */
class WNatDecodingTest {

    private static String word(long v) {
        return String.format("%064x", v);
    }

    private static String addressWord(String address) {
        return "0".repeat(24) + address.substring(2).toLowerCase();
    }

    /** Builds the answer the contract gives for a list of delegations. */
    private static String delegatesPayload(int mode, List<String> delegates, List<Long> bips) {
        int n = delegates.size();
        long addressesOffset = 4 * 32L;
        long bipsOffset = addressesOffset + (1L + n) * 32L;

        StringBuilder sb = new StringBuilder("0x");
        sb.append(word(addressesOffset)); // where the address array starts
        sb.append(word(bipsOffset)); // where the shares array starts
        sb.append(word(n)); // count, static in the head despite the arrays above
        sb.append(word(mode));
        sb.append(word(n));
        delegates.forEach(d -> sb.append(addressWord(d)));
        sb.append(word(n));
        bips.forEach(b -> sb.append(word(b)));
        return sb.toString();
    }

    private static final String ALICE = "0x1111111111111111111111111111111111111111";
    private static final String BOB = "0x2222222222222222222222222222222222222222";

    @Test
    @DisplayName("decodes the empty answer observed live on Coston2")
    void emptyDelegation() {
        // Captured verbatim from the chain: offsets 0x80 and 0xa0, then four zero words.
        String live = "0x" + word(0x80) + word(0xa0) + word(0) + word(0) + word(0) + word(0);

        DelegationInfo info = DefaultWNatClient.decodeDelegations(live);
        assertEquals(DelegationMode.NOT_SET, info.mode());
        assertFalse(info.isDelegating());
        assertTrue(info.delegations().isEmpty());
    }

    @Test
    @DisplayName("decodes two delegates with their shares, in order")
    void twoDelegates() {
        String payload = delegatesPayload(1, List.of(ALICE, BOB), List.of(6000L, 4000L));

        DelegationInfo info = DefaultWNatClient.decodeDelegations(payload);
        assertEquals(DelegationMode.PERCENTAGE, info.mode());
        assertTrue(info.isDelegating());
        assertEquals(2, info.delegations().size());
        assertEquals(ALICE, info.delegations().get(0).delegate());
        assertEquals(BigInteger.valueOf(6000), info.delegations().get(0).bips());
        assertEquals(BOB, info.delegations().get(1).delegate());
        assertEquals(BigInteger.valueOf(4000), info.delegations().get(1).bips());
        assertEquals(BigInteger.valueOf(10_000), info.totalBips());
    }

    @Test
    @DisplayName("basis points convert to a percentage exactly")
    void bipsToPercent() {
        assertEquals(
                0, new Delegation(ALICE, BigInteger.valueOf(2500)).percent().compareTo(new BigDecimal("25")));
        assertEquals(0, new Delegation(ALICE, BigInteger.valueOf(1)).percent().compareTo(new BigDecimal("0.01")));
        assertEquals(0, new Delegation(ALICE, Delegation.FULL_BIPS).percent().compareTo(new BigDecimal("100")));
    }

    @Test
    @DisplayName("a partial delegation does not silently look like a full one")
    void partialDelegation() {
        String payload = delegatesPayload(1, List.of(ALICE), List.of(3000L));
        DelegationInfo info = DefaultWNatClient.decodeDelegations(payload);
        assertEquals(BigInteger.valueOf(3000), info.totalBips());
        assertTrue(info.totalBips().compareTo(Delegation.FULL_BIPS) < 0);
    }

    @Test
    @DisplayName("summing shares is refused under AMOUNT mode, where they are not shares")
    void totalBipsRefusedUnderAmountMode() {
        String payload = delegatesPayload(2, List.of(ALICE), List.of(1_000_000L));
        DelegationInfo info = DefaultWNatClient.decodeDelegations(payload);
        assertEquals(DelegationMode.AMOUNT, info.mode());

        // Under AMOUNT mode those figures are token amounts. Adding them up as basis points would
        // produce a confident, meaningless number.
        Flare4jException e = assertThrows(Flare4jException.class, info::totalBips);
        assertTrue(e.getMessage().contains("AMOUNT"));
    }

    @Test
    @DisplayName("a count that disagrees with the array length is treated as a decoding failure")
    void countMismatchDetected() {
        // Hand-built so the declared count says three while two delegates are present.
        String broken = "0x" + word(0x80) + word(0xe0) + word(3) + word(1) + word(2) + addressWord(ALICE)
                + addressWord(BOB) + word(2) + word(6000) + word(4000);

        RpcException e = assertThrows(RpcException.class, () -> DefaultWNatClient.decodeDelegations(broken));
        assertTrue(e.getMessage().contains("count"));
    }

    @Test
    @DisplayName("an unknown delegation mode is surfaced instead of guessed at")
    void unknownModeSurfaced() {
        String payload = delegatesPayload(7, List.of(), List.of());
        Flare4jException e = assertThrows(Flare4jException.class, () -> DefaultWNatClient.decodeDelegations(payload));
        assertTrue(e.getMessage().contains("Unknown delegation mode 7"));
    }

    @Test
    @DisplayName("delegation modes map to their on-chain values")
    void modeValues() {
        assertEquals(DelegationMode.NOT_SET, DelegationMode.fromValue(BigInteger.ZERO));
        assertEquals(DelegationMode.PERCENTAGE, DelegationMode.fromValue(BigInteger.ONE));
        assertEquals(DelegationMode.AMOUNT, DelegationMode.fromValue(BigInteger.TWO));
        assertThrows(Flare4jException.class, () -> DelegationMode.fromValue(BigInteger.TWO.pow(200)));
    }

    @Test
    @DisplayName("a malformed delegation is rejected at construction")
    void malformedDelegationRejected() {
        assertThrows(IllegalArgumentException.class, () -> new Delegation(null, BigInteger.ONE));
        assertThrows(IllegalArgumentException.class, () -> new Delegation(ALICE, null));
        assertThrows(IllegalArgumentException.class, () -> new Delegation(ALICE, BigInteger.valueOf(-1)));
    }
}
