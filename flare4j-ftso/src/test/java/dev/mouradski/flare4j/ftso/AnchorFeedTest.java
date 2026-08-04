package dev.mouradski.flare4j.ftso;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.web3j.abi.FunctionEncoder;
import org.web3j.crypto.Hash;

import dev.mouradski.flare4j.core.Flare4jException;

/**
 * Anchor feed encoding, entirely offline.
 *
 * <p>No proof produced by a real data provider has been seen here: fetching one needs a Data
 * Availability Layer API key. What <em>is</em> proven is the encoding, and by the strongest means
 * available short of a real proof — see {@link #selectorMatchesTheDeployedDispatcher()}.
 */
class AnchorFeedTest {

    /**
     * The selector of {@code verifyFeedData((bytes32[],(uint32,bytes21,int32,uint16,int8)))}, read
     * out of the FtsoV2 implementation deployed on Coston2.
     */
    private static final String DEPLOYED_SELECTOR = "0xceb05472";

    private static AnchorFeedData sample() {
        return new AnchorFeedData(1_413_233L, WellKnownFeeds.FLR_USD, 618_000, 9_500, 8);
    }

    @Test
    @DisplayName("the encoded selector is the one in the deployed dispatcher")
    void selectorMatchesTheDeployedDispatcher() {
        // A selector is the hash of its signature, so a match proves the field order and every
        // field type at once. Change int32 to uint32, or move a field, and this breaks — which is
        // the point, because those mistakes are otherwise invisible until a proof mysteriously
        // fails to verify.
        String calldata =
                FunctionEncoder.encode(DefaultFtsoClient.verifyFeedDataFunction(sample().withProof(List.of())));
        assertTrue(
                calldata.startsWith(DEPLOYED_SELECTOR),
                "expected " + DEPLOYED_SELECTOR + " but the encoding produced " + calldata.substring(0, 10));
    }

    @Test
    @DisplayName("the struct encodes to five words with no leading offset")
    void staticStructHasNoOffsetWord() {
        // Every field is statically sized, so abi.encode prefixes nothing. Adding an offset word by
        // analogy with the dynamic FDC responses would change the leaf entirely.
        byte[] encoded = sample().abiEncoded();
        assertEquals(5 * 32, encoded.length);

        // First word is the voting round, not 0x20.
        assertEquals(1_413_233L, new java.math.BigInteger(1, Arrays.copyOfRange(encoded, 0, 32)).longValueExact());
    }

    @Test
    @DisplayName("bytes21 is left-aligned while the numbers are right-aligned")
    void alignmentIsNotUniform() {
        // The subtlety that makes hand-rolling this encoding a bad idea: a bytesN pads on the right,
        // a number pads on the left, and both live in the same struct.
        byte[] encoded = sample().abiEncoded();
        byte[] idWord = Arrays.copyOfRange(encoded, 32, 64);

        assertArrayEquals(WellKnownFeeds.FLR_USD.toBytes(), Arrays.copyOfRange(idWord, 0, 21));
        for (int i = 21; i < 32; i++) {
            assertEquals(0, idWord[i], "byte " + i + " of the id word should be right padding");
        }

        // turnoutBips, a uint16, sits in the last two bytes of its word.
        byte[] turnoutWord = Arrays.copyOfRange(encoded, 96, 128);
        assertEquals(9_500, ((turnoutWord[30] & 0xff) << 8) | (turnoutWord[31] & 0xff));
    }

    @Test
    @DisplayName("value is a signed int32, unlike a block-latency feed's unsigned uint256")
    void valueIsSignedInt32() {
        AnchorFeedData negative = new AnchorFeedData(1L, WellKnownFeeds.FLR_USD, -12_345, 10_000, 3);
        assertEquals(0, negative.asBigDecimal().compareTo(new BigDecimal("-12.345")));

        // Sign extension fills the leading bytes of the word.
        byte[] valueWord = Arrays.copyOfRange(negative.abiEncoded(), 64, 96);
        assertEquals((byte) 0xff, valueWord[0]);
        assertEquals((byte) 0xff, valueWord[27]);
    }

