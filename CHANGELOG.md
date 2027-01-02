# Changelog

Changes in WG Tunnel X releases, newest first. A version is `<WG Tunnel version>-x.<fork revision>`; what changed in WG Tunnel itself is in [its releases](https://github.com/wgtunnel/android/releases). Downloads and signing details are on the [releases page](https://github.com/bkaganovich-stack/wgtunnelx/releases).

## 5.15.0-x.1 — 2027-01-02

WG Tunnel 5.15.0, Xray-core v26.12.22.

- Based on [WG Tunnel 5.15.0](https://github.com/wgtunnel/android/releases/tag/5.15.0):
  - the Lockdown mode is replaced by a kill switch that works in every mode; Lockdown users move to VPN mode with the kill switch on;
  - auto-tunnel can fall back to other tunnels when a server is unreachable, and can leave another VPN app running instead of taking over;
  - per-peer health and current speed;
  - replace a tunnel's config or update its keys from a new config;
  - separate theme mode, dark background and accent color;
  - AdGuard integration for proxy tunnels;
  - stronger backup encryption.
- **Domain routing is off while the kill switch is on:** all traffic goes through the tunnel, and the routing screen says so. Turning the kill switch off brings routing back without restarting the tunnel by hand.
- A tunnel with domain routing is shown as a VPN tunnel in the app, not as a proxy.
- When you disconnect the VPN in the system settings or start another VPN app, auto-tunnel no longer brings a tunnel with domain routing back at once. It waits for a network change, like with other tunnels.
- AndroidLibXrayLite v26.12.22 (was v26.12.11) with Xray-core v26.12.22 (was v26.11.9). Custom Xray configs with the older nested `servers`/`vnext` proxy outbounds are converted when the tunnel starts.

## 5.14.0-x.1 — 2026-12-16

WG Tunnel 5.14.0, Xray-core v26.11.9.

- Based on [WG Tunnel 5.14.0](https://github.com/wgtunnel/android/releases/tag/5.14.0):
  - app lock can use your fingerprint, face or screen lock instead of a PIN;
  - an option to choose whether tiles, the widget and shortcuts need unlocking;
  - the Block option for transit DNS also blocks DNS over TLS and QUIC;
  - auto-tunnel keeps a manual start or stop after a brief disconnect;
  - fixes for DoH servers with a username and password, and for the log screen in long sessions.
- Multihop tunnels with domain routing respect the apps that the entry tunnel bypasses, like other multihop tunnels do since WG Tunnel 5.14.0. If that leaves no app for the tunnel, it doesn't start and shows an error.
- AndroidLibXrayLite v26.12.11 (was v26.12.2), still on Xray-core v26.11.9: fixes for deadlocks when the core starts and stops.

## 5.13.0-x.1 — 2026-12-12

WG Tunnel 5.13.0, Xray-core v26.11.9.

- Based on [WG Tunnel 5.13.0](https://github.com/wgtunnel/android/releases/tag/5.13.0):
  - auto-tunnel no longer starts and stops a tunnel in a loop on unusable Wi-Fi, and has a Wi-Fi stop delay setting;
  - lower battery use with the screen off: tunnel stats are not polled then;
  - confirmation before rotating a tunnel's keys;
  - tunnels without an MTU use 1280 in proxy mode too, the mode routed tunnels run in;
  - tunnels no longer get stuck starting when the DNS line has a search domain;
  - log lines are no longer lost.
- The fork's code logs through Kermit, which WG Tunnel now uses, with the same tags (`WgxAutoTunnel`, `WgxRouting`).

## 5.12.0-x.1 — 2026-12-07

WG Tunnel 5.12.0, Xray-core v26.11.9.

- Based on [WG Tunnel 5.12.0](https://github.com/wgtunnel/android/releases/tag/5.12.0):
  - a home screen widget to turn tunnels on and off;
  - multihop shows the entry tunnel's live config, and the entry tunnel recovers with its own settings;
  - encrypted tunnel DNS works on slow, high-latency links such as satellite;
  - fixes for tunnels stuck resolving DNS while the Linux terminal is running, and for IPv6 sometimes not being used on Wi-Fi.
- The widget starts tunnels the same way the tiles do, so a tunnel with domain routing started from it keeps its routing.

## 5.11.0-x.2 — 2026-12-06

WG Tunnel 5.11.0, Xray-core v26.11.9.

- A tunnel with domain routing that stops answering is restarted again and again until it comes back, with growing pauses (up to every 10 minutes), even with the screen off. Before, it was restarted only once, after a network change, so on a network where it had already worked it could stay down until restarted by hand.

## 5.11.0-x.1 — 2026-12-06

WG Tunnel 5.11.0, Xray-core v26.11.9.

- Based on [WG Tunnel 5.11.0](https://github.com/wgtunnel/android/releases/tag/5.11.0).

## 5.10.1-x.1 — 2026-12-04

WG Tunnel 5.10.1, Xray-core v26.11.9.

- Based on [WG Tunnel 5.10.1](https://github.com/wgtunnel/android/releases/tag/5.10.1).

## 5.10.0-x.2 — 2026-12-02

WG Tunnel 5.10.0, Xray-core v26.11.9.

- Security update of the Xray library: AndroidLibXrayLite v26.12.2 (was v26.11.9), still on Xray-core v26.11.9. It fixes CVE-2026-116591 in zstd and GO-2026-6278, and updates the Go dependencies of the library, including quic-go, golang.org/x/crypto and golang.org/x/net.

## 5.10.0-x.1 — 2026-12-01

WG Tunnel 5.10.0, Xray-core v26.11.9.

- Based on [WG Tunnel 5.10.0](https://github.com/wgtunnel/android/releases/tag/5.10.0):
  - Disallowed IPs: exclude ranges from a tunnel's Allowed IPs;
  - multihop sends each destination through the hop that covers it best, with MTU fixes;
  - DNS over HTTPS with authentication;
  - auto-tunnel treats Wi-Fi without internet as mobile data and waits during Android Auto;
  - more reliable tunnel recovery and IPv6 fallback, fixes for Always-on VPN, restore on boot and split tunneling on Meta Quest.
- Disallowed IPs also work on tunnels with domain routing: those ranges go direct, ahead of every routing rule, as they bypass the VPN in WG Tunnel.

## 5.9.1-x.2 — 2026-11-22

WG Tunnel 5.9.1, Xray-core v26.11.9.

- Strict split tunneling now also protects tunnels with domain routing. An app kept out of the VPN, or let in only for other apps, can no longer bind to the VPN network and reach the tunnel to learn your server's IP. As in WG Tunnel, connections whose app can't be identified are refused too, and it needs Android 10 or newer. A custom Xray config is used as written, without this protection.

## 5.9.1-x.1 — 2026-11-22

WG Tunnel 5.9.1, Xray-core v26.11.9.

- Based on WG Tunnel 5.9.1. It also brings everything from [WG Tunnel 5.9.0](https://github.com/wgtunnel/android/releases/tag/5.9.0), which WG Tunnel X skipped:
  - strict split tunneling: apps excluded from the VPN can't use the tunnel to learn your server's IP (Advanced settings; turned on automatically for SIM cards from Russia, suggested for the Russian locale);
  - a reworked PIN lock screen; dialogs no longer show over it;
  - the quick settings tile and shortcut start the tunnels you used last;
  - Android TV navigation fixes, crash fixes, fixes for DNS and dual stack in proxy and lockdown modes.
- Xray-core v26.11.9 (was v26.10.31).
- Known limitation: strict split tunneling doesn't work yet for a tunnel with domain routing turned on, where Xray owns the VPN. It works as in WG Tunnel for every other tunnel.

## 5.8.2-x.5 — 2026-11-12

WG Tunnel 5.8.2, Xray-core v26.10.31.

- New app icon: launcher, quick settings tile, notifications and TV banner.
- Xray-core v26.10.31 (was v26.10.21).

## 5.8.2-x.4 — 2026-10-26

WG Tunnel 5.8.2, Xray-core v26.10.21.

- A routed tunnel that stops answering after a network change (for example, Wi-Fi to mobile data with the screen off) is restarted once per network, 5 seconds after it stops answering.
- QUIC (UDP 443) that would go through the tunnel is refused, so apps fall back to TCP. This keeps traffic off the tunnel's SOCKS5 UDP relay, which could crash the app. Settings → Domain routing → **No QUIC through the tunnel**, on by default.

## 5.8.2-x.3 — 2026-10-26

WG Tunnel 5.8.2, Xray-core v26.10.21.

- If the tunnel has no IPv6, IPv6 connections are refused at once instead of failing seconds later, so apps such as Telegram fall back to IPv4 right away.
- The Russian presets send the Telegram apps through the tunnel as a whole: Telegram connects to its servers by IP address, so site and address lists can't be relied on to catch it. Settings saved from those presets get the rule once.

## 5.8.2-x.2 — 2026-10-25

WG Tunnel 5.8.2, Xray-core v26.10.21.

- Xray-core runs in its own `:xray` process. AmneziaWG and Xray each bring a Go runtime, and in one process they could crash Xray with `fatal error: unknown caller pc` and leave the VPN up with no traffic. If either process dies, the VPN is closed and the tunnel stops.
- Auto-tunnel is restarted when it's enabled but not running, for example after the app crashed twice in a row and Android didn't restart it.
- Exported logs include the `:xray` process, and fork log lines keep readable tags in release builds.

## 5.8.2-x.1 — 2026-10-23

WG Tunnel 5.8.2, Xray-core v26.10.21.

The first WG Tunnel X release.

- Domain-based split routing powered by Xray-core: each connection goes to the tunnel, direct or is blocked, by domain (TLS SNI, HTTP Host and QUIC sniffing), `geosite:`/`geoip:` category, IP/CIDR, port, network, protocol or app.
- Rule syntax as in Xray; import from v2rayNG custom routing and Xray configs, and export.
- Presets for Russia: Russian sites direct, or only blocked sites and popular foreign services through the tunnel.
- Geo databases from runetfreedom (default), Loyalsoldier, v2fly or your own URLs, downloaded on first use and refreshed weekly. Rules are checked against them before the tunnel starts.
- Installs next to WG Tunnel (`com.wgtunnelx.android`) and updates itself from this repository.
