# Tunnel Testing

## Canonical Commands

Run exactly one command according to the requested scope. The Telegram and
signing properties are prerequisites supplied in the user's global
`gradle.properties`; do not pass them through `-P` arguments or modify them.

For no-emulator Java/Go and host C++ tunnel checks without APK packaging:

```bash
./gradlew --no-daemon tunnelCheck
```

For JNI/CMake/native changes or a complete debug APK check:

```bash
./gradlew --no-daemon tunnelPackageDebug
```

`tunnelPackageDebug` transitively runs `tunnelCheck`, the native APK packaging
verification, and the APK build. The lower-level Gradle tasks are implementation
details, not alternative canonical commands.

The release workflow runs `clean`, then the canonical `tunnelCheck`, then
`assembleAfatRelease`. Before copying the APK to history/latest it runs
`Tools/verify-tunnel-apk.py --abi arm64-v8a` against that same APK. Missing
WireGuard/AmneziaWG wrappers, the shared Go runtime, the tunnel log sink or
`libtwidget.so` stop publication. Every additional packaged ABI must also have
all five libraries; Go cache/build entries and separate legacy Go runtimes
are rejected. Python 3, a host C++17 compiler and Go compatible with the module's
`go.mod` (currently at least 1.25.0) must be available on `PATH` on the self-hosted
runner for both `tunnelCheck` and Android builds. Both use `GOTOOLCHAIN=local`;
install Go in the runner environment before invoking Gradle. Builds do not
download a Go toolchain.

The CI image in `.github/runner/Dockerfile` installs Go 1.26.4 under
`/usr/local/go` and adds its `bin` directory to `PATH`. Override `GO_VERSION`
with a Docker build argument to update it. Rebuild and recreate the runner
container after changing the image; `entrypoint.sh` prints the installed Go
version at startup.

Only the CI release command loads `Tools/ci-target-abi.init.gradle` through
`--init-script`. It requires `android.buildOnlyTargetAbi=true` and a supported
comma-separated `android.injected.build.abi` list, and sets the app's
`ndk.abiFilters` during DSL finalization. CI passes `arm64-v8a`, so dependency
AARs cannot add partial ARMv7/x86/x86_64 payloads. Missing or unsupported target
ABIs fail configuration. Ordinary builds do not load the script and retain
all four supported ABIs.

## Automated Coverage

IPv6 policy regression tests cover global native strategy clamping and literal
rejection, Go endpoint/DNS/TCP/UDP selection, local/DNS profile filtering, retirement
of old runtime handles during policy changes, bidirectional IPv4 outer-bind
send/receive and close/reopen for both protocols, and Java deferred
application across overlapping VoIP instances and reversed UI toggles. They run
through the canonical checks. Device smoke checks should additionally cover
mixed-family and IPv6-only proxy/peer endpoints, P2P/relay/group/live calls,
switching during calls, restarting the app, and the explicit WEB proxy exception.

APK verifier fixture tests under `Tools/tests/test_verify_tunnel_apk.py` run
through `tunnelCheck`. They cover ARM64-only and multi-ABI archives, each missing
library, missing required ABI, incomplete additional ABIs, forbidden Go outputs
and invalid ZIP archives.

Preparation tests under `Tools/tests/test_prepare_tgcalls.py` run through the
canonical command. They exercise a real temporary Git repository: clean and
repeated preparation, dirty upstream isolation, changed patches, missing/edited
outputs, revision mismatch, unapplicable patches, concurrent preparation, and
preparation inside a parent repository. Static guards read the prepared sources
that CMake compiles, not old copies under `jni/voip/tgcalls`.

After upstream merges, synchronize submodules to their recorded gitlinks with
`git submodule update --init --recursive` before running the canonical check.
An older local submodule checkout can otherwise hide a patch-base mismatch that
fails on a clean checkout or CI.

Device smoke tests should include IPv4-only profiles with dual-stack relays,
private custom and reference video calls, camera enable/disable and P2P on/off.
Check both call directions and group/live playback with WireGuard and AmneziaWG.
Native compilation and static guards validate the integration shape; they do not
prove connectivity to a real server or successful call negotiation.

