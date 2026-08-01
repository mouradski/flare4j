package dev.mouradski.flare4j.core;

import java.util.List;
import java.util.Optional;

import org.web3j.abi.FunctionReturnDecoder;
import org.web3j.abi.TypeReference;
import org.web3j.abi.datatypes.Type;
import org.web3j.abi.datatypes.Utf8String;

/**
 * Extracts the human-readable reason out of a revert payload.
 *
 * <p>Solidity's {@code require(cond, "msg")} encodes the message as a call to the synthetic
 * {@code Error(string)} function, so a reverting call comes back as selector {@code 0x08c379a0}
 * followed by an ABI-encoded string.
 *
 * <p>Not every revert carries one. Malformed calldata is rejected by the ABI decoder before the
 * contract body executes, and the node then returns a bare error with no data. Callers must handle
 * {@link Optional#empty()} rather than assume a reason is always available.
 */
public final class RevertDecoder {

    /** Selector of the synthetic {@code Error(string)} function. */
    public static final String ERROR_SELECTOR = "08c379a0";

    private static final List<TypeReference<Type>> STRING_OUTPUT =
            org.web3j.abi.Utils.convert(List.of(new TypeReference<Utf8String>() {}));

    private RevertDecoder() {}

    /**
     * Decodes a revert reason, if the payload carries one.
     *
     * @param data raw hex payload from the node, with or without a {@code 0x} prefix; may be null
     * @return the reason string, or empty when the payload is absent, too short, or not an
     *     {@code Error(string)}
     */
    public static Optional<String> reasonOf(String data) {
        if (data == null || data.isBlank()) {
            return Optional.empty();
        }
        String hex = data.startsWith("0x") || data.startsWith("0X") ? data.substring(2) : data;

        // Selector plus at least the offset and length words.
        if (hex.length() < 8 + 64 + 64 || !hex.regionMatches(true, 0, ERROR_SELECTOR, 0, 8)) {
            return Optional.empty();
        }

        try {
            List<Type> decoded = FunctionReturnDecoder.decode(hex.substring(8), STRING_OUTPUT);
            if (decoded.isEmpty()) {
                return Optional.empty();
            }
            String reason = ((Utf8String) decoded.get(0)).getValue();
            return reason == null || reason.isEmpty() ? Optional.empty() : Optional.of(reason);
        } catch (RuntimeException e) {
            // A payload shaped like Error(string) that does not decode is not worth propagating as
            // a failure of its own: the caller already has a revert to report.
            return Optional.empty();
        }
    }
}
