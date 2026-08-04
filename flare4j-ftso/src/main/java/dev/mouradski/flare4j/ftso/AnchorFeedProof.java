package dev.mouradski.flare4j.ftso;

import java.util.List;

import dev.mouradski.flare4j.core.Flare4jException;

/**
 * An anchor feed reading together with the Merkle proof that places it in its round's tree.
 *
 * <p>As with FDC, flare4j <strong>consumes</strong> a proof rather than fetching one: the Data
 * Availability Layer needs an API key, so the caller retrieves the proof themselves and hands over
 * the two parts.
 *
 * @param data the reading
 * @param merkleProof sibling hashes ordered leaf-to-root; empty for a single-leaf round
 */
public record AnchorFeedProof(AnchorFeedData data, List<byte[]> merkleProof) {

    public AnchorFeedProof {
        if (data == null) {
            throw new Flare4jException("data must not be null");
        }
        if (merkleProof == null) {
            throw new Flare4jException("merkleProof must not be null; use an empty list for a single-leaf round");
        }
        merkleProof = List.copyOf(merkleProof);
        for (byte[] sibling : merkleProof) {
            if (sibling == null || sibling.length != 32) {
                throw new Flare4jException("every proof element is exactly 32 bytes");
            }
        }
    }

    public long votingRoundId() {
        return data.votingRoundId();
    }

    @Override
    public String toString() {
        return data + " with a proof of " + merkleProof.size() + " sibling(s)";
    }
}
