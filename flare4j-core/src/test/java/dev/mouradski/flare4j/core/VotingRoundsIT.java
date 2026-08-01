package dev.mouradski.flare4j.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Voting round arithmetic and Relay reads, against live Coston2.
 *
 * <p>Run with {@code mvn verify -Pintegration}.
 */
class VotingRoundsIT {

    private static FlareClient flare;

    @BeforeAll
    static void connect() {
        flare = FlareClient.of(Network.COSTON2);
    }

    @AfterAll
    static void disconnect() {
        if (flare != null) {
            flare.close();
        }
    }

    @Test
    @DisplayName("the round we compute is the round the chain reports")
    void ourArithmeticAgreesWithTheChain() {
        // The check that matters. Our formula uses two constants read from FlareSystemsManager;
        // the Relay computes the same thing independently on chain. A drift of even one round
        // would mean the constants are wrong and every proof lookup would target the wrong round.
        Instant head = flare.votingRounds().headBlockTime();
        long ours = flare.votingRounds().roundIdAt(head);
        long theirs = flare.relay().votingRoundIdAt(head.getEpochSecond());
        assertEquals(theirs, ours);
    }

    @Test
    @DisplayName("a voting round lasts 90 seconds and counts from a fixed origin")
    void constants() {
        assertEquals(Duration.ofSeconds(90), flare.votingRounds().epochDuration());
        assertTrue(flare.votingRounds().firstRoundStart().isBefore(Instant.now()));
    }

    @Test
    @DisplayName("round boundaries are contiguous and exactly one epoch apart")
    void boundaries() {
        VotingRounds rounds = flare.votingRounds();
        long id = rounds.currentRoundId();

        assertEquals(rounds.endOf(id), rounds.startOf(id + 1));
        assertEquals(rounds.epochDuration(), Duration.between(rounds.startOf(id), rounds.endOf(id)));
        assertEquals(id, rounds.roundIdAt(rounds.startOf(id)));
        assertEquals(id, rounds.roundIdAt(rounds.endOf(id).minusSeconds(1)));
        assertEquals(id + 1, rounds.roundIdAt(rounds.endOf(id)));
    }

    @Test
    @DisplayName("an instant before round zero is rejected rather than wrapped into a negative id")
    void beforeTheBeginning() {
        Instant tooEarly = flare.votingRounds().firstRoundStart().minusSeconds(1);
        assertThrows(Flare4jException.class, () -> flare.votingRounds().roundIdAt(tooEarly));
    }

    @Test
    @DisplayName("recent rounds are finalised for FDC and the round in progress is not")
    void finalisation() {
        long current = flare.votingRounds().currentRoundId();
        assertTrue(flare.relay().isFinalized(FlareProtocol.FDC, current - 5), "a five-round-old round should be final");
        assertFalse(flare.relay().isFinalized(FlareProtocol.FDC, current + 100), "a future round cannot be final");
    }

    @Test
    @DisplayName("FDC and FTSO publish different roots for the same round")
    void protocolsAreKeyedApart() {
        // Proof that the protocol id is not decorative: pass the wrong one and you silently read
        // another protocol's data.
        long round = flare.votingRounds().currentRoundId() - 5;
        byte[] fdc = flare.relay().merkleRoot(FlareProtocol.FDC, round);
        byte[] ftso = flare.relay().merkleRoot(FlareProtocol.FTSO, round);

        assertEquals(32, fdc.length);
        assertEquals(32, ftso.length);
        assertFalse(java.util.Arrays.equals(fdc, ftso), "the two protocols should not share a root");
    }

    @Test
    @DisplayName("an unpublished root raises instead of coming back as thirty-two zeros")
    void missingRootRaises() {
        // The Relay answers a round it knows nothing about with zeros and no revert. Verifying a
        // proof against a zero root would accept anything, so the absence has to surface.
        long future = flare.votingRounds().currentRoundId() + 10_000;

        RoundNotFinalizedException e = assertThrows(
                RoundNotFinalizedException.class, () -> flare.relay().merkleRoot(FlareProtocol.FDC, future));
        assertEquals(future, e.roundId());
        assertEquals(FlareProtocol.FDC, e.protocol());
        assertTrue(flare.relay().findMerkleRoot(FlareProtocol.FDC, future).isEmpty());
    }

    @Test
    @DisplayName("history is not pruned: an old round still has its root")
    void oldRoundsRemainReadable() {
        assertTrue(flare.relay().findMerkleRoot(FlareProtocol.FDC, 1_000_000).isPresent());
    }

    @Test
    @DisplayName("negative or null arguments are rejected locally")
    void argumentValidation() {
        assertThrows(Flare4jException.class, () -> flare.relay().isFinalized(FlareProtocol.FDC, -1));
        assertThrows(Flare4jException.class, () -> flare.relay().merkleRoot(null, 1));
        assertThrows(Flare4jException.class, () -> flare.votingRounds().startOf(-1));
    }
}
