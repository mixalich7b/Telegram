# Tunnel Integration

This build uses tgnet for every account. The server setting for the Rust MTProto
engine is ignored until its sessions support tunnel route changes.

## Purpose

Telegram traffic can be routed through WireGuard or AmneziaWG inside the
Telegram process, without Android `VpnService`, without `/dev/tun`, and without
a device-level VPN session.

Users manage both protocol types from the existing proxy settings flow. They can
add profiles manually, import config files, scan config QR codes, persist
settings across restarts, enable a tunnel before authorization, switch saved
profiles, and delete profiles.

The global `Use IPv6` preference is enforced in tgnet strategy selection and
socket boundaries, WebRTC device sockets/DNS/network enumeration, and the shared
Go runtime. IPv4-only tunnel startup filters local/DNS addresses and endpoints;
TCP dials use `tcp4`, UDP destinations and DNS answers are filtered, and a
dedicated IPv4 outer bind prevents IPv6 endpoint roaming. Policy changes
atomically retire the previous Go runtime policy and its socket handles before
the asynchronous restart, including when the toggle is quickly reversed. IPv6-only paths fail
closed without changing saved profiles or selecting a direct route. WEB proxy
is exempt. `NetworkAddressSettings` tracks all native VoIP instance lifetimes
and defers policy application/reconnect until the last active instance stops.

## Protocols

- WireGuard uses `wireguard-go` with `tun/netstack`.
- AmneziaWG uses `github.com/amnezia-vpn/amneziawg-go/v3 v3.1.20261116` with
  `tun/netstack` and requires Go 1.25 or newer. The runtime supports 3.0/3.1
  options and interoperates with 2.0 peers when these options are absent.

WireGuard and AmneziaWG use separate JNI wrappers backed by one shared Go
library, `libtg-tunnel-go.so`. The active profile selects the protocol runtime.

Reviewed upstream references:

- `https://github.com/amnezia-vpn/amneziawg-go`
- `https://docs.amnezia.org/documentation/amnezia-wg/`

## Routing

Both protocols use direct tunnel socket bridges for `tgnet` and WebRTC VoIP:

```text
tgnet TCP traffic
  -> native tgnet tunnel TCP transport
  -> direct TCP socket API in wireguard-go or amneziawg-go tun/netstack
  -> UDP to the configured peer
  -> Telegram datacenters

WebRTC VoIP relay and P2P traffic, when Use Tunnel For Calls is enabled
  -> Instance.Proxy.PROTOCOL_TUNNEL marker
  -> native TunnelPacketSocketFactory
  -> direct TCP/UDP socket API in wireguard-go or amneziawg-go tun/netstack
  -> UDP to the configured peer
  -> Telegram relay/datacenter/peer path
```

The app never creates an Android VPN session. When a tunnel is user-enabled,
tgnet and VoIP traffic selected for tunnel routing fail closed. Explicitly
disabled tunnel-for-calls routing is a deliberate direct route, not fallback
behavior.

## Route Policy

`NetworkRouteSettings` is the policy layer for route-mode changes.

- Ordinary proxy, WireGuard, and AmneziaWG are mutually exclusive.
- Enabling any tunnel disables ordinary proxy, proxy-for-calls, and proxy
  rotation.
- Enabling ordinary proxy disables the active tunnel first.
- Disabling a tunnel leaves ordinary proxy, proxy-for-calls, and proxy rotation
  disabled.
- `Use Tunnel For Calls` is persisted independently and defaults to enabled.
- If startup, restart, or native network refresh fails while a tunnel is enabled,
  the app applies blocked tunnel route state instead of going direct.
- On devices without Keystore-backed profile storage, add/import/scan/enable and
  profile selection actions are blocked. Stale enabled settings remain
  fail-closed and disable-able.

`ConnectionsManager.setProxySettings(...)` must preserve the native tunnel route
while a tunnel is enabled; user proxy or direct-route writes must not replace it.

Ordinary SOCKS5, MTPROTO and WEB proxies use `org.telegram.utils.proxy.ProxySettings`.
`NetworkRouteSettings` persists the complete settings, including `proxy_type`,
and calls `ConnectionsManager.setProxySettings(boolean, ProxySettings)`.
Account startup selects tunnel/blocked routing before considering a WEB carrier.
Proxy updates do not start a WEB carrier while a tunnel is user-enabled; enabling
a tunnel applies its route before stopping the ordinary WEB carrier, without a
native direct-route reset. Delayed rotation cannot enable an ordinary proxy while
a tunnel is enabled. WEB connection probes use a separate diagnostic transport;
they do not change the selected route or start the main carrier.

