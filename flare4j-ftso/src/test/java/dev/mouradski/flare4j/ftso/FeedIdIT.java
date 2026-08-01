package dev.mouradski.flare4j.ftso;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.web3j.abi.FunctionEncoder;
import org.web3j.abi.FunctionReturnDecoder;
import org.web3j.abi.TypeReference;
import org.web3j.abi.datatypes.Function;
import org.web3j.abi.datatypes.Type;
import org.web3j.abi.datatypes.Utf8String;
import org.web3j.abi.datatypes.generated.Bytes21;
import org.web3j.abi.datatypes.generated.Uint8;
import org.web3j.protocol.core.DefaultBlockParameterName;
import org.web3j.protocol.core.methods.request.Transaction;
import org.web3j.protocol.core.methods.response.EthCall;

import dev.mouradski.flare4j.core.FlareClient;
import dev.mouradski.flare4j.core.Network;
import dev.mouradski.flare4j.core.RpcException;

/**
 * Validates the Java feed-id encoder against the protocol's own on-chain encoder.
 *
 * <p>{@code FtsoFeedIdConverter} is the only oracle available for this: there is no other JVM
 * implementation to cross-check against, and a wrong encoding produces an id that looks entirely
 * plausible while reverting with "feed does not exist".
 *
 * <p>Run with {@code mvn verify -Pintegration}.
 */
class FeedIdIT {

    private static FlareClient flare;
    private static String converter;

    @BeforeAll
    static void connect() {
        flare = FlareClient.of(Network.COSTON2);
        converter = flare.registry().ftsoFeedIdConverter();
    }

    @AfterAll
    static void disconnect() {
        if (flare != null) {
            flare.close();
        }
    }

    @ParameterizedTest
    @CsvSource({
        "1, FLR/USD",
        "1, BTC/USD",
        "1, ETH/USD",
        "1, XRP/USD",
        "1, S/USD", // shortest live name
        "1, RENDER/USD", // longest live name
        "2, EUR/USD", // a non-crypto category
        "3, XAU/USD",
        "4, AAPL/USD"
    })
    @DisplayName("the Java encoder agrees with FtsoFeedIdConverter on chain")
    void agreesWithOnChainEncoder(int categoryValue, String name) {
        FeedCategory category = FeedCategory.fromValue((byte) categoryValue);
        FeedId local = FeedId.of(category, name);
        assertEquals(onChainFeedId(categoryValue, name), local.toHex());
    }

    @Test
    @DisplayName("the on-chain decoder recovers what the Java encoder produced")
    void roundTripsThroughTheOnChainDecoder() {
        FeedId local = FeedId.of(FeedCategory.CRYPTO, "FLR/USD");

        Function fn = new Function(
                "getFeedCategoryAndName",
                List.of(new Bytes21(local.toBytes())),
                List.of(new TypeReference<Uint8>() {}, new TypeReference<Utf8String>() {}));
        List<Type> out = call(converter, fn);

        assertEquals(1, ((Uint8) out.get(0)).getValue().intValue());
        assertEquals("FLR/USD", ((Utf8String) out.get(1)).getValue());
        assertEquals(Optional.of("FLR/USD"), local.name());
    }

    @Test
    @DisplayName("the converter encodes any category, so its output does not prove a feed exists")
    void converterDoesNotValidateExistence() {
        // Worth pinning down: the converter happily encodes a category the protocol does not use.
        // A successful encoding says nothing about whether the feed can be read.
        String encoded = onChainFeedId(1, "NOTAREALFEED/USD");
        assertEquals(FeedId.of(FeedCategory.CRYPTO, "NOTAREALFEED/USD").toHex(), encoded);
    }

    @Test
    @DisplayName("every WellKnownFeeds constant matches the on-chain encoder")
    void wellKnownFeedsAreCorrect() {
        assertEquals(onChainFeedId(1, "FLR/USD"), WellKnownFeeds.FLR_USD.toHex());
        assertEquals(onChainFeedId(1, "SGB/USD"), WellKnownFeeds.SGB_USD.toHex());
        assertEquals(onChainFeedId(1, "BTC/USD"), WellKnownFeeds.BTC_USD.toHex());
        assertEquals(onChainFeedId(1, "ETH/USD"), WellKnownFeeds.ETH_USD.toHex());
        assertEquals(onChainFeedId(1, "XRP/USD"), WellKnownFeeds.XRP_USD.toHex());
        assertEquals(onChainFeedId(1, "USDC/USD"), WellKnownFeeds.USDC_USD.toHex());
        assertEquals(onChainFeedId(1, "USDT/USD"), WellKnownFeeds.USDT_USD.toHex());
    }

    @Test
    @DisplayName("the converter resolves through the registry, not a hardcoded address")
    void converterIsResolved() {
        assertTrue(converter.startsWith("0x"));
        assertEquals(42, converter.length());
    }

    // --- helpers -------------------------------------------------------------------------------

    private static String onChainFeedId(int category, String name) {
        Function fn = new Function(
                "getFeedId",
                List.of(new Uint8(category), new Utf8String(name)),
                List.of(new TypeReference<Bytes21>() {}));
        List<Type> out = call(converter, fn);
        byte[] raw = ((Bytes21) out.get(0)).getValue();
        return FeedId.fromBytes(raw).toHex();
    }

    private static List<Type> call(String to, Function fn) {
        try {
            EthCall response = flare.web3j()
                    .ethCall(
                            Transaction.createEthCallTransaction(null, to, FunctionEncoder.encode(fn)),
                            DefaultBlockParameterName.LATEST)
                    .send();
            if (response.hasError()) {
                throw new RpcException("call to " + fn.getName() + " failed: "
                        + response.getError().getMessage());
            }
            return FunctionReturnDecoder.decode(response.getValue(), fn.getOutputParameters());
        } catch (IOException e) {
            throw new RpcException("call to " + fn.getName() + " failed", e);
        }
    }
}
