package dev.mouradski.flare4j.core;

import java.io.IOException;
import java.math.BigInteger;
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

/**
 * Reads the Relay, which publishes one Merkle root per protocol per voting round.
 *
 * <p>Both FTSO and FDC anchor their per-round data here, under different protocol ids, so this sits
 * in core rather than in either protocol module.
 *
 * <h2>The trap</h2>
 *
 * <p>{@code merkleRoots} does not revert for a round it knows nothing about. A round still open,
 * a round in the future, an unknown protocol id — all return thirty-two zero bytes without error.
 * Verifying a proof against a zero root would accept anything, so {@link #merkleRoot} raises and
 * only {@link #findMerkleRoot} hands back the absence.
 *
 * <p>Verified on Coston2: the method really is {@code merkleRoots(uint256,uint256)};
 * {@code merkleRoot} and {@code getMerkleRoot} do not exist and revert. FDC (200) and FTSO (100)
 * return genuinely different roots for one and the same round.
 */
public final class RelayClient {

    private static final byte[] ZERO_ROOT = new byte[32];

    private final FlareClient client;

    RelayClient(FlareClient client) {
        this.client = client;
    }

    /**
     * Whether a round has been finalised for a protocol.
     *
     * <p>Finalisation is what makes a Merkle root trustworthy. A round that is still open reads as
     * false.
     */
    public boolean isFinalized(FlareProtocol protocol, long roundId) {
        requireArgs(protocol, roundId);
        Function fn = new Function(
                "isFinalized",
                List.of(new Uint256(protocol.id()), new Uint256(roundId)),
                List.of(new TypeReference<org.web3j.abi.datatypes.Bool>() {}));
        List<Type> out = call(fn);
        return ((org.web3j.abi.datatypes.Bool) out.get(0)).getValue();
    }

    /**
     * The Merkle root of a round, when one is published.
     *
     * @return empty when the Relay has nothing for this protocol and round
     */
    public Optional<byte[]> findMerkleRoot(FlareProtocol protocol, long roundId) {
        requireArgs(protocol, roundId);
        Function fn = new Function(
                "merkleRoots",
                List.of(new Uint256(protocol.id()), new Uint256(roundId)),
                List.of(new TypeReference<Bytes32>() {}));
        List<Type> out = call(fn);
        byte[] root = ((Bytes32) out.get(0)).getValue();
        return isZero(root) ? Optional.empty() : Optional.of(root);
    }

    /**
     * The Merkle root of a round.
     *
     * @throws RoundNotFinalizedException when no root is published, rather than returning zeros
     */
    public byte[] merkleRoot(FlareProtocol protocol, long roundId) {
        return findMerkleRoot(protocol, roundId).orElseThrow(() -> new RoundNotFinalizedException(protocol, roundId));
    }

    /** The round the Relay itself says a timestamp falls in. Useful as a cross-check. */
    public long votingRoundIdAt(long epochSeconds) {
        Function fn = new Function(
                "getVotingRoundId",
                List.of(new Uint256(BigInteger.valueOf(epochSeconds))),
                List.of(new TypeReference<Uint256>() {}));
        List<Type> out = call(fn);
        return ((Uint256) out.get(0)).getValue().longValueExact();
    }

    /** Convenience for logging and comparison. */
    public static String toHex(byte[] root) {
        return "0x" + HexFormat.of().formatHex(root);
    }

    private static boolean isZero(byte[] root) {
        return root == null || java.util.Arrays.equals(root, ZERO_ROOT);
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
        } catch (IOException e) {
            throw new RpcException("Relay call '" + fn.getName() + "' failed on " + client.network(), e);
        }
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
