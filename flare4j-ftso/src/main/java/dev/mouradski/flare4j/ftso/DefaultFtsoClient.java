package dev.mouradski.flare4j.ftso;

import java.io.IOException;
import java.math.BigInteger;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.web3j.abi.FunctionEncoder;
import org.web3j.abi.FunctionReturnDecoder;
import org.web3j.abi.TypeReference;
import org.web3j.abi.datatypes.Bool;
import org.web3j.abi.datatypes.DynamicArray;
import org.web3j.abi.datatypes.DynamicStruct;
import org.web3j.abi.datatypes.Function;
import org.web3j.abi.datatypes.StaticStruct;
import org.web3j.abi.datatypes.Type;
import org.web3j.abi.datatypes.generated.Bytes21;
import org.web3j.abi.datatypes.generated.Bytes32;
import org.web3j.abi.datatypes.generated.Int32;
import org.web3j.abi.datatypes.generated.Int8;
import org.web3j.abi.datatypes.generated.Uint16;
import org.web3j.abi.datatypes.generated.Uint256;
import org.web3j.abi.datatypes.generated.Uint32;
import org.web3j.abi.datatypes.generated.Uint64;
import org.web3j.protocol.core.DefaultBlockParameterName;
import org.web3j.protocol.core.Response;
import org.web3j.protocol.core.methods.request.Transaction;
import org.web3j.protocol.core.methods.response.EthCall;
import org.web3j.protocol.exceptions.ClientConnectionException;

import dev.mouradski.flare4j.core.ContractCallException;
import dev.mouradski.flare4j.core.Flare4jException;
import dev.mouradski.flare4j.core.FlareClient;
import dev.mouradski.flare4j.core.FlareProtocol;
import dev.mouradski.flare4j.core.MerkleVerifier;
import dev.mouradski.flare4j.core.RevertDecoder;
import dev.mouradski.flare4j.core.RpcException;

/**
 * Reads FTSO block-latency feeds over {@code eth_call}.
 *
 * <pre>{@code
 * try (FlareClient flare = FlareClient.of(Network.COSTON2)) {
 *     FtsoClient ftso = DefaultFtsoClient.of(flare);
 *     BigDecimal price = ftso.getFeedById(WellKnownFeeds.FLR_USD).asBigDecimal();
 * }
 * }</pre>
 *
 * <h2>Why this is hand-written rather than generated</h2>
 *
 * <p>The FTSO read methods are declared {@code payable} in the ABI, so a code generator emits them
 * as transaction-sending calls returning a {@code TransactionReceipt}. Signing a transaction and
 * paying gas to read a price is not an acceptable public API, so the calls are built here and sent
 * through {@code eth_call} with no value attached. A {@code payable} method reads perfectly well
 * that way.
 *
 * <p>The fee is nevertheless enforced inside the EVM rather than at the RPC layer, so an
 * {@code eth_call} does execute the check. See {@link FeeRequiredException}.
 */
public final class DefaultFtsoClient implements FtsoClient {

    private static final String FEED_NOT_FOUND = "feed does not exist";
    private static final String CUSTOM_NOT_SUPPORTED = "custom feed id not supported";
    private static final String TOO_LOW_FEE = "too low fee";

    private final FlareClient client;

    private DefaultFtsoClient(FlareClient client) {
        this.client = client;
    }

    public static FtsoClient of(FlareClient client) {
        if (client == null) {
            throw new Flare4jException("client must not be null");
        }
        return new DefaultFtsoClient(client);
    }

    @Override
    public FeedValue getFeedById(FeedId feedId) {
        requireReadable(feedId);
        Function fn = singleFeedFunction(feedId);
        List<Type> out = call(fn, feedId);
        return toFeedValue(feedId, out.get(0), out.get(1), out.get(2));
    }

    private static Function singleFeedFunction(FeedId feedId) {
        return new Function(
                "getFeedById",
                List.of(new Bytes21(feedId.toBytes())),
                List.of(new TypeReference<Uint256>() {}, new TypeReference<Int8>() {}, new TypeReference<Uint64>() {}));
    }

    /**
     * Decodes the three-word answer of {@code getFeedById}.
     *
     * <p>Package-private so it can be exercised on synthetic payloads without a network: the signed
     * decoding of {@code decimals} is the kind of thing that only misbehaves on values no live feed
     * currently produces.
     */
    static FeedValue decodeSingleFeed(FeedId feedId, String returnData) {
        Function fn = singleFeedFunction(feedId);
        List<Type> out = FunctionReturnDecoder.decode(returnData, fn.getOutputParameters());
        if (out.size() != 3) {
            throw new RpcException("Expected three words from getFeedById, decoded " + out.size());
        }
        return toFeedValue(feedId, out.get(0), out.get(1), out.get(2));
    }

