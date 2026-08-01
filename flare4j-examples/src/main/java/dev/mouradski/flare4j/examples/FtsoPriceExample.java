package dev.mouradski.flare4j.examples;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

import dev.mouradski.flare4j.core.Flare4jException;
import dev.mouradski.flare4j.core.FlareClient;
import dev.mouradski.flare4j.core.Network;
import dev.mouradski.flare4j.ftso.DefaultFtsoClient;
import dev.mouradski.flare4j.ftso.FeedId;
import dev.mouradski.flare4j.ftso.FeedValue;
import dev.mouradski.flare4j.ftso.FtsoClient;
import dev.mouradski.flare4j.ftso.WellKnownFeeds;

/**
 * Reads FTSO price feeds from Coston2.
 *
 * <pre>{@code
 * mvn install -DskipTests && mvn -q -pl flare4j-examples exec:java \
 *     -Dexec.mainClass=dev.mouradski.flare4j.examples.FtsoPriceExample
 * }</pre>
 */
public final class FtsoPriceExample {

    public static void main(String[] args) {
        try (FlareClient flare = FlareClient.of(Network.COSTON2)) {
            FtsoClient ftso = DefaultFtsoClient.of(flare);

            // --- one feed ---------------------------------------------------------------------
            FeedValue flr = ftso.getFeedById(WellKnownFeeds.FLR_USD);
            System.out.println("FLR/USD  " + flr.asBigDecimal().toPlainString() + "   (raw " + flr.value()
                    + ", decimals " + flr.decimals() + ")");
            System.out.println("last written in a block at " + flr.lastUpdatedBlockTime());
            System.out.println();

            // --- several feeds in one call ----------------------------------------------------
            List<FeedId> wanted = List.of(
                    WellKnownFeeds.BTC_USD,
                    WellKnownFeeds.ETH_USD,
                    WellKnownFeeds.XRP_USD,
                    WellKnownFeeds.USDC_USD,
                    WellKnownFeeds.USDT_USD);

            System.out.printf("%-10s %16s %10s%n", "FEED", "PRICE (USD)", "DECIMALS");
            for (FeedValue v : ftso.getFeedsById(wanted)) {
                System.out.printf(
                        "%-10s %16s %10d%n",
                        v.feedId().name().orElse("?"),
                        v.asBigDecimal().setScale(Math.min(v.decimals(), 6), RoundingMode.HALF_UP),
                        v.decimals());
            }

            // --- the catalogue is read, not assumed -------------------------------------------
            System.out.println();
            System.out.println(ftso.supportedFeeds().size() + " feeds are live on " + flare.network());
            System.out.println("reading them costs " + ftso.calculateFee(WellKnownFeeds.FLR_USD) + " wei");

            // Decimals differ per feed, which is why no scale is ever hardcoded.
            BigDecimal btc = ftso.getFeedById(WellKnownFeeds.BTC_USD).asBigDecimal();
            System.out.println("one BTC is worth " + btc.divide(flr.asBigDecimal(), 0, RoundingMode.HALF_UP) + " FLR");
        } catch (Flare4jException e) {
            System.out.println("could not read from Coston2: " + e.getMessage());
        }
    }

    private FtsoPriceExample() {}
}
