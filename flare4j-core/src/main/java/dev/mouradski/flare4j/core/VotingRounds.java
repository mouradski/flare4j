package dev.mouradski.flare4j.core;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.web3j.abi.FunctionEncoder;
import org.web3j.abi.FunctionReturnDecoder;
import org.web3j.abi.TypeReference;
import org.web3j.abi.datatypes.Function;
import org.web3j.abi.datatypes.Type;
import org.web3j.abi.datatypes.generated.Uint64;
import org.web3j.protocol.core.DefaultBlockParameterName;
import org.web3j.protocol.core.methods.request.Transaction;
import org.web3j.protocol.core.methods.response.EthCall;
import org.web3j.protocol.exceptions.ClientConnectionException;

/**
 * Converts between wall-clock time and voting round ids.
 *
 * <p>Flare divides time into fixed voting epochs — 90 seconds on every network at the time of
 * writing — counted from a fixed origin:
 *
 * <pre>
 * roundId = floor((timestamp - firstVotingRoundStartTs) / votingEpochDurationSeconds)
 * </pre>
 *
 * <p>Both constants are read from {@code FlareSystemsManager} rather than hardcoded, then cached:
 * they are genuinely immutable for a network, but they differ between networks and guessing them
 * silently shifts every round id.
 *
 * <p>Verified on Coston2: origin 1658430000, duration 90s. Computing the round from the head block
 * timestamp gives the same id the chain reports through two independent getters.
 */
public final class VotingRounds {

    private final FlareClient client;

    private volatile Instant firstRoundStart;
    private volatile Duration epochDuration;

    VotingRounds(FlareClient client) {
        this.client = client;
    }

    /** When round zero began on this network. */
    public Instant firstRoundStart() {
        loadConstants();
        return firstRoundStart;
    }

    /** How long one voting round lasts. */
    public Duration epochDuration() {
        loadConstants();
        return epochDuration;
    }

    /**
     * The round covering a given instant.
     *
     * @throws Flare4jException if the instant predates round zero
     */
    public long roundIdAt(Instant instant) {
        if (instant == null) {
            throw new Flare4jException("instant must not be null");
        }
        loadConstants();
        long elapsed = instant.getEpochSecond() - firstRoundStart.getEpochSecond();
        if (elapsed < 0) {
            throw new Flare4jException("Instant " + instant + " predates the first voting round, which began at "
                    + firstRoundStart + " on " + client.network());
        }
        return elapsed / epochDuration.toSeconds();
    }

    /**
     * The round in progress right now, according to the chain's own clock.
     *
     * <p>Derived from the head block timestamp rather than the local clock: a machine whose clock
     * drifts would otherwise compute a round the chain disagrees with.
     */
    public long currentRoundId() {
        return roundIdAt(headBlockTime());
    }

    /** When a round opened. */
    public Instant startOf(long roundId) {
        requireNonNegative(roundId);
        loadConstants();
        return firstRoundStart.plusSeconds(roundId * epochDuration.toSeconds());
    }

    /** When a round closed, exclusive — this is the start of the next one. */
    public Instant endOf(long roundId) {
        return startOf(roundId + 1);
    }

    /** Timestamp of the head block, which is the chain's notion of now. */
    public Instant headBlockTime() {
        try {
            return Instant.ofEpochSecond(client.web3j()
                    .ethGetBlockByNumber(DefaultBlockParameterName.LATEST, false)
                    .send()
                    .getBlock()
                    .getTimestamp()
                    .longValueExact());
        } catch (IOException | ClientConnectionException e) {
            throw new RpcException("Failed to read the head block from " + client.network(), e);
        }
    }

    private static void requireNonNegative(long roundId) {
        if (roundId < 0) {
            throw new Flare4jException("roundId must not be negative, got " + roundId);
        }
    }

    private void loadConstants() {
        if (firstRoundStart != null && epochDuration != null) {
            return;
        }
        synchronized (this) {
            if (firstRoundStart != null && epochDuration != null) {
                return;
            }
            String manager = client.registry().addressOf("FlareSystemsManager");
            long origin = readUint64(manager, "firstVotingRoundStartTs");
            long seconds = readUint64(manager, "votingEpochDurationSeconds");
            if (seconds <= 0) {
                throw new RpcException("FlareSystemsManager reported a voting epoch duration of " + seconds
                        + " seconds, which cannot be right");
            }
            firstRoundStart = Instant.ofEpochSecond(origin);
            epochDuration = Duration.ofSeconds(seconds);
        }
    }

    private long readUint64(String to, String method) {
        Function fn = new Function(method, List.of(), List.of(new TypeReference<Uint64>() {}));
        EthCall response;
        try {
            response = client.web3j()
                    .ethCall(
                            Transaction.createEthCallTransaction(null, to, FunctionEncoder.encode(fn)),
                            DefaultBlockParameterName.LATEST)
                    .send();
        } catch (IOException | ClientConnectionException e) {
            throw new RpcException("FlareSystemsManager." + method + " failed on " + client.network(), e);
        }
        if (response.hasError()) {
            throw new RpcException("FlareSystemsManager." + method + " was rejected: "
                    + response.getError().getMessage());
        }
        List<Type> out = FunctionReturnDecoder.decode(response.getValue(), fn.getOutputParameters());
        if (out.isEmpty()) {
            throw new RpcException("Could not decode FlareSystemsManager." + method);
        }
        return ((Uint64) out.get(0)).getValue().longValueExact();
    }
}