Native configure/build tasks must prepare tgcalls, while `externalNativeBuildClean*`
tasks must not. Making cleanup generate files under `build/` blocks Gradle's
producer/delete ordering when `clean` and assemble run in one invocation.
`./gradlew clean` removes root/module `build/` directories, `buildSrc/build/`,
and native staging trees (`.cxx/` and legacy `.externalNativeBuild/`). This includes
APKs, object files, generated tgcalls sources and Go module/build caches.
Host Go test caches also live under the module's `build/` directory. The next
build downloads Go modules again; the Go installation from the environment
remains intact. Gradle's project state and shared dependency caches, Android SDK/NDK and
source submodules remain build inputs and are not deleted.

Cleanup uses Gradle `Delete` tasks, makes read-only Go cache directories writable,
and never follows symlinks. Permission failures identify the affected path.
A qualified module clean only removes that module's build outputs;
both `clean` and `:clean` at the repository root cover all modules.

JVM unit tests under `TMessagesProj/src/test/java` cover:

- userspace config generation and key validation;
- WireGuard and AmneziaWG parser detection, forced-protocol behavior, validation
  errors, and UAPI output;
- profile serialization, encrypted envelope behavior, AmneziaWG 3.1 schema
  round trips, and decoding stored WireGuard and AmneziaWG 2.0 profiles;
- controller startup, restart, network refresh, fail-closed behavior, and
  aggregation of parallel/sequential tunnel TCP attempts for IPv4-only profiles;
- eight concurrent download TCP attempts retain the runtime while pending or
  successful; an all-failed group restarts only after the last failure settles;
- repeated route updates across all accounts retain a blocked enabled tunnel
  after native failure or a missing profile, until explicit disable;
- tunnel marker metadata;
- VoIP route policy for direct, enabled/disabled tunnel-for-calls, active
  tunnel, blocked tunnel, and tunnel-routed P2P cases.

Go bridge tests cover:

- address and endpoint parsing;
- domain endpoint preprocessing to `IP:port` and DNS failure reporting;
- direct TCP tunnel socket exports for tgnet;
- direct TCP/UDP tunnel socket exports for WebRTC VoIP;
- tunnel DNS lookup, complete TCP writes, and stale runtime-generation socket
  rejection;
- network-change handling through fake bind refreshes;
- AmneziaWG UAPI acceptance with 2.0 options and with every 3.0/3.1 option;
- bidirectional UDP payload transfer using two local AmneziaWG peers with
  header protection, content padding and random trailers enabled.

The Gradle Go test tasks keep `GOCACHE` and `GOMODCACHE` under the Gradle
user home directory, never under `TMessagesProj/jni`.

## Tunnel Connection Trace

All dedicated tunnel logs use the independent build property
`TG_TUNNEL_LOGS_ENABLED` (default `true`), in both debug and release builds.
Set it in the user or project `gradle.properties` before building:

```properties
TG_TUNNEL_LOGS_ENABLED=true
```

Use `false` to disable them. Only literal `true` and `false` are accepted.
Gradle passes the same value to Java BuildConfig, CMake and the shared Go
library; standalone CMake uses the same-named ON/OFF option. Rebuild and install
the APK after changing it. This flag has no dependency on `LOGS_ENABLED`, the
Telegram logging menu or the build type. It controls Java lifecycle/storage
logs, tgnet tunnel TCP/MTProto events, JNI bridge errors, Go bridge/device errors,
and dedicated VoIP tunnel socket logs. Turning general app logging on cannot
re-enable these logs when the tunnel flag is false.

Tunnel diagnostics go to logcat under `Telegram/Tunnel` and to the dedicated
`tunnel.log` in the app's normal logs directory. Java, tgnet, JNI, Go and VoIP
share one asynchronous native file worker (`libtg-tunnel-log.so`, with no Go
runtime), independent of Telegram's FileLog. It starts before tunnel startup;
filesystem writes do not run on lifecycle, tgnet or UI threads. Capture logcat
with:

```bash
adb logcat -v threadtime 'Telegram/Tunnel:D' '*:S'
```

The file uses UTC timestamps and severity, appends across restarts, and rotates
at 4 MiB into `tunnel.1.log` (at most 8 MiB of retained logs). A bounded queue
holds up to 1024 pending messages; overload is reported by a
`file_log_overflow dropped=...` record. Abrupt process termination can lose queued
file records; logcat is emitted immediately. File I/O failures are reported in
logcat without disrupting tunnel routing.

