package dev.mouradski.flare4j.core;

import java.math.BigInteger;
import java.util.HexFormat;

/**
 * A transaction assembled but not signed, and not sent.
 *
 * <p>This is how flare4j supports write operations without becoming a wallet. It works out the
 * destination, the calldata and the value; you sign and broadcast with whatever signer you already
 * trust. No private key ever reaches this library, and nothing here touches the network.
 *
 * <p>Gas is deliberately absent: estimation depends on the sender and the moment, and guessing it
 * here would produce a number your signer would have to second-guess anyway.
 *
 * @param to the contract being called
 * @param data ABI-encoded calldata
 * @param value wei to attach — zero for most calls, non-zero when the contract charges a fee
 */
public record UnsignedTransaction(String to, byte[] data, BigInteger value) {

    public UnsignedTransaction {
        if (to == null || !to.matches("0x[0-9a-fA-F]{40}")) {
            throw new Flare4jException("to must be a 20-byte hex address, got: " + to);
        }
        if (data == null || data.length < 4) {
            throw new Flare4jException("data must at least carry a 4-byte selector");
        }
        if (value == null || value.signum() < 0) {
            throw new Flare4jException("value must not be null or negative");
        }
        data = data.clone();
    }

    /** Calldata as a {@code 0x} hex string, ready to paste into a signer. */
    public String dataHex() {
        return "0x" + HexFormat.of().formatHex(data);
    }

    /** The 4-byte selector this transaction targets. */
    public String selector() {
        return "0x" + HexFormat.of().formatHex(data, 0, 4);
    }

    @Override
    public String toString() {
        return "to=" + to + " value=" + value + " wei data=" + selector() + "… (" + data.length + " bytes)";
    }
}
