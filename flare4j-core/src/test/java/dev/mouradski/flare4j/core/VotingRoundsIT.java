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
        // another protocol's data. FTSO is dense, so it anchors the search for a round where both
        // are present — FDC has permanent gaps.
        long head = flare.votingRounds().currentRoundId();
        for (long round = head - 5; round > head - 40; round--) {
            var fdc = flare.relay().merkleRoot(FlareProtocol.FDC, round);
            var ftso = flare.relay().merkleRoot(FlareProtocol.FTSO, round);
            if (fdc.isPresent() && ftso.isPresent()) {
                assertEquals(32, fdc.get().length);
                assertFalse(
                        java.util.Arrays.equals(fdc.get(), ftso.get()),
                        "round " + round + ": the two protocols should not share a root");
                return;
            }
        }
        throw new AssertionError("no round in the last 40 carried both an FDC and an FTSO root");
    }

    @Test
    @DisplayName("an absent root is an empty Optional, never an exception")
    void absentRootIsNotAnError() {
        // Five different situations produce thirty-two zero bytes and are indistinguishable on
        // chain, so absence is a normal state rather than a failure. Claiming a cause here would
        // be asserting something the chain does not tell us.
        long future = flare.votingRounds().currentRoundId() + 10_000;
        assertTrue(flare.relay().merkleRoot(FlareProtocol.FDC, future).isEmpty());
        assertFalse(flare.relay().isFinalized(FlareProtocol.FDC, future));
    }

    @Test
    @DisplayName("round status tells the five causes of an absent root apart")
    void statusDisambiguates() {
        long head = flare.votingRounds().currentRoundId();

        assertEquals(RoundStatus.FUTURE, flare.relay().statusOf(FlareProtocol.FDC, head + 10_000));
        assertEquals(RoundStatus.FINALIZED, flare.relay().statusOf(FlareProtocol.FTSO, head - 5));

        // Round 1 predates FDC entirely: long past, no root, and waiting will never help.
        assertEquals(RoundStatus.ABSENT, flare.relay().statusOf(FlareProtocol.FDC, 1));
    }

    @Test
    @DisplayName("history is not pruned, though FDC coverage is sparse rather than continuous")
    void oldRoundsRemainReadable() {
        // Deliberately not asserting on one fixed round: FDC rounds have permanent gaps, so any
        // single old round may legitimately be empty. What matters is that old roots survive.
        long found = 0;
        for (long round = 1_000_000; round < 1_000_040; round++) {
            if (flare.relay().merkleRoot(FlareProtocol.FDC, round).isPresent()) {
                found++;
            }
        }
        assertTrue(found > 0, "expected at least one FDC root in rounds 1000000..1000039, found none");
    }

    @Test
    @DisplayName("negative or null arguments are rejected locally")
    void argumentValidation() {
        assertThrows(Flare4jException.class, () -> flare.relay().isFinalized(FlareProtocol.FDC, -1));
        assertThrows(Flare4jException.class, () -> flare.relay().merkleRoot(null, 1));
        assertThrows(Flare4jException.class, () -> flare.votingRounds().startOf(-1));
    }
}
