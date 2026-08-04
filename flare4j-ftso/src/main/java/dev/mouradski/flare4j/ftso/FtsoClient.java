package dev.mouradski.flare4j.ftso;

import java.math.BigInteger;
import java.util.List;

/**
 * Reads price feeds from the Flare Time Series Oracle.
 *
 * <p>Two feed families exist. Block-latency feeds update every block (~1.8s) and are the ones you
 * want for a plain price read. Anchor (Scaling) feeds are published once per 90s voting epoch and
 * come with a Merkle proof, for when the value has to be provable on chain. This interface covers
 * block-latency feeds; anchor feeds land with issue FLARE-17.
 *
 * <p>Every method here is a read. Nothing is signed and no value is ever attached to a call.
 */
public interface FtsoClient {

    /**
     * Reads a single feed.
     *
     * @throws FeedNotFoundException if the network does not serve this feed
     * @throws UnsupportedFeedException if the feed is a custom one, which FtsoV2 does not serve
     * @throws FeeRequiredException if reading the feed would cost money
     */
    FeedValue getFeedById(FeedId feedId);

    /**
     * Reads several feeds in one call.
     *
     * <p><b>All or nothing.</b> Unlike the contract registry, which degrades per element, FtsoV2
     * reverts the entire call if any single id is unreadable, wherever it sits in the list. One bad
     * id loses every result, so validate before batching.
     *
     * <p>All values in the batch share one timestamp, which is the block time of the read rather
     * than a per-feed update time.
     *
     * @return values in the same order as the requested ids
     */
    List<FeedValue> getFeedsById(List<FeedId> feedIds);

    /**
     * Every feed the connected network currently serves.
     *
     * <p>Read this rather than assuming a feed exists: the catalogue differs between networks and
     * changes over time. Do not treat a position in this list as an on-chain feed index — the two
     * are not aligned.
     */
    List<FeedId> supportedFeeds();

    /**
     * Verifies an anchor feed reading against its round's published Merkle root, locally.
     *
     * <p>Costs one call to read the root and nothing else. Prefer this to the on-chain check: it is
     * free, exhaustively testable and reaches the same verdict, since both fold the same proof
     * against the same root.
     *
     * @return false if the round has no root, or the proof does not fold to it
     */
    boolean verifyAnchorFeed(AnchorFeedProof proof);

    /**
     * Asks FtsoV2 itself to verify an anchor reading.
     *
     * <p>Useful as a parity check against {@link #verifyAnchorFeed}; the two must always agree, and
     * a disagreement is a bug in this SDK.
     *
     * <p>Note the error model, which is the opposite of FDC's: this contract <em>reverts</em> with
     * {@code merkle proof invalid} rather than returning false. flare4j translates that into a
     * plain boolean so callers do not have to care which convention a given Flare contract chose.
     */
    boolean verifyAnchorFeedOnChain(AnchorFeedProof proof);

    /**
     * What reading this feed would cost, in wei.
     *
     * <p>Zero for every feed at the time of writing, on both Coston2 and Flare. It is not a
     * constant though: the protocol's default fee is one wei and cannot be set to zero, so a
     * category that is not explicitly configured would become chargeable.
     */
    BigInteger calculateFee(FeedId feedId);
}
