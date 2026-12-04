# Working in this fork

This is a fork of Exclave carrying MASQUE (Cloudflare WARP) as a first class
protocol, plus a smaller build.

**Read [MASQUE.md](MASQUE.md) before touching the packet path, the QUIC socket,
the netstack device, or anything MTU related.** Several of the constraints there
fail on a device rather than at compile time, and were expensive to find.

The core and mobile bindings are pinned submodules with filesystem replacements
in `library/core/go.mod`. Initialise both before building.

```
git submodule update --init library/core/deps/exclave-core library/core/deps/libexclavecore
```

The core build binds two packages: libexclavecore, and the fork's
`common/speedtest` from the core submodule, which the speed test calls. Keep
both in `library/core/{build,debug}.{sh,bat}` when merging upstream changes to
those scripts.
