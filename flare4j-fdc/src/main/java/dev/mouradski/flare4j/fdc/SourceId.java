package dev.mouradski.flare4j.fdc;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;

import dev.mouradski.flare4j.core.Flare4jException;

/**
 * The data source an attestation refers to — a chain, or the public web.
 *
 * <p>Encoded exactly like an attestation type: ASCII, zero-padded on the right to 32 bytes.
 *
 * <p>Deliberately not an enum. Flare adds sources over time — {@code testHYPE} and {@code testBASE}
 * arrived after the original set — and an enum would reject a source that the chain accepts. The
 * constants below are a convenience, not the full list.
 *
 * <p><b>Case is strict.</b> The {@code test} prefix is lowercase and the ticker uppercase:
 * {@code testXRP}, never {@code TestXRP} nor {@code testXrp}. {@code PublicWeb2} and {@code Ignite}
 * are CamelCase. Any slip changes the bytes and the lookup fails.
 */
public final class SourceId {

    public static final SourceId XRP = of("XRP");
    public static final SourceId TEST_XRP = of("testXRP");
    public static final SourceId BTC = of("BTC");
    public static final SourceId TEST_BTC = of("testBTC");
    public static final SourceId DOGE = of("DOGE");
    public static final SourceId TEST_DOGE = of("testDOGE");
    public static final SourceId ETH = of("ETH");
    public static final SourceId TEST_ETH = of("testETH");
    public static final SourceId FLR = of("FLR");
    public static final SourceId TEST_FLR = of("testFLR");
    public static final SourceId SGB = of("SGB");
    public static final SourceId TEST_SGB = of("testSGB");
    public static final SourceId PUBLIC_WEB2 = of("PublicWeb2");

    private final String name;
    private final byte[] id;

    private SourceId(String name, byte[] id) {
        this.name = name;
        this.id = id;
    }

    /** Builds a source from its exact on-chain name. */
    public static SourceId of(String name) {
        return new SourceId(name, AttestationType.Bytes32Names.encode(name));
    }

    public String sourceName() {
        return name;
    }

    /** The 32-byte identifier, defensively copied. */
    public byte[] id() {
        return id.clone();
    }

    public String idHex() {
        return "0x" + HexFormat.of().formatHex(id);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof SourceId other && Arrays.equals(id, other.id);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(id);
    }

    @Override
    public String toString() {
        return name;
    }

    static {
        // Guards the assumption the constants above rely on.
        if ("testXRP".getBytes(StandardCharsets.US_ASCII).length != 7) {
            throw new Flare4jException("ASCII encoding is not behaving as expected");
        }
    }
}
