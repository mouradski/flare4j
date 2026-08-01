package dev.mouradski.flare4j.ftso;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Optional;

import dev.mouradski.flare4j.core.Flare4jException;

/**
 * A 21-byte FTSO feed identifier.
 *
 * <p>Layout: one category byte, then the feed name in UTF-8, then zero bytes padding <em>on the
 * right</em>. The right padding is not a guess — the left-padded variant of FLR/USD reverts with
 * {@code feed does not exist} on chain.
 *
 * <pre>
 * category                  01
 * "FLR/USD" as ASCII        46 4c 52 2f 55 53 44
 * padded right to 21 bytes  01464c522f55534400000000000000000000000000
 * </pre>
 *
 * <p>Instances are immutable and safe to share.
 */
public final class FeedId {

    /** A feed id is exactly 21 bytes. */
    public static final int LENGTH = 21;

    /** One byte goes to the category, leaving 20 for the name. */
    public static final int MAX_NAME_BYTES = LENGTH - 1;

    private static final HexFormat HEX = HexFormat.of();

    private final byte[] bytes;

    private FeedId(byte[] bytes) {
        this.bytes = bytes;
    }

    /**
     * Builds a feed id from a category and a feed name such as {@code "FLR/USD"}.
     *
     * @throws UnsupportedFeedException if the category is {@link FeedCategory#CUSTOM}, whose 20
     *     trailing bytes are a hash rather than the name
     * @throws Flare4jException if the name is blank or does not fit in 20 UTF-8 bytes
     */
    public static FeedId of(FeedCategory category, String name) {
        if (category == null) {
            throw new Flare4jException("category must not be null");
        }
        if (category == FeedCategory.CUSTOM) {
            throw new UnsupportedFeedException("Custom feed ids (category 0x21) cannot be derived from a name: "
                    + "the trailing 20 bytes are a hash whose derivation is not publicly specified. "
                    + "Use FeedId.parse(hex) with an id obtained elsewhere.");
        }
        if (name == null || name.isBlank()) {
            throw new Flare4jException("feed name must not be blank");
        }

        byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
        if (nameBytes.length > MAX_NAME_BYTES) {
            throw new Flare4jException("Feed name '" + name + "' is " + nameBytes.length
                    + " UTF-8 bytes, which exceeds the " + MAX_NAME_BYTES + " available in a feed id");
        }
        for (byte b : nameBytes) {
            if (b == 0) {
                throw new Flare4jException(
                        "Feed name must not contain a NUL byte: it is indistinguishable " + "from the right padding");
            }
        }

        byte[] out = new byte[LENGTH];
        out[0] = category.value();
        System.arraycopy(nameBytes, 0, out, 1, nameBytes.length);
        return new FeedId(out);
    }

    /** Parses a feed id from its hex form, with or without a {@code 0x} prefix. */
    public static FeedId parse(String hex) {
        if (hex == null || hex.isBlank()) {
            throw new Flare4jException("feed id hex must not be blank");
        }
        String cleaned = hex.startsWith("0x") || hex.startsWith("0X") ? hex.substring(2) : hex;
        byte[] raw;
        try {
            raw = HEX.parseHex(cleaned);
        } catch (IllegalArgumentException e) {
            throw new Flare4jException("Feed id '" + hex + "' is not valid hex", e);
        }
        return fromBytes(raw);
    }

    /** Wraps 21 raw bytes. The array is defensively copied. */
    public static FeedId fromBytes(byte[] raw) {
        if (raw == null) {
            throw new Flare4jException("feed id bytes must not be null");
        }
        if (raw.length != LENGTH) {
            throw new Flare4jException("A feed id is exactly " + LENGTH + " bytes, got " + raw.length);
        }
        // Validates the category byte eagerly rather than at read time.
        FeedCategory.fromValue(raw[0]);
        return new FeedId(raw.clone());
    }

    public FeedCategory category() {
        return FeedCategory.fromValue(bytes[0]);
    }

    /**
     * The feed name, when the trailing bytes are a readable name.
     *
     * <p>Empty for custom feeds, whose trailing bytes are a hash, and for anything else that does
     * not decode to printable ASCII.
     */
    public Optional<String> name() {
        int end = LENGTH;
        while (end > 1 && bytes[end - 1] == 0) {
            end--;
        }
        if (end == 1) {
            return Optional.empty();
        }
        for (int i = 1; i < end; i++) {
            int b = bytes[i] & 0xff;
            if (b < 0x20 || b > 0x7e) {
                return Optional.empty();
            }
        }
        return Optional.of(new String(bytes, 1, end - 1, StandardCharsets.US_ASCII));
    }

    /** The raw 21 bytes. Defensively copied. */
    public byte[] toBytes() {
        return bytes.clone();
    }

    /** Hex form with a {@code 0x} prefix, as the Flare documentation writes it. */
    public String toHex() {
        return "0x" + HEX.formatHex(bytes);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof FeedId other && Arrays.equals(bytes, other.bytes);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(bytes);
    }

    @Override
    public String toString() {
        return name().map(n -> n + " (" + toHex() + ")").orElseGet(this::toHex);
    }
}
