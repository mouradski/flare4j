# Contributing to flare4j

Thanks for considering a contribution. This project is young — the API still moves, and issues
marked `good first issue` are the easiest way in.

## Ground rules

**flare4j never handles key material.** Signing exists, through a `FlareSigner` the caller
supplies, but no API takes a key and no shipped signer reads one from a file, an environment
variable or a configuration property. Pull requests adding `fromPrivateKey(String)` or equivalent
will not be merged — that signature is how keys end up in properties files and log lines. A test
fails if one appears.

**Anything that can spend belongs in `FlareTransactor`.** Adding a send path elsewhere defeats the
one property that makes this layer reviewable.

**Never hardcode a contract address.** Flare resolves contracts at runtime through the
ContractRegistry. Only the registry address itself is stable per network.

**Never use `double` for a price or a balance.** Amounts go through `BigInteger` and `BigDecimal`.
A feed value is a `(value, decimals)` pair and the scaling must be exact. This is not a style
preference: a silently rounded price is a bug that only shows up once real value is at stake.

**Unit tests never touch the network.** If a test needs an RPC endpoint, it is an integration test
and belongs behind the `integration` Maven profile. A flaky testnet must never break a pull
request.

## Getting set up

Requires JDK 21.

```bash
git clone https://github.com/mouradski/flare4j.git
cd flare4j
mvn clean verify
```

Run the example, which reads Coston2's head block:

```bash
mvn install -DskipTests && mvn -q -pl flare4j-examples exec:java
```

Integration tests run against the Coston2 testnet and are excluded from the default build:

```bash
mvn verify -Pintegration
```

Testnet tokens come from the [Coston2 faucet](https://faucet.flare.network/coston2).

## Code style

Formatting is enforced by [Spotless](https://github.com/diffplug/spotless) using
palantir-java-format. `mvn verify` fails if the tree is not formatted.

```bash
mvn spotless:apply     # fix formatting
mvn spotless:check     # verify only
```

## Commit messages

This project uses [Conventional Commits](https://www.conventionalcommits.org/). CI checks the
format of every commit on a pull request.

```
<type>(<optional scope>): <description>

[optional body]
```

Types: `feat`, `fix`, `docs`, `style`, `refactor`, `perf`, `test`, `build`, `ci`, `chore`, `revert`.

```
feat(ftso): read block-latency feeds by id
fix(core): reject fractional wei instead of rounding
docs: correct the example command in the README
```

Breaking changes carry a `!` after the type (`feat(core)!: ...`) and a `BREAKING CHANGE:` footer.

## Pull requests

- One logical change per pull request.
- `mvn clean verify` passes locally before you open it.
- New behaviour comes with a test. Bug fixes come with a test that fails without the fix.
- If you touched anything protocol-facing (a contract call, an encoding, a decoded return value),
  say in the description how you verified it against a live network. "It compiles" is not
  verification for this kind of change.

## Reporting a security issue

Do not open a public issue for a security problem. Use GitHub's
[private vulnerability reporting](https://github.com/mouradski/flare4j/security/advisories/new)
instead.

## Licence

By contributing, you agree that your contributions are licensed under the
[Apache License 2.0](LICENSE).