    @Override
    public List<FeedValue> getFeedsById(List<FeedId> feedIds) {
        if (feedIds == null || feedIds.isEmpty()) {
            return List.of();
        }
        feedIds.forEach(DefaultFtsoClient::requireReadable);

        Function fn = new Function(
                "getFeedsById",
                List.of(new DynamicArray<>(
                        Bytes21.class,
                        feedIds.stream().map(id -> new Bytes21(id.toBytes())).toList())),
                List.of(
                        new TypeReference<DynamicArray<Uint256>>() {},
                        new TypeReference<DynamicArray<Int8>>() {},
                        new TypeReference<Uint64>() {}));

        // The whole call reverts if any single id is unreadable, so there is no partial result to
        // salvage and no per-element error to report.
        List<Type> out = call(fn, feedIds.size() == 1 ? feedIds.get(0) : null);

        @SuppressWarnings("unchecked")
        List<Uint256> values = ((DynamicArray<Uint256>) out.get(0)).getValue();
        @SuppressWarnings("unchecked")
        List<Int8> decimals = ((DynamicArray<Int8>) out.get(1)).getValue();
        Type timestamp = out.get(2);

        if (values.size() != feedIds.size() || decimals.size() != feedIds.size()) {
            throw new RpcException("FtsoV2 returned " + values.size() + " values and " + decimals.size()
                    + " decimals for " + feedIds.size() + " requested feeds");
        }

        List<FeedValue> result = new ArrayList<>(feedIds.size());
        for (int i = 0; i < feedIds.size(); i++) {
            result.add(toFeedValue(feedIds.get(i), values.get(i), decimals.get(i), timestamp));
        }
        return result;
    }

    @Override
    public List<FeedId> supportedFeeds() {
        Function fn =
                new Function("getSupportedFeedIds", List.of(), List.of(new TypeReference<DynamicArray<Bytes21>>() {}));

        List<Type> out = call(fn, null);
        @SuppressWarnings("unchecked")
        List<Bytes21> ids = ((DynamicArray<Bytes21>) out.get(0)).getValue();
        return ids.stream().map(b -> FeedId.fromBytes(b.getValue())).toList();
    }

    @Override
    public boolean verifyAnchorFeed(AnchorFeedProof proof) {
        if (proof == null) {
            throw new Flare4jException("proof must not be null");
        }
        // Anchor feeds are anchored under the FTSO protocol id, not FDC's. Passing the wrong one
        // reads another protocol's root and every proof fails for no visible reason.
        Optional<byte[]> root = client.relay().merkleRoot(FlareProtocol.FTSO, proof.votingRoundId());
        if (root.isEmpty()) {
            return false;
        }
        return MerkleVerifier.verify(proof.data().leaf(), proof.merkleProof(), root.get());
    }

    @Override
    public boolean verifyAnchorFeedOnChain(AnchorFeedProof proof) {
        if (proof == null) {
            throw new Flare4jException("proof must not be null");
        }
        Function fn = verifyFeedDataFunction(proof);
        try {
            List<Type> out = call(fn, proof.data().feedId());
            return ((Bool) out.get(0)).getValue();
        } catch (ContractCallException e) {
            // This contract reverts on an invalid proof instead of returning false — the opposite
            // of FdcVerification. A rejection is an answer, not a failure, so it is translated
            // rather than propagated. Anything else still propagates.
            if (e.revertReason().filter(r -> r.contains("merkle proof invalid")).isPresent()) {
                return false;
            }
            throw e;
        }
    }

    /**
     * Builds the {@code verifyFeedData} call.
     *
     * <p>Package-private so a test can pin that the encoded selector is exactly the one present in
     * the deployed dispatcher. A selector is the hash of its signature, so a match proves every
     * field type and their order — and a single wrong type would change it.
     */
    static Function verifyFeedDataFunction(AnchorFeedProof proof) {
        AnchorFeedData d = proof.data();
        StaticStruct body = new StaticStruct(
                new Uint32(BigInteger.valueOf(d.votingRoundId())),
                new Bytes21(d.feedId().toBytes()),
                new Int32(BigInteger.valueOf(d.value())),
                new Uint16(BigInteger.valueOf(d.turnoutBips())),
                new Int8(BigInteger.valueOf(d.decimals())));

        DynamicStruct argument = new DynamicStruct(
                new DynamicArray<>(
                        Bytes32.class,
                        proof.merkleProof().stream().map(Bytes32::new).toList()),
                body);

        return new Function("verifyFeedData", List.of(argument), List.of(new TypeReference<Bool>() {}));
    }

