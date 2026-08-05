package dev.mouradski.flare4j.core;

import java.io.IOException;
import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;

import org.web3j.crypto.Hash;
import org.web3j.crypto.RawTransaction;
import org.web3j.protocol.core.DefaultBlockParameterName;
import org.web3j.protocol.core.methods.request.Transaction;
import org.web3j.protocol.core.methods.response.EthSendTransaction;
import org.web3j.protocol.core.methods.response.TransactionReceipt;
import org.web3j.protocol.exceptions.ClientConnectionException;
import org.web3j.utils.Numeric;

/**
 * Sends transactions. The only type in flare4j whose purpose is to spend.
 *
 * <pre>{@code
 * // Coston2's base fee sits around 500 gwei and the tip around 150, so a ceiling has to clear
 * // 2 * base + tip. 5000 gwei leaves room for the network to move.
 * GasPolicy policy = GasPolicy.of(300_000, BigInteger.valueOf(5_000_000_000_000L));
 * FlareTransactor tx = FlareTransactor.using(flare, signer, policy);
 * TransactionReceipt receipt = tx.sendAndAwait(call, Duration.ofMinutes(2));
 * }</pre>
 *
 * <h2>What it guarantees</h2>
 *
 * <p>Construction verifies the endpoint's chain id against the configured network. Signing for one
 * Flare network and broadcasting to another is an expensive mistake, and the chain id is baked into
 * the signature.
 *
 * <p>Gas is estimated and checked against a {@link GasPolicy} the caller had to supply, before
 * anything is signed, so a rejection costs nothing.
 *
 * <p>Value only ever moves because an {@link UnsignedCall} carried it. Nothing here reads a value
 * from configuration or infers one.
 *
 * <h2>What it does not guarantee</h2>
 *
 * <p><b>It is not the only way to spend.</b> {@link FlareClient#web3j()} is public and hands back
 * the underlying client, through which anything can be broadcast. Concentrating spending here is a
 * convention that makes review easier, not a barrier — treat direct use of {@code web3j()} as the
 * thing to look for in a security review.
 *
 * <p><b>It is not safe to share across threads.</b> Two concurrent calls to {@link #send} read the
 * same pending nonce and one of them is rejected. {@code send} is synchronized so a single instance
 * serialises its own callers, but two instances for the same account, in one process or several,
 * will still collide. Sequence your sends if that matters.
 *
 * <p><b>{@link GasPolicy} bounds fees, not value.</b> It cannot stop a call that carries the whole
 * balance, because that is the caller's decision to make.
 */
public final class FlareTransactor {

    /** Headroom above the current base fee, which moves between blocks. The surplus is refunded. */
    private static final int BASE_FEE_MULTIPLIER = 2;

    /** Headroom above the gas estimate, which is computed against state that has since moved. */
    private static final int GAS_ESTIMATE_PERCENT_MARGIN = 25;

    private final FlareClient client;
    private final FlareSigner signer;
    private final GasPolicy gasPolicy;

    private FlareTransactor(FlareClient client, FlareSigner signer, GasPolicy gasPolicy) {
        this.client = client;
        this.signer = signer;
        this.gasPolicy = gasPolicy;
    }

    /**
     * Binds a signer to a client.
     *
     * @throws Flare4jException if the endpoint serves a different network than the client was
     *     configured for
     */
    public static FlareTransactor using(FlareClient client, FlareSigner signer, GasPolicy gasPolicy) {
        if (client == null || signer == null || gasPolicy == null) {
            throw new Flare4jException("client, signer and gasPolicy are all required");
        }
        // Blocking, not advisory. Everything below this line can cost money.
        client.verifyChainId();
        if (signer.address() == null || !signer.address().matches("0x[0-9a-fA-F]{40}")) {
            throw new Flare4jException("The signer reports an invalid address: " + signer.address());
        }
        return new FlareTransactor(client, signer, gasPolicy);
    }

    public String address() {
        return signer.address();
    }

    public GasPolicy gasPolicy() {
        return gasPolicy;
    }

