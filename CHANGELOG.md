# Changelog

Release notes for NiraEx. Every published version has a `## <version>` section here; the release
workflow uses it as the GitHub Release description and fails if it is missing.

## 0.1

First NiraEx release (the fork of Nira Browser; app name NiraEx, new icon).

### New
- **Profiles start screen.** The app opens on the list of profiles instead of the browser. Each row shows the name, the proxy address (expandable when a profile has several proxies), a short expandable note and the last launch time. Tap to launch, long-press for the profile settings.
- **Profile editor.** Name, note, language, time zone and a prioritised list of proxies per profile (SOCKS5, SOCKS4a, HTTP, HTTPS, Shadowsocks). Every proxy has a "Test" button. Proxy passwords are stored encrypted with an Android Keystore key.
- **Proxy gateway (library, not wired in yet).** Local SOCKS5 gateway with SOCKS5 / SOCKS4a / HTTP(S) / Shadowsocks (aes-128/192/256-gcm, chacha20-ietf-poly1305) upstreams, ordered failover and a fail-closed design. Covered by unit tests and checked against a reference Shadowsocks server.
- Xray upstream placeholder with documentation (`docs/xray-upstream.md`).

### Known limitations
- **Proxies are saved but NOT yet applied to browsing**: a launched profile still connects directly. Do not rely on this build for privacy.
- There is no way back to the profile list from the browser yet (close the app).
- Profiles still share one engine data directory (separate engine directories per profile come next).
