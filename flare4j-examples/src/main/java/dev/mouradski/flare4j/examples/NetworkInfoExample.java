package dev.mouradski.flare4j.examples;

import java.math.RoundingMode;

import dev.mouradski.flare4j.core.Amount;
import dev.mouradski.flare4j.core.DefaultWNatClient;
import dev.mouradski.flare4j.core.Flare4jException;
import dev.mouradski.flare4j.core.FlareClient;
import dev.mouradski.flare4j.core.Network;
import dev.mouradski.flare4j.core.WNatClient;

/**
 * Prints the network catalogue, then connects to Coston2 and reads its head block.
 *
 * <pre>{@code
 * mvn -q -pl flare4j-examples -am compile exec:java \
 *     -Dexec.mainClass=dev.mouradski.flare4j.examples.NetworkInfoExample
 * }</pre>
 *
 * <p>Needs outbound network access. A failure to reach the endpoint is reported and does not crash
 * the example — the testnet being down is not a bug in the SDK.
 */
public final class NetworkInfoExample {

    public static void main(String[] args) {
        System.out.printf("%-9s %-9s %-7s %s%n", "NETWORK", "CHAIN ID", "TOKEN", "RPC");
        for (Network n : Network.values()) {
            System.out.printf("%-9s %-9d %-7s %s%n", n, n.chainId(), n.nativeSymbol(), n.rpcUrl());
        }

        Network target = Network.COSTON2;
        System.out.println();
        System.out.println("Connecting to " + target + "...");

        try (FlareClient flare = FlareClient.of(target)) {
            flare.verifyChainId();
            System.out.println("  chain id     : " + flare.chainId() + " (verified)");
            System.out.println("  head block   : " + flare.blockNumber());
            System.out.println("  explorer     : " + target.explorerUrl());

            // Contracts are resolved at runtime; nothing but the registry is hardcoded.
            System.out.println("  FtsoV2       : " + flare.registry().ftsoV2());
            System.out.println("  WNat         : " + flare.registry().wNat());

            WNatClient wnat = DefaultWNatClient.of(flare);
            System.out.println();
            System.out.println("Wrapped native token");
            System.out.println("  " + wnat.name() + " (" + wnat.symbol() + "), " + wnat.decimals() + " decimals");
            System.out.println("  total supply : "
                    + Amount.fromWei(wnat.totalSupply()).setScale(2, RoundingMode.DOWN) + " " + wnat.symbol());
            System.out.println(
                    "  vote power   : " + Amount.fromWei(wnat.totalVotePower()).setScale(2, RoundingMode.DOWN));
        } catch (Flare4jException e) {
            System.out.println("  could not reach " + target + ": " + e.getMessage());
        }
    }

    private NetworkInfoExample() {}
}