    /**
     * Signs and broadcasts, returning the transaction hash without waiting.
     *
     * <p>A hash means the node accepted the transaction, not that it succeeded. Use
     * {@link #sendAndAwait} if the outcome matters.
     *
     * @throws BroadcastUncertainException if the bytes went out but no answer came back. That is not
     *     a failure, and resending would risk executing the call twice — poll the hash it carries.
     */
    public synchronized String send(UnsignedCall call) {
        if (call == null) {
            throw new Flare4jException("call must not be null");
        }
        long chainId = client.network().chainId();
        BigInteger nonce = nonce();
        BigInteger gasLimit = gasLimitWithinPolicy(call);
        BigInteger maxPriorityFee = maxPriorityFeePerGas();
        BigInteger maxFee = maxFeePerGasWithinPolicy(maxPriorityFee);

        RawTransaction transaction = RawTransaction.createTransaction(
                chainId, nonce, gasLimit, call.to(), call.valueWei(), call.dataHex(), maxPriorityFee, maxFee);

        byte[] signed = signer.sign(transaction, chainId);
        if (signed == null || signed.length == 0) {
            throw new Flare4jException("The signer returned no bytes for " + call);
        }

        // Computed before broadcasting, so it is known even if nothing comes back. This is what
        // turns a lost response from "resend and hope" into "poll and find out".
        String expectedHash = Numeric.toHexString(Hash.sha3(signed));

        EthSendTransaction response;
        try {
            response = client.web3j()
                    .ethSendRawTransaction(Numeric.toHexString(signed))
                    .send();
        } catch (IOException | ClientConnectionException e) {
            throw new BroadcastUncertainException(expectedHash, "the response was lost (" + e.getMessage() + ")", e);
        }

        if (response.hasError()) {
            return interpretBroadcastError(response.getError().getMessage(), expectedHash);
        }

        String hash = response.getTransactionHash();
        if (hash == null || hash.isBlank()) {
            // Some gateways answer with neither an error nor a result. The bytes still went out.
            throw new BroadcastUncertainException(expectedHash, "the node returned neither an error nor a hash", null);
        }
        return hash;
    }

    /**
     * Signs, broadcasts and waits for the receipt.
     *
     * <p>A receipt whose status is not {@code 0x1} means the transaction was mined and reverted: the
     * fee is spent and the effect did not happen.
     *
     * <p>Once the transaction is out, a failure to <em>read</em> the receipt is absorbed and polling
     * continues to the deadline. A rate limit or a gateway 502 says nothing about what the network
     * did, and reporting it as {@link RpcException} — which everywhere else in this SDK marks an
     * idempotent read worth retrying — would invite a retry that broadcasts a second time.
     *
     * @throws BroadcastUncertainException on timeout, including a timeout spent unable to reach the
     *     endpoint at all. The transaction may still be mined, so this is unknown rather than
     *     failed, and it carries the hash to poll. It is deliberately a distinct type from the
     *     refusals that never signed anything, so a blanket retry on {@link Flare4jException} cannot
     *     resend it.
     */
    public TransactionReceipt sendAndAwait(UnsignedCall call, Duration timeout) {
        if (timeout == null || timeout.isNegative() || timeout.isZero()) {
            throw new Flare4jException("timeout must be positive");
        }
        String hash = send(call);
        Instant deadline = Instant.now().plus(timeout);

        // Past this line the transaction is on the network, so a failure to *read* is not a reason
        // to stop and must never surface as RpcException — that is this SDK's signal for an
        // idempotent read worth retrying, and retrying here means broadcasting a second time.
        RpcException lastReadFailure = null;

        while (Instant.now().isBefore(deadline)) {
            Optional<TransactionReceipt> receipt;
            try {
                receipt = receiptOf(hash);
            } catch (RpcException e) {
                // A rate limit, a gateway 502, a reset. It says nothing about the transaction, so
                // keep asking until the deadline rather than turning a hiccup into an answer.
                lastReadFailure = e;
                sleep(Duration.ofSeconds(2));
                continue;
            }
            if (receipt.isPresent()) {
                TransactionReceipt r = receipt.get();
                if (!isSucceeded(r)) {
                    throw new ContractCallException("Transaction " + hash + " was mined but reverted; the fee is "
                            + "spent and the call had no effect");
                }
                return r;
            }
            sleep(Duration.ofSeconds(2));
        }

        // Distinguish a slow transaction from an endpoint that could not be asked. Both leave the
        // outcome unknown, but only one of them is worth pointing at.
        String detail = lastReadFailure == null
                ? "no receipt within " + timeout
                : "no receipt within " + timeout + ", and reading it kept failing (" + lastReadFailure.getMessage()
                        + "), so the endpoint may be the problem rather than the transaction";
        throw new BroadcastUncertainException(hash, detail, lastReadFailure);
    }

