# Repository Notes for Tunnel Integration

This repository contains an Android Telegram client with in-process WireGuard
and AmneziaWG integrations.

## Feature Goal

Route Telegram traffic through a WireGuard or AmneziaWG server without using
Android `VpnService`, without creating a TUN interface on the device, and
without a device-level VPN session.

The current implementation supports UI-managed WireGuard and AmneziaWG profiles
in the existing proxy settings flow. Users can add profiles manually, import
standard WireGuard or AmneziaWG config files, scan config QR codes, persist
settings across app restarts, enable a tunnel before authorization, switch
between multiple tunnel profiles, and delete saved profiles.

Current routing shape:

```text
tgnet TCP traffic
  -> native tgnet tunnel TCP transport
  -> direct TCP socket API in wireguard-go tun/netstack
  -> UDP to configured WireGuard peer
  -> Telegram datacenters

WebRTC VoIP relay traffic
  -> native tunnel packet socket factory
  -> direct TCP/UDP socket API in wireguard-go tun/netstack
  -> UDP to configured WireGuard peer
  -> Telegram relay/datacenter

Private-call P2P traffic, when Telegram allows P2P
  -> native tunnel packet socket factory
  -> direct UDP socket API in wireguard-go tun/netstack
  -> UDP to configured WireGuard peer
  -> Telegram peer path
```

AmneziaWG uses the same direct tgnet TCP and VoIP TCP/UDP tunnel socket shape
through `amneziawg-go` tun/netstack, then sends obfuscated UDP to the configured
AmneziaWG peer.

## Hard Constraints

- Do not introduce Android `VpnService`, `Builder.establish()`, `/dev/tun`, or a
  device-level VPN session for this feature.
- Do not commit real WireGuard keys, endpoints, Telegram `APP_ID`, or Telegram
  `APP_HASH`.
- When a tunnel is user-enabled, tgnet and VoIP traffic selected for tunnel
  routing must fail closed. Do not add a silent direct fallback. Explicitly
  disabled tunnel-for-calls routing is a deliberate direct route.
- Existing proxy behavior must stay mutually exclusive with WireGuard and
  AmneziaWG through `NetworkRouteSettings`.
- Tunnel profiles must be stored with Android Keystore-backed encryption on
  supported devices. Do not add plaintext SharedPreferences fallback for
  profile private keys, preshared keys, endpoints, or AmneziaWG masking fields.
- On devices without Keystore-backed tunnel profile storage, UI must not
  enable/add/import/scan tunnel profiles. Stale enabled settings should remain
  fail-closed and disable-able.
- UDP ASSOCIATE is not implemented. Tunnel-routed VoIP UDP uses the direct
  tunnel socket API, not SOCKS5 UDP ASSOCIATE.

## Code Map

- Java configuration and orchestration:
  - `TMessagesProj/src/main/java/org/telegram/messenger/TunnelProtocol.java`
  - `TMessagesProj/src/main/java/org/telegram/messenger/TunnelConfigParser.java`
  - `TMessagesProj/src/main/java/org/telegram/messenger/TunnelManager.java`
  - `TMessagesProj/src/main/java/org/telegram/messenger/TunnelProxySettings.java`
  - `TMessagesProj/src/main/java/org/telegram/messenger/TunnelVoipRouting.java`
  - `TMessagesProj/src/main/java/org/telegram/messenger/WireGuardUserspaceConfig.java`
  - `TMessagesProj/src/main/java/org/telegram/messenger/WireGuardManager.java`
  - `TMessagesProj/src/main/java/org/telegram/messenger/TunnelController.java`
  - `TMessagesProj/src/main/java/org/telegram/messenger/WireGuardProxySettings.java`
  - `TMessagesProj/src/main/java/org/telegram/messenger/WireGuardVoipRouting.java`
  - `TMessagesProj/src/main/java/org/telegram/messenger/WireGuardProfile.java`
  - `TMessagesProj/src/main/java/org/telegram/messenger/WireGuardSettings.java`
  - `TMessagesProj/src/main/java/org/telegram/messenger/WireGuardSecureStore.java`
  - `TMessagesProj/src/main/java/org/telegram/messenger/WireGuardConfigParser.java`
  - `TMessagesProj/src/main/java/org/telegram/messenger/NetworkRouteSettings.java`
