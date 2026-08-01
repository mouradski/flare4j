package dev.mouradski.flare4j.core;

/** Base unchecked exception for every failure raised by flare4j. */
public class Flare4jException extends RuntimeException {

    public Flare4jException(String message) {
        super(message);
    }

    public Flare4jException(String message, Throwable cause) {
        super(message, cause);
    }
}
