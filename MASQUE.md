# MASQUE in this fork

MASQUE (CONNECT-IP, RFC 9484) as Cloudflare WARP deploys it, over QUIC/HTTP3 and
over TCP+TLS/HTTP2. Written against
[usque](https://github.com/Diniboy1123/usque) (MIT), which documented
Cloudflare's departures from the RFC.

Upstream has since added a MASQUE protocol of its own, a standard RFC 9484
client for self hosted servers. It cannot reach WARP: it asks for
`connect-ip` where Cloudflare wants `cf-connect-ip`, uses extended CONNECT over
HTTP/2 where Cloudflare wants a plain CONNECT with `cf-connect-proto`, does not
send the old H3 datagram setting, and waits for the server to assign addresses,
which WARP hands out at enrollment instead. So the two live side by side, and
this one is named WARP MASQUE throughout; see "Names" below.

This file is the handover note. Read the traps section before changing the
packet path: most of them cost a build-and-test cycle on a device to find, and
none of them fail at compile time.

## Where things live

The app tracks the following forks. The gitlinks in the app select the exact
core and mobile-library commits used in each build.

| Repository | What it holds |
| --- | --- |
| `miron404/Exclave` | the app: profile, config builder, UI, CI |
| `miron404/libexclavecore` | Android bindings, protected socket dialer, SystemTun listener |
| `miron404/exclave-core` | the outbound: `proxy/warpmasque`, `infra/conf/v4/warpmasque.go` |
| `miron404/connect-ip-go` | two fixes, described below |

The core is pinned as a submodule at `library/core/deps/exclave-core` and
substituted with a filesystem replace in `library/core/go.mod`:

```
replace github.com/exclavenetwork/exclave-core/v5 => ./deps/exclave-core
```

It has to be a *filesystem* replace. Go requires a module-path replacement to
declare the path it is replacing, which a fork at a different URL does not, so
`=> github.com/miron404/exclave-core/v5` is rejected. A filesystem replace has no
such requirement, which is what keeps the fork free of a rename across every
import in the tree. `connect-ip-go` is small enough that it owns its path
instead and is required normally.

The mobile library is pinned at `library/core/deps/libexclavecore` with a
second filesystem replace in the same go.mod. Build the bindings from
`library/core` so both pins and the app’s gVisor replacement apply.

## The app side

Wired the way any protocol is here; `git show 3be5bc44` (Snell) is the template.
`WarpMasqueBean` holds the device material. Pasting a usque `config.json`, or a
`warp-masque://` link (the same document, base64url), creates a profile. Links
from before the rename, `masque://`, are still read.

### Names

Upstream's MASQUE arrived under every name this fork had used: type 31, the
`masqueBean` column, database version 38, `fmt.masque`, the settings screen and
its XML, the `action_new_masque` menu item, `proxy/masque` and the `masque`
protocol in the core. Upstream keeps all of those. This fork's are:

| | Upstream MASQUE | WARP MASQUE |
| --- | --- | --- |
| Profile type | `TYPE_MASQUE = 31` | `TYPE_WARP_MASQUE = 1000` |
| Column | `masqueBean` | `warpMasqueBean` |
| Bean | `fmt.masque.MASQUEBean` | `fmt.warpmasque.WarpMasqueBean` |
| Screen | `MASQUESettingsActivity`, `masque_preferences.xml` | `WarpMasqueSettingsActivity`, `warp_masque_preferences.xml` |
| Core | `proxy/masque`, protocol `masque` | `proxy/warpmasque`, protocol `warp-masque` |

The type number is far above upstream's, which are handed out one by one, so a
protocol upstream adds never takes it.

**The database version** follows the same idea. This fork's versions start at
1001: a fork version is 1000 plus the number of schema changes made on top of
upstream's 38, upstream's own counted in once they are merged. Upstream's
versions are never used again, so its numbers can never collide with the
fork's. When upstream bumps its version, keep the fork's `version` line,
keep upstream's `AutoMigration` entry, which costs nothing, and add a
migration from the fork's current version to the next one that does what
upstream's does. Room's path from an old database goes through the largest
step it can, so a database at 38 takes `38 -> 1001` and never upstream's
`38 -> 39`.

`SagerDatabase_Migration_38_1001` moves every type 31 row to type 1000 and its
data to the new column. At 38 every such row is WARP MASQUE, because this
fork's 38 never had upstream's MASQUE. Backups made before the rename still say
31; `ProxyEntity.putByteArray` recognises this fork's format by trying to read
it (`WarpMasqueBean.isSerialized`) and moves those too, leaving upstream's
alone.

Room exports the schema of the current version to `app/schemas` at build time,
and only CI builds here, so the debug build uploads `app/schemas` as the
`Schemas` artifact, running KSP again for it since a run from the build cache
writes none. Commit a new version's file from there: an `AutoMigration` from
that version needs it. `1001.json` came from there, and the 38 to 1001
migration was checked against it by applying it to `38.json` in SQLite.

A profile can also be made from scratch: "Cloudflare WARP" in the tools tab
registers a device and adds the profile. `fmt/warp/WarpEnrollment.kt` repeats
what usque's `register` command does, which is two calls to an undocumented
API:

| | |
| --- | --- |
| `POST /v0a4471/reg` | registers a device, with a throwaway WireGuard key because that is the only kind registration takes, and answers with an id and an access token |
| `PATCH /v0a4471/reg/{id}` | amends it with the P-256 key actually used, and answers with the endpoint, its public key and the addresses assigned to this device |

The awkward part is the key. Cloudflare is handed PKIX, which is what
`PublicKey.getEncoded()` already is, but the outbound and usque both read the
private key with Go's `x509.ParseECPrivateKey`, which wants RFC 5915. Android
hands out PKCS#8, and the structure nested inside it leaves the curve out, so
unwrapping it is not enough: `sec1PrivateKey` re-encodes the key with the curve
named. The result is byte for byte what `x509.MarshalECPrivateKey` produces,
which is what keeps an exported profile readable by usque.

The same file registers a WireGuard device, from
[bash-warp-generator](https://github.com/ImMALWARE/bash-warp-generator). It is
the same two calls, but that reference was written against an older API version
which wraps its answers in `result`, and there the key that matters goes with
the registration itself, since WireGuard is what the API takes by default. Each
flow is kept at the version its reference used rather than merged onto one:
the request bodies, the timestamp format and the answer shape all differ, and
none of it can be tested without registering a real device. The X25519 key comes
from BouncyCastle, which is already a dependency and, unlike the platform, has
carried X25519 for far longer than this app's minimum API level.

The API is reached through the tunnel when one is running, like every other
network access in the app, so a device can be registered from a network where
`api.cloudflareclient.com` is not reachable.

## The outbound

`proxy/warpmasque` mirrors `proxy/wireguard`, which is the closest thing in the
tree: both carry IP packets on a gVisor stack. It reuses
`proxy/wireguard/netstack` rather than bringing its own, which keeps gvisor at
one version.

| File | |
| --- | --- |
| `masque.go` | pinned TLS, dialing over QUIC and over HTTP/2 |
| `tunnel.go` | the stack, the supervisor, the two packet pumps |
| `client.go` | `proxy.Outbound`: resolution and per-connection plumbing |
| `packet.go` | UDP reader and writer, copied from wireguard's |
| `packetconn.go` | unwrapping the socket the core dialer returns |

## Traps

**The socket has to reach quic-go intact.** quic-go decides whether it can set
the don't-fragment bit, and so whether to discover the path MTU, from the
methods the socket carries:

```go
if !c.config.DisablePathMTUDiscovery && c.conn.capabilities().DF {
    c.mtuDiscoverer.Start(now)
}
```

`singbridge`'s counting wrapper deliberately hides `syscall.Conn`, so going
through it leaves the packet size at the initial 1280 for the life of the
connection and a full size tunnel packet never fits a datagram. Wrapping it
back up to count bytes does not work either: the out of band read path goes
through `golang.org/x/net/ipv4` straight to the socket, which also asserts it to
`net.Conn` and panics on anything that only carries `net.PacketConn`. The socket
is passed on as it comes and the counters travel beside it. See
`packetconn.go` and `TestUnwrappedSocketIsUsableByQUIC`.

**The reading pump must never write to the device.** The stack hands outgoing
packets over an unbuffered channel that only that pump drains, so a write which
makes the stack answer waits on the pump itself and the whole outbound direction
stops. ICMP answers go through a queue drained by a goroutine of its own. Note
that mihomo writes them from the reading loop and gets away with it because
sing-wireguard's device buffers 256 packets; this one buffers none.

**Only one goroutine reads the device.** It runs for the life of the tunnel
and hands each packet over a channel to whoever is waiting: the outgoing
pump while a session is up, the supervisor while none is. The pump used to
read the device itself, under a mutex, and could not be stopped while parked
there: when its session ended it held the supervisor off, then took the next
packet and dropped it, though that was the packet that should have brought
the session back. A packet a pump takes for a session that has just ended is
now carried into the next one. `TestFirstPacketAfterSessionLossReachesTheSupervisor`.

**Every dial is for a packet.** The supervisor dials only when something in
the stack wants to send, and after a failure no sooner than the backoff
allows. It used to retry a failed dial on a timer, up to every 30 seconds,
for as long as the tunnel existed, which on a network that blocks the
endpoint was a handshake attempt every half minute all night.
`TestFailedDialWaitsForDemand`.

**Closing the device must not close the channel the stack delivers on.** A
packet picked up between the two panics the process with "send on closed
channel", which a url test over a group landing on this outbound hits readily.
`netstack/tun.go` closes a separate channel and both sides give up on it.

**The keepalive period is halved unless the idle timeout says otherwise.**
quic-go pings at `min(KeepAlivePeriod, MaxIdleTimeout/2)`, and an unset
`MaxIdleTimeout` is 30 seconds, so the 30 second default period used to mean a
ping every 15 seconds. On a phone that is a radio wakeup every 15 seconds for as
long as the tunnel is up, and raising the period in the profile did nothing on
its own. `quicConfig` now derives the idle timeout from the period instead, which
leaves one unanswered ping of grace. The endpoint's own advertised idle timeout
is still taken into account and the smaller of the two wins, so the period is a
ceiling rather than a promise. `TestKeepalivePeriodIsNotHalvedByTheIdleTimeout`
holds the relationship.

What the endpoint advertises was measured in October 2026 by the core's
`MASQUE probe` workflow, which registers a throwaway device and records the
transport parameters a consumer endpoint sends: a `max_idle_timeout` of 56
seconds, and it holds to it. So an idle tunnel pings every 28 seconds at most,
whatever the profile asks for; a keepalive period above 28 changes nothing.
The only way to make an idle QUIC tunnel quieter than that is to not keep the
session at all. Run the workflow again if Cloudflare's numbers are in doubt.

**Below 1280 there is no IPv6.** gVisor refuses a link smaller than that
outright, so the tunnel drops IPv6 addresses when it is resized below it, and
says so. A profile MTU under 1280 costs IPv6 the same way.

**A migrated connection keeps every socket it has used.** (Moot against
Cloudflare for now, see below, but true of any endpoint that allows it.) quic-go leaves the
connection registered on each transport it ran on, and closing a transport, or
the socket under it, which makes its reader fail and close it, destroys every
connection registered there. So the old socket is held until the session ends,
and a session moves at most `maxMigrations` times before a network change
redials it instead.

## When the network changes

Android reports a change of default network or of its addresses through
`InterfaceUpdate`, whenever "interrupt reused connections" is on, which is the
default. The tunnel used to be dropped whole, stack included, so every
connection in it was reset. Now the stack stays, and with it the addresses and
every flow on them:

- over QUIC, the connection is to be moved onto a socket opened on the new
  network (`AddPath`, `Probe`, `Switch`). No handshake and no new CONNECT-IP
  request, just a few PATH_CHALLENGE frames, and quic-go restarts congestion
  control and MTU discovery for the new path. **Cloudflare's endpoints do not
  allow it**: they send `disable_active_migration`, measured by the probe, and
  quic-go's `AddPath` refuses outright when the peer has. Against them every
  network change takes the next branch, which is what the device tests in
  September actually exercised;
- if that cannot be done (Cloudflare, HTTP/2, a chained outbound, a refused or
  unanswered probe, too many moves), the session is dropped and redialed the
  usual lazy way, on the first packet something wants to send, so an idle
  tunnel spends nothing on it;
- only a tunnel whose MTU was lowered for the old path is rebuilt, because a
  stack's link MTU is fixed when it is made.

Whether an inner flow survives a redial depends on Cloudflare keeping the
device's egress mapping across sessions, which could not be checked here.
Switching networks on the device did not break anything, which suggests it
does, since the redial is what ran there.

## How the MTU works

Three values, and only the outermost is discovered:

| | | |
| --- | --- | --- |
| tunnel MTU | largest IP packet inside | the profile, fixed when the tunnel is built |
| QUIC packet | UDP datagram going out | quic-go, starts at 1280, climbs to at most 1452 |
| datagram payload | what actually fits | packet size less about 37 bytes |

A tunnel MTU of 1280 does not grow. What grows is the room around it, until
1281 bytes fit. Until then packets are refused, which is expected, and the ICMP
answer keeps TCP flows moving meanwhile.

If the search settles without ever making room, the tunnel is rebuilt at what
the path does carry. That is decided on evidence rather than a clock: the limit
reported with each refusal climbs while discovery works, so the wait restarts
whenever it improves and expires only once it has held still. A connection that
cannot discover anything is resized at once. A learned MTU only ever goes down,
so it is reset when the network changes.

`initialPacketSize` in the profile pins the QUIC packet size and turns discovery
off, which is usque's meaning of the field. quic-go clamps it to 1452, so any
value above that is the same as 1452. Leave it at 0 unless you want to skip the
climb on a network you know: pinned, there is nothing to fall back to.

## Each transport has its own settings

`keepalive_period` and `initial_packet_size` reach quic-go and nothing else;
`http2_ping_period` reaches `http2.Transport.ReadIdleTimeout` and
`tcp_keepalive_period` the HTTP/2 connection's socket, and nothing else.
The profile editor shows one set or the other, following the selected
transport, so that none of them is a knob that quietly does nothing.

Over QUIC a dead path is found by the keepalive, because the idle timeout then
expires and fails the connection. HTTP/2 has no such clock: the tunnel request
stays open for the life of the session, so a TCP path that dies silently would
park both pumps on a socket that will never deliver again, with no error to end
them and nothing to make the supervisor redial. Three things cover that:

- **an on-demand ping** (`liveness.go`): when the session has sent something
  and heard nothing back for ten seconds, it pings the endpoint, and a session
  that does not answer within ten more is closed and redialed. The endpoint
  itself answers, so this works through any chain of proxies, and an idle
  tunnel never triggers it;
- **`TCP_USER_TIMEOUT` of 30 seconds** on the socket: data that goes that long
  unacknowledged gives the connection up, again only when something was sent;
- **a TCP keepalive**, four minutes by default, which keeps the carrier's NAT
  mapping alive so that incoming data, a notification say, still arrives after
  a long quiet spell. 0 in the profile turns it off.

### TCP settings and precedence

**Settings → Protocol settings** accepts whole seconds. Restart a running
service to apply changes. The app stores these values in its public settings
database and includes them in settings backups. Missing keys in an older
installation or backup select the defaults. A malformed restored value uses
the default for that field. The editor rejects out-of-range input.

| Socket | First probe after idle | Retry after an unanswered probe | Unanswered probe count |
| --- | --- | --- | --- |
| Accepted SystemTun TCP, IPv4 and IPv6 | 75 s (15–240) | 15 s (5–120) | Go listener default, 9 |
| Physical TCP through the common core dialer | 240 s (15–3600) | 15 s (5–120) | Fork policy, 3 |

The local fields are enabled for the System VPN stack. The VPN service passes
them through the mobile `TunConfig` to the SystemTun TCP listener’s
`net.ListenConfig.KeepAliveConfig`. gVisor uses its own TCP stack.
The outbound fields apply with either stack. Each service, URL test and speed
test passes a snapshot to `LoadConfigWithTCPKeepalive`. The core instance
owns the resulting context. Each outbound takes the policy from its creation
context when dialing, even if a worker supplies a fresh request context.

* **Physical dial.** After the default or protected dialer returns, `DialSystem`
  applies the instance policy to the TCP socket. On Android this runs after
  `net.FileConn` has installed Go's defaults. VLESS, VMess, Shadowsocks,
  Trojan, SOCKS, HTTP(S) and Direct use this path for ordinary TCP. The TCP,
  native WebSocket and gRPC transports call it, including their applicable
  TLS and REALITY paths. External plugins, browser-forwarded WebSocket and
  sockets opened by independent networking code have separate ownership.
* **Explicit sockopt.** As before, either nonzero TCP keepalive sockopt opts
  the ordinary socket out of the fork's whole default policy. Positive fields
  set the corresponding kernel options. For a partial override the other
  field and count follow the underlying dialer. The protected dialer reapplies
  positive values after FileConn, preserving its other Go defaults. A negative
  sockopt suppresses the common fallback and is not a portable disable switch.
* **HTTP(S) proxy.** The physical proxy socket retains the timing and enabled
  state selected by its dialer. On Android/Linux the proxy retains its count
  of 3 and its 30-second user timeout. Its HTTP/2 read-idle PING stays at four
  minutes on a physical socket and 15 seconds on the existing logical path.
* **Direct WARP H2.** The profile owns idle, including its four-minute default
  and the editor's zero to disable (serialized as a negative core value).
  A raw core configuration with the field omitted or zero uses four minutes.
  A positive explicit retry sockopt wins, otherwise the instance retry applies
  when the field is unset. The direct socket keeps its 30-second user timeout
  and, when enabled, its count of 3. The socket lookup traverses tracking,
  statistics and supported TLS wrappers.
* **WARP H2 via HTTPS.** The physical dial reaches the HTTPS proxy. The inner
  WARP leg uses a logical stream through CONNECT. Its profile, including
  “disabled”, cannot retune the outer socket. The endpoint still answers the
  on-demand H2 liveness check through the chain.

On a healthy connection an ACK normally starts another idle period.
`TCP_KEEPINTVL` controls the spacing after a missed answer. With
`TCP_USER_TIMEOUT=0`, Linux uses the outstanding probe count at keepalive
timer checks. With a positive user timeout the kernel can close at a timer
check once at least one probe is outstanding and elapsed idle time exceeds
the timeout. For example, after 240 seconds idle and a lost probe, a
30-second user timeout can already be exceeded at the next 15-second check.
Unacknowledged data and a zero receive window also have their own TCP timeout
paths. Kernel scheduling, retransmissions and device sleep affect observation
times. Adding idle to interval times count cannot predict all failures.
[Android common kernel, TCP timers](https://android.googlesource.com/kernel/common/+/refs/heads/android15-6.6/net/ipv4/tcp_timer.c)

HTTP/2 periodic and on-demand PING, QUIC liveness and idle timeouts, gRPC
health checks, WireGuard persistent keepalive, pool expiration and
demand-driven reconnect retain their own configuration.

### SystemTun NAT and idle traffic

Each IPv4 or IPv6 probe from the accepted socket traverses `LookupInverse`
before SystemTun writes the translated packet. That lookup updates
`lastActive` when its previous update is more than a second old. A reply
from the app traverses forward `Lookup`, which reuses the mapping. A reply
lost after translation still leaves the probe's refresh in place. With timely
processing, the longest gap among the allowed idle and retry values is 240
seconds. Adding idle and retry would overstate this gap because the first
probe itself refreshes the mapping.

The manual Fork regression tests workflow also runs a real Linux TUN in an
isolated network namespace. IPv4 and IPv6 clients disable their own probes.
The test uses local 240/120, leaves both streams idle for 610 seconds, inspects
the mapping after each cleanup tick without refreshing it, then sends data
both ways. The ordinary suite exercises lost replies and late cleanup with a
virtual clock.

The existing ticker checks every 300 seconds and removes entries older than
300 seconds. At maximum idle there are 60 seconds of nominal margin; at the
75-second default there are 225. If suspend, queued TUN work, or local loss
prevents the inverse lookup itself for long enough, cleanup can run first.
Expiry depends on elapsed time seen by Go and ticker phase. Device wall-clock
sleep alone does not predict that ordering. Losing every reply can also
exhaust the accepted socket's own probe budget. The UI calls out the expiry
risk. The listener uses kernel timers and the NAT keeps its original cleanup.

### Android A/B validation

Use the same APK, profile, MTU, server, apps, notification schedule, screen-off
workload and power settings for both arms. Run Wi-Fi and LTE separately. Fix
location, carrier, signal range, charging state, temperature and starting
battery level. Alternate order (AB/BA), restart the VPN between arms, allow
the same settling period and repeat each pair across several screen-off runs.

| Comparison | Observation |
| --- | --- |
| Local idle 15 vs 75 s, then 75 vs 180 or 240 s | Hold outbound at 240/15 and local retry at 15. Keep an IPv4 and IPv6 session idle over at least three 300-second cleanup ticks, then exchange data in both directions. |
| Outbound idle 240 vs 60 and 600 s | Hold local at 75/15. Test direct, WARP H2 and an HTTPS chain on both stacks. Check the outer peer and profile precedence. |
| Retry 5, 15 and 120 s | Use a controlled peer or test router to drop probes or replies for prescribed windows, then restore traffic. Compare time to detect loss, reconnect on demand, and first payload delivery. Exercise screen-off suspend/resume, Wi-Fi/LTE handover and VPN stop/start. |

On a test handset with capture privileges, record SystemTun traffic and
physical-interface traffic separately by socket tuple. Distinguish probes,
ACKs and application-layer PINGs. Capture the physical stream at the test
server as a cross-check. Record CPU time, wakeups and suspend residency with
Perfetto or supported device counters, plus reconnect count, successful
post-idle reads/writes, missed notifications and median/tail delivery delay.
Use separate minimally instrumented runs for battery measurements; record
actual screen-off discharge or an external power meter over equal durations.
Report run-to-run spread and environmental differences alongside probe counts.

## How the HTTP/2 mode spends CPU

The HTTP/2 client writes a DATA frame, and flushes it to the connection, for
every read it makes from the request body. connect-ip-go used to feed it
through an `io.Pipe`, one packet per read, so every packet cost its own frame,
TLS record and write system call. It now queues capsules while the transport
is busy and hands them over together (`h2_body.go`), with nothing waiting on a
timer. Measured through a real endpoint with the probe workflow, client CPU per
gigabyte: upload 19.2s to 6.9s, download 32s to 23.7s, against QUIC's 21s.
Download stays dearer than upload because the inner TCP's acknowledgements go
out one at a time as data trickles in, and each is still a write.

## Updating from upstream

**Exclave.** An ordinary merge. The app diff is confined to the files any
protocol touches, plus `version.properties` (the application id, so this
installs beside the original), `buildSrc/Helpers.kt` and the two workflows.

**exclave-core.** Merge upstream into the fork's `masque` branch. Only two lines
are in shared files, so conflicts are unlikely: the entry in the outbound loader
map in `infra/conf/v4/v2ray.go` and the import in `main/distro/all/all.go`.
Everything else is `proxy/warpmasque`, `infra/conf/v4/warpmasque.go`, and the
netstack close fix. `proxy/http/capsule.go` is the exception: CONNECT-UDP was
rewritten on both sides, and the merged one is upstream's tunnel per
destination with this fork's buffered reads and batched writes. Then move the submodule and `go mod tidy` in `library/core`.

What does conflict, every time, is `go.sum` on both sides, and
`library/core/go.mod` in the app. Take upstream's dependency versions, keep the
two lines MASQUE adds (`connect-ip-go` and `httpsfv`), and let `go mod tidy`
settle the rest. Resolving `library/core/go.mod` by taking one side wholesale
drops the filesystem replace at the end of the file, and `tidy` then quietly
resolves against the upstream core instead of the submodule; put it back before
running tidy.

Watch the build tags too. Since Go 1.27, `golang.org/x/net/http2` is a thin
wrapper over net/http's own HTTP/2 client unless the build sets
`http2legacy`, which keeps x/net's original one. Upstream used the tag for a
while and dropped it in October 2026. The HTTP/2 mode runs on whichever one
the build picks and works on both: the endpoint takes a plain CONNECT, not the
extended one net/http refuses, and `ReadIdleTimeout` reaches net/http as
`SendPingTimeout`. The core's `masque.yml` workflow tests with the app's tags,
so keep the two in step when upstream changes them.

Watch for a quic-go bump. 0.60 to 0.61 replaced `http3.ParseCapsule` with a
stateful `http3.CapsuleParser`, which is why connect-ip-go is forked at all, and
the datagram and path MTU behaviour described above lives there too. 0.65 made
`HTTPStream` return an error as well, which broke connect-ip-go's build, and
moved restored transport parameters into an event of their own, which the
probe test reads. Build the core after every upstream merge: a quic-go bump
there arrives with "Update dependencies" and nothing else to warn of it.

**usque.** Its `api/masque.go` and `api/tunnel.go` are what this was derived
from, so a change there is worth reading, but do not depend on the module: it
brings cobra, water, netlink and a newer gvisor that conflicts with the one this
core pins. Two of the bugs fixed here exist upstream: `MaintainTunnel` writes
the ICMP answer from its reading goroutine, and the wait for the peer's HTTP/3
settings has no deadline of its own.

**connect-ip-go.** These commits on top of upstream, all worth sending back:

- the quic-go 0.61 capsule API, and 0.65's `HTTPStream`;
- the ICMP "packet too big" answer carried a constant 1280 instead of the
  peer's actual datagram limit, so a sender already at 1280 had nothing to
  shrink to and every full size packet was dropped and retransmitted unchanged
  forever, while small ones went through.

Keep the module path rename in its own commit so merges stay clean.

## Building

`git submodule update --init library/core/deps/exclave-core library/core/deps/libexclavecore` first; CI does this
explicitly rather than recursively, since the naive submodule is large.

A push to `dev-masque` builds one ABI and one flavour, which is a couple of
minutes; a manual run builds everything, for a release. The `legacy` flavour is
gone, and with it the KSP flake that only ever hit its tasks. Release builds are
signed with the debug identity when no keystore is configured, so re-sign before
publishing.

The Go side can be checked without an Android toolchain:

```
cd library/core
GOOS=android GOARCH=arm64 CGO_ENABLED=0 go build -tags with_clash \
    github.com/exclavenetwork/exclave-core/v5/main/distro/all
```

The app's `Fork regression tests` workflow tests the pinned core with the race
detector, including `common/speedtest`, and runs Android instrumentation tests
on an x86_64 emulator. They cover the fork's database migrations, speed result
writes concurrent with profile edits/deletions, WARP backup compatibility,
front/landing chains and cancellation when the speed test's view is destroyed.
The core's own MASQUE workflow also runs the speed test package.

With the Android SDK/NDK and Go Mobile installed, the same Android tests can be
run locally against an x86_64 emulator:

```
GOMOBILE_TARGET=android/amd64 ./run lib core debug
./gradlew :app:downloadAssets
ABI_FILTERS=x86_64 ./gradlew :app:connectedOssDebugAndroidTest
```

The Room schemas under `app/schemas` are packaged into the test APK so that
the migration tests validate the resulting schema as well as retained data.

## Left undone

- The two connect-ip-go fixes are not upstream yet, nor is the usque report.
- A url test starts an instance per proxy, and each builds its own tunnel to
  Cloudflare. That is how url test works, not something this outbound decides,
  but it makes the measurements pessimistic.
- Profile strings are English only.
