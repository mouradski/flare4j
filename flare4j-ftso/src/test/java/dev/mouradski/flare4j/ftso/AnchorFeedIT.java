package dev.mouradski.flare4j.ftso;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import dev.mouradski.flare4j.core.FlareClient;
import dev.mouradski.flare4j.core.FlareProtocol;
import dev.mouradski.flare4j.core.Network;

/**
 * Anchor feed verification against live Coston2.
 *
 * <p>These prove the <em>rejection</em> path and the parity between the two verifiers. The
 * acceptance path needs a proof from the Data Availability Layer, which requires an API key, so it
 * remains unproven — that limit is deliberate and recorded in FLARE-17.
 *
 * <p>Run with {@code mvn verify -Pintegration}.
 */
class AnchorFeedIT {

    private static FlareClient flare;
    private static FtsoClient ftso;

    @BeforeAll
    static void connect() {
        flare = FlareClient.of(Network.COSTON2);
        ftso = DefaultFtsoClient.of(flare);
    }

    @AfterAll
    static void disconnect() {
        if (flare != null) {
            flare.close();
        }
    }

    /** A recent round that actually carries an FTSO root, so verification has something to reject. */
    private static long roundWithRoot() {
        long head = flare.votingRounds().currentRoundId();
        for (long r = head - 4; r > head - 40; r--) {
            if (flare.relay().merkleRoot(FlareProtocol.FTSO, r).isPresent()) {
                return r;
            }
        }
        throw new AssertionError("no FTSO root found in the last 40 rounds");
    }

    @Test
    @DisplayName("FTSO rounds carry a root, densely")
    void ftsoRoundsAreDense() {
        // Unlike FDC, which has permanent gaps, FTSO settles every round. Worth pinning because the
        // two protocols share the Relay and it is easy to carry an assumption across.
        long head = flare.votingRounds().currentRoundId();
        long present = 0;
        for (long r = head - 5; r > head - 15; r--) {
            if (flare.relay().merkleRoot(FlareProtocol.FTSO, r).isPresent()) {
                present++;
            }
        }
        assertTrue(present >= 8, "expected FTSO roots to be dense, found " + present + " in 10 rounds");
    }

    @Test
    @DisplayName("a fabricated reading is rejected by both verifiers, identically")
    void localAndOnChainAgreeOnRejection() {
        // The parity check that matters: both fold the same proof against the same root, so any
        // disagreement is a bug in this SDK rather than a fact about the chain.
        AnchorFeedProof fabricated =
                new AnchorFeedData(roundWithRoot(), WellKnownFeeds.FLR_USD, 618_000, 9_500, 8).withProof(List.of());

        boolean local = ftso.verifyAnchorFeed(fabricated);
        boolean onChain = ftso.verifyAnchorFeedOnChain(fabricated);

        assertFalse(local, "a fabricated reading must not verify locally");
        assertEquals(local, onChain, "the two verifiers must always agree");
    }

    @Test
    @DisplayName("the on-chain revert is translated into false rather than propagated")
    void revertBecomesFalse() {
        // FtsoV2 reverts with "merkle proof invalid" where FdcVerification would return false. Three
        // different error models now live in this SDK; callers should not have to know which.
        AnchorFeedProof fabricated = new AnchorFeedData(roundWithRoot(), WellKnownFeeds.BTC_USD, 1, 10_000, 2)
                .withProof(List.of(new byte[32]));
        assertFalse(ftso.verifyAnchorFeedOnChain(fabricated));
    }

    @Test
    @DisplayName("a round with no root verifies nothing rather than throwing")
    void roundWithoutRoot() {
        long future = flare.votingRounds().currentRoundId() + 10_000;
        AnchorFeedProof proof = new AnchorFeedData(future, WellKnownFeeds.FLR_USD, 1, 10_000, 2).withProof(List.of());
        assertFalse(ftso.verifyAnchorFeed(proof));
    }
}
