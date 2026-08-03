package dev.mouradski.flare4j.core;

/**
 * The transaction was signed and sent, and we do not know whether the network took it.
 *
 * <p>This is deliberately <em>not</em> a failure. A lost HTTP response — a read timeout, a load
 * balancer reset, a gateway 502 — says nothing about what the node did with the bytes it already
 * received. The transaction may be in a mempool right now, or already mined.
 *
 * <p><b>Never resend after catching this.</b> Resending re-reads the nonce; if the first attempt was
 * mined, the second gets the next nonce and executes the call a second time. That is how a payment
 * goes out twice.
 *
 * <p>Use {@link #transactionHash()} instead. It is computed locally from the signed bytes before
 * broadcasting, so it is known even when nothing came back, and it is the same hash the network
 * will index the transaction under. Poll it:
 *
 * <pre>{@code
 * try {
 *     tx.send(call);
 * } catch (BroadcastUncertainException e) {
 *     // Do not retry. Find out what happened.
 *     Optional<TransactionReceipt> receipt = tx.receiptOf(e.transactionHash());
 * }
 * }</pre>
 */
public class BroadcastUncertainException extends Flare4jException {

    private final String transactionHash;

    public BroadcastUncertainException(String transactionHash, String detail, Throwable cause) {
        super(
                "The transaction was signed and sent, but the outcome is unknown: " + detail
                        + ". It may already be in a mempool or mined. Do NOT resend — poll "
                        + transactionHash + " instead, because resending would execute it twice.",
                cause);
        this.transactionHash = transactionHash;
    }

    /**
     * The hash the network will index this transaction under.
     *
     * <p>Computed locally from the signed bytes, so it is available even though the node never
     * answered.
     */
    public String transactionHash() {
        return transactionHash;
    }
}
