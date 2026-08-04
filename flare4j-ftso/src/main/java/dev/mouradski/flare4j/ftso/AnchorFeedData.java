package dev.mouradski.flare4j.ftso;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.HexFormat;
import java.util.List;

import org.web3j.abi.TypeEncoder;
import org.web3j.abi.datatypes.generated.Bytes21;
import org.web3j.abi.datatypes.generated.Int32;
import org.web3j.abi.datatypes.generated.Int8;
import org.web3j.abi.datatypes.generated.Uint16;
import org.web3j.abi.datatypes.generated.Uint32;
import org.web3j.crypto.Hash;
import org.web3j.utils.Numeric;

import dev.mouradski.flare4j.core.Amount;
import dev.mouradski.flare4j.core.Flare4jException;

/**
 * One anchor (Scaling) feed reading, as published for a voting round.
 *
 * <p>Anchor feeds are settled once per 90-second voting round and come with a Merkle proof, so a
 * value can be proven on chain rather than merely read. Block-latency feeds update every block but
 * prove nothing.
 *
 * <h2>The value type is not the same as a block-latency feed's</h2>
 *
 * <p>Here it is a signed {@code int32}; {@link FeedValue} carries an unsigned {@code uint256}. That
 * is a real divergence in the protocol, not an oversight in this SDK, and the two cannot share a
 * type. An anchor value is bounded by roughly ±2.1 billion before scaling.
 *
 * <p>The field order below is not guesswork: the selector of
 * {@code verifyFeedData((bytes32[],(uint32,bytes21,int32,uint16,int8)))} is present in the deployed
 * FtsoV2 dispatcher, and a selector is the hash of its signature — so the order and the types are
 * proven.
 *
 * @param votingRoundId the round this value was settled for
 * @param feedId which feed
 * @param value raw signed value, to be scaled by {@code decimals}
 * @param turnoutBips share of total vote power that participated, in basis points
 * @param decimals signed number of decimals, as for block-latency feeds
 */
public record AnchorFeedData(long votingRoundId, FeedId feedId, int value, int turnoutBips, int decimals) {

    /** 100% turnout, in basis points. */
    public static final int FULL_TURNOUT_BIPS = 10_000;

    public AnchorFeedData {
        if (votingRoundId < 0 || votingRoundId > 0xFFFFFFFFL) {
            throw new Flare4jException("votingRoundId is a uint32 on chain, got " + votingRoundId);
        }
        if (feedId == null) {
            throw new Flare4jException("feedId must not be null");
        }
        if (turnoutBips < 0 || turnoutBips > 0xFFFF) {
            throw new Flare4jException("turnoutBips is a uint16 on chain, got " + turnoutBips);
        }
        if (decimals < Byte.MIN_VALUE || decimals > Byte.MAX_VALUE) {
            throw new Flare4jException("decimals is an int8 on chain, got " + decimals);
        }
    }

    /** The value as an exact decimal number. Never a {@code double}. */
    public BigDecimal asBigDecimal() {
        return Amount.scaled(BigInteger.valueOf(value), decimals);
    }

    /** Turnout as a percentage, exact. */
    public BigDecimal turnoutPercent() {
        return BigDecimal.valueOf(turnoutBips).movePointLeft(2);
    }

    /**
     * The ABI encoding the Merkle leaf is computed over.
     *
     * <p>Every field is statically sized, so this is five 32-byte words with <em>no</em> leading
     * offset word — the same static-versus-dynamic distinction that decides FDC leaves.
     *
     * <p>Watch the alignment: {@code bytes21} is left-aligned and padded on the right, while every
     * numeric field is right-aligned. Hand-rolling this is how the leaf silently comes out wrong,
     * which is why the encoding goes through web3j rather than through string concatenation.
     */
    public byte[] abiEncoded() {
        String encoded = TypeEncoder.encode(new Uint32(BigInteger.valueOf(votingRoundId)))
                + TypeEncoder.encode(new Bytes21(feedId.toBytes()))
                + TypeEncoder.encode(new Int32(BigInteger.valueOf(value)))
                + TypeEncoder.encode(new Uint16(BigInteger.valueOf(turnoutBips)))
                + TypeEncoder.encode(new Int8(BigInteger.valueOf(decimals)));
        return Numeric.hexStringToByteArray(encoded);
    }

    /**
     * The Merkle leaf: a plain {@code keccak256} of the encoded struct.
     *
     * <p>Single hash, no domain prefix, no double hashing — the same convention as FDC.
     */
    public byte[] leaf() {
        return Hash.sha3(abiEncoded());
    }

    public String leafHex() {
        return "0x" + HexFormat.of().formatHex(leaf());
    }

    /** Convenience for building a proof around this reading. */
    public AnchorFeedProof withProof(List<byte[]> merkleProof) {
        return new AnchorFeedProof(this, merkleProof);
    }

    @Override
    public String toString() {
        return feedId + " = " + asBigDecimal().toPlainString() + " at round " + votingRoundId + " ("
                + turnoutPercent().stripTrailingZeros().toPlainString() + "% turnout)";
    }
}
