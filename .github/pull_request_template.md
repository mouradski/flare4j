## What this changes

<!-- One or two sentences. Link the issue if there is one. -->

## How it was verified

<!--
"It compiles" is not verification for protocol-facing changes.
If you touched a contract call, an encoding, or a decoded return value, say what you ran
against a live network and what you observed.
-->

- [ ] `mvn clean verify` passes locally
- [ ] New behaviour is covered by a test (or: bug fix has a test that fails without it)
- [ ] Verified against Coston2 — command and observed output:

## Checklist

- [ ] No contract address is hardcoded (resolution goes through the ContractRegistry)
- [ ] No `double` is used for a price or a balance
- [ ] Unit tests do not touch the network; any network test is behind the `integration` profile
- [ ] No private key handling or transaction signing introduced
- [ ] Commit messages follow Conventional Commits
