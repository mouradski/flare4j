package dev.mouradski.flare4j.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.web3j.crypto.Credentials;
import org.web3j.crypto.Hash;
import org.web3j.crypto.Keys;
import org.web3j.protocol.core.methods.response.TransactionReceipt;
import org.web3j.utils.Numeric;

/**
 * What {@link FlareTransactor#sendAndAwait} does once the transaction is already on the network.
 *
 * <p>Driven by a real JSON-RPC server running in-process, so web3j's own parsing and error handling
 * are exercised rather than stubbed. The node is made to misbehave in the specific way that used to
 * matter: it accepts the broadcast, then refuses to answer for the receipt.
 *
 * <p>The bug this pins down (FLARE-51) was not that the wait failed — it was the <em>type</em> it
 * failed with. {@link RpcException} marks an idempotent read worth retrying everywhere else in this
 * SDK; escaping from here, it invites a retry that broadcasts a second time.
 */
class TransactorPollingTest {

    private HttpServer server;
    private String rpcUrl;

    /** Set per test to decide how eth_getTransactionReceipt behaves. */
    private final AtomicInteger receiptFailuresLeft = new AtomicInteger();

    private final AtomicReference<String> receiptMode = new AtomicReference<>("fail");

    /** The raw transaction the node was actually handed, so its hash can be recomputed. */
    private final AtomicReference<String> broadcastRaw = new AtomicReference<>();

    /** Set to false to make eth_sendRawTransaction answer with neither an error nor a hash. */
    private final AtomicReference<Boolean> returnHashOnBroadcast = new AtomicReference<>(true);

    /** Set to make the node answer broadcasts with an HTTP status instead of JSON-RPC. */
    private final AtomicInteger broadcastHttpStatus = new AtomicInteger(200);

    @BeforeEach
    void startNode() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String method = between(body, "\"method\":\"", "\"");
            if ("eth_sendRawTransaction".equals(method) && broadcastHttpStatus.get() != 200) {
                broadcastRaw.set(between(body, "\"params\":[\"", "\""));
                byte[] page = "429 Too Many Requests".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(broadcastHttpStatus.get(), page.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(page);
                }
                return;
            }
            String id = between(body, "\"id\":", ",");
            String answer = answerFor(method, body, id == null ? "1" : id.trim());

            byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        rpcUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
    }

    @AfterEach
    void stopNode() {
        if (server != null) {
            server.stop(0);
        }
    }

    private String answerFor(String method, String body, String id) {
        return switch (method) {
            case "eth_chainId" -> result(id, "\"0x72\"");
            case "eth_getTransactionCount" -> result(id, "\"0x7\"");
            case "eth_estimateGas" -> result(id, "\"0x5208\"");
            case "eth_maxPriorityFeePerGas" -> result(id, "\"0x22ecb25c00\""); // 150 gwei
            case "eth_getBlockByNumber" -> result(id, "{\"number\":\"0x1\",\"baseFeePerGas\":\"0x746a528800\"}");
            case "eth_sendRawTransaction" -> {
                String raw = between(body, "\"params\":[\"", "\"");
                broadcastRaw.set(raw);
                yield returnHashOnBroadcast.get()
                        ? result(id, "\"" + Numeric.toHexString(Hash.sha3(Numeric.hexStringToByteArray(raw))) + "\"")
                        // Some gateways answer with neither an error nor a result.
                        : result(id, "null");
            }
            case "eth_getTransactionReceipt" -> {
                if (receiptFailuresLeft.getAndDecrement() > 0) {
                    yield "{\"jsonrpc\":\"2.0\",\"id\":" + id
                            + ",\"error\":{\"code\":-32005,\"message\":\"rate limit exceeded\"}}";
                }
                yield switch (receiptMode.get()) {
                    case "success" -> result(id, receiptJson("0x1"));
                    case "reverted" -> result(id, receiptJson("0x0"));
                    default -> result(id, "null"); // not mined yet
                };
            }
            default -> result(id, "null");
        };
    }

    private String receiptJson(String status) {
        String hash = Numeric.toHexString(Hash.sha3(Numeric.hexStringToByteArray(broadcastRaw.get())));
        return "{\"transactionHash\":\"" + hash + "\",\"transactionIndex\":\"0x0\",\"blockHash\":\"0x"
                + "1111111111111111111111111111111111111111111111111111111111111111\",\"blockNumber\":\"0x2\","
                + "\"cumulativeGasUsed\":\"0x5208\",\"gasUsed\":\"0x5208\",\"contractAddress\":null,\"logs\":[],"
                + "\"logsBloom\":\"0x0\",\"status\":\"" + status + "\"}";
    }

    private static String result(String id, String value) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":" + value + "}";
    }

    private static String between(String haystack, String prefix, String suffix) {
        int start = haystack.indexOf(prefix);
        if (start < 0) {
            return null;
        }
        start += prefix.length();
        int end = haystack.indexOf(suffix, start);
        return end < 0 ? null : haystack.substring(start, end);
    }

    private FlareTransactor transactor() {
        FlareClient client = FlareClient.of(Network.COSTON2, rpcUrl);
        Credentials credentials;
        try {
            credentials = Credentials.create(Keys.createEcKeyPair());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return FlareTransactor.using(
                client,
                CredentialsSigner.of(credentials),
                GasPolicy.of(300_000, BigInteger.valueOf(5_000_000_000_000L)));
    }

    private static UnsignedCall someTransfer() {
        return UnsignedCall.transfer("0x00000000000000000000000000000000deadbeef", BigInteger.ONE);
    }

    @Test
    @DisplayName("a node that cannot be read after broadcast never raises RpcException")
    void readFailuresNeverEscapeAsRetryable() {
        // The whole point. RpcException means "an idempotent read failed, retry it" in every other
        // corner of this SDK. Retrying here re-reads the nonce and sends the transaction again.
        receiptFailuresLeft.set(Integer.MAX_VALUE);

        Flare4jException thrown = assertThrows(
                Flare4jException.class, () -> transactor().sendAndAwait(someTransfer(), Duration.ofSeconds(3)));

        assertFalse(
                thrown instanceof RpcException,
                "a failure to read the receipt must not surface as the SDK's retryable read error");
        assertInstanceOf(BroadcastUncertainException.class, thrown);
    }

    @Test
    @DisplayName("the uncertainty carries the hash, and says the endpoint was the problem")
    void uncertaintyCarriesTheHashAndTheReason() {
        receiptFailuresLeft.set(Integer.MAX_VALUE);

        BroadcastUncertainException thrown = assertThrows(
                BroadcastUncertainException.class,
                () -> transactor().sendAndAwait(someTransfer(), Duration.ofSeconds(3)));

        assertEquals(
                Numeric.toHexString(Hash.sha3(Numeric.hexStringToByteArray(broadcastRaw.get()))),
                thrown.transactionHash(),
                "the hash to poll must be the hash of the bytes that were actually broadcast");
        assertTrue(
                thrown.getMessage().contains("rate limit exceeded"),
                "a broken endpoint should not read as a merely slow transaction");
        assertTrue(thrown.getMessage().contains("Do NOT resend"));
    }

    @Test
    @DisplayName("a transient read failure is absorbed rather than answered")
    void transientFailureDoesNotEndTheWait() {
        // A 502 or a rate limit says nothing about what the network did with the transaction.
        // Treating it as an outcome turns a hiccup into a lost receipt.
        receiptFailuresLeft.set(2);
        receiptMode.set("success");

        TransactionReceipt receipt = transactor().sendAndAwait(someTransfer(), Duration.ofSeconds(30));

        assertEquals("0x1", receipt.getStatus());
    }

    @Test
    @DisplayName("a mined revert is still reported as a failure, not as uncertainty")
    void revertIsNotUncertain() {
        // The counterpart: once the outcome IS known, it must be stated. Reverted means the fee is
        // spent and the call did nothing — resending would only do it again.
        receiptFailuresLeft.set(0);
        receiptMode.set("reverted");

        assertThrows(
                ContractCallException.class, () -> transactor().sendAndAwait(someTransfer(), Duration.ofSeconds(30)));
    }

    @Test
    @DisplayName("the locally computed hash matches the bytes handed to the node")
    void locallyComputedHashMatchesTheBroadcastBytes() {
        // BroadcastUncertainException promises "the same hash the network will index the transaction
        // under", computed without the node's help. The whole recovery procedure — poll, do not
        // resend — rests on it. Confirmed against a real mined transaction on Coston2
        // (0x38ef3e01f56e418782eef7cc552a3cf34f9714594361d831df39e66805d7f317); pinned here so it
        // cannot drift.
        returnHashOnBroadcast.set(false);

        BroadcastUncertainException thrown = assertThrows(
                BroadcastUncertainException.class, () -> transactor().send(someTransfer()));

        byte[] raw = Numeric.hexStringToByteArray(broadcastRaw.get());
        assertEquals((byte) 0x02, raw[0], "an EIP-1559 transaction is hashed with its type byte included");
        assertEquals(Numeric.toHexString(Hash.sha3(raw)), thrown.transactionHash());
    }

    @Test
    @DisplayName("an HTTP error on the broadcast still says do not resend")
    void httpErrorOnBroadcastIsStillUncertain() {
        // web3j signals a non-200 from the node with ClientConnectionException, which extends
        // RuntimeException and is NOT an IOException. Catching only IOException here let a gateway
        // 429 or 502 escape raw — with no hash and no warning — while the bytes had already gone
        // out. A 502 from a load balancer is a far more ordinary failure than a socket timeout.
        broadcastHttpStatus.set(429);

        BroadcastUncertainException thrown = assertThrows(
                BroadcastUncertainException.class, () -> transactor().send(someTransfer()));

        assertEquals(
                Numeric.toHexString(Hash.sha3(Numeric.hexStringToByteArray(broadcastRaw.get()))),
                thrown.transactionHash(),
                "the hash to poll must survive an HTTP-level failure");
        assertTrue(thrown.getMessage().contains("Do NOT resend"));
    }
}