- UI:
  - `TMessagesProj/src/main/java/org/telegram/ui/ProxyListActivity.java`
  - `TMessagesProj/src/main/java/org/telegram/ui/WireGuardSettingsActivity.java`
  - `TMessagesProj/src/main/java/org/telegram/ui/LoginActivity.java`
  - `TMessagesProj/src/main/java/org/telegram/ui/DialogsActivity.java`
  - `TMessagesProj/src/main/java/org/telegram/ui/LaunchActivity.java`
  - `TMessagesProj/src/main/java/org/telegram/ui/CameraScanActivity.java`
- Telegram runtime proxy enforcement:
  - `TMessagesProj/src/main/java/org/telegram/tgnet/ConnectionsManager.java`
- Startup hook:
  - `TMessagesProj/src/main/java/org/telegram/messenger/ApplicationLoader.java`
- Shared Go tunnel runtime:
  - `TMessagesProj/jni/tg_tunnel/go/`
  - exports `tgWg*`, `tgAwg*`, and `tgTunnel*` from one
    `libtg-tunnel-go.so`
  - pinned AmneziaWG upstream module: `github.com/amnezia-vpn/amneziawg-go/v3 v3.1.20261116`
  - upstream Go requirement: `go 1.25.0`
  - `TMessagesProj/jni/CMakeLists.txt`
- JNI WireGuard runtime:
  - `TMessagesProj/jni/tg_wg/tg_wg_jni.cpp`
  - `TMessagesProj/jni/CMakeLists.txt`
- JNI AmneziaWG runtime:
  - `TMessagesProj/jni/tg_awg/tg_awg_jni.cpp`
  - `TMessagesProj/jni/CMakeLists.txt`
- Private VoIP routing:
  - `TMessagesProj/src/main/java/org/telegram/messenger/voip/Instance.java`
  - `TMessagesProj/src/main/java/org/telegram/messenger/voip/NativeInstance.java`
  - `TMessagesProj/src/main/java/org/telegram/messenger/voip/VoIPService.java`
  - `TMessagesProj/jni/voip/org_telegram_messenger_voip_Instance.cpp`
  - `TMessagesProj/build/generated/tunnel-tgcalls/tgcalls/Instance.h`
  - `TMessagesProj/build/generated/tunnel-tgcalls/tgcalls/TunnelPacketSocketFactory.cpp`
  - `TMessagesProj/build/generated/tunnel-tgcalls/tgcalls/v2/NativeNetworkingImpl.cpp`
  - `TMessagesProj/build/generated/tunnel-tgcalls/tgcalls/v2/InstanceV2ReferenceImpl.cpp`
  - `TMessagesProj/build/generated/tunnel-tgcalls/tgcalls/v2/InstanceV2CompatImpl.cpp`
- Group/live VoIP routing:
  - `TMessagesProj/src/main/java/org/telegram/ui/Stories/RtcLivePlayer.java`
  - `TMessagesProj/build/generated/tunnel-tgcalls/tgcalls/group/GroupInstanceReferenceImpl.cpp`
  - `TMessagesProj/build/generated/tunnel-tgcalls/tgcalls/group/GroupInstanceCustomImpl.cpp`
  - `TMessagesProj/build/generated/tunnel-tgcalls/tgcalls/group/GroupInstanceImpl.h`
  - `TMessagesProj/build/generated/tunnel-tgcalls/tgcalls/group/GroupNetworkManager.cpp`
  - `TMessagesProj/build/generated/tunnel-tgcalls/tgcalls/group/GroupNetworkManager.h`
- Patched VoIP source ownership:
  - `TMessagesProj/jni/tgcalls` is the pinned, unmodified upstream submodule.
  - `patches/tgcalls/series` and `upstream-revision` are the committed patch inputs.
  - `Tools/prepare-tgcalls.py` prepares the generated paths above; edit patches, not generated files.
- Build and static guards:
  - `TMessagesProj/build.gradle`
  - `TMessagesProj_App/build.gradle`
- Docs:
  - `docs/tunnel-integration.md`
  - `docs/tunnel-ui-configuration.md`
  - `docs/tunnel-testing.md`

## Runtime Invariants

- `TunnelManager` is the Java entry point. `WireGuardManager` is a compatibility
  facade. Keep runtime proxy selection centralized in `TunnelManager` and
  `TunnelController`.
- Native tunnel lifecycle work and reconnect attempts must run on the dedicated
  serial tunnel lifecycle queue, never on the Android UI thread. Do not hold the
  controller state lock across native start, stop, or network-refresh calls.
