# Xray upstream (placeholder)

`XrayUpstream` is a deliberately unimplemented stub. It marks where an Xray-core backed engine
(or a fork / similar project such as sing-box or SagerNet v2ray-core) can be plugged in later.

## Why it exists
The built-in Shadowsocks client covers the AEAD ciphers `aes-128-gcm`, `aes-192-gcm`,
`aes-256-gcm` and `chacha20-ietf-poly1305` (the last one needs a device whose crypto provider has
ChaCha20-Poly1305). It does not cover:

- Shadowsocks 2022 (`2022-blake3-*`),
- VLESS / VMess / Trojan / REALITY and transports such as WebSocket, gRPC, TLS,
- legacy stream ciphers (Xray does not support those either; shadowsocks-rust or the SagerNet
  v2ray-core fork do).

## How it is meant to plug in
1. The app ships (or downloads at build time, pinned by version and SHA-256) an Xray binary or
   library and starts it **on loopback only, with its own authentication**.
2. Xray exposes a local SOCKS5 inbound and has the real server as its outbound. It must have **no
   `direct` outbound** and a default `blackhole` route so it can never connect directly.
3. `XrayUpstream` is then just a `Socks5Upstream` pointing at that local inbound. It keeps the
   same `Upstream` interface, so the failover pool, fail-closed behaviour, health probes and
   Gecko-facing gateway stay unchanged.

Xray must sit **behind** the gateway, never in front of it: the gateway owns failover, status
reporting and the guarantee that nothing is sent directly.

## Costs to weigh
Larger APK (a Go binary per ABI), another process Android may kill, one more local port, a build
supply chain to pin and verify, and licence notices (Xray-core is MPL-2.0 as far as we know; verify).