    @Override
    public BigInteger calculateFee(FeedId feedId) {
        if (feedId == null) {
            throw new Flare4jException("feedId must not be null");
        }
        Function fn = new Function(
                "calculateFeeById", List.of(new Bytes21(feedId.toBytes())), List.of(new TypeReference<Uint256>() {}));

        List<Type> out = call(fn, feedId);
        return ((Uint256) out.get(0)).getValue();
    }

    // --- decoding ------------------------------------------------------------------------------

    /**
     * Builds a reading out of the three decoded words.
     *
     * <p>{@code decimals} is {@code int8} and therefore signed. Decoding it as unsigned is a latent
     * bug: a negative value arrives sign-extended and would read back as a huge positive number.
     */
    private static FeedValue toFeedValue(FeedId feedId, Type value, Type decimals, Type timestamp) {
        BigInteger raw = ((Uint256) value).getValue();
        int scale = ((Int8) decimals).getValue().intValueExact();
        long seconds = ((Uint64) timestamp).getValue().longValueExact();
        return new FeedValue(feedId, raw, scale, Instant.ofEpochSecond(seconds));
    }

    /** Package-private so the local rejection can be tested without a network. */
    static void requireReadable(FeedId feedId) {
        if (feedId == null) {
            throw new Flare4jException("feedId must not be null");
        }
        if (feedId.category() == FeedCategory.CUSTOM) {
            // Fail locally with a clear message rather than pay a round trip to be told
            // "custom feed id not supported".
            throw new UnsupportedFeedException("Feed " + feedId + " is a custom feed (category 0x21). "
                    + "FtsoV2 does not serve those; they are read through a separate custom feed "
                    + "contract, which flare4j does not support yet.");
        }
    }

    // --- transport -----------------------------------------------------------------------------

    private List<Type> call(Function fn, FeedId context) {
        String to = client.registry().ftsoV2();
        EthCall response;
        try {
            response = client.web3j()
                    .ethCall(
                            // from is null and no value is attached: this must stay a free read.
                            Transaction.createEthCallTransaction(null, to, FunctionEncoder.encode(fn)),
                            DefaultBlockParameterName.LATEST)
                    .send();
        } catch (IOException | ClientConnectionException e) {
            throw new RpcException("FtsoV2 call '" + fn.getName() + "' failed on " + client.network(), e);
        }

        if (response.hasError()) {
            throw mapRevert(fn.getName(), response.getError(), context);
        }
        if (response.isReverted()) {
            throw mapReason(fn.getName(), RevertDecoder.reasonOf(response.getValue()), context);
        }

        String value = response.getValue();
        if (value == null || value.equals("0x")) {
            throw new RpcException("FtsoV2 call '" + fn.getName() + "' returned no data");
        }
        return FunctionReturnDecoder.decode(value, fn.getOutputParameters());
    }

    private Flare4jException mapRevert(String method, Response.Error error, FeedId context) {
        // Nodes are inconsistent about where the reason lands: some put the ABI-encoded
        // Error(string) in `data`, others inline it in the message. Try both before giving up.
        Optional<String> reason = RevertDecoder.reasonOf(error.getData());
        if (reason.isEmpty()) {
            reason = reasonFromMessage(error.getMessage());
        }
        return mapReason(method, reason, context);
    }

    private Flare4jException mapReason(String method, Optional<String> reason, FeedId context) {
        String text = reason.orElse("");
        if (text.contains(FEED_NOT_FOUND) && context != null) {
            return new FeedNotFoundException(context);
        }
        if (text.contains(CUSTOM_NOT_SUPPORTED)) {
            return new UnsupportedFeedException("FtsoV2 rejected the feed id as a custom feed, which it "
                    + "does not serve: " + (context == null ? "batch call" : context.toString()));
        }
        if (text.contains(TOO_LOW_FEE) && context != null) {
            // Reading with no value attached hit a chargeable feed. Report what it would cost
            // rather than a bare revert; calculateFeeById is a free view call so this is cheap.
            return new FeeRequiredException(context, feeOrUnknown(context));
        }
        return new ContractCallException("FtsoV2 call '" + method + "' reverted", reason.orElse(null));
    }

    /**
     * Best-effort fee lookup for the error path. Never recurses into the fee branch, because
     * {@code calculateFeeById} is a free {@code view} call and cannot itself report "too low fee".
     */
    private BigInteger feeOrUnknown(FeedId feedId) {
        try {
            return calculateFee(feedId);
        } catch (RuntimeException e) {
            return BigInteger.valueOf(-1);
        }
    }

    private static Optional<String> reasonFromMessage(String message) {
        if (message == null) {
            return Optional.empty();
        }
        int marker = message.indexOf("execution reverted:");
        if (marker < 0) {
            return Optional.empty();
        }
        String tail = message.substring(marker + "execution reverted:".length()).trim();
        return tail.isEmpty() ? Optional.empty() : Optional.of(tail);
    }
}
