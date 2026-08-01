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
     * @param feedId the feed identifier, as a 21-byte hex string
     */
    FeedValue getFeedById(String feedId);

    /**
     * Reads several feeds in one call. Cheaper than looping over {@link #getFeedById(String)}.
     *
     * @return values in the same order as the requested ids
     */
    List<FeedValue> getFeedsById(List<String> feedIds);
}