`ConnectionSocket.cpp` implements the tgnet tunnel bridge, socket-generation
checks and complete-write behavior.

## Patched VoIP Sources

Telegram 13 moves tgcalls into the pinned `TMessagesProj/jni/tgcalls` submodule.
Local routing changes live in `patches/tgcalls/0001-tunnel-routing.patch`, with
application order and expected commit in `series` and `upstream-revision`.
`Tools/prepare-tgcalls.py` exports committed sources and applies the patches into
`TMessagesProj/build/generated/tunnel-tgcalls`; it does not modify the submodule.

Gradle preparation, CMake/IDE configuration, and static guards share that tree.
Preparation validates the revision, patches and output content, serializes ABI
preparations, and fails on incompatible inputs instead of compiling unpatched
sources. CMake checks that the routed implementations are actual target inputs.
Telegram 13.4.6 uses the pinned WebRTC m159 submodule. CMake applies
`patches/webrtc` to the three WebRTC sources that implement socket, network
enumeration and DNS address-family policy. The remaining WebRTC sources compile
directly from the submodule. See `patches/tgcalls/README.md` for upstream updates.

## Java Architecture

The public Java entry point is protocol-neutral:

- `TunnelManager`: start/stop/select/save/delete/import, active proxy settings,
  network changes, and support gating.
- `TunnelProtocol`: `WIREGUARD` and `AMNEZIA_WG`.
- `TunnelConfigParser`: protocol-neutral parser wrapper.
- `TunnelProxySettings` and `TunnelVoipRouting`: tunnel marker metadata and VoIP
  route policy.
- `WireGuardManager`, `WireGuardProxySettings`, and `WireGuardVoipRouting`:
  compatibility facades for older call sites.

The existing `WireGuardProfile`, `WireGuardSettings`,
`WireGuardSecureStore`, `WireGuardConfigParser`, and
`WireGuardUserspaceConfig` classes remain the storage/parser/config-generation
implementation. They now carry both WireGuard common fields and AmneziaWG fields
to avoid a high-risk rename across UI and persistence code.

`TunnelController` owns runtime start/restart/stop, fail-closed tunnel route
application, reconnect backoff, and network-refresh recovery. Potentially
blocking native lifecycle operations run on a dedicated serial
`tunnelLifecycleQueue`; callers immediately receive a blocked tunnel route until
runtime startup or refresh completes.

Runtime startup does not count as a successful network connection. The tgnet
socket path reports `onTunnelTcpConnected` only after a tunnel TCP handle has
been attached to the socket. That callback resets reconnect backoff. A runtime
that repeatedly starts but cannot establish tgnet TCP connections therefore
continues through the configured backoff sequence.

tgnet can try several datacenter addresses and address families concurrently.
The socket path reports start, success, failure, and cancellation for each
tunnel TCP attempt. `TunnelController` aggregates those events per lifecycle
generation: one failed destination, including an IPv6 `no route to host` from
an IPv4-only profile, does not stop the runtime while another attempt is pending
or has succeeded. A 250 ms settlement window lets a sequential alternate-address
attempt join the same failed group. Every alternate attempt still uses the Go
tunnel socket API; aggregation never permits a direct socket fallback.
An unfinished dial terminated by tgnet's own timeout counts as failure rather
than cancellation. A shared native completion guard assigns exactly one result
to each admitted attempt and retains its original lifecycle generation;
suspension/explicit closure remains cancellation. The Go dial can finish later
without delivering a second result.

The first failure starts an independent 20-second recovery window. If repeated
replacement attempts keep the unsuccessful group alive until that window
expires, the controller temporarily stops admitting new dials while existing
ones drain under their original deadlines. Boolean JNI admission is decided
atomically with incrementing the pending counter, before any Go dial starts.
Rejected attempts receive a transient tunnel-only error and do not generate
aggregate terminal callbacks. The route stays active for admitted attempts;
success cancels recovery and reopens admission. With pending=0 and no success,
the existing settlement/lifecycle/backoff recovery runs. Lifecycle changes
invalidate both deadline and settlement tasks. The 20-second budget bounds
admission, not total reconnect time, and leaves the Go connect timeout unchanged.
`TunnelManager` selects the native runtime from the active profile protocol.

