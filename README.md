# flare4j

A Java SDK for [Flare Network](https://flare.network) — FTSO price feeds, FDC attestations and
runtime contract resolution, without leaving the JVM.

[![build](https://github.com/mouradski/flare4j/actions/workflows/build.yml/badge.svg)](https://github.com/mouradski/flare4j/actions/workflows/build.yml)
[![License](https://img.shields.io/badge/license-Apache%202.0-blue.svg)](LICENSE)

> **Status: early.** Contract resolution, FTSO price feeds and anchor proofs, WNat, FDC proof
> retrieval and verification, and transaction signing all work and are verified against the live
> Coston2 testnet — including a real signed transaction, and real FDC proofs fetched from the Data
> Availability Layer and folded against the Relay's own root. Not published to Maven Central. Expect
> the API to move.

## Why

The Flare Developer Hub ships guides for JavaScript, Python, Rust and Go. The official SDK,
`@flarenetwork/flare-tx-sdk`, is Node-only. There is no comfortable way to read a Flare oracle feed
from a Java service — which is what a lot of fintech, insurance and trading backends actually run.

flare4j is the first JVM implementation of the Flare *protocols* — FTSO, FDC, contract resolution.
Other JVM libraries do reach Flare (Tangem's Kotlin SDK, forestfish, Finja), but they stop at the
EVM network layer: none of them resolves the contract registry, encodes a feed id, or reads a
price feed.

## Scope

Reads are the bulk of it. Sending transactions is supported, deliberately narrowly.

**flare4j never holds a key.** There is no API that takes one, and no signer is shipped that reads a
key from a file, an environment variable or a configuration property. Signing goes through a
`FlareSigner` you implement or, for the one adapter shipped, a web3j `Credentials` you unlocked
yourself. Hardware wallets, KMS and vaults plug in through the same interface.

Spending is concentrated in a single type, `FlareTransactor`, so a reviewer can find it by name. Be
aware this is a convention rather than a barrier: `FlareClient.web3j()` exposes the underlying
client, and anything can be broadcast through it.

## Modules

| Module | Contents |
|---|---|
| `flare4j-core` | Network configuration, RPC client, amount conversions |
| `flare4j-ftso` | Flare Time Series Oracle client — price feeds |
| `flare4j-fdc` | Flare Data Connector client — attestations and Merkle proofs |
| `flare4j-aws-kms` | Sign with a key held in AWS KMS — optional |
| `flare4j-gcp-kms` | Sign with a key held in Google Cloud KMS — optional |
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

Reading a price feed:

```java
try (FlareClient flare = FlareClient.of(Network.COSTON2)) {
    FtsoClient ftso = DefaultFtsoClient.of(flare);

    FeedValue flr = ftso.getFeedById(WellKnownFeeds.FLR_USD);
    System.out.println(flr.asBigDecimal());        // 0.00618041

    // One call, several feeds. All or nothing: one bad id reverts the lot.
    ftso.getFeedsById(List.of(WellKnownFeeds.BTC_USD, WellKnownFeeds.ETH_USD))
        .forEach(v -> System.out.println(v.feedId() + " " + v.asBigDecimal()));
}
```

Real output from Coston2, showing why no scale can be hardcoded:

```
FEED            PRICE (USD)   DECIMALS
BTC/USD            62533.21          2
ETH/USD            1834.445          3
XRP/USD            1.053292          6
USDC/USD           0.999924          6
USDT/USD           0.999250          6
```

Reading the wrapped native token, which is what FTSO delegation and governance operate on:

```java
WNatClient wnat = DefaultWNatClient.of(flare);

BigDecimal balance = Amount.fromWei(wnat.balanceOf(address));
DelegationInfo info = wnat.delegatesOf(address);
if (info.isDelegating()) {
    info.delegations().forEach(System.out::println);   // 0xabc… 60%
}
```

Fetching an FDC attestation proof and checking it two ways. The Data Availability Layer is open —
no credentials — unlike the attestation verifiers at the other end of the cycle:

```java
DataAvailabilityClient da = DefaultDataAvailabilityClient.of(Network.COSTON2);
FdcClient fdc = DefaultFdcClient.of(flare);

da.proofFor(votingRound, requestBytes).ifPresent(proof -> {
    boolean locally = fdc.verify(proof);          // folds the Merkle proof in Java
    boolean onChain = fdc.verifyOnChain(proof);   // asks FdcVerification the same question
    // The two must always agree. A disagreement is a bug in this SDK.
});
```

Resolving a contract, if you need one this SDK does not wrap yet:

```java
String fdcHub = flare.registry().addressOf("FdcHub");   // raises on an unknown name
```

Sending a transaction. Note that the key is yours: flare4j takes a signer, never a key.

```java
FlareSigner signer = CredentialsSigner.of(credentials);   // credentials you unlocked yourself
GasPolicy policy = GasPolicy.of(300_000, BigInteger.valueOf(5_000_000_000_000L));

FlareTransactor tx = FlareTransactor.using(flare, signer, policy);
TransactionReceipt receipt = tx.sendAndAwait(call, Duration.ofMinutes(2));
```

If the response to a broadcast is ever lost, a `BroadcastUncertainException` carries the hash — poll
it rather than resending, because resending would execute the call twice.

Keeping the key out of the process entirely. Both modules are optional, and both are one class on
top of `RemoteSecp256k1Signer`, which handles the parts that break silently:

```java
FlareSigner signer = AwsKmsSigner.of(KmsClient.create(), "alias/flare-treasury");
// or
FlareSigner signer = GcpKmsSigner.of(client, "projects/…/cryptoKeyVersions/1");
```

Any other backend — an HSM, a custody provider, a Vault plugin — is the same shape: extend
`RemoteSecp256k1Signer`, hand the backend a 32-byte digest, return the `(r, s)` it produced.

Two things are handled there rather than by you, because both fail quietly. An ECDSA signature is
`(r, s)` and Ethereum needs `(r, s, v)`; the recovery id has to be found by trying both and keeping
the one that recovers to the address the signer claims. And since EIP-2 only a lower-half `s` is
accepted, so an upper-half one must be flipped **together with** the recovery bit — doing only the
first yields a well-formed signature for the wrong address. AWS returns whichever half it landed on;
Google always normalises. The same code handles both without being told which it is talking to.

## Design rules

- **No hardcoded contract addresses.** Everything resolves through the ContractRegistry at runtime.
  Its own address is the single exception, and it is identical on all four networks.
- **No `double`, ever.** Prices go through `BigInteger` and `BigDecimal`. A feed value is a
  `(value, decimals)` pair, `decimals` is signed, and the scaling is exact.
- **A missing name never passes silently.** The registry answers an unknown name with the zero
  address rather than reverting, and calling the zero address succeeds with empty data — so the
  check happens at resolution time.
- **The FTSO timestamp is not the age of the price.** It is the block time of the last write,
  identical across every feed in that block. The SDK deliberately offers no staleness guard built
  on it, because such a guard reports a frozen feed as perfectly fresh.
- **Reads never attach value.** The FTSO getters are `payable`, but they are called through
  `eth_call` with nothing attached. If a feed ever became chargeable the SDK raises rather than
  paying on your behalf.
- **The same bytes, two opposite rules.** An FDC response is hashed *with* the leading `0x20`
  offset word a dynamic struct carries, and passed to the contract *without* it. Both are measured
  against the chain, and both live in one place, because nothing about the bytes says which applies.
- **Unit tests never touch the network.** Integration tests run against Coston2 under a separate
  Maven profile, so a flaky testnet cannot break a pull request.

## Build

```bash
mvn clean verify
```

Requires JDK 21. Run the price example against Coston2:

```bash
mvn install -DskipTests && mvn -q -pl flare4j-examples exec:java
```

Integration tests hit the live testnet and are excluded from the default build:

```bash
mvn verify -Pintegration
```

## Roadmap

1. ~~ContractRegistry resolution~~ — done
2. ~~FTSO block-latency feeds and typed feed ids~~ — done
3. ~~WNat reads and delegation~~ — done
4. ~~FDC rounds, Merkle verification, fees~~ — done
5. ~~FDC proofs from the Data Availability Layer, verified locally and on chain~~ — done
6. ~~Transaction signing through a caller-supplied signer~~ — done
7. ~~FTSO anchor feeds with Merkle proof verification~~ — done
8. ~~Remote signing through AWS KMS and Google Cloud KMS~~ — done
9. Publication to Maven Central
10. A `quarkus-flare` extension on top

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md). In short: formatting is enforced by Spotless
(`mvn spotless:apply`), commit messages follow Conventional Commits, and protocol-facing changes
have to say how they were verified against a live network.

This project follows the [Contributor Covenant](CODE_OF_CONDUCT.md).

## Licence

[Apache 2.0](LICENSE)