- Reconnect backoff resets after tgnet reports a successfully established tunnel
  TCP connection, not merely after the userspace runtime starts.
- Track concurrent tgnet tunnel TCP attempts per lifecycle generation. A failure
  for one destination or unsupported address family must not restart the runtime
  while another tunnel TCP attempt is pending or has succeeded. Restart only
  after the current attempt group has no success; alternate-address attempts
  must remain on the tunnel route and must never fall back to direct sockets.
- An unfinished tgnet tunnel TCP dial closed by timeout is a failed attempt,
  not an ordinary cancellation. Each admitted attempt has exactly one terminal
  result tied to its original lifecycle generation. Explicit suspension and
  route/lifecycle closure remain cancellations; late Go results cannot complete
  an attempt twice.
- A continuously failing TCP attempt group has a 20-second admission window
  from its first failure. After expiry without success, defer new starts on the
  tunnel route while admitted attempts drain; do not close their sockets to
  force recovery. Only restart after pending reaches zero without success.
  TCP success reopens admission and cancels recovery. Lifecycle changes must
  invalidate recovery timers. JNI admission returns boolean; rejected attempts
  must not increment pending or launch a Go dial.
- `NetworkRouteSettings` is the route-mode policy layer for proxy/tunnel mutual
  exclusion.
- `ConnectionsManager.setProxySettings(...)` must not clear or replace the
  native tunnel route while a tunnel is enabled.
- Ordinary proxy settings use `org.telegram.utils.proxy.ProxySettings`, including
  the persisted `proxy_type`. WEB proxy carrier startup must be gated by tunnel
  state; enabling a tunnel must stop the ordinary WEB carrier without clearing
  the native tunnel route. Delayed proxy rotation must not disable a tunnel.
- If tunnel startup, restart, or network-refresh recovery fails, apply blocked
  tunnel route state to all accounts instead of going direct.
- Network changes should call the native refresh path. If native bind refresh
  fails, restart the runtime and reapply proxy settings; if restart fails, fail
  closed.
- Keep the upstream Rust MTProto engine disabled for every account until it can
  enforce tunnel routing across live route changes.
- tgnet tunnel routing uses the direct native tunnel TCP transport, not a
  loopback SOCKS/HTTP proxy.
- Profile contents are encrypted separately from `mainconfig`; only route state
  such as enabled/current profile id and tunnel-for-calls belongs in global
  preferences.
- All AmneziaWG configuration fields are profile contents and must stay inside
  the encrypted profile blob, including the 3.0/3.1 fields and keepalive ranges.
- AmneziaWG profiles with no 3.0/3.1 fields must keep interoperating with 2.0
  peers, including profiles stored under the previous profile schema.
- Android bridge builds and host Go tests use `go` from `PATH` with
  `GOTOOLCHAIN=local`. Install Go compatible with `go.mod` in the environment;
  do not download or manage a separate Go toolchain during builds.
- Go module/cache output must stay outside `TMessagesProj/jni`; Android Gradle
  scans JNI folders recursively and may otherwise package dependency `.so`
  files.
- WireGuard and AmneziaWG must be built into one Go c-shared library
  (`libtg-tunnel-go.so`) so the app process has a single Go runtime. Do not
  reintroduce separate `libtg-wg-go.so` and `libtg-awg-go.so` libraries.
- Android Gradle native target filters must include `tmessages.49`, `tg-wg`,
  and `tg-awg`; `tg-tunnel-go` is built transitively by both JNI wrappers.
- Direct tunnel socket handles must be tied to the active runtime generation;
  stale handles from a stopped/restarted runtime must fail closed.
- Tunnel TCP writes must write complete protocol frames or fail; do not treat
  partial TCP writes as successful VoIP sends.

## Tunnel Logging

- All dedicated tunnel diagnostics (Java, tgnet, JNI, shared Go runtime/device
  errors and VoIP tunnel sockets) use `TG_TUNNEL_LOGS_ENABLED`, default `true`.
  Set the Gradle property to literal `true` or `false`; Gradle must propagate the
  same value to Java BuildConfig, CMake and the Go build.
- Tunnel logging must remain independent of general `LOGS_ENABLED` and debug or
  release build type. Disabled tunnel logs must stay off with app logging on;
  enabled tunnel logs must work with app logging off.