Settings → Debug → Send Logs / Send Last Logs includes both tunnel files with
ordinary logs, even when general app logging is off. Export drains preceding
queued records and copies both files on the file worker before building the
ZIP; new traffic and rotation cannot change that snapshot. The usual 24-hour
filter still applies to Send Last Logs. Temporary snapshots are deleted after
export. Clear Logs clears the tunnel files on their worker and allows later
records to create a new file. When the build flag is false, no new tunnel files
are created; previously saved files can still be exported or cleared.

Start capture before reproducing the delay; add `-d` to dump the retained logcat
buffer, or redirect output to a file to preserve a long reproduction. These logs
cover both WireGuard and AmneziaWG. They include:

- `lifecycle_queued`, `lifecycle_begin`, `lifecycle_end`: operation, generation,
  queue wait (`queue_wait_ms`), and execution duration (`elapsed_ms`);
- `runtime_starting`, `native_start_begin`, `native_start_result`: startup,
  native status code and duration (including config construction, library loading,
  peer endpoint DNS resolution and runtime creation);
- `runtime_failed`: reason, generation, retryability and blocked route;
- `runtime_stop_begin`, `runtime_stopped`, `runtime_stop_failed`: shutdown timing;
- `network_refresh_begin/result/failed`: bind refresh timing, status, and restart
  decision after failure;
- `reconnect_scheduled`, `reconnect_timer_fired`, `reconnect_started/cancelled`:
  requested delay (`delay_ms`), actual wait (`actual_wait_ms`), and schedule ID;
- existing `runtime_active/refreshed` and `tcp_attempt_*` events;
- `tcp_connected_timing`: time since runtime activation or refresh
  (`route_elapsed_ms`), not the duration of an individual TCP dial.

Durations use a monotonic clock. `runtime_active` means local runtime startup,
not a completed peer handshake; `tcp_attempt_connected` confirms a tunnel TCP
connection. A begin event without a result identifies work still in progress.
Large queue wait means earlier lifecycle work is blocking; large native startup
means config/library/DNS/runtime work; large TCP wait points to the peer/network
or netstack. Native startup status `-10` identifies peer endpoint DNS failure.
Java exceptions expose their type without exception messages or stack traces
that might contain profile data. Native tgnet's per-attempt TCP timing and
MTProto readiness follow the same tunnel build flag and use the same tag.

Timeout recovery checks also cover the native attempt's single terminal result:
an unfinished dial closed with tgnet timeout is `tcp_dial_failed` with
`source=tgnet_timeout`; a Go dial error uses `source=go_connect_failed`, and an
unfinished socket setup/I/O error uses `source=socket_error`. Explicit closure
or suspension remains cancelled. A timeout after a connected result does not
report the initial attempt again. A late Go timeout can still appear as a Go
error after tgnet logically ended the dial; it must not duplicate the aggregate
callback. No shorter Go timeout or direct fallback is introduced.

`tcp_recovery_window` records the first failure's 20-second admission budget.
Ordinary failed groups can recover earlier through the existing 250 ms
settlement. New retries can cancel settlement, but cannot extend the recovery
window. `tcp_recovery_draining` marks expiry without success: new attempts are
deferred with a transient tunnel-only error, while admitted attempts keep their
existing deadlines. `tcp_attempt_deferred` is logged once per episode;
`tcp_recovery_drained` and `tcp_recovery_cleared` include the total deferred count.
The runtime is not stopped until pending=0 and no attempt in the group has
succeeded. A success during draining immediately reopens admission and cancels
recovery. `tcp_recovery_cleared` records `tcp_success` or `lifecycle_reset`.
The window is not a maximum reconnect duration: draining, settlement, backoff,
runtime startup and Android scheduling may add time.

Host C++ tests exercise timeout/cancellation classification, original generation
identity, duplicate/late results, and competing terminal completions. JVM tests
exercise overlapping four-account groups, success during draining, ordinary
cancellation, stale recovery tasks after disable/refresh/restart, concurrent
admission at expiry and admission exceptions without leaked pending counts.

Connection phase diagnostics extend this trace:

- `ipv6_policy` records `requested`, `effective`, `deferred` and a fixed reason
  (`startup`, `requested`, `last_session_ended`, `applied`). `requested` describes
  the policy decision; `applied` follows native policy application. Call deferral
  can leave requested/effective values different. Native `route_state` and
  `address_selected` include `ipv6_enabled`; `address_family_rejected` explains
  a policy rejection without printing an address.
