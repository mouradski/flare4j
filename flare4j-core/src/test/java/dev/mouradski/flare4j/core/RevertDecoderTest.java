package dev.mouradski.flare4j.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class RevertDecoderTest {

    /** Builds the payload Solidity produces for {@code require(false, message)}. */
    private static String errorPayload(String message) {
        byte[] utf8 = message.getBytes(StandardCharsets.UTF_8);
        int paddedLength = ((utf8.length + 31) / 32) * 32;
        byte[] padded = new byte[paddedLength];
        System.arraycopy(utf8, 0, padded, 0, utf8.length);

        String offset = String.format("%064x", 32); // the string data starts one word in
        String length = String.format("%064x", utf8.length);
        return "0x" + RevertDecoder.ERROR_SELECTOR + offset + length
                + HexFormat.of().formatHex(padded);
    }

    @ParameterizedTest
    @ValueSource(strings = {"feed does not exist", "custom feed id not supported", "too low fee", "no fee expected"})
    @DisplayName("decodes the revert strings FtsoV2 actually emits")
    void decodesRealReasons(String message) {
        assertEquals(Optional.of(message), RevertDecoder.reasonOf(errorPayload(message)));
    }

    @Test
    @DisplayName("works with or without the 0x prefix")
    void prefixOptional() {
        String payload = errorPayload("feed does not exist");
        assertEquals(RevertDecoder.reasonOf(payload), RevertDecoder.reasonOf(payload.substring(2)));
    }

    @Test
    @DisplayName("handles a message spanning more than one word")
    void multiWordMessage() {
        String long1 = "this revert reason is deliberately longer than thirty-two bytes";
        assertEquals(Optional.of(long1), RevertDecoder.reasonOf(errorPayload(long1)));
    }

    @Test
    @DisplayName("handles a message exactly on the 32-byte boundary")
    void exactlyOneWord() {
        String exact = "0123456789012345678901234567890a"; // 32 bytes
        assertEquals(32, exact.length());
        assertEquals(Optional.of(exact), RevertDecoder.reasonOf(errorPayload(exact)));
    }

    @Test
    @DisplayName("decodes non-ASCII reasons without mangling them")
    void utf8Message() {
        String accented = "échec de la lecture";
        assertEquals(Optional.of(accented), RevertDecoder.reasonOf(errorPayload(accented)));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(
            strings = {
                "0x", // empty payload, as returned for malformed calldata
                "0x08c379a0", // selector alone, truncated
                "0x08c379a000000000", // still too short to hold offset and length
                "0xdeadbeef00000000000000000000000000000000000000000000000000000000000000",
                "not hex at all"
            })
    @DisplayName("returns empty rather than inventing a reason")
    void noReasonAvailable(String payload) {
        // Malformed calldata reverts carry no reason data at all. Guessing one would be worse than
        // admitting the failure is not diagnosable.
        assertEquals(Optional.empty(), RevertDecoder.reasonOf(payload));
    }

    @Test
    @DisplayName("a custom error selector is not mistaken for Error(string)")
    void customErrorSelectorIgnored() {
        String customError = "0xabcdef12" + "0".repeat(128);
        assertEquals(Optional.empty(), RevertDecoder.reasonOf(customError));
    }

    @Test
    @DisplayName("ContractCallException says so when no reason was available")
    void exceptionAdmitsMissingReason() {
        ContractCallException withReason = new ContractCallException("call failed", "feed does not exist");
        assertEquals(Optional.of("feed does not exist"), withReason.revertReason());
        assertTrue(withReason.getMessage().contains("feed does not exist"));

        ContractCallException without = new ContractCallException("call failed");
        assertEquals(Optional.empty(), without.revertReason());
        assertTrue(without.getMessage().contains("no reason data"));
    }
}