    /**
     * The receipt, if the transaction has been mined.
     *
     * <p>Empty means not mined yet, or unknown to this node. A node error is raised rather than
     * folded into empty: reading "rate limit exceeded" as "not mined" would turn a mined success
     * into a timeout.
     */
    public Optional<TransactionReceipt> receiptOf(String transactionHash) {
        try {
            var response =
                    client.web3j().ethGetTransactionReceipt(transactionHash).send();
            if (response.hasError()) {
                throw new RpcException("Reading the receipt of " + transactionHash + " was rejected: "
                        + response.getError().getMessage());
            }
            return response.getTransactionReceipt();
        } catch (IOException | ClientConnectionException e) {
            throw new RpcException("Reading the receipt of " + transactionHash + " failed", e);
        }
    }

    // --- broadcast error interpretation ---------------------------------------------------------

    /**
     * Some rejections mean the transaction is already on its way, not that it failed.
     *
     * <p>"already known" is the node saying it holds these exact bytes. "nonce too low" usually
     * means a transaction with that nonce is already mined. Reporting either as a failure invites a
     * resend, which is precisely the wrong move.
     */
    private String interpretBroadcastError(String message, String expectedHash) {
        String lower = message == null ? "" : message.toLowerCase(Locale.ROOT);
        if (lower.contains("already known") || lower.contains("already exists")) {
            // The node has it. That is success, arriving by an unusual route.
            return expectedHash;
        }
        if (lower.contains("nonce too low") || lower.contains("replacement transaction underpriced")) {
            throw new BroadcastUncertainException(
                    expectedHash,
                    "the node answered \"" + message + "\", which usually means a transaction with this "
                            + "nonce is already mined",
                    null);
        }
        throw new ContractCallException("The node rejected the transaction: " + message);
    }

    /**
     * Whether a receipt reports success.
     *
     * <p>Not {@code TransactionReceipt.isStatusOK()}, which answers true when the status field is
     * absent. An absent status is unknown, and reporting unknown as success is the wrong direction
     * for a value-moving call.
     */
    private static boolean isSucceeded(TransactionReceipt receipt) {
        String status = receipt.getStatus();
        if (status == null) {
            throw new ContractCallException("Transaction " + receipt.getTransactionHash() + " has a receipt with no "
                    + "status field, so whether it succeeded cannot be determined from it");
        }
        return "0x1".equals(status);
    }

    // --- fee and nonce mechanics ----------------------------------------------------------------

    private BigInteger nonce() {
        try {
            // Pending, so sends sequenced through this instance do not reuse a nonce. Concurrent
            // instances for the same account still can — see the class documentation.
            return client.web3j()
                    .ethGetTransactionCount(signer.address(), DefaultBlockParameterName.PENDING)
                    .send()
                    .getTransactionCount();
        } catch (IOException | ClientConnectionException e) {
            throw new RpcException("Reading the nonce of " + signer.address() + " failed", e);
        }
    }

    private BigInteger gasLimitWithinPolicy(UnsignedCall call) {
        BigInteger estimate = estimateGas(call);

        // The estimate is computed against head state; the transaction executes later, and a
        // storage slot that was warm can be cold by then. Running out of gas costs the whole limit
        // and achieves nothing, so pay for headroom the same way the fee does.
        BigInteger withMargin = estimate.multiply(BigInteger.valueOf(100 + GAS_ESTIMATE_PERCENT_MARGIN))
                .divide(BigInteger.valueOf(100));

        if (withMargin.compareTo(gasPolicy.maxGasLimit()) > 0) {
            throw new Flare4jException("Gas estimate " + estimate + " plus " + GAS_ESTIMATE_PERCENT_MARGIN
                    + "% margin is " + withMargin + ", which exceeds the policy limit of " + gasPolicy.maxGasLimit()
                    + " for " + call + ". Nothing was signed. Raise the policy deliberately if this is expected — "
                    + "an unexpected estimate usually means a failing call.");
        }
        return withMargin;
    }