- Use the `Telegram/Tunnel` logcat tag and dedicated sinks, without routing back
  through app-wide FileLog or WebRTC logging gates. Do not log profile secrets
  or raw Java exception messages/stack traces that could contain profile data.
- Enabled tunnel logs go to both logcat and the shared asynchronous file sink
  (`libtg-tunnel-log.so`), which contains no Go runtime. Initialize it before
  tunnel startup. Keep `tunnel.log` and one rotated `tunnel.1.log` bounded to
  4 MiB each, with a bounded queue and explicit overflow markers.
- Export must drain queued records and copy a consistent snapshot on the file
  worker, then add both files to the normal log archive. Export controls must
  remain available with tunnel logging on and general app logging off. Clearing
  logs must use the file worker so an unlinked open file cannot swallow new logs.
- Canonical checks include native logger on/off coverage with each general-log
  state, queue drain/snapshot, concurrent writers, rotation and clear/reopen,
  Go logger on/off coverage and guards against bypassing the flag.
- Connection delay traces correlate tgnet phase/timer/close events and Go bridge
  first-I/O events by TCP attempt, account and lifecycle generation. Preserve
  that generation when a route changes. First socketpair write and full Go TCP
  write are separate milestones; neither proves peer acknowledgement. Aggregate
  blocked-route bursts per account and flush suppression on route transitions.
  Record IPv6 requested/effective/deferred state without profile data or payloads.

## UI Invariants

- Tunnel settings live in the combined proxy settings flow.
- The global IPv6 switch defaults to enabled and persists across restarts.
  When disabled, tgnet (including retries), SOCKS5/MTProto, native VoIP and
  WireGuard/AmneziaWG inner and outer connections must use IPv4 only. WEB
  proxy's WebView networking is explicitly exempt. Preserve saved profiles.
- Defer effective IPv6 policy changes and tunnel restarts while any native
  private/group/conference/live VoIP instance is alive; apply the latest
  requested setting after the last instance stops. Never interrupt calls for
  this switch. Load the saved policy before networking on process startup.
- The login/start screen must expose the proxy/tunnel settings entry before
  authorization.
- Enabling WireGuard or AmneziaWG disables ordinary proxy, proxy-for-calls, and
  proxy rotation.
- Enabling ordinary proxy disables the active tunnel first.
- Disabling a tunnel leaves ordinary proxy, proxy-for-calls, and proxy rotation
  disabled.
- `Use Proxy For Calls` must not be available while a tunnel is active.
- Ordinary proxy-for-calls is supported only for SOCKS5, not MTPROTO or WEB.
  TCP and raw reflector sockets must negotiate SOCKS5 CONNECT; ordinary proxy
  mode must disable UDP relay because UDP ASSOCIATE is unsupported. Tunnel UDP
  remains supported through the tunnel socket API.
- `Use Tunnel For Calls` must be available while a tunnel is active and must
  default to enabled for existing and new installs.
- Manual entry, config-file import, and QR-code import must use the same
  validation rules.
- Deleting a saved tunnel profile requires user confirmation.
- Deleting the active tunnel profile must stop the active runtime.
- Multiple `[Peer]` sections remain unsupported until runtime and UI support them
  deliberately.

## VoIP Invariants

- Tunnel-enabled private calls must ignore user proxy preferences.
- `Use Tunnel For Calls` controls tunnel socket routing for private-call P2P,
  relay, group/conference calls, and live/group streaming. It applies only to
  newly created VoIP sessions.
- Private-call P2P availability must follow Telegram's requested P2P value and
  must not be disabled by tunnel routing. When tunnel-for-calls is enabled,
  P2P host/reflexive UDP candidates must use the tunnel socket API, not direct
  device UDP.
- When tunnel-for-calls is enabled, private-call relay may use UDP or TCP, but
  both must use the tunnel socket API and must not bypass the tunnel.
- Tunnel-created VoIP proxies use `Instance.Proxy.PROTOCOL_TUNNEL`. Keep
  default/user `Instance.Proxy` behavior as SOCKS5 unless deliberately changing
  user proxy semantics.
- Native WebRTC paths must use `TunnelPacketSocketFactory` and the synthetic
  tunnel `NetworkManager` when a tunnel proxy is present. They must not call
  `BasicPortAllocator::set_proxy(...)` for tunnel proxies.
- Native WebRTC DNS resolution in tunnel mode must use the `tgTunnelLookupHost`
  bridge and tunnel netstack DNS, not the device/system resolver.
