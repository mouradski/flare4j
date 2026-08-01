package dev.mouradski.flare4j.ftso;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.Arrays;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class FeedValueTest {

    private static FeedValue feed(long value, int decimals) {
        return new FeedValue(WellKnownFeeds.FLR_USD, BigInteger.valueOf(value), decimals, Instant.now());
    }

    @Test
    @DisplayName("scales by the decimals the feed declares")
    void scaling() {
        // Real reading observed on Coston2: value 618000, decimals 8 -> 0.00618 USD.
        assertEquals(0, feed(618_000, 8).asBigDecimal().compareTo(new BigDecimal("0.00618")));
    }

    @Test
    @DisplayName("keeps the scale the feed declared rather than trimming it")
    void scaleIsPreserved() {
        // 618000 at 8 decimals is 0.00618000, not 0.00618. The trailing zeros are the precision
        // the oracle published, so they are kept: the reading claims eight decimals of precision
        // and the SDK is not entitled to decide otherwise.
        BigDecimal price = feed(618_000, 8).asBigDecimal();
        assertEquals(8, price.scale());
        assertEquals("0.00618000", price.toPlainString());
    }

    @Test
    @DisplayName("handles the full range of decimals seen in production")
    void decimalsRange() {
        // Coston2 carries decimals from 2 (BTC) to 11 (SHIB) in the same block, which is why
        // hardcoding a scale is always wrong.
        assertEquals(0, feed(6_242_119, 2).asBigDecimal().compareTo(new BigDecimal("62421.19")));
        assertEquals(0, feed(485_000, 11).asBigDecimal().compareTo(new BigDecimal("0.00000485")));
    }

    @Test
    @DisplayName("supports negative decimals, which int8 allows even if no feed uses them today")
    void negativeDecimals() {
        // decimals is a signed int8 on chain. No live feed is negative, but the type permits it
        // and the decoder must not assume a floor.
        assertEquals(new BigDecimal("1230000"), feed(123, -4).asBigDecimal());
    }

    @Test
    @DisplayName("blockTimeLag measures the block clock, not the price age")
    void blockTimeLagIsAboutTheBlockClock() {
        Instant twoMinutesAgo = Instant.now().minusSeconds(120);
        FeedValue v = new FeedValue(WellKnownFeeds.FLR_USD, BigInteger.TEN, 2, twoMinutesAgo);
        assertTrue(v.blockTimeLag().toSeconds() >= 119);
    }

    @Test
    @DisplayName("no staleness guard is exposed, by design")
    void noStalenessGuardIsExposed() {
        // Regression guard for FLARE-47. The FTSO timestamp is the block time of the last write,
        // identical across every feed in that block, so any isOlderThan()-style method built on it
        // reports a frozen feed as perfectly fresh. If someone reintroduces one in good faith,
        // this test tells them why not.
        boolean hasStalenessMethod = Arrays.stream(FeedValue.class.getDeclaredMethods())
                .map(java.lang.reflect.Method::getName)
                .anyMatch(n -> n.equals("age") || n.equals("isOlderThan") || n.equals("isStale"));
        assertTrue(
                !hasStalenessMethod,
                "FeedValue must not expose a staleness guard: the FTSO "
                        + "timestamp cannot detect a frozen feed. See FLARE-47.");
    }

    @Test
    @DisplayName("rejects incomplete readings rather than carrying nulls")
    void rejectsIncompleteReadings() {
        assertThrows(IllegalArgumentException.class, () -> new FeedValue(null, BigInteger.ONE, 2, Instant.now()));
        assertThrows(
                IllegalArgumentException.class, () -> new FeedValue(WellKnownFeeds.FLR_USD, null, 2, Instant.now()));
        assertThrows(
                IllegalArgumentException.class, () -> new FeedValue(WellKnownFeeds.FLR_USD, BigInteger.ONE, 2, null));
    }
}