    private BigInteger estimateGas(UnsignedCall call) {
        try {
            var response = client.web3j()
                    .ethEstimateGas(Transaction.createFunctionCallTransaction(
                            signer.address(), null, null, null, call.to(), call.valueWei(), call.dataHex()))
                    .send();

            if (response.hasError()) {
                // The overwhelmingly common cause. Nothing has been signed at this point.
                throw new Flare4jException("The node could not estimate gas for " + call + ": "
                        + response.getError().getMessage() + ". This usually means the call would revert. "
                        + "Nothing was signed.");
            }
            BigInteger estimate = response.getAmountUsed();
            if (estimate == null || estimate.signum() <= 0) {
                throw new Flare4jException("The node returned no gas estimate for " + call + ". Nothing was signed.");
            }
            return estimate;
        } catch (IOException | ClientConnectionException e) {
            throw new RpcException("Estimating gas for " + call + " failed", e);
        }
    }

    private BigInteger maxPriorityFeePerGas() {
        try {
            var response = client.web3j().ethMaxPriorityFeePerGas().send();
            if (response.hasError()) {
                throw new RpcException("Reading the priority fee was rejected: "
                        + response.getError().getMessage());
            }
            return response.getMaxPriorityFeePerGas();
        } catch (IOException | ClientConnectionException e) {
            throw new RpcException("Reading the priority fee failed", e);
        }
    }

    /**
     * Decides the transaction's {@code maxFeePerGas}.
     *
     * <p>The policy ceiling <em>is</em> the answer, not merely a threshold to compare against: under
     * EIP-1559 the caller pays base plus tip and the rest is refunded, so signing with the amount
     * they authorised costs nothing extra and gives the transaction room to survive a rising base
     * fee. Refusing happens only when the network already costs more than they allowed.
     */
    private BigInteger maxFeePerGasWithinPolicy(BigInteger maxPriorityFee) {
        BigInteger baseFee = baseFeePerGas();
        BigInteger needed =
                baseFee.multiply(BigInteger.valueOf(BASE_FEE_MULTIPLIER)).add(maxPriorityFee);

        if (needed.compareTo(gasPolicy.maxFeePerGasWei()) > 0) {
            throw new Flare4jException("The network currently needs about " + needed + " wei per gas (base fee "
                    + baseFee + ", tip " + maxPriorityFee + "), which exceeds the policy ceiling of "
                    + gasPolicy.maxFeePerGasWei() + ". Nothing was signed.");
        }
        if (maxPriorityFee.compareTo(gasPolicy.maxFeePerGasWei()) > 0) {
            throw new Flare4jException("The endpoint reported a priority fee of " + maxPriorityFee
                    + " wei per gas, above the whole policy ceiling. The tip is paid in full and never "
                    + "refunded, so this is refused. Nothing was signed.");
        }
        return gasPolicy.maxFeePerGasWei();
    }

    private BigInteger baseFeePerGas() {
        try {
            var response = client.web3j()
                    .ethGetBlockByNumber(DefaultBlockParameterName.LATEST, false)
                    .send();
            if (response.hasError()) {
                throw new RpcException("Reading the head block was rejected: "
                        + response.getError().getMessage());
            }
            BigInteger baseFee = response.getBlock().getBaseFeePerGas();
            if (baseFee == null) {
                throw new Flare4jException("The head block carries no base fee, so this endpoint does not support "
                        + "EIP-1559 transactions");
            }
            return baseFee;
        } catch (IOException | ClientConnectionException e) {
            throw new RpcException("Reading the base fee failed", e);
        }
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Flare4jException("Interrupted while waiting for a receipt", e);
        }
    }
}
