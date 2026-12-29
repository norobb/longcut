# Contributing

## Language
Commit messages, pull request texts, docs and new code comments are in **English**. Existing German comments stay until you touch the code around them.

## Commits
Write the subject line in the imperative (“Add region check”, not “Added” or “Adds”).

## Tests
Run what your change touches, on x86-64 (the car tests do not run on ARM Linux):

```bash
cargo test --release --workspace
./gradlew :app:testDebugUnitTest
node --test tools/*-test.mjs
```

## No private data
No private addresses, names, e-mail addresses, keys or tokens in code, docs, tests or screenshots. Test points are public places.

## Licence
The code is [AGPL-3.0](LICENSE); contributions are accepted under it. Data keeps its own licence.
