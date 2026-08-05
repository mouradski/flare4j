package dev.mouradski.flare4j.core;

import java.util.Arrays;

/**
 * The four Flare networks, with their canonical public endpoints.
 *
 * <p>Development path for dApps is {@link #COSTON2} then {@link #FLARE}. Protocol work goes
 * {@link #COSTON} then {@link #SONGBIRD} then {@link #COSTON2} then {@link #FLARE}.
 *
 * <p>Contract addresses are deliberately absent here: they are resolved at runtime through the
 * ContractRegistry, never hardcoded.
 */
public enum Network {

    /** Production network. */
    FLARE(
            14,
            "FLR",
            "https://flare-api.flare.network/ext/C/rpc",
            "wss://flare-api.flare.network/ext/C/ws",
            "https://flare-explorer.flare.network",
            "https://flr-data-availability.flare.network"),

    /** Canary network, used to trial protocol changes before Flare. */
    SONGBIRD(
            19,
            "SGB",
            "https://songbird-api.flare.network/ext/C/rpc",
            "wss://songbird-api.flare.network/ext/C/ws",
            "https://songbird-explorer.flare.network",
            "https://sgb-data-availability.flare.network"),

    /** dApp testnet. This is the one to develop against. */
    COSTON2(
            114,
            "C2FLR",
            "https://coston2-api.flare.network/ext/C/rpc",
            "wss://coston2-api.flare.network/ext/C/ws",
            "https://coston2-explorer.flare.network",
            "https://ctn2-data-availability.flare.network"),

    /** Protocol testnet for Songbird. */
    COSTON(
            16,
            "CFLR",
            "https://coston-api.flare.network/ext/C/rpc",
            "wss://coston-api.flare.network/ext/C/ws",
            "https://coston-explorer.flare.network",
            "https://ctn-data-availability.flare.network");

    private final long chainId;
    private final String nativeSymbol;
    private final String rpcUrl;
    private final String wsUrl;
    private final String explorerUrl;
    private final String dataAvailabilityUrl;

    Network(
            long chainId,
            String nativeSymbol,
            String rpcUrl,
            String wsUrl,
            String explorerUrl,
            String dataAvailabilityUrl) {
        this.chainId = chainId;
        this.nativeSymbol = nativeSymbol;
        this.rpcUrl = rpcUrl;
        this.wsUrl = wsUrl;
        this.explorerUrl = explorerUrl;
        this.dataAvailabilityUrl = dataAvailabilityUrl;
    }

    public long chainId() {
        return chainId;
    }

    /** Symbol of the native gas token: FLR, SGB, C2FLR or CFLR. Always 18 decimals. */
    public String nativeSymbol() {
        return nativeSymbol;
    }

    public String rpcUrl() {
        return rpcUrl;
    }

    public String wsUrl() {
        return wsUrl;
    }

    public String explorerUrl() {
        return explorerUrl;
    }

    /**
     * Base URL of the Data Availability Layer, which serves finalised attestation responses and
     * their Merkle proofs.
     *
     * <p>Open: a POST with no credentials is answered on all four networks. Do not confuse it with
     * the attestation <em>verifier</em> servers, which sit at the other end of the cycle, build the
     * request and its message integrity code, and do require an API key.
     */
    public String dataAvailabilityUrl() {
        return dataAvailabilityUrl;
    }

    /** True for the two testnets, which are the only networks safe to experiment on. */
    public boolean isTestnet() {
        return this == COSTON2 || this == COSTON;
    }

    /**
     * Resolves a network from its EVM chain id.
     *
     * @throws Flare4jException if the chain id belongs to no Flare network
     */
    public static Network fromChainId(long chainId) {
        return Arrays.stream(values())
                .filter(n -> n.chainId == chainId)
                .findFirst()
                .orElseThrow(() -> new Flare4jException("Chain id " + chainId + " is not a Flare network. Known ids: "
                        + Arrays.stream(values())
                                .map(n -> n.name() + "=" + n.chainId)
                                .reduce((a, b) -> a + ", " + b)
                                .orElse("")));
    }
}
