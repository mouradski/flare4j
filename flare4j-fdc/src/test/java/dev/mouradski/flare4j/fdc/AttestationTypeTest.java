package dev.mouradski.flare4j.fdc;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.web3j.crypto.Hash;

import dev.mouradski.flare4j.core.Flare4jException;

class AttestationTypeTest {

    @ParameterizedTest
    @CsvSource({
        "EVM_TRANSACTION, 0x45564d5472616e73616374696f6e000000000000000000000000000000000000",
        "PAYMENT, 0x5061796d656e7400000000000000000000000000000000000000000000000000",
        "ADDRESS_VALIDITY, 0x4164647265737356616c69646974790000000000000000000000000000000000",
        "CONFIRMED_BLOCK_HEIGHT_EXISTS, 0x436f6e6669726d6564426c6f636b486569676874457869737473000000000000",
        "BALANCE_DECREASING_TRANSACTION, 0x42616c616e636544656372656173696e675472616e73616374696f6e00000000",
        "REFERENCED_PAYMENT_NONEXISTENCE, 0x5265666572656e6365645061796d656e744e6f6e6578697374656e6365000000",
        "XRP_PAYMENT, 0x5852505061796d656e7400000000000000000000000000000000000000000000",
        "XRP_PAYMENT_NONEXISTENCE, 0x5852505061796d656e744e6f6e6578697374656e636500000000000000000000",
        "WEB2_JSON, 0x576562324a736f6e000000000000000000000000000000000000000000000000"
    })
    @DisplayName("identifiers match the values read from chain")
    void identifiers(AttestationType type, String expectedHex) {
        assertEquals(expectedHex, type.idHex());
    }

    @Test
    @DisplayName("an identifier is the ASCII name, not a hash of it")
    void notAHash() {
        // A natural but wrong assumption. keccak256("EVMTransaction") resolves to nothing on chain.
        byte[] hashed = Hash.sha3("EVMTransaction".getBytes(StandardCharsets.US_ASCII));
        assertNotEquals(Arrays.toString(hashed), Arrays.toString(AttestationType.EVM_TRANSACTION.id()));
        assertArrayEquals(
                "EVMTransaction".getBytes(StandardCharsets.US_ASCII),
                Arrays.copyOfRange(AttestationType.EVM_TRANSACTION.id(), 0, 14));
    }

    @ParameterizedTest
    @EnumSource(AttestationType.class)
    @DisplayName("padding goes on the right and every id is exactly 32 bytes")
    void paddingAndLength(AttestationType type) {
        byte[] id = type.id();
        assertEquals(32, id.length);

        byte[] name = type.typeName().getBytes(StandardCharsets.US_ASCII);
        assertArrayEquals(name, Arrays.copyOfRange(id, 0, name.length));
        for (int i = name.length; i < 32; i++) {
            assertEquals(0, id[i], "byte " + i + " should be padding");
        }
    }

    @Test
    @DisplayName("five response types are static and four are dynamic")
    void staticDynamicSplit() {
        // Not cosmetic: abi.encode prefixes a dynamic struct with an offset word and a static one
        // with nothing, so getting this wrong changes the leaf and breaks every proof of the type.
        assertEquals(
                5,
                Arrays.stream(AttestationType.values())
                        .filter(AttestationType::hasStaticResponse)
                        .count());

        assertTrue(AttestationType.PAYMENT.hasStaticResponse());
        assertTrue(AttestationType.CONFIRMED_BLOCK_HEIGHT_EXISTS.hasStaticResponse());
        assertTrue(AttestationType.XRP_PAYMENT_NONEXISTENCE.hasStaticResponse());

        assertTrue(!AttestationType.EVM_TRANSACTION.hasStaticResponse());
        assertTrue(!AttestationType.WEB2_JSON.hasStaticResponse());
        // XRPPayment and XRPPaymentNonexistence differ on this, which is easy to get backwards.
        assertTrue(!AttestationType.XRP_PAYMENT.hasStaticResponse());
    }

    @ParameterizedTest
    @EnumSource(AttestationType.class)
    @DisplayName("an identifier round-trips through byName and byId")
    void roundTrip(AttestationType type) {
        assertEquals(type, AttestationType.byName(type.typeName()));
        assertEquals(type, AttestationType.byId(type.id()));
    }

    @Test
    @DisplayName("names are case-sensitive")
    void caseSensitive() {
        assertThrows(Flare4jException.class, () -> AttestationType.byName("evmtransaction"));
        assertThrows(Flare4jException.class, () -> AttestationType.byName("EvmTransaction"));
        assertThrows(Flare4jException.class, () -> AttestationType.byName("EVMTransaction "));
    }

    @Test
    @DisplayName("the numeric ids quoted by third-party write-ups are not accepted")
    void numericIdsRejected() {
        // Some documentation claims 0x08 for XRPPayment. No on-chain artifact supports it: every
        // padding variant reverts, and only the ASCII form resolves.
        byte[] numeric = new byte[32];
        numeric[31] = 0x08;
        assertThrows(Flare4jException.class, () -> AttestationType.byId(numeric));

        byte[] leftPadded = new byte[32];
        leftPadded[0] = 0x08;
        assertThrows(Flare4jException.class, () -> AttestationType.byId(leftPadded));
    }

    @Test
    @DisplayName("source ids use the same encoding, with strict case")
    void sourceIds() {
        assertEquals("0x7465737445544800000000000000000000000000000000000000000000000000", SourceId.TEST_ETH.idHex());
        assertEquals("0x7465737458525000000000000000000000000000000000000000000000000000", SourceId.TEST_XRP.idHex());
        assertEquals("0x5852500000000000000000000000000000000000000000000000000000000000", SourceId.XRP.idHex());

        // Sources are an open set — Flare adds them — so arbitrary names are allowed, but the case
        // has to be exact or the lookup silently finds nothing.
        assertNotEquals(SourceId.of("testXRP"), SourceId.of("TestXRP"));
        assertEquals(SourceId.TEST_XRP, SourceId.of("testXRP"));
    }

    @Test
    @DisplayName("the fee key is keccak of the two words concatenated")
    void feeKey() {
        // Pinned against the value read from chain, so the encoding cannot drift unnoticed.
        assertEquals(
                "0x965da96609530048150cd9f9d09461f5ce790008b288cd55cd704ae1cd385910",
                "0x"
                        + java.util.HexFormat.of()
                                .formatHex(
                                        DefaultFdcClient.feeKey(AttestationType.EVM_TRANSACTION, SourceId.TEST_ETH)));
    }

    @Test
    @DisplayName("the request prefix is type then source, in that order")
    void requestPrefix() {
        byte[] prefix = DefaultFdcClient.requestPrefix(AttestationType.EVM_TRANSACTION, SourceId.TEST_ETH);
        assertEquals(64, prefix.length);
        assertArrayEquals(AttestationType.EVM_TRANSACTION.id(), Arrays.copyOfRange(prefix, 0, 32));
        assertArrayEquals(SourceId.TEST_ETH.id(), Arrays.copyOfRange(prefix, 32, 64));
        // Reversing them reverts on chain with "Type and source combination not supported".
        assertEquals(AttestationType.EVM_TRANSACTION, DefaultFdcClient.typeOf(prefix));
    }
}