Builds with `TG_TUNNEL_LOGS_ENABLED=true` (the default) emit `tunnel_trace` events at runtime activation or successful
network refresh, native route application, each direct tunnel TCP attempt,
aggregate attempt decisions, and the first current-datacenter MTProto packet
per active route generation. Attempt and lifecycle identifiers correlate
concurrent work; monotonic elapsed values separate tunnel TCP dial latency from
tgnet/MTProto readiness latency without logging tunnel profile secrets or
request payloads. All dedicated Java, tgnet, JNI, Go and VoIP tunnel diagnostics
use the same build flag and the `Telegram/Tunnel` logcat tag, independently of
`LOGS_ENABLED`. Set `TG_TUNNEL_LOGS_ENABLED=false` in `gradle.properties` to
silence them, including when general app logging is enabled. Tunnel logs bypass
the application's file log sink and use a dedicated shared asynchronous sink
in `libtg-tunnel-log.so`. It records all sources into `tunnel.log`, rotates at
4 MiB with one backup, and supplies consistent snapshots to the existing log
export. Export remains available when only tunnel logging is enabled. This
small native library contains no Go runtime; `libtg-tunnel-go.so` remains the
only Go runtime in the process.

## Profile Storage

Route state lives in global `mainconfig`:

- `tunnel_enabled`
- `tunnel_current_profile_id`
- `tunnel_voip_enabled`

Legacy `wireguard_enabled` and `wireguard_current_profile_id` are still read and
written during the compatibility period.

Profile contents live in `wireguard_secure` as an encrypted serialized blob
protected by Android Keystore and `AES/GCM/NoPadding`. Android API 23 or newer
is required for profile storage support. There is no plaintext
SharedPreferences fallback.

Encrypted profile schema v3 adds the 3.0/3.1 fields and a keepalive range.
Schema v2 profiles retain their AmneziaWG 2.0 settings and scalar keepalive.
Schema v1 profiles are read as `protocol=WIREGUARD`.

Sensitive profile contents include:

- private key and preshared key;
- peer endpoint;
- local addresses, DNS, allowed IPs, MTU, keepalive;
- all AmneziaWG options, including the header protection key.

Do not log sensitive fields, show them in profile lists, store them in plaintext
preferences, or commit real profiles.

## Config Parsing

Only one `[Interface]` and one `[Peer]` section are supported. Multiple peers
remain unsupported until runtime and UI support them deliberately.

Common WireGuard fields:

```ini
[Interface]
PrivateKey =
Address =
DNS =
MTU =

[Peer]
PublicKey =
PresharedKey =
AllowedIPs =
Endpoint =
PersistentKeepalive =
```

AmneziaWG interface fields:

```ini
Jc =
Jmin =
Jmax =
S1 =
S2 =
S3 =
S4 =
H1 =
H2 =
H3 =
H4 =
I1 =
I2 =
I3 =
I4 =
I5 =
HeaderProtectionKey =
ContentPaddingAddition =
RekeyAfterTime =
RekeyTimeout =
RejectAfterTime =
KeepaliveTimeout =
MaxHandshakeAttempts =
RandomTrailers =
DisableCookies =
```

