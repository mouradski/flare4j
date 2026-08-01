package dev.mouradski.flare4j.ftso;

/**
 * Convenience constants for feeds you are likely to want.
 *
 * <p>This is <em>not</em> a catalogue. The set of live feeds is decided on chain and changes; read
 * it with {@code FtsoClient.supportedFeeds()} rather than assuming this list is complete. On
 * Coston2 at the time of writing there were 63 live block-latency feeds, all in the
 * {@link FeedCategory#CRYPTO} category.
 */
public final class WellKnownFeeds {

    public static final FeedId FLR_USD = FeedId.of(FeedCategory.CRYPTO, "FLR/USD");
    public static final FeedId SGB_USD = FeedId.of(FeedCategory.CRYPTO, "SGB/USD");
    public static final FeedId BTC_USD = FeedId.of(FeedCategory.CRYPTO, "BTC/USD");
    public static final FeedId ETH_USD = FeedId.of(FeedCategory.CRYPTO, "ETH/USD");
    public static final FeedId XRP_USD = FeedId.of(FeedCategory.CRYPTO, "XRP/USD");
    public static final FeedId USDC_USD = FeedId.of(FeedCategory.CRYPTO, "USDC/USD");
    public static final FeedId USDT_USD = FeedId.of(FeedCategory.CRYPTO, "USDT/USD");

    private WellKnownFeeds() {}
}
