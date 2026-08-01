package dev.mouradski.flare4j.ftso;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import dev.mouradski.flare4j.core.FlareClient;
import dev.mouradski.flare4j.core.Network;

/**
 * FTSO reads against the live Coston2 network.
 *
 * <p>Run with {@code mvn verify -Pintegration}.
 */
class FtsoClientIT {

    private static FlareClient flare;
    private static FtsoClient ftso;

    @BeforeAll
    static void connect() {
        flare = FlareClient.of(Network.COSTON2);
        ftso = DefaultFtsoClient.of(flare);
    }

    @AfterAll
    static void disconnect() {
        if (flare != null) {
            flare.close();
        }
    }

    @Test
    @DisplayName("reads a real FLR/USD price")
    void readsFlrUsd() {
        FeedValue v = ftso.getFeedById(WellKnownFeeds.FLR_USD);

        assertEquals(WellKnownFeeds.FLR_USD, v.feedId());
        assertTrue(v.value().signum() > 0, "price should be positive, was " + v.value());
        assertTrue(v.decimals() >= 0 && v.decimals() <= 18, "unexpected decimals: " + v.decimals());
        assertNotNull(v.lastUpdatedBlockTime());
        assertTrue(v.asBigDecimal().signum() > 0);
    }

    @Test
    @DisplayName("stablecoins land within a whisker of one dollar, from different raw magnitudes")
    void stablecoinsAreTheStrongestPlausibilityCheck() {
        // The most discriminating check available. USDC and USDT are pegged to the dollar but are
        // published with different raw magnitudes, so both landing on 1.00 is essentially
        // impossible under a wrong decimals rule. A scaling bug fails here even when a single
        // price still looks plausible.
        List<FeedValue> pegged = ftso.getFeedsById(List.of(WellKnownFeeds.USDC_USD, WellKnownFeeds.USDT_USD));

        for (FeedValue v : pegged) {
            BigDecimal price = v.asBigDecimal();
            assertTrue(
                    price.compareTo(new BigDecimal("0.95")) > 0 && price.compareTo(new BigDecimal("1.05")) < 0,
                    v.feedId() + " should sit near 1.00 but was " + price.toPlainString());
        }
        assertNotEqualRawValues(pegged);
    }

    private static void assertNotEqualRawValues(List<FeedValue> values) {
        // Guards against the check above passing trivially because both feeds decoded identically.
        assertFalse(
                values.get(0).value().equals(values.get(1).value()),
                "the two stablecoin feeds decoded to the same raw value, which would make the "
                        + "plausibility check meaningless");
    }

    @Test
    @DisplayName("a batch read returns values in the order requested")
    void batchPreservesOrder() {
        List<FeedId> requested = List.of(WellKnownFeeds.BTC_USD, WellKnownFeeds.FLR_USD, WellKnownFeeds.ETH_USD);
        List<FeedValue> values = ftso.getFeedsById(requested);

        assertEquals(requested.size(), values.size());
        for (int i = 0; i < requested.size(); i++) {
            assertEquals(requested.get(i), values.get(i).feedId());
        }
    }

    @Test
    @DisplayName("BTC is worth far more than FLR, so the scales are not swapped")
    void relativeMagnitudesMakeSense() {
        List<FeedValue> values = ftso.getFeedsById(List.of(WellKnownFeeds.BTC_USD, WellKnownFeeds.FLR_USD));
        BigDecimal btc = values.get(0).asBigDecimal();
        BigDecimal flr = values.get(1).asBigDecimal();
        assertTrue(btc.compareTo(flr) > 0, "BTC " + btc + " should exceed FLR " + flr);
    }

    @Test
    @DisplayName("feeds in one batch carry different decimals, so no scale can be hardcoded")
    void decimalsVaryAcrossFeeds() {
        List<FeedValue> all = ftso.getFeedsById(ftso.supportedFeeds());
        long distinct = all.stream().map(FeedValue::decimals).distinct().count();
        assertTrue(distinct > 1, "expected several distinct decimals across the catalogue, got " + distinct);
    }

    @Test
    @DisplayName("the supported catalogue is populated and round-trips through FeedId")
    void supportedFeeds() {
        List<FeedId> feeds = ftso.supportedFeeds();
        assertFalse(feeds.isEmpty());
        feeds.forEach(id -> {
            assertEquals(21, id.toBytes().length);
            assertEquals(id, FeedId.parse(id.toHex()));
        });
        assertTrue(feeds.contains(WellKnownFeeds.FLR_USD), "FLR/USD should be in the catalogue");
    }

    @Test
    @DisplayName("an unknown feed raises FeedNotFoundException rather than returning zeros")
    void unknownFeedRaises() {
        // The mirror image of the registry, which answers address(0) without reverting.
        FeedId bogus = FeedId.of(FeedCategory.CRYPTO, "ZZZ/USD");
        FeedNotFoundException e = assertThrows(FeedNotFoundException.class, () -> ftso.getFeedById(bogus));
        assertEquals(bogus, e.feedId());
    }

    @Test
    @DisplayName("one bad id in a batch loses the whole batch, unlike the registry")
    void batchIsAllOrNothing() {
        List<FeedId> mixed = List.of(WellKnownFeeds.FLR_USD, FeedId.of(FeedCategory.CRYPTO, "ZZZ/USD"));
        // No partial result is returned: this is the opposite of the registry's per-element
        // degradation, and generalising one to the other is a real source of bugs.
        assertThrows(dev.mouradski.flare4j.core.Flare4jException.class, () -> ftso.getFeedsById(mixed));
    }

    @Test
    @DisplayName("a custom feed is refused without a round trip")
    void customFeedRefused() {
        FeedId custom = FeedId.parse("0x21" + "a1b2c3d4e5f60718293a4b5c6d7e8f9012345678");
        assertThrows(UnsupportedFeedException.class, () -> ftso.getFeedById(custom));
    }

    @Test
    @DisplayName("reading is free today, and the fee is read rather than assumed")
    void feeIsZeroButQueried() {
        BigInteger fee = ftso.calculateFee(WellKnownFeeds.FLR_USD);
        assertEquals(BigInteger.ZERO, fee, "expected a free read; if this ever fails the SDK must not pay silently");
    }

    @Test
    @DisplayName("an empty batch is answered locally, without a call")
    void emptyBatch() {
        assertTrue(ftso.getFeedsById(List.of()).isEmpty());
    }
}