    @Test
    @DisplayName("the extremes of int32 survive the round trip")
    void int32Bounds() {
        assertEquals(
                Integer.MAX_VALUE, new AnchorFeedData(1L, WellKnownFeeds.FLR_USD, Integer.MAX_VALUE, 0, 0).value());
        assertEquals(
                Integer.MIN_VALUE, new AnchorFeedData(1L, WellKnownFeeds.FLR_USD, Integer.MIN_VALUE, 0, 0).value());
    }

    @Test
    @DisplayName("the leaf is a single keccak of the encoding")
    void leafIsSingleKeccak() {
        AnchorFeedData data = sample();
        assertArrayEquals(Hash.sha3(data.abiEncoded()), data.leaf());
        assertNotEquals(
                HexFormat.of().formatHex(Hash.sha3(Hash.sha3(data.abiEncoded()))),
                HexFormat.of().formatHex(data.leaf()));
    }

    @Test
    @DisplayName("changing any single field changes the leaf")
    void everyFieldIsBound() {
        String base = sample().leafHex();
        assertNotEquals(base, new AnchorFeedData(1_413_234L, WellKnownFeeds.FLR_USD, 618_000, 9_500, 8).leafHex());
        assertNotEquals(base, new AnchorFeedData(1_413_233L, WellKnownFeeds.BTC_USD, 618_000, 9_500, 8).leafHex());
        assertNotEquals(base, new AnchorFeedData(1_413_233L, WellKnownFeeds.FLR_USD, 618_001, 9_500, 8).leafHex());
        assertNotEquals(base, new AnchorFeedData(1_413_233L, WellKnownFeeds.FLR_USD, 618_000, 9_501, 8).leafHex());
        assertNotEquals(base, new AnchorFeedData(1_413_233L, WellKnownFeeds.FLR_USD, 618_000, 9_500, 7).leafHex());
    }

    @Test
    @DisplayName("fields that would not fit their on-chain type are refused")
    void onChainBoundsAreEnforced() {
        FeedId id = WellKnownFeeds.FLR_USD;
        assertThrows(Flare4jException.class, () -> new AnchorFeedData(-1L, id, 0, 0, 0));
        assertThrows(Flare4jException.class, () -> new AnchorFeedData(1L << 32, id, 0, 0, 0));
        assertThrows(Flare4jException.class, () -> new AnchorFeedData(1L, id, 0, 65_536, 0));
        assertThrows(Flare4jException.class, () -> new AnchorFeedData(1L, id, 0, -1, 0));
        assertThrows(Flare4jException.class, () -> new AnchorFeedData(1L, id, 0, 0, 128));
        assertThrows(Flare4jException.class, () -> new AnchorFeedData(1L, id, 0, 0, -129));
    }

    @Test
    @DisplayName("turnout reads as a percentage")
    void turnout() {
        assertEquals(0, sample().turnoutPercent().compareTo(new BigDecimal("95")));
        assertEquals(
                0,
                new AnchorFeedData(1L, WellKnownFeeds.FLR_USD, 1, AnchorFeedData.FULL_TURNOUT_BIPS, 0)
                        .turnoutPercent()
                        .compareTo(new BigDecimal("100")));
    }

    @Test
    @DisplayName("a proof copies its siblings and validates their size")
    void proofValidation() {
        AnchorFeedData data = sample();
        assertThrows(Flare4jException.class, () -> data.withProof(null));
        assertThrows(Flare4jException.class, () -> data.withProof(List.of(new byte[31])));

        assertTrue(data.withProof(List.of()).merkleProof().isEmpty());
        assertEquals(1_413_233L, data.withProof(List.of()).votingRoundId());
    }
}
