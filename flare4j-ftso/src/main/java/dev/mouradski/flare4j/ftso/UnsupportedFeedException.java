package dev.mouradski.flare4j.ftso;

import dev.mouradski.flare4j.core.Flare4jException;

/**
 * The feed exists as an identifier but this SDK cannot serve it.
 *
 * <p>Raised for custom feeds (category {@code 0x21}), which FtsoV2 rejects on chain with
 * {@code custom feed id not supported} and which are read through a separate contract.
 */
public class UnsupportedFeedException extends Flare4jException {

    public UnsupportedFeedException(String message) {
        super(message);
    }
}