- `lifecycle_request` identifies network change or the fixed restart initiator
  (`ENABLE`, `PROFILE_SELECTED`, `PROFILE_SAVED`, `IPV6_POLICY_CHANGED`,
  `EXPLICIT`) and the resulting lifecycle generation.
- `connection_start`, `connection_tcp_ready`, `tgnet_connected`,
  `tgnet_first_write`, `tgnet_first_read`, and `connection_mtproto_ready` follow
  one socket attempt. `attempt`, `account`, and `generation` correlate with the
  existing `tcp_dial_*` events. `dc` and `type` identify the datacenter and native
  connection type. The trace retains the attempt's original lifecycle generation
  even after the account route changes.
- `elapsed_ms` is measured from attempt start; `tcp_elapsed_ms`,
  `write_elapsed_ms`, and `read_elapsed_ms` measure time since TCP completion,
  first successful socket write, and first read respectively, or `-1` if that
  phase has not happened. `phase` describes the furthest observed phase.
- tgnet's socket in tunnel mode is a local socketpair: `tgnet_first_write` means
  bytes entered that local bridge. `bridge_first_write` follows the first full
  Go tunnel TCP write; it is not an acknowledgement from Telegram.
  `bridge_first_read` follows the first positive Go tunnel TCP read.
  Bridge events report their own thread's result and elapsed time using the
  same monotonic clock; thread scheduling can reorder their log records.
- `connection_closed` records numeric `reason` and `error` before cleanup.
  `connection_timeout`/`timeout_details` record idle duration, configured timeout
  and whether tgnet was notified of TCP connection establishment.
  `socket_read_failed`/`socket_write_failed` preserve the syscall error code;
  `bridge_write_failed`/`bridge_read_end` report Go API results and whether the
  handle was already closing. A Go API result is not a system errno.
- `tgnet_state` accompanies connection, suspension, disconnection and retry
  decisions. It records network availability, handshake state, pending requests,
  failure/retry counts, address flags, and tgnet's separate connection generation.
  `address_retry_advance` marks address/port rotation; fixed `reconnect_*` event
  names distinguish transport errors, malformed headers/framing, decryption
  failure and session recreation. `mtproto_transport_error` adds only the numeric
  transport error, never packet contents or key/session identifiers.
- `tgnet_retry_scheduled`/`tgnet_retry_delay`, `tgnet_retry_fired`, and
  `tgnet_retry_cancelled` expose timer decisions; fired events compare requested
  `delay_ms` with `actual_wait_ms`. Timers and route selection are unchanged.
- `route_blocked` replaces the repetitive `tunnel route is blocked` message.
  It reports at most once per second per account while blocked;
  `route_blocked_summary` counts suppressed repetitions and flushes on route
  transitions, including generation changes. This state is independent of IPv6.

For a fast TCP dial followed by slow readiness, compare the first-write event
with `connection_tcp_ready`, the first-read event with the first write, and
readiness with the first read. For example, immediate write followed by an
8-second wait to read places the delay on the response path; an 8-second pause
before writing instead points to local scheduling/request/handshake processing.
Use `tgnet_state` and reconnect/timeout events to distinguish these from a new
attempt. `mtproto_ready` retains its existing meaning: tgnet's connected-state
transition, not proof that authentication or all queued requests have completed.

Read one lifecycle generation in this order:

- `runtime_active`: the WireGuard or AmneziaWG userspace runtime started;
  `runtime_refreshed` starts a new lifecycle generation after a successful
  network-binding refresh without restarting that runtime;
- `route_state`: the native route reached an account's tgnet queue;
- `tcp_dial_start` followed by `tcp_dial_connected`, `tcp_dial_failed`, or
  `tcp_dial_cancelled`: one direct tunnel TCP attempt, correlated by `attempt`;
  terminal events include time spent in the tunnel TCP dial as `elapsed_ms`;
- `tcp_attempt_*`: the Java aggregate state after the native callback, including
  `pending`, `success_seen`, and whether the 250 ms failure settlement was
  scheduled or cancelled; `tcp_attempt_group_failed` confirms that settlement
  completed with no success and selected a runtime restart;
- `mtproto_ready`: the first valid packet on the current datacenter's generic
  connection for that active route generation; `route_elapsed_ms` measures from
  active native route application.

