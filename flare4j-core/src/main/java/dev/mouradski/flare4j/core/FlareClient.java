package dev.mouradski.flare4j.core;

import java.io.IOException;
import java.math.BigInteger;
import java.time.Duration;

import org.web3j.protocol.Web3j;
import org.web3j.protocol.exceptions.ClientConnectionException;
import org.web3j.protocol.http.HttpService;

/**
 * Entry point of the SDK: holds the RPC connection to one Flare network.
 *
 * <pre>{@code
 * try (FlareClient flare = FlareClient.of(Network.COSTON2)) {
 *     flare.verifyChainId();
 *     System.out.println(flare.blockNumber());
 * }
 * }</pre>
 *
 * <p>This client itself only reads. Sending transactions goes through {@link FlareTransactor},
 * which needs a {@link FlareSigner} you supply — flare4j never holds a key.
 *
 * <p>Note that {@link #web3j()} hands back the underlying client, through which anything can be
 * broadcast. Reading a price and spending money are separated by convention here, not by a
 * barrier.
 */
public final class FlareClient implements AutoCloseable {

    private final Network network;
    private final Web3j web3j;
    private final ContractRegistry registry;
    private final VotingRounds votingRounds;
    private final RelayClient relay;

    private FlareClient(Network network, Web3j web3j, Duration registryCacheTtl) {
        this.network = network;
        this.web3j = web3j;
        this.registry = new ContractRegistry(this, registryCacheTtl);
        this.votingRounds = new VotingRounds(this);
        this.relay = new RelayClient(this);
    }

    /** Connects to a network using its canonical public RPC endpoint. */
    public static FlareClient of(Network network) {
        if (network == null) {
            throw new Flare4jException("network must not be null");
        }
        return of(network, network.rpcUrl());
    }

    /** Connects to a network through a custom RPC endpoint (private node, local fork, proxy). */
    public static FlareClient of(Network network, String rpcUrl) {
        return of(network, rpcUrl, ContractRegistry.DEFAULT_CACHE_TTL);
    }

    /**
     * Connects with an explicit lifetime for cached contract-address lookups.
     *
     * <p>Flare re-points contract names across protocol upgrades and does not publish how often, so
     * this is a policy decision rather than a value derived from the protocol. Shorten it if you
     * would rather pay an extra call than run against a stale address.
     */
    public static FlareClient of(Network network, String rpcUrl, Duration registryCacheTtl) {
        if (network == null) {
            throw new Flare4jException("network must not be null");
        }
        if (rpcUrl == null || rpcUrl.isBlank()) {
            throw new Flare4jException("rpcUrl must not be blank");
        }
        if (registryCacheTtl == null || registryCacheTtl.isNegative()) {
            throw new Flare4jException("registryCacheTtl must not be null or negative");
        }
        return new FlareClient(network, Web3j.build(new HttpService(rpcUrl)), registryCacheTtl);
    }

    public Network network() {
        return network;
    }

    /** The underlying Web3j instance, for calls the SDK does not wrap yet. */
    public Web3j web3j() {
        return web3j;
    }

    /**
     * Resolves contract addresses by name.
     *
     * <p>Every Flare contract other than the registry itself is looked up here at runtime. Nothing
     * is hardcoded, because the protocol re-points names across upgrades.
     */
    public ContractRegistry registry() {
        return registry;
    }

    /**
     * Converts between wall-clock time and voting round ids.
     *
     * <p>Shared by FTSO and FDC, which both key their per-round data by the same rounds.
     */
    public VotingRounds votingRounds() {
        return votingRounds;
    }

    /** Reads the per-round Merkle roots both FTSO and FDC anchor in the Relay. */
    public RelayClient relay() {
        return relay;
    }

    /** Chain id reported by the endpoint. */
    public long chainId() {
        try {
            return web3j.ethChainId().send().getChainId().longValueExact();
        } catch (IOException | ClientConnectionException e) {
            throw new Flare4jException("Failed to read chain id from " + network + " endpoint", e);
        }
    }

    public BigInteger blockNumber() {
        try {
            return web3j.ethBlockNumber().send().getBlockNumber();
        } catch (IOException | ClientConnectionException e) {
            throw new Flare4jException("Failed to read block number from " + network + " endpoint", e);
        }
    }

    /**
     * Checks that the endpoint really serves the network this client was built for.
     *
     * <p>Guards against a whole class of painful mistakes: pointing at a mainnet RPC while
     * believing you are on a testnet. Worth calling at application startup.
     *
     * @throws Flare4jException if the endpoint reports a different chain id
     */
    public void verifyChainId() {
        long actual = chainId();
        if (actual != network.chainId()) {
            throw new Flare4jException("Endpoint chain id mismatch: expected " + network.chainId()
                    + " (" + network + ") but endpoint reports " + actual
                    + ". Check the configured RPC URL.");
        }
    }

    @Override
    public void close() {
        web3j.shutdown();
    }
}