- Native private WebRTC paths must keep UDP/STUN and host/reflexive ICE
  candidates available when P2P is enabled, while routing their sockets through
  the tunnel socket API.
- If P2P is disabled, native private WebRTC paths must retain relay-only
  behavior by disabling UDP/STUN and filtering direct ICE candidates.
- Native group/live WebRTC paths must use tunnel sockets in tunnel mode.
- Telegram reflector TCP over tunnel must use the raw reflector framing
  (`0xeeeeeeee` prologue and little-endian 32-bit packet lengths), not generic
  WebRTC 16-bit TCP packet framing.
- WebRTC TLS socket wrapping for tunnel TCP sockets must use `SSLAdapter`
  over the Go tunnel TCP handle, not a device socket or a separate Go TLS stack.
  Raw reflector TCP does not use TLS wrapping.
- tgcalls patches must be reproducible from the pinned submodule. CMake and
  static guards must use the same prepared tree outside JNI sources. A revision
  mismatch or patch failure must stop the build, never select unpatched sources.
- Native clean tasks must not depend on tgcalls source preparation. Otherwise
  combined `clean` and assemble invocations can deadlock Gradle's producer/delete
  ordering for the generated sources under `build/`.
- Root `clean` must reclaim project build outputs, including module `build/`,
  native `.cxx/`/`.externalNativeBuild/`, `buildSrc/build/`, and project-owned Go
  caches. Use Gradle `Delete` without following symlinks; handle
  read-only Go cache directories before deletion. Keep host Go test caches under
  the module build directory. Do not delete SDK/NDK or shared Gradle caches.
- Audit private V2 custom, reference and compatibility paths, and both custom
  and reference group engines when changing socket or DNS routing.
- The Android build excludes the legacy network manager and native/WASM pump.
  Reintroducing either requires porting its tunnel policy before registration.
- Reflector factories must receive no device socket factory in tunnel mode.
- Private V2 reference and compatibility paths must retain TCP TURN servers
  with `?transport=tcp` when a proxy is present.
- WebRTC is a pinned submodule. Maintain its global IPv6 policy changes in
  `patches/webrtc` and compile its prepared translation units.
- Active VoIP sessions are not dynamically rerouted by UI toggles. New sessions
  read the current tunnel settings at creation time.

## Tests and Verification

Canonical tunnel commands:

Run exactly one of these commands according to the requested scope. Do not add
`-P` arguments for Telegram or signing properties; `TG_APP_ID`, `TG_APP_HASH`,
and `TG_RELEASE_*` are expected to be provided in the user's global
`gradle.properties`.

For no-emulator Java/Go and host C++ tunnel checks without APK packaging:

```bash
./gradlew --no-daemon tunnelCheck
```

For JNI/CMake/native changes or a complete debug APK check:

```bash
./gradlew --no-daemon tunnelPackageDebug
```

`tunnelPackageDebug` transitively runs `tunnelCheck`, the native APK packaging
verification, and the APK build. The lower-level `testTunnelGo`,
`verifyTunnelStaticGuards`, and `assembleAfatDebug` tasks are implementation
details, not alternative canonical commands.

Important details:

- `tunnelPackageDebug` is expected to run JVM unit tests, the shared WireGuard /
  AmneziaWG Go tests, static guards, and APK packaging verification.
- Static guards are part of the safety net. If an invariant intentionally
  changes, update tests, guards, docs, and this file together.
- Release CI runs `tunnelCheck` before release assembly and verifies the exact
  APK before publication with `Tools/verify-tunnel-apk.py`. Require ARM64 and
  complete tunnel JNI/shared Go/logger plus twidget libraries for every packaged
  ABI; reject Go build/cache entries and separate legacy Go runtimes. Verifier
  fixture tests run through the canonical checks.
- Long Gradle builds can take many minutes. Do not kill a running Gradle build
  unless explicitly asked.
- Canonical checks include host C++17 SOCKS5 handshake tests; `CXX` may select
  the host compiler (defaults to `c++`). Outputs must stay outside JNI sources.
- Prefer no-emulator coverage for glue logic. Real WireGuard/AmneziaWG server
  validation, packet captures, and active call checks belong to manual/device
  smoke testing.

## Documentation Policy

When changing this feature, update docs in the same change if behavior,
architecture, build commands, test coverage, or known risks change.