The trace includes Telegram datacenter destinations but never profile contents,
WireGuard or AmneziaWG peer endpoints, private/preshared keys, or request
payloads. If `tcp_dial_connected` is slow, investigate the tunnel handshake or
netstack path. If it is fast but `mtproto_ready` is slow, investigate tgnet
address selection, MTProto handshake, or request processing. If no attempt
succeeds, use the aggregate `pending` and settlement events to distinguish a
long-running attempt from reconnect backoff.

Host checks exercise the native logger with the tunnel flag both on and off,
and each app-wide log state; disabled logging must not evaluate log arguments
or create files. They also cover records before initialization, Java/Go C ABI
inputs, queue drain, concurrent producers, stable export snapshots, rotation,
clear/reopen, preservation of prior-process records and recovery after export
or file-open failure. Connection diagnostic checks cover first-I/O milestones,
empty/failed I/O, single readiness/close events, attempt resets, direct-route
clearing, blocked-burst aggregation and export of the resulting records, under
each tunnel/general logging combination. Go tests exercise enabled and disabled bridge diagnostics. Static guards prevent
Java and dedicated VoIP diagnostics from returning to app-wide log sinks and
prevent upstream Go device loggers from bypassing the flag via stdout.

## Static Guards

`verifyTunnelStaticGuards` protects invariants that should not be removed
accidentally:

- no Android `VpnService`, `Builder.establish()`, or `/dev/tun` in tunnel
  integration files;
- no silent direct fallback for tgnet or VoIP selected for tunnel routing;
- profile storage uses Android Keystore-backed AES-GCM and does not write
  plaintext profile contents to `mainconfig`;
- all route-mode changes go through `NetworkRouteSettings`;
- `ConnectionsManager.setProxySettings(...)` preserves the active native tunnel
  route;
- account startup and proxy updates gate the main WEB carrier behind tunnel
  selection; tunnel activation stops the main WEB carrier without resetting the
  native route, and delayed rotation cannot switch away from the tunnel;
- ordinary proxy persistence retains `proxy_type`, and ordinary VoIP proxies
  are restricted to SOCKS5;
- unsupported-device UI checks exist for add/import/scan/enable/select;
- parser rejects multiple peers;
- VoIP paths use `PROTOCOL_TUNNEL`, `TunnelPacketSocketFactory`, and the
  direct Go TCP/UDP tunnel socket bridge; private P2P UDP/STUN/ICE candidates
  remain available when Telegram allows P2P, but their sockets use the tunnel;
- private Java call creation forwards the selected proxy instead of `null`;
- both group engines use tunnel sockets and tunnel DNS in routed sessions;
  private reflector TCP has no device socket factory in tunnel mode;
- tunnel VoIP DNS uses `tgTunnelLookupHost`, reflector TCP uses raw reflector
  framing, and WebRTC TLS socket wrapping uses `SSLAdapter` over the Go tunnel
  TCP handle;
- WireGuard and AmneziaWG Go cache/module artifacts stay out of
  `TMessagesProj/jni`;
- WireGuard and AmneziaWG use one shared Go bridge with a linker version script
  that hides non-API Go runtime symbols;
- Android Go bridge builds use Go from `PATH` without downloading a toolchain;
- AmneziaWG imports stay limited to the intended Go bridge dependency.

## Packaging Expectations

APK verification requires these libraries for every supported ABI:

- `libtg-wg.so`;
- `libtg-tunnel-go.so`;
- `libtg-awg.so`;

Static command-contract checks also require every Android Gradle native target
filter to include `tmessages.49`, `tg-wg`, and `tg-awg`. The shared Go library
is produced transitively from the JNI wrapper targets.

APK verification rejects entries containing:

- `gomod/`;
- `gocache/`;
- `tg_wg/go/build`;
- `tg_awg/go/build`;
- `tg_tunnel/go/build`;
- `libtg-wg-go.so`;
- `libtg-awg-go.so`;
- `vdso_`;
- downloaded Go module shared objects accidentally packaged from build caches.

## Manual Device Validation

Manual validation uses WireGuard, AmneziaWG 2.0 and AmneziaWG 3.1 servers, and
packet capture or server-side connection logs where possible.

Cover these flows:

- migrate an app install with existing WireGuard and AmneziaWG 2.0 profiles and
  check connectivity with their servers;
