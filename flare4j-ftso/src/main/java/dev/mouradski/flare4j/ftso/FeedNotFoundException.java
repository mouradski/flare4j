package dev.mouradski.flare4j.ftso;

import dev.mouradski.flare4j.core.Flare4jException;

/**
 * FtsoV2 does not serve this feed on the connected network.
 *
 * <p>Note the contrast with the contract registry, which answers an unknown name with the zero
 * address and no revert. FtsoV2 does the opposite: it always reverts, with a decodable
 * {@code feed does not exist}, and never returns zeros.
 */
public class FeedNotFoundException extends Flare4jException {

    private final FeedId feedId;

    public FeedNotFoundException(FeedId feedId) {
        super("Feed " + feedId + " does not exist on this network. The set of live feeds is decided "
                + "on chain and differs between networks — read FtsoClient.supportedFeeds() rather "
                + "than assuming a feed is available.");
        this.feedId = feedId;
    }

    public FeedId feedId() {
        return feedId;
    }
}
