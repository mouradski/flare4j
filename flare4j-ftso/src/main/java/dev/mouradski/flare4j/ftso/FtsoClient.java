package dev.mouradski.flare4j.ftso;

import java.util.List;

/**
 * Reads price feeds from the Flare Time Series Oracle.
 *
 * <p>Two feed families exist. Block-latency feeds update every block (~1.8s) and are the ones you
 * want for a plain price read. Anchor (Scaling) feeds are published once per 90s voting epoch and
 * come with a Merkle proof, for when the value has to be provable on chain.
 *
 * <p>Implementation lands in issue FLARE-15 (block-latency) and FLARE-17 (anchor feeds).
 */
public interface FtsoClient {

    /**
     * Reads a single feed.
     *
     * @throws UnsupportedFeedException if the feed is a custom one, which FtsoV2 does not serve
     */
    FeedValue getFeedById(FeedId feedId);

    /**
     * Reads several feeds in one call.
     *
     * <p><b>All or nothing.</b> Unlike the contract registry, which degrades per element, FtsoV2
     * reverts the entire call if any single id is unreadable, wherever it sits in the list. One
     * typo loses every result, so validate before batching.
     *
     * @return values in the same order as the requested ids
     */
    List<FeedValue> getFeedsById(List<FeedId> feedIds);

    /** Every feed the connected network currently serves. */
    List<FeedId> supportedFeeds();
}
