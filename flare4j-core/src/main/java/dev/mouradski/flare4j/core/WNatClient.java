package dev.mouradski.flare4j.core;

import java.math.BigInteger;

/**
 * Reads the wrapped native token: WFLR on Flare, WSGB on Songbird, WC2FLR on Coston2, WCFLR on
 * Coston.
 *
 * <p>WNat wraps the native gas token one-for-one into an ERC-20, which is what FTSO delegation,
 * governance voting and most DeFi on Flare actually operate on. Balances are in wei with 18
 * decimals; convert with {@link Amount}.
 *
 * <h2>Read-only, and the write side is absent on purpose</h2>
 *
 * <p>The contract also exposes {@code deposit()}, {@code withdraw(uint256)}, {@code delegate(...)}
 * and friends. Those are signed transactions that move real value, and they are deliberately not
 * offered here: wiring them would require a key-management design this SDK does not have yet, and a
 * half-considered one is worse than none. When they land it will be through an external or hardware
 * signer, as a deliberate API, not as an incremental addition.
 */
public interface WNatClient {

    /** Token name, e.g. {@code Wrapped Coston2Flare}. */
    String name();

    /** Token symbol, e.g. {@code WC2FLR}. */
    String symbol();

    /** Always 18, matching the native token. Read rather than assumed. */
    int decimals();

    /** Total wrapped supply, in wei. */
    BigInteger totalSupply();

    /** Wrapped balance of an account, in wei. */
    BigInteger balanceOf(String address);

    /**
     * Vote power held by an account, in wei.
     *
     * <p>This is not the same as the balance: vote power received by delegation counts here and
     * vote power delegated away does not.
     */
    BigInteger votePowerOf(String address);

    /** The part of an account's vote power it has not delegated away, in wei. */
    BigInteger undelegatedVotePowerOf(String address);

    /** Total vote power across the network, in wei. */
    BigInteger totalVotePower();

    /** How much vote power one account has delegated to another, in wei. */
    BigInteger votePowerFromTo(String from, String to);

    /** What an account has delegated, and how. */
    DelegationInfo delegatesOf(String address);
}