`HeaderProtectionKey`, `ContentPaddingAddition`, the five timing options and
the `[Peer]` `PersistentKeepalive` range come from the [3.0 changelog](https://github.com/amnezia-vpn/amneziawg-go/commit/457d920).
`RandomTrailers` and `DisableCookies` come from the [3.1 changelog](https://github.com/amnezia-vpn/amneziawg-go/commit/1f50ad7).

Parser behavior:

- comments beginning with `#` or `;` are accepted;
- whitespace is trimmed;
- `Address`, `DNS`, and `AllowedIPs` are comma-separated;
- endpoints can use domains, IPv4 addresses, or bracketed IPv6 addresses;
- automatic import sets `protocol=AMNEZIA_WG` when any AmneziaWG-specific
  interface field or a `PersistentKeepalive` range is present;
- standard configs without AmneziaWG keys remain `protocol=WIREGUARD`;
- forced AmneziaWG parsing can create an AmneziaWG profile from a standard
  WireGuard-shaped config;
- forced WireGuard parsing rejects AmneziaWG keys instead of silently dropping
  obfuscation settings.

Validation:

- common WireGuard keys, endpoint, addresses, allowed IPs, and MTU use
  existing validation. WireGuard keepalive uses a scalar in `0..65535`;
- if any junk-packet field is set, `Jc`, `Jmin`, and `Jmax` must all be positive
  and `Jmin <= Jmax`;
- `S1..S4` must be non-negative;
- `H1..H4` accept an unsigned 32-bit value or `start-end` with `start <= end`;
- non-empty `H1..H4` ranges must not overlap;
- `I1..I5` follow the pinned `amneziawg-go` custom packet grammar: `b`, `t`,
  `r`, `rd`, `rc`, `d`, `ds`, and `dz` tags. `b` requires even-sized hex and
  `r`/`rd`/`rc`/`dz` lengths are bounded by Java validation;
- `HeaderProtectionKey` is Base64 for a 32-byte key. Header protection requires
  each of `S1`–`S4` to be at least 12 bytes. The key must match on both peers;
- content padding, timing options and AmneziaWG keepalive accept an unsigned
  32-bit scalar, an inclusive `start-end` range, or `off`;
- `RandomTrailers` and `DisableCookies` accept `on`/`off`, `true`/`false` or
  `1`/`0`. Both peers need matching `RandomTrailers` settings.

AmneziaWG UAPI device keys are emitted before the first `public_key=` line,
because `public_key` switches the upstream UAPI parser from device configuration
to peer configuration. The header key is converted to hex. `PersistentKeepalive`
is emitted with the peer fields. An unset 3.x option is omitted and uses the
upstream default. Profiles with only 2.0 settings emit the previous UAPI shape.

Domain peer endpoints are resolved by the Go runtime to `IP:port` before calling
the upstream UAPI parser. DNS resolution failure keeps startup failed and
therefore fail-closed. Retryable runtime failures automatically schedule a
fail-closed reconnect loop with backoff delays of 1s, 2s, 2s, 3s, 3s, 5s,
5s; if the runtime still cannot recover after that sequence, the
sequence starts again from 1s. Validation failures such as a missing profile are
not retried.

When all tgnet tunnel TCP attempts in the current group fail while the native
tunnel route is active, the route is blocked, the current runtime is stopped,
and the same reconnect backoff is used. The native route remains blocked until a
retry starts the runtime successfully and reapplies tunnel settings. A failure
of only one destination or address family closes that connection only and lets
tgnet continue alternate-address attempts through the same tunnel runtime.

## Native Runtime And Build

Native libraries:

- `libtg-wg.so`: JNI/C++ wrapper for WireGuard.
- `libtg-tunnel-go.so`: shared Go bridge for WireGuard and AmneziaWG.
- `libtg-awg.so`: JNI/C++ wrapper for AmneziaWG.

WireGuard and AmneziaWG share one Go `c-shared` library. Loading two independent
Go shared libraries in the same Android process can corrupt the Go runtime when
users switch between protocol profiles, so `libtg-wg-go.so` and
`libtg-awg-go.so` must not be rebuilt or packaged. The shared bridge is built
with a linker version script that exports only `tgWg*`, `tgAwg*`, and
`tgTunnel*` C API symbols; Go runtime and cgo helper symbols remain local.

Android bridge builds and host Go tests use `go` from `PATH`. Install Go compatible
with the module’s `go.mod` (currently at least 1.25.0) before running Gradle. Both
paths set `GOTOOLCHAIN=local`, so an incompatible toolchain fails rather than
downloading another Go version. Android builds retain module/build caches in the
native build directory; they do not download or manage a Go toolchain.
Android Gradle native target filters explicitly build `tmessages.49`, `tg-wg`,
and `tg-awg`; the shared `tg-tunnel-go` target is built transitively by the two
JNI wrappers.

Bridge behavior shared by both protocols:

- `netstack.CreateNetTUN`;
- direct TCP tunnel socket exports for tgnet;
- direct TCP/UDP tunnel socket exports for WebRTC VoIP;
- tunnel DNS lookup export for native WebRTC hostname resolution;
- endpoint DNS preprocessing;
- bind refresh on network change;
- host-side endpoint and tunnel socket tests.

Go module/cache output must stay outside `TMessagesProj/jni`; Android Gradle
scans JNI directories recursively and may otherwise package dependency shared
objects or cache files.

`./gradlew --no-daemon tunnelPackageDebug` verifies that tunnel libraries are
present for every supported ABI and that Go cache/module artifacts are absent
from the APK. This is the canonical packaging command; it also runs the
canonical no-emulator tunnel checks first.

## VoIP

New private/group/live VoIP sessions read
`TunnelManager.getVoipProxySettings()` at creation time.

Tunnel VoIP behavior:

- Java passes an internal `Instance.Proxy.PROTOCOL_TUNNEL` marker, not a
  loopback proxy endpoint;
- private calls ignore user proxy preferences while a tunnel is active;
- `Use Tunnel For Calls` controls private P2P, private relay,
  group/conference, and live/group streaming routing and defaults to enabled;
- Telegram-authorized private P2P remains enabled, but host/reflexive UDP
  candidates use the tunnel socket API while tunnel-for-calls is enabled;
- private relay may use UDP or TCP while tunnel-for-calls is enabled; both
  socket types go through `TunnelPacketSocketFactory`;
- native WebRTC paths use `TunnelPacketSocketFactory` and a synthetic tunnel
  `NetworkManager` instead of `BasicPortAllocator::set_proxy(...)` for tunnel
  proxies;
- WebRTC hostname resolution in tunnel mode uses the Go tunnel netstack DNS via
  `tgTunnelLookupHost`;
- private paths keep UDP/STUN and host/reflexive ICE candidates when P2P is
  enabled, with all sockets opened through the tunnel bridge;
- private paths retain relay-only filtering when P2P is disabled;
- group/live paths use the same tunnel socket factory in tunnel mode;
- reflector TCP over tunnel uses Telegram raw TCP framing, while TURN TCP keeps
  STUN/TURN framing;
- WebRTC TLS socket wrapping in tunnel mode uses `SSLAdapter` over the Go
  tunnel TCP handle; raw reflector TCP does not use TLS wrapping;
- V2 reference and compatibility networking keep TCP TURN servers with
  `?transport=tcp` when a tunnel or ordinary proxy is present.

Android registers the V2 custom and reference private call implementations.
Both group engines (custom and PeerConnection reference) receive the session's
tunnel selection, including calls created by `RtcLivePlayer`. RTMP broadcast
parts are fetched through tgnet. The Android source list no longer builds the
legacy private network manager or the native/WASM call pump.

Ordinary SOCKS5-for-calls uses CONNECT for both WebRTC TCP and raw reflector
TCP. It suppresses UDP relay and P2P candidates because UDP ASSOCIATE is not
implemented. Tunnel proxies retain UDP and Telegram-authorized P2P. A rejected
proxy handshake fails the socket instead of dialing the relay directly.

Active sessions are not dynamically rerouted by UI changes. UDP ASSOCIATE is not
implemented; tunnel VoIP UDP uses the direct tunnel socket bridge instead.

## Key Files

- Java runtime/settings:
  `TunnelManager`, `TunnelProtocol`, `TunnelProxySettings`, `TunnelVoipRouting`,
  `TunnelConfigParser`, `WireGuardManager`, `TunnelController`,
  `WireGuardSettings`, `WireGuardSecureStore`, `WireGuardProfile`,
  `WireGuardConfigParser`, `WireGuardUserspaceConfig`, `NetworkRouteSettings`.
- UI:
  `ProxyListActivity`, `WireGuardSettingsActivity`, `LoginActivity`,
  `DialogsActivity`, `LaunchActivity`, `CameraScanActivity`.
- Tgnet enforcement:
  `ConnectionsManager`.
- Shared Go native runtime:
  `TMessagesProj/jni/tg_tunnel/go/`.
- WireGuard JNI wrapper:
  `TMessagesProj/jni/tg_wg/tg_wg_jni.cpp`.
- AmneziaWG JNI wrapper:
  `TMessagesProj/jni/tg_awg/tg_awg_jni.cpp`.
- VoIP routing:
  `VoIPService`, `Instance`, `NativeInstance`, `LivePlayer`, native `tgcalls`
  network managers.
- Build and guards:
  `TMessagesProj/build.gradle`, `TMessagesProj_App/build.gradle`,
  `TMessagesProj/jni/CMakeLists.txt`.

## Known Limits

- UDP ASSOCIATE is not implemented.
- Multiple `[Peer]` sections are unsupported.
- Non-`tgnet` networking beyond audited VoIP/live paths must be reviewed before
  being treated as mandatory tunnel-routed.
- `wireguard-go` and `amneziawg-go` increase binary size and CPU overhead.
- Real WireGuard and AmneziaWG server validation is required for release
  confidence.
- License review is required for tunnel dependencies.

See `docs/tunnel-ui-configuration.md` for UI behavior and
`docs/tunnel-testing.md` for verification.
