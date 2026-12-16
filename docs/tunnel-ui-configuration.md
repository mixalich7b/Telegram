# Tunnel UI Configuration

## Purpose

Tunnel configuration lives in the existing Telegram proxy settings flow. The UI
manages WireGuard and AmneziaWG profiles before and after authorization while
preserving the same fail-closed and mutual-exclusion rules as the runtime.

## Proxy Settings Screen

`ProxyListActivity` is the combined route settings screen. It shows ordinary
proxy controls and tunnel controls:

- `Use IPv6`, shared across all accounts and routes;
- `Use Proxy`;
- `Use WireGuard / AmneziaWG`;
- `Use tunnel for calls` while a tunnel is active;
- proxy list, add, rotation, and delete controls;
- tunnel profile list;
- `Add Connection`;
- `Import Config`;
- `Scan Config QR Code`.

When a tunnel is active, ordinary proxy rows remain visible but inactive,
`Use Proxy For Calls` is hidden, and selecting or enabling an ordinary proxy
disables the active tunnel first.

Ordinary proxies can be SOCKS5, MTPROTO or WEB. `Use Proxy For Calls` is available
only for SOCKS5 when no tunnel is active; rotation controls are hidden for a
selected WEB proxy. Editing a saved, disabled proxy preserves its type and does
not enable it or disable the tunnel. Adding or explicitly enabling a proxy is a
route change and disables the tunnel. Switching to a tunnel stops the active
WEB carrier and leaves ordinary proxy, proxy-for-calls and rotation disabled.

`Use tunnel for calls` defaults to enabled and is persisted independently from
the selected tunnel profile. It controls private-call P2P, private-call relay,
group/conference calls, and live/group streaming for newly created sessions.
Telegram-authorized private P2P availability still follows Telegram's server
policy, but its UDP sockets use the tunnel while this setting is enabled.
Existing active sessions are not rerouted when the setting changes.

`Use IPv6` defaults to enabled. Disabling it restricts Telegram connections,
SOCKS5/MTProto proxy connections, native calls and both tunnel protocols to IPv4,
including DNS-selected destinations, tunnel interface/DNS addresses and the outer
peer UDP transport. IPv6-only destinations or profiles fail closed. Saved profile
contents are not modified. WEB proxy networking is explicitly exempt because its
carrier runs in Android WebView.

The preference is saved immediately. If any native private/group/conference/live
VoIP instance is active, the entire effective change is deferred until the last
instance stops, including new connections made during that interval. The latest
requested value then applies, reconnecting Telegram and restarting the active
tunnel without disabling the selected route. This also preserves calls during
outer peer address changes. The saved preference applies before networking on
the next process startup. The explanation below the switch states this delay.

Each saved tunnel profile row shows the display name, protocol label, endpoint
or status, active/connecting/failed state when relevant, and edit/delete actions.
Profile rows must not show private keys, preshared keys, or AmneziaWG
header/signature details.

`LoginActivity` keeps the proxy/tunnel settings entry visible before login and
opens the same `ProxyListActivity`. Global settings are reused after login.

## Profile Editor

`WireGuardSettingsActivity` is protocol-aware and is used for manual entry and
for reviewing imported drafts before saving.

Common fields for both protocols:

- name;
- private key;
- interface addresses;
- DNS servers;
- MTU;
- peer public key;
- preshared key;
- endpoint;
- allowed IPs;
- persistent keepalive.

AmneziaWG profiles additionally show:

- junk packets: `Jc`, `Jmin`, `Jmax`;
- paddings: `S1`, `S2`, `S3`, `S4`;
- headers: `H1`, `H2`, `H3`, `H4`;
- signature packets `I1`, `I2`, `I3`, `I4`, `I5`;
- AmneziaWG 3.0 options `HeaderProtectionKey`, `ContentPaddingAddition`,
  `RekeyAfterTime`, `RekeyTimeout`, `RejectAfterTime`, `KeepaliveTimeout`, and
  `MaxHandshakeAttempts`;
- AmneziaWG 3.1 options `RandomTrailers` and `DisableCookies`.

Use a scalar or a range like `22-30` for AmneziaWG `PersistentKeepalive`.
The form accepts the same syntax and validation as file and QR import. Leave
the 3.0/3.1 fields empty and use scalar keepalive for a 2.0 server. Existing
2.0 profiles keep their original settings.

## Import And QR

`Import Config` opens an Android content picker, reads UTF-8 text with a 64 KB
limit, parses it with `TunnelConfigParser`, and opens the parsed draft in
`WireGuardSettingsActivity`. The source URI is not persisted.

`Scan Config QR Code` opens `CameraScanActivity` in `TYPE_QR` mode with gallery
import enabled. Camera and gallery results are treated as raw config text and
use the same parser/review path as file import.

Protocol detection belongs to the shared parser:

- configs with AmneziaWG-specific interface keys or a peer keepalive range
  become AmneziaWG drafts;
- standard configs without AmneziaWG keys become WireGuard drafts;
- `TYPE_QR_LOGIN` remains separate and keeps its `tg://login?token=` guard.

## Unsupported Devices

If Keystore-backed profile storage is unavailable:

- block add/import/scan/enable/select actions for both protocols;
- show the unsupported-device dialog;
- never write plaintext profile contents;
- keep stale enabled tunnel state fail-closed;
- allow the user to disable stale enabled state.

## Delete And Selection

Deleting a saved tunnel profile requires confirmation.

Deleting the active profile stops the active runtime, clears the current profile
id, persists disabled tunnel state, leaves ordinary proxy/proxy-for-calls/proxy
rotation disabled, and refreshes route status UI.

Selecting another profile while a tunnel is enabled restarts through the
blocked-proxy-first path so there is no direct routing gap.

## Status Labels

Status surfaces in `DialogsActivity`, `LoginActivity`, and profile rows must not
label an AmneziaWG profile as WireGuard. Top-level route status can be generic
(`Tunnel connected`, `Tunnel connecting`, `Tunnel failed`, and
`Tunnel failed, reconnecting`) or protocol-specific when there is enough space.
When a tunnel enters `Tunnel failed`, the UI also briefly shows the failure
reason in a toast.

## Non-Goals

- Exporting or sharing profiles.
- UDP ASSOCIATE support.
- Multiple peers per profile.
- Device-level VPN UI or Android VPN permission prompts.
