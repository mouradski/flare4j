package dev.mouradski.flare4j.ftso;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import dev.mouradski.flare4j.core.Flare4jException;

class FeedIdTest {

    @ParameterizedTest
    @CsvSource({
        "FLR/USD,  0x01464c522f55534400000000000000000000000000",
        "BTC/USD,  0x014254432f55534400000000000000000000000000",
        "XRP/USD,  0x015852502f55534400000000000000000000000000",
        "ETH/USD,  0x014554482f55534400000000000000000000000000"
    })
    @DisplayName("encodes the documented crypto feed ids")
    void knownVectors(String name, String expectedHex) {
        assertEquals(expectedHex, FeedId.of(FeedCategory.CRYPTO, name).toHex());
    }

    @Test
    @DisplayName("padding goes on the right, which is what the chain accepts")
    void paddingIsOnTheRight() {
        // The left-padded variant, 0x0100...00464c522f555344, reverts on chain with
        // "feed does not exist". Getting this backwards produces an id that looks plausible.
        String hex = FeedId.of(FeedCategory.CRYPTO, "FLR/USD").toHex();
        assertTrue(hex.startsWith("0x01464c522f555344"), "category then name must come first");
        assertTrue(hex.endsWith("00000000000000000000000000"), "zeros must trail");
    }

    @Test
    @DisplayName("the slash is a literal 0x2f, not an escape or separator")
    void slashIsLiteral() {
        byte[] bytes = FeedId.of(FeedCategory.CRYPTO, "FLR/USD").toBytes();
        assertEquals(0x2f, bytes[4]);
    }

    @Test
    @DisplayName("a feed id is always exactly 21 bytes")
    void alwaysTwentyOneBytes() {
        assertEquals(21, FeedId.of(FeedCategory.CRYPTO, "S/USD").toBytes().length);
        assertEquals(21, FeedId.of(FeedCategory.CRYPTO, "RENDER/USD").toBytes().length);
        assertEquals(21, FeedId.of(FeedCategory.CRYPTO, "12345678901234567890").toBytes().length);
    }

    @Test
    @DisplayName("hex round-trips, with or without the 0x prefix")
    void hexRoundTrip() {
        FeedId original = FeedId.of(FeedCategory.CRYPTO, "FLR/USD");
        assertEquals(original, FeedId.parse(original.toHex()));
        assertEquals(original, FeedId.parse(original.toHex().substring(2)));
        assertEquals(original, FeedId.fromBytes(original.toBytes()));
    }

    @Test
    @DisplayName("recovers the category and the name from raw bytes")
    void decodesBackToCategoryAndName() {
        FeedId parsed = FeedId.parse("0x01464c522f55534400000000000000000000000000");
        assertEquals(FeedCategory.CRYPTO, parsed.category());
        assertEquals(Optional.of("FLR/USD"), parsed.name());
    }

    @Test
    @DisplayName("every non-custom category encodes into the leading byte")
    void categoriesEncode() {
        assertEquals(0x01, FeedId.of(FeedCategory.CRYPTO, "FLR/USD").toBytes()[0]);
        assertEquals(0x02, FeedId.of(FeedCategory.FOREX, "EUR/USD").toBytes()[0]);
        assertEquals(0x03, FeedId.of(FeedCategory.COMMODITY, "XAU/USD").toBytes()[0]);
        assertEquals(0x04, FeedId.of(FeedCategory.STOCK, "AAPL/USD").toBytes()[0]);
    }

    @Test
    @DisplayName("custom is 0x21, not 0x05 as some write-ups claim")
    void customCategoryValue() {
        assertEquals(0x21, FeedCategory.CUSTOM.value());
        assertEquals(FeedCategory.CUSTOM, FeedCategory.fromValue((byte) 0x21));
    }

    @Test
    @DisplayName("a custom feed id cannot be derived from a name")
    void customCannotBeBuiltFromAName() {
        // The 20 trailing bytes of a custom id are a hash whose derivation is not published,
        // so building one from a name would silently produce something meaningless.
        UnsupportedFeedException e =
                assertThrows(UnsupportedFeedException.class, () -> FeedId.of(FeedCategory.CUSTOM, "sFLR/USD"));
        assertTrue(e.getMessage().contains("0x21"));
    }

    @Test
    @DisplayName("a custom id can still be parsed, and its name is simply not readable")
    void customCanBeParsed() {
        FeedId custom = FeedId.parse("0x21" + "a1b2c3d4e5f60718293a4b5c6d7e8f9012345678");
        assertEquals(FeedCategory.CUSTOM, custom.category());
        assertEquals(Optional.empty(), custom.name());
    }

    @Test
    @DisplayName("a name that does not fit in 20 bytes is rejected")
    void nameTooLong() {
        Flare4jException e =
                assertThrows(Flare4jException.class, () -> FeedId.of(FeedCategory.CRYPTO, "123456789012345678901"));
        assertTrue(e.getMessage().contains("21"));
    }

    @Test
    @DisplayName("a NUL byte in the name is rejected, being indistinguishable from padding")
    void nulByteRejected() {
        // "FLR\0USD" would encode to exactly the same 21 bytes as a truncated "FLR",
        // so the name could never be recovered. Reject it rather than let two names collide.
        assertThrows(Flare4jException.class, () -> FeedId.of(FeedCategory.CRYPTO, "FLR\0USD"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    @DisplayName("a blank name is rejected")
    void blankNameRejected(String name) {
        assertThrows(Flare4jException.class, () -> FeedId.of(FeedCategory.CRYPTO, name));
    }

    @Test
    @DisplayName("a wrong length or an unknown category is rejected at parse time")
    void malformedIdsRejected() {
        assertThrows(Flare4jException.class, () -> FeedId.parse("0x01464c522f5553"));
        assertThrows(Flare4jException.class, () -> FeedId.parse("0x" + "01".repeat(32)));
        assertThrows(Flare4jException.class, () -> FeedId.parse("0xff" + "00".repeat(20)));
        assertThrows(Flare4jException.class, () -> FeedId.parse("nothex"));
    }

    @Test
    @DisplayName("equality is by bytes, and the bytes cannot be mutated from outside")
    void valueSemantics() {
        FeedId a = FeedId.of(FeedCategory.CRYPTO, "FLR/USD");
        FeedId b = FeedId.of(FeedCategory.CRYPTO, "FLR/USD");
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());

        byte[] stolen = a.toBytes();
        stolen[0] = 0x04;
        assertEquals(FeedCategory.CRYPTO, a.category());
    }

    @Test
    @DisplayName("WellKnownFeeds matches the documented ids")
    void wellKnownFeeds() {
        assertEquals("0x01464c522f55534400000000000000000000000000", WellKnownFeeds.FLR_USD.toHex());
        assertEquals(FeedId.of(FeedCategory.CRYPTO, "BTC/USD"), WellKnownFeeds.BTC_USD);
    }
}
