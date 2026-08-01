# flare4j

A Java SDK for [Flare Network](https://flare.network) — FTSO price feeds, FDC attestations and
runtime contract resolution, without leaving the JVM.

[![build](https://github.com/mouradski/flare4j/actions/workflows/build.yml/badge.svg)](https://github.com/mouradski/flare4j/actions/workflows/build.yml)
[![License](https://img.shields.io/badge/license-Apache%202.0-blue.svg)](LICENSE)

> **Status: early scaffold.** The module layout, network configuration and amount handling are in
> place and tested. The FTSO and FDC clients are interfaces awaiting implementation. Not yet
> published to Maven Central. Expect the API to move.

## Why

The Flare Developer Hub ships guides for JavaScript, Python, Rust and Go. The official SDK,
`@flarenetwork/flare-tx-sdk`, is Node-only. There is no comfortable way to read a Flare oracle feed
from a Java service — which is what a lot of fintech, insurance and trading backends actually run.

## Scope

Read-only, deliberately.

Everything in this SDK reads chain state. Transaction signing is not implemented and will not be
bolted on casually: it needs an explicit key-management design, and private keys must never transit
through the SDK in clear text. When it lands it will delegate to an external or hardware signer.

## Modules

| Module | Contents |
|---|---|
| `flare4j-core` | Network configuration, RPC client, amount conversions |
| `flare4j-contracts` | Contract wrappers generated from the official periphery ABIs |
| `flare4j-ftso` | Flare Time Series Oracle client — price feeds |
| `flare4j-fdc` | Flare Data Connector client — attestations and Merkle proofs |
| `flare4j-examples` | Runnable examples, not published |

## Networks

| Network | Chain ID | Token | Role |
|---|---|---|---|
| Flare | 14 | FLR | Production |
| Songbird | 19 | SGB | Canary |
| Coston2 | 114 | C2FLR | dApp testnet — develop here |
| Coston | 16 | CFLR | Protocol testnet |

Testnet tokens: [faucet.flare.network/coston2](https://faucet.flare.network/coston2)

## Usage

```java
try (FlareClient flare = FlareClient.of(Network.COSTON2)) {
    flare.verifyChainId();          // guards against pointing at the wrong network
    System.out.println(flare.blockNumber());
}
```

Reading a price feed is the next milestone:

```java
// Not implemented yet — this is the target API.
FeedValue flr = flare.ftso().getFeedById(FeedId.FLR_USD);
BigDecimal price = flr.asBigDecimal();
if (flr.isOlderThan(Duration.ofMinutes(5))) { /* too stale to act on */ }
```

## Design rules

- **No hardcoded contract addresses.** Flare resolves everything through the ContractRegistry at
  runtime; only the registry address itself is stable per network.
- **No `double`, ever.** Prices and balances go through `BigInteger` and `BigDecimal`. A feed value
  is a `(value, decimals)` pair and the scaling is exact.
- **Freshness is part of the answer.** A `FeedValue` always carries its timestamp, because a price
  without an age is not safe to act on.
- **Unit tests never touch the network.** Integration tests run against Coston2 under a separate
  Maven profile, so a flaky testnet cannot break a pull request.

## Build

```bash
mvn clean verify
```

Requires JDK 21. Run the example, which prints the network catalogue and reads Coston2's head
block:

```bash
mvn install -DskipTests && mvn -q -pl flare4j-examples exec:java
```

## Roadmap

1. ContractRegistry resolution
2. FTSO block-latency feeds and a typed feed-id catalogue
3. FTSO anchor feeds with Merkle proof verification
4. WNat reads
5. FDC attestation reads
6. Publication to Maven Central
7. A `quarkus-flare` extension on top

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md). In short: formatting is enforced by Spotless
(`mvn spotless:apply`), commit messages follow Conventional Commits, and protocol-facing changes
have to say how they were verified against a live network.

This project follows the [Contributor Covenant](CODE_OF_CONDUCT.md).

## Licence

[Apache 2.0](LICENSE)