- configure WireGuard and AmneziaWG manually before login;
- import WireGuard and AmneziaWG config files;
- scan WireGuard and AmneziaWG QR codes from camera and gallery. Verify that
  AmneziaWG 3.1 imports populate the same fields as file import and manual entry;
- restart the app and verify state persists;
- log in and verify the same settings are available after authorization;
- switch direct/proxy/WireGuard/AmneziaWG modes and verify mutual exclusion;
- switch between multiple profiles across both protocols;
- delete inactive and active profiles;
- simulate startup and tunnel TCP connection failures, verify traffic fails
  closed, and verify reconnect delays cycle through 1s, 2s, 2s, 3s, 3s, 5s,
  5s before restarting the sequence; verify the profile status changes from
  `Tunnel failed` to `Tunnel failed, reconnecting` when each retry starts and
  finally to `Tunnel connected` after TCP succeeds, and verify the failure
  reason appears once in a short toast when `Tunnel failed` is entered;
- with an IPv4-only profile, trigger parallel and sequential IPv6/IPv4 tgnet
  attempts; verify an immediate IPv6 `no route to host` closes only that attempt,
  IPv4 continues through the tunnel, and no direct socket fallback occurs;
- switch Wi-Fi/LTE while each protocol is active;
- send messages/media while each protocol is active;
- start new private and group/live VoIP sessions while each protocol is active;
- repeat private and group/live session creation with `Use tunnel for calls`
  enabled and disabled;
- verify allowed private P2P and fallback relay both use the tunnel when
  `Use tunnel for calls` is enabled;
- verify Telegram datacenter traffic does not go direct while either protocol is
  enabled.

## Maintenance

- Keep Java logic unit-testable without Android runtime dependencies.
- Keep Android-only Go exports and logging behind Android build tags.
- Pin AmneziaWG to a reviewed tag or commit and update tests when the pin
  changes.
- Re-run license review when tunnel dependencies change.
- Do not place Go module/cache output under `TMessagesProj/jni`.
- Do not add SOCKS5 UDP ASSOCIATE assertions for tunnel routing; VoIP UDP tunnel
  coverage belongs to the direct tunnel socket bridge.
- Do not add real-server tests to default Gradle tasks.
- When an invariant intentionally changes, update tests, static guards, docs,
  and `AGENTS.md` together.

## Proxy And Tunnel Interaction Smoke Checks

On a device, exercise both WG and AWG with a saved WEB proxy: cold start,
WEB-to-tunnel switching, a blocked tunnel, and more than one Telegram account.
The main WEB carrier must not run while the tunnel is selected, and a failed
tunnel must not reconnect directly. Check a delayed rotation callback and a
proxy-error dialog opened before tunnel activation: neither may change the
selected tunnel route. Diagnostic proxy availability probes are separate from
the selected Telegram route.

Check SOCKS5/MTPROTO/WEB links and editor saves. Editing the disabled current
proxy must retain its type without enabling it; explicit proxy activation must
disable the tunnel. Verify ordinary proxy-for-calls appears only for SOCKS5,
and tunnel-for-calls continues to control only newly created sessions. Include
private P2P/relay, group and live sessions in the server-backed smoke test.

Verify that the proxy/tunnel entry remains available before login. Static
guards do not replace route-switching UI or real-server checks.

### Private and group call routing

Exercise custom and reference private and group calls with WG and AWG. Cover P2P on/off,
UDP relay, TCP-only TURN, hostname TURN with tunnel DNS, session reconfiguration,
and stopped/restarted tunnel runtimes. Capture traffic to confirm no direct
relay/peer or system DNS bypass when tunnel-for-calls is enabled. Repeat with
tunnel-for-calls disabled and with an ordinary SOCKS5 call proxy.
Static source guards and APK compilation cover wiring, not actual packet paths;
these runtime cases require a device and test servers.

SOCKS5 regression tests also run transitively in the canonical commands using a
host C++17 compiler (`CXX`, default `c++`). They cover no-auth and authenticated
CONNECT, IPv4/IPv6/domain destinations, byte-wise output draining, fragmented
responses, coalesced application data, malformed replies and proxy rejection.
The native socket adapters and both normal/raw TCP factories are compiled in
the APK check; socket callback timing still requires a device smoke test.
Ordinary SOCKS5 call tests must verify TCP relay traffic reaches the proxy and
UDP relay is suppressed; proxy failure must not connect directly to a relay.
