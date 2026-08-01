package dev.mouradski.flare4j.core;

/** A JSON-RPC call failed at the transport level, or the node returned an error object. */
public class RpcException extends Flare4jException {

    public RpcException(String message) {
        super(message);
    }

    public RpcException(String message, Throwable cause) {
        super(message, cause);
    }
}
