package dev.mouradski.flare4j.core;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.HexFormat;

import org.web3j.crypto.Keys;
import org.web3j.crypto.WalletUtils;

/**
 * A call that would change chain state, assembled but not signed.
 *
 * <p>This is the only shape in which flare4j hands back something that can spend. Reading the type
 * name in a diff is meant to be enough to know money may be involved — {@link #valueWei()} is right
 * there, never hidden behind a method that looks like a getter.
 *
 * <p>Building one costs nothing and sends nothing. It becomes a transaction only when handed to a
 * {@link FlareTransactor}, which needs a {@link FlareSigner} the caller supplied.
 *
 * <p>Immutable in both directions: the calldata is copied on the way in <em>and</em> on the way out,
 * so a policy or audit layer that inspects a call cannot alter what later gets signed.
 *
 * @param to the contract or account being called
 * @param data calldata; empty for a plain value transfer
 * @param valueWei native token to attach, in wei; zero for a pure call
 */
public record UnsignedCall(String to, byte[] data, BigInteger valueWei) {

    public UnsignedCall {
        requireAddress(to);
        if (data == null) {
            throw new Flare4jException("data must not be null; use an empty array for a plain transfer");
        }
        if (valueWei == null || valueWei.signum() < 0) {
            throw new Flare4jException("valueWei must not be null or negative");
        }
        data = data.clone();
    }

    /** A call carrying no value. */
    public static UnsignedCall of(String to, byte[] data) {
        return new UnsignedCall(to, data, BigInteger.ZERO);
    }

    /** A plain native transfer. */
    public static UnsignedCall transfer(String to, BigInteger valueWei) {
        return new UnsignedCall(to, new byte[0], valueWei);
    }

    /**
     * The calldata, defensively copied.
     *
     * <p>Overrides the accessor a record would generate, which hands out the field itself. Without
     * this, an inspection layer could change the bytes between the moment a call is checked and the
     * moment it is signed.
     */
    @Override
    public byte[] data() {
        return data.clone();
    }

    public String dataHex() {
        return "0x" + HexFormat.of().formatHex(data);
    }

    public boolean carriesValue() {
        return valueWei.signum() > 0;
    }

    /**
     * Value equality, by content.
     *
     * <p>A record with a {@code byte[]} component compares that component by reference, so two
     * identical payments would be unequal. Deduplication is the standard defence against sending the
     * same transaction twice, and this is the natural key for it.
     */
    @Override
    public boolean equals(Object o) {
        return o instanceof UnsignedCall other
                && to.equalsIgnoreCase(other.to)
                && valueWei.equals(other.valueWei)
                && Arrays.equals(data, other.data);
    }

    @Override
    public int hashCode() {
        return java.util.Objects.hash(to.toLowerCase(), valueWei, Arrays.hashCode(data));
    }

    @Override
    public String toString() {
        return "call to " + to + " with " + valueWei + " wei and " + data.length + " bytes of calldata";
    }

    /**
     * Rejects anything that is not a 20-byte hex address, and — when the address is mixed case —
     * anything whose EIP-55 checksum does not hold.
     *
     * <p>A mixed-case address carries a checksum precisely so that a transposed digit is caught.
     * Ignoring it means a mistyped destination silently becomes a valid-looking one, and value sent
     * there is gone. An all-lowercase or all-uppercase address carries no checksum to verify, so it
     * is accepted as-is.
     */
    private static void requireAddress(String to) {
        if (to == null || !to.matches("0x[0-9a-fA-F]{40}")) {
            throw new Flare4jException("to must be a 20-byte hex address, got: " + to);
        }
        String body = to.substring(2);
        boolean mixedCase = !body.equals(body.toLowerCase()) && !body.equals(body.toUpperCase());
        if (mixedCase && !WalletUtils.isValidAddress(to)) {
            throw new Flare4jException("Address " + to + " is not valid");
        }
        if (mixedCase && !Keys.toChecksumAddress(to).equals(to)) {
            throw new Flare4jException("Address " + to + " fails its EIP-55 checksum, which usually means a "
                    + "digit was mistyped or transposed. Expected " + Keys.toChecksumAddress(to)
                    + ". Pass it in all lowercase if you deliberately want to skip the check.");
        }
    }
}
