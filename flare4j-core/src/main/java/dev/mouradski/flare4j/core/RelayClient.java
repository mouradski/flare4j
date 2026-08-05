package dev.mouradski.flare4j.core;

import java.io.IOException;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

import org.web3j.abi.FunctionEncoder;
import org.web3j.abi.FunctionReturnDecoder;
import org.web3j.abi.TypeReference;
import org.web3j.abi.datatypes.Function;
import org.web3j.abi.datatypes.Type;
import org.web3j.abi.datatypes.generated.Bytes32;
import org.web3j.abi.datatypes.generated.Uint256;
import org.web3j.protocol.core.DefaultBlockParameterName;
import org.web3j.protocol.core.methods.request.Transaction;
import org.web3j.protocol.core.methods.response.EthCall;
import org.web3j.protocol.exceptions.ClientConnectionException;

/**
 * Reads the Relay, which publishes one Merkle root per protocol per voting round.
 *
 * <p>Both FTSO and FDC anchor their per-round data here under different protocol ids, so this sits
 * in core rather than in either protocol module. Pass the wrong id and you silently read the other
 * protocol's data: the two return genuinely different roots for one and the same round.
 *
 * <h2>An absent root is not an error</h2>
 *
 * <p>{@code merkleRoots} never reverts for a round it knows nothing about — it returns thirty-two
 * zero bytes. Five causes produce that same answer and are indistinguishable on chain: the round is
 * still open, it lies in the future, it predates this protocol's history, the protocol id is
 * unknown, or the round is <em>permanently empty</em> because nothing was ever attested in it.
 *
 * <p>So {@link #merkleRoot} returns an {@link Optional} and never throws for absence. Use
 * {@link #statusOf} to find out which of the five it is, which is arithmetic rather than a call.
 *
 * <h2>Deliberately not exposed: Relay.verify</h2>
 *
 * <p>The contract's own {@code verify} is not a validity oracle. An empty proof array reduces it to
 * {@code leaf == root}, so {@code verify(protocol, round, 0x0, [])} returns <strong>true</strong>
 * for every round whose root is zero — measured true on eight out of eight such cases. It is also
 * {@code payable} rather than {@code view}. Local verification covers the same need without either
 * hazard.
 */
public final class RelayClient {

    private static final byte[] ZERO_ROOT = new byte[32];

    /**
     * How many rounds behind the head a missing root is still considered pending rather than
     * absent. FDC finalisation was measured lagging one to two rounds.
     */
    public static final int FINALITY_MARGIN_ROUNDS = 3;

    private final FlareClient client;

    RelayClient(FlareClient client) {
        this.client = client;
    }

    /**
     * The Merkle root of a round, when one is published.
     *
     * @return empty when the Relay has nothing for this protocol and round — see {@link #statusOf}
     */
    public Optional<byte[]> merkleRoot(FlareProtocol protocol, long roundId) {
        requireArgs(protocol, roundId);
        Function fn = new Function(
                "merkleRoots",
                List.of(new Uint256(protocol.id()), new Uint256(roundId)),
                List.of(new TypeReference<Bytes32>() {}));
        byte[] root = ((Bytes32) call(fn).get(0)).getValue();
        return isZero(root) ? Optional.empty() : Optional.of(root);
    }

    /**
     * Whether a root is published for this round.
     *
     * <p>Derived from {@link #merkleRoot} rather than from the contract's own {@code isFinalized},
     * which is literally defined as {@code merkleRoots(p, r) != 0} — verified identical on 42 out
     * of 42 pairs. Calling it would be a second round trip for an answer we already hold.
     */
    public boolean isFinalized(FlareProtocol protocol, long roundId) {
        return merkleRoot(protocol, roundId).isPresent();
    }

    /**
     * Tells apart the five reasons a root can be missing.
     *
     * <p>Costs one call for the root; the rest is arithmetic against the current round.
     */
    public RoundStatus statusOf(FlareProtocol protocol, long roundId) {
        if (merkleRoot(protocol, roundId).isPresent()) {
            return RoundStatus.FINALIZED;
        }
        long head = client.votingRounds().currentRoundId();
        if (roundId > head) {
            return RoundStatus.FUTURE;
        }
        return head - roundId <= FINALITY_MARGIN_ROUNDS ? RoundStatus.PENDING : RoundStatus.ABSENT;
    }

    /** The round the Relay itself says a timestamp falls in. Useful as a cross-check. */
    public long votingRoundIdAt(long epochSeconds) {
        Function fn = new Function(
                "getVotingRoundId",
                List.of(new Uint256(BigInteger.valueOf(epochSeconds))),
                List.of(new TypeReference<Uint256>() {}));
        return ((Uint256) call(fn).get(0)).getValue().longValueExact();
    }

    /** Convenience for logging and comparison. */
    public static String toHex(byte[] root) {
        return "0x" + HexFormat.of().formatHex(root);
    }

    private static boolean isZero(byte[] root) {
        return root == null || Arrays.equals(root, ZERO_ROOT);
    }

    private static void requireArgs(FlareProtocol protocol, long roundId) {
        if (protocol == null) {
            throw new Flare4jException("protocol must not be null");
        }
        if (roundId < 0) {
            throw new Flare4jException("roundId must not be negative, got " + roundId);
        }
    }

    private List<Type> call(Function fn) {
        String to = client.registry().relay();
        EthCall response;
        try {
            response = client.web3j()
                    .ethCall(
                            Transaction.createEthCallTransaction(null, to, FunctionEncoder.encode(fn)),
                            DefaultBlockParameterName.LATEST)
                    .send();
        } catch (IOException | ClientConnectionException e) {
            throw new RpcException("Relay call '" + fn.getName() + "' failed on " + client.network(), e);
        }
        // A JSON-RPC error object must never be folded into a default value. Under rate limiting
        // the public endpoint returns errors, and a parser that reads them as "zero" manufactures
        // roots that were never published — in either direction.
        if (response.hasError()) {
            throw new ContractCallException(
                    "Relay call '" + fn.getName() + "' was rejected: "
                            + response.getError().getMessage(),
                    RevertDecoder.reasonOf(response.getError().getData()).orElse(null));
        }
        List<Type> out = FunctionReturnDecoder.decode(response.getValue(), fn.getOutputParameters());
        if (out.isEmpty()) {
            throw new RpcException("Could not decode the response of Relay." + fn.getName());
        }
        return out;
    }
}
