package dev.mouradski.flare4j.ftso;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Decoding of the FtsoV2 answer, exercised on synthetic payloads.
 *
 * <p>No network. These cover the shapes a live feed does not currently produce but the ABI permits,
 * which is exactly where a decoder quietly goes wrong.
 */
class FeedDecodingTest {

    /** Encodes a value into one 32-byte ABI word, two's complement for negatives. */
    private static String word(long value) {
        BigInteger v = BigInteger.valueOf(value);
        if (v.signum() < 0) {
            v = v.add(BigInteger.ONE.shiftLeft(256));
        }
        String hex = v.toString(16);
        return "0".repeat(64 - hex.length()) + hex;
    }

    private static String returnData(long value, long decimals, long timestamp) {
        return "0x" + word(value) + word(decimals) + word(timestamp);
    }

    @Test
    @DisplayName("decodes the exact reading observed on Coston2")
    void realReading() {
        // Captured live: FLR/USD, value 618000, decimals 8, timestamp 1785614291.
        FeedValue v =
                DefaultFtsoClient.decodeSingleFeed(WellKnownFeeds.FLR_USD, returnData(618_000, 8, 1_785_614_291L));

        assertEquals(BigInteger.valueOf(618_000), v.value());
        assertEquals(8, v.decimals());
        assertEquals(Instant.ofEpochSecond(1_785_614_291L), v.lastUpdatedBlockTime());
        assertEquals(0, v.asBigDecimal().compareTo(new BigDecimal("0.00618")));
    }

    @Test
    @DisplayName("decimals is int8 and therefore signed")
    void decimalsIsSigned() {
        // The trap: decoding this word as unsigned yields 253, and the price comes out
        // astronomically small instead of large. No live feed is negative today, but int8 allows
        // it and the contract itself does signed arithmetic on the field.
        FeedValue v = DefaultFtsoClient.decodeSingleFeed(WellKnownFeeds.BTC_USD, returnData(123, -3, 1_785_614_291L));

        assertEquals(-3, v.decimals());
        assertEquals(0, v.asBigDecimal().compareTo(new BigDecimal("123000")));
    }

    @Test
    @DisplayName("the extreme int8 values decode to themselves")
    void int8Bounds() {
        assertEquals(
                127,
                DefaultFtsoClient.decodeSingleFeed(WellKnownFeeds.FLR_USD, returnData(1, 127, 1))
                        .decimals());
        assertEquals(
                -128,
                DefaultFtsoClient.decodeSingleFeed(WellKnownFeeds.FLR_USD, returnData(1, -128, 1))
                        .decimals());
    }

    @Test
    @DisplayName("a uint256 value larger than a long survives intact")
    void largeValue() {
        // value is uint256; anything that narrows it to a long would be silently lossy.
        BigInteger huge = BigInteger.TWO.pow(200).add(BigInteger.ONE);
        String hex = huge.toString(16);
        String payload = "0x" + "0".repeat(64 - hex.length()) + hex + word(0) + word(1_785_614_291L);

        FeedValue v = DefaultFtsoClient.decodeSingleFeed(WellKnownFeeds.FLR_USD, payload);
        assertEquals(huge, v.value());
    }

    @Test
    @DisplayName("the whole uint64 timestamp range is accepted")
    void largeTimestamp() {
        // Year 2106 and beyond: a naive int seconds field would have overflowed long before here.
        long far = 4_294_967_295L;
        FeedValue v = DefaultFtsoClient.decodeSingleFeed(WellKnownFeeds.FLR_USD, returnData(1, 2, far));
        assertEquals(Instant.ofEpochSecond(far), v.lastUpdatedBlockTime());
    }

    @Test
    @DisplayName("a zero price decodes rather than being mistaken for an error")
    void zeroValue() {
        // FtsoV2 signals a missing feed by reverting, never by returning zeros — so a zero here is
        // a real reading and must not be swallowed.
        FeedValue v = DefaultFtsoClient.decodeSingleFeed(WellKnownFeeds.FLR_USD, returnData(0, 8, 1_785_614_291L));
        assertEquals(BigInteger.ZERO, v.value());
        assertEquals(0, v.asBigDecimal().signum());
    }

    @Test
    @DisplayName("a custom feed is rejected locally, without a round trip")
    void customFeedRejectedLocally() {
        // FtsoV2 would answer "custom feed id not supported" anyway; failing here saves the call
        // and gives a message that explains why rather than quoting the chain.
        FeedId custom = FeedId.parse("0x21" + "a1b2c3d4e5f60718293a4b5c6d7e8f9012345678");
        UnsupportedFeedException e = org.junit.jupiter.api.Assertions.assertThrows(
                UnsupportedFeedException.class, () -> DefaultFtsoClient.requireReadable(custom));
        assertTrue(e.getMessage().contains("custom feed"));
    }

    @Test
    @DisplayName("a null feed id is rejected before any encoding happens")
    void nullFeedIdRejected() {
        org.junit.jupiter.api.Assertions.assertThrows(
                dev.mouradski.flare4j.core.Flare4jException.class, () -> DefaultFtsoClient.requireReadable(null));
    }
}
