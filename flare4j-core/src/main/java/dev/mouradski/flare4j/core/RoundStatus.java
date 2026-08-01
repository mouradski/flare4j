package dev.mouradski.flare4j.core;

/**
 * What an absent Merkle root actually means for a given round.
 *
 * <p>The Relay answers every round it has nothing for with thirty-two zero bytes, and the five
 * causes are indistinguishable on chain. Only round arithmetic separates them, which is why this is
 * derived client-side rather than read.
 *
 * <p>The distinction is not academic. FDC rounds have <em>permanent gaps</em>: rounds that existed,
 * are long past, and will never carry a root because nobody requested an attestation during them.
 * Four were measured in a hundred-round window on Coston2, each with a non-zero FTSO root proving
 * the round itself happened. Code that waits for such a round to finalise waits forever.
 */
public enum RoundStatus {

    /** A root is published. */
    FINALIZED,

    /** The round has not happened yet. */
    FUTURE,

    /** Recent enough that finalisation is still plausible — FDC lags one to two rounds. */
    PENDING,

    /**
     * Old enough that a root would already be there. Either nothing was ever attested in this
     * round, or it predates this protocol's history on the Relay. Waiting will not help.
     */
    ABSENT
}
