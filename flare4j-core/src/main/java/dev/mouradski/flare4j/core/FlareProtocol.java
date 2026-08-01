package dev.mouradski.flare4j.core;

/**
 * The protocol ids Flare's system contracts key their data by.
 *
 * <p>The same voting round carries one Merkle root per protocol, and they are different roots.
 * Passing the wrong id does not fail: it returns the other protocol's data, or zero.
 */
public enum FlareProtocol {

    /** Flare Time Series Oracle. */
    FTSO(100),

    /** Flare Data Connector. */
    FDC(200);

    private final int id;

    FlareProtocol(int id) {
        this.id = id;
    }

    public int id() {
        return id;
    }
}
