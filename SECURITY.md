# Security Policy

**English** · [Русский](SECURITY.ru.md)

WG Tunnel X is an unofficial fork of [WG Tunnel](https://github.com/wgtunnel/android), maintained separately from it. Security reports about the fork go here, not to the WG Tunnel authors.

## Reporting a vulnerability

Please don't open a public issue. Report it privately through GitHub instead: **[Report a vulnerability](https://github.com/bkaganovich-stack/wgtunnelx/security/advisories/new)** (the *Security* tab → *Report a vulnerability*). Only you and the maintainers can see the report, and the fix and the advisory can be worked out right there.

Helpful details:

- the WG Tunnel X version (for example, `5.12.0-x.1`), the device and the Android version;
- what an attacker can do and under what conditions;
- steps to reproduce or a proof of concept;
- logs, if they help. Remove private keys, server addresses and other personal data first.

## Scope

This repository covers what the fork adds on top of WG Tunnel:

- domain routing: the Xray-core integration, the `:xray` process and its VPN service, the routing rules and settings, geo database downloads;
- strict split tunneling on tunnels with domain routing (since 5.9.1-x.2), where the fork's Xray config keeps apps outside the VPN away from the tunnel. Strict split on tunnels without routing is WG Tunnel's own;
- Disallowed IPs on tunnels with domain routing (since 5.10.0-x.1), where the fork's Xray config sends those ranges direct, outside the tunnel. On tunnels without routing they are WG Tunnel's own;
- the update check against this repository;
- release builds, signing and the GitHub Actions automation.

A vulnerability in WG Tunnel itself that affects the original app too should go to WG Tunnel under [its security policy](https://github.com/wgtunnel/android/security/policy). Issues in [Xray-core](https://github.com/XTLS/Xray-core/security/policy) and [AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite) belong to those projects. If you're not sure where a problem belongs, report it here.

## Supported versions

Only the latest release gets security fixes. WG Tunnel X follows WG Tunnel's stable releases, so please update to the [latest release](https://github.com/bkaganovich-stack/wgtunnelx/releases/latest) before reporting.

Fixes in Xray-core and AndroidLibXrayLite reach the app through a fork release: a new AndroidLibXrayLite version is picked up within a week, committed after the tests and config validation pass, and goes out with the next release. For security fixes a separate `-x.N` revision is released without waiting for WG Tunnel. 5.10.0-x.2 was such a release: AndroidLibXrayLite v26.12.2 with fixes for CVE-2026-116591 (zstd) and GO-2026-6278. Each release's description and [CHANGELOG.md](CHANGELOG.md) entry name its Xray-core version.

## Verifying releases

All release APKs are signed with the same key. Every release lists the signing certificate fingerprint and a `SHA256SUMS` file, so you can check that an APK came from this repository and wasn't modified.
