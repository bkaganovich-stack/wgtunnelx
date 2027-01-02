# WG Tunnel X — development plan

**English** · [Русский](PLAN.ru.md)

This document covers what the fork does and why, how it's built, where its weak spots are and what comes next. State as of January 2, 2027 (release 5.15.0-x.1); based on WG Tunnel 5.15.0 and Xray-core 26.12.22 (AndroidLibXrayLite 26.12.22).

## 1. Goal and scope

**Goal.** Give WG Tunnel split routing by domain with the same flexibility as Xray and the clients built on it (v2rayNG, v2RayTun): rules by `geosite`/`geoip`, domain, IP, port, protocol and app, with a decision for every connection and no Android routing table involved.

**Hard requirements.**

1. Every WG Tunnel feature stays, AmneziaWG included.
2. The fork has to release a new version on its own right after each stable WG Tunnel release. That means changes to upstream files must be minimal and predictable, otherwise every merge would need a human.
3. The name is WG Tunnel X, the repository is `wgtunnelx`, and the icon is a stylized X drawn in the style of the original W.

**Out of scope for the first version:** Xray's own protocols (VLESS, Reality, etc.) as outbounds, balancers, and routing in "Local proxy" mode or together with the kill switch (the "Lockdown" mode before WG Tunnel 5.15.0).

## 2. Chosen architecture

### 2.1. Options considered

| Option | Pros | Why rejected / accepted |
| --- | --- | --- |
| A. Xray's built-in WireGuard outbound | One engine | No AmneziaWG; WG Tunnel's recovery, DNS bootstrap and statistics are lost. **Rejected** |
| B. Fork `wgtunnel/core` (the Go backend) and route inside it | One process, one TUN | A second fork with a heavy Go/NDK build and conflicts on every core update. **Rejected** |
| C. sing-box instead of Xray | Built-in WireGuard, rule-sets | The requirement is Xray's behavior and databases; sing-box has no AmneziaWG. **Rejected** |
| D. WG Tunnel backend in userspace mode + Xray-core owning the VPN | Backend untouched, AmneziaWG works, rules match Xray 1:1 | **Accepted** |

### 2.2. Traffic flow (option D)

```
Apps ─► TUN (XrayVpnService) ─► Xray-core (tun inbound, sniffing http/tls/quic)
                                   │  routing: user rules
                                   ├─ proxy  ─► SOCKS5 127.0.0.1:<random port>, random username/password
                                   │             └─► WG Tunnel backend in Proxy mode (AmneziaWG + gVisor netstack) ─► server
                                   ├─ direct ─► the app's own sockets; the app is excluded from its own VPN,
                                   │             so the traffic goes out to the regular network with no loops
                                   ├─ block  ─► blackhole
                                   └─ dns-out ─► Xray DNS module: "tunnel" domains via the tunnel's DNS,
                                                "direct" ones via the system resolver
```

Key decisions:

- **Xray reads the TUN itself.** Xray-core has a `tun` inbound; on Android it gets the file descriptor through `xray.tun.fd` ([proxy/tun](https://github.com/XTLS/Xray-core/tree/main/proxy/tun)). The [AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite) library passes it to `CoreController.startLoop(config, tunFd)`. No tun2socks layer in between.
- **Xray runs in a separate `:xray` process.** AmneziaWG (`libam-go.so`) and Xray (`libgojni.so`) are written in Go, and each library carries its own Go runtime. Two runtimes in one process share the signal handlers: one runtime takes a fault in the other's code for its own, after which Xray crashes with `fatal error: unknown caller pc` and the process hangs with the VPN up and no traffic. This happened in version `5.8.2-x.1` on a user's phone. The Go developers don't support this setup ([golang/go#22192](https://golang.org/issue/22192), [golang/go#18976](https://golang.org/issue/18976)). So `XrayVpnService` is declared with `android:process=":xray"`, and the app controls it through a `Messenger` (`XrayEngine` ↔ `XrayVpnService`, protocol in `XrayIpc`). If the Xray process dies, the app stops the tunnel, and auto-tunnel brings it back up if needed. If the app process dies, `:xray` closes the VPN by itself. If Xray doesn't confirm a stop within 5 seconds, its process is killed, so the stop always takes effect.
- **The app excludes itself from the VPN** (`addDisallowedApplication`). The WireGuard UDP socket and Xray's `direct` sockets go to the physical network without `protect()`, so routing loops can't happen.
- **The WG Tunnel backend is unchanged.** `BackendMode.Proxy.Standard` already exists upstream (it's what "Local proxy" uses), and its SOCKS5 server supports UDP ASSOCIATE (go-socks5 in [wireproxy-awg](https://github.com/wgtunnel/wireproxy-awg)).
- **Swapping in through DI.** `RoutingTunnelProvider` is a `TunnelProvider` decorator declared in the fork's Koin module, which loads after the upstream modules and overrides the original definition. It intercepts only VPN-mode starts for tunnels that routing applies to. All other calls go to upstream unchanged.
- **Settings live outside Room.** The DB schema and migration numbers belong to upstream; a fork-specific migration would clash with every future one. The rules are stored in `files/xray/routing.json`.
- **Geo databases aren't in the APK.** The runetfreedom geosite file is ~74 MB. The databases are downloaded when routing is turned on, verified (by parsing the category list) and replaced atomically. Xray reads them as a stream, so file size barely affects memory.

### 2.3. Modules and files

| Where | What |
| --- | --- |
| `xray/` (new module) | Rule models and presets, Xray config generator, rule validator against the geo databases, import/export (v2rayNG, Xray), geo database download and WorkManager updates, `XrayVpnService` (`:xray` process), `XrayEngine` and `XrayIpc` (inter-process link), `XrayProcess` |
| `app/src/main/java/.../xray/` | `TunnelProvider` decorator, `AutoTunnelWatchdog`, Koin module, settings screen (Compose, separate Activity) |
| `app/src/x/` | Fork resources and manifest overlay: icons, banner, en/ru strings, Activity |
| `app/wgtunnelx.gradle` + `wgtunnelx.properties` | applicationId, name, version, FileProvider authority, update source, wiring of `:xray` |
| `scripts/`, `.github/` | Upstream merging, hooks, config validation, release publishing |

### 2.4. Hook points in upstream

Every change to WG Tunnel files is listed in `scripts/apply-hooks.py`. There are seven of them, about 20 lines in total:

1. `app/build.gradle.kts` — `apply(from = "wgtunnelx.gradle")` at the end of the file;
2. `settings.gradle.kts` — `include(":xray")`;
3. `WireGuardAutoTunnel.kt` — `xrayModule` in the Koin module list, plus an early return from `onCreate`/`onTrimMemory` in the `:xray` process (Koin, the backend and AmneziaWG must not start there);
4. `di/NetworkModule.kt` — update checks against the fork's repository;
5. `SettingsScreen.kt` — the "Domain routing (Xray)" row;
6. `logcatter/.../LogcatStreamReader.kt` — no `--pid` filter, so the log export includes entries from the `:xray` process and earlier processes (logd only hands an app its own entries anyway);
7. `service/autotunnel/AutoTunnelService.kt` — any active tunnel counts as the app's own VPN, not only one in the backend's VPN mode. Without it, on Android 8–10 auto-tunnel would take the fork's own VPN for another app's (since WG Tunnel 5.15.0).

The hooks are idempotent. If a merge hits a conflict in one of these files, the upstream version is taken and the hooks are applied again by their anchors.

## 3. Automatic releases

| Workflow | When | What it does |
| --- | --- | --- |
| `x-upstream-release` | cron every 15 min + manual | Fetches `releases/latest` from `wgtunnel/android` (this endpoint doesn't return drafts or pre-releases), checks the `X.Y.Z` format and whether a fork release already exists. Merges the tag, resolves conflicts by policy, builds, tests, publishes `X.Y.Z-x.1` |
| `x-release` | manual | Releases fork changes without a new upstream: `xRevision + 1` |
| `x-release-notes` | manual | Rewrites the "What's new" section of a published release from `docs/release-notes/<version>.md` and refreshes its `CHANGELOG.md` entry |
| `x-update-xray` | weekly | Updates `libv2ray.aar` to the latest release, commits only if the tests and config validation pass. AndroidLibXrayLite tags don't always match Xray-core (26.12.2 is Xray-core 26.11.9 with newer dependencies), so the validation runs on the Xray-core release pinned in its `go.mod` (`scripts/xray-core-version.sh`), built from source when that commit has no release |
| `x-ci` | push / PR | Hooks in place, unit tests, config validation with a real Xray, debug build |

**Changelog.** Both release workflows publish through `scripts/publish-release.sh`. Before tagging, it runs `scripts/changelog.sh`, which adds the release's entry to the top of `CHANGELOG.md` (date, WG Tunnel and Xray-core versions, the notes file as the list; without a notes file, a link to the WG Tunnel release) and pushes it to `main`, so the tag includes it. Run again for the same version, the script replaces the entry in place and keeps its date.

**Conflict policy** (`scripts/resolve-upstream-conflicts.sh`):

- upstream `.github/**` is deleted (upstream workflows aren't needed in the fork and must not run; new upstream workflows are removed too);
- `README.md` and `SECURITY.md` keep the fork's version (`.gitattributes`, `ours` driver);
- files with hooks take the upstream version, and the hooks are applied again;
- anything else: the merge is rolled back and an issue is opened with the list of files and the commands for a manual merge.

The mechanism was tested locally on synthetic releases: a changed and a new upstream workflow, changes next to a hook, a direct conflict on a hook line. In every case the release built without human input; an unrecoverable conflict rolls back cleanly with exit code 2.

**What to know about GitHub Actions:**

- Delay. The minimum schedule interval is 5 minutes, and runs get pushed back under load, so the real delay is usually 15–30 minutes after an upstream release. Reacting instantly to someone else's repository without its webhooks isn't possible.
- 60 days. In public repositories, schedules are disabled after 60 days without activity ([GitHub docs](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/disable-and-enable-workflows)). Upstream merges and the weekly Xray update create activity; on top of that, the workflow calls the `enable` API for its own schedules once a day.
- Forking with the Fork button. In forks of public repositories, schedules are off by default (same docs page), so `wgtunnelx` is created as a regular repository.
- Workflow permissions. If upstream commits change `.github/workflows`, `GITHUB_TOKEN` can't push them; a token with the `workflows` permission is needed (the `SYNC_TOKEN` secret, see [RELEASING.md](RELEASING.md)).

## 4. Quality checks

What was done and verified while building the fork:

- unit tests for the `:xray` module (33 tests): rule order, DNS, fake DNS, per-app rules, strict split, custom config, validator, import/export, geo database reading;
- **every preset and a config with every condition type pass `xray run -test` on Xray-core 26.12.22 with the real runetfreedom databases** — the same check CI runs before every release (`scripts/validate-xray-configs.sh`);
- preset categories were checked against the list of codes in the runetfreedom geosite/geoip files;
- the `assembleStandaloneDebug` build and the signed `assembleStandaloneRelease` build with R8: gomobile classes are kept, the manifest contains the fork's service and Activity, applicationId is `com.wgtunnelx.android`, the authority is `wgtunnelx.provider` (no clash with the original), and there are no geo files in the APK.

**On-device testing.** Version `5.8.2-x.1` was used day to day on a Pixel 11 Pro XL (Android 17), and that's where the Go runtime clash showed up (section 2.2). Before `5.8.2-x.2` shipped, its test build went through a manual pass over adb on the same phone:

- the app and Xray run in two separate processes;
- if the `:xray` process crashes, the VPN closes in about 0.1 s and the tunnel stops;
- if the app process crashes, `:xray` closes the VPN on its own in about 6 s;
- a normal stop takes about 50 ms;
- after a force stop, the auto-tunnel service starts again as soon as the app is opened;
- no Go runtime errors (`fatal error`) in the log.

Before `5.9.1-x.2` shipped, strict split tunneling on a routed tunnel was checked on the same phone with a debug build and two probe apps ([details](https://github.com/bkaganovich-stack/wgtunnelx/pull/1)): the policy is built for excluded and for included apps, apps the VPN lets in keep working on direct and tunnel routes, and Xray blocked nothing during a minute of the whole phone's background traffic. Android 17 itself refuses an app outside the VPN binding to the VPN network, so the new block rules couldn't be exercised that way there.

Before `5.10.0-x.1` shipped, a debug build with a routed tunnel was checked on mobile data on the same phone: the VPN came up and traffic went through. Disallowed IPs going direct (new in WG Tunnel 5.10.0) is covered by a unit test of the generated config; after the release it was also checked on the phone, where the Xray log showed a disallowed range going `[tun -> direct]`.

`5.10.0-x.2` was installed on the same phone over `5.10.0-x.1` from the published APK: settings and tunnels were kept and the app starts without errors. A routed tunnel was then started on the phone with the new library, and it works.

`5.10.1-x.1` was installed the same way over `5.10.0-x.2` from the published APK (checksum checked against `SHA256SUMS`): the app starts without errors, and a routed tunnel started on it works.

`5.11.0-x.1` was installed over `5.10.1-x.1` the same way, and the settings database moved to upstream's new tables without errors. On a drive the same day the tunnel went down for 49 minutes and nothing restarted it until it was restarted by hand (section 5, item 10); the log showed no crash. `5.11.0-x.2`, which keeps restarting a tunnel that doesn't answer, was installed over it: the app starts without errors. The repeated restarts haven't been seen on the phone yet: that takes another outage, and the log should then show "not answering … restart N" lines.

`5.12.0-x.1` was installed over `5.11.0-x.2` the same way: the app starts without errors. A routed tunnel started on it works, and so does one turned on and off from the new home screen widget.

`5.13.0-x.1` was first tried as a debug build installed next to the release app: it starts without errors, and the fork's log entries come through the new logger. The release build was then installed over `5.12.0-x.1` from the published APK (checksum checked against `SHA256SUMS`): the app starts without errors, and a routed tunnel started on it works.

`5.14.0-x.1` was installed over `5.13.0-x.1` from the published APK (checksum checked against `SHA256SUMS`): the app starts without errors, the routed tunnel and auto-tunnel came back on their own after the update, and the tunnel works. Multihop with apps bypassed by the entry tunnel hasn't been tried on the phone.

Before `5.15.0-x.1` shipped, a debug build was checked on an Android 14 emulator with a tunnel whose server doesn't exist, so the switching was checked but not traffic: turning the kill switch on moved a running routed tunnel to the plain VPN path behind it, turning it off brought routing back, and a tunnel started with the kill switch on started without routing. After a disconnect in the system VPN settings auto-tunnel left the tunnel off. The release build was then installed on the phone over `5.14.0-x.1` from the published APK (checksum checked against `SHA256SUMS`): the app starts without errors, and the tunnel works on mobile data. The kill switch hasn't been tried on the phone.

So far only one phone has been tested. Runs on other Android versions are still planned (section 6, stage 1).

## 5. Known limitations

1. Routing works in **VPN** mode with the kill switch off. In "Local proxy" mode, or with the kill switch on, the tunnel starts the way it does upstream. The kill switch (WG Tunnel 5.15.0, instead of the "Lockdown" mode) holds the VPN interface itself and sends everything to the tunnel, so Xray can't own the VPN at the same time. `RoutingTunnelProvider` moves a running tunnel between the two when the switch is turned; the routing screen shows a note while routing is off.
2. In the notification a routed tunnel shows up as a proxy. In the app it has been shown as a VPN tunnel since 5.15.0-x.1: `RoutingTunnelProvider` reports it that way, which also keeps the internal proxy away from the AdGuard integration.
3. The tunnel's `AllowedIPs` limit what can go through `proxy`. Routing needs `0.0.0.0/0, ::/0`; private networks from `AllowedIPs` are automatically pinned to the tunnel ahead of the "local network direct" rule. Peer `DisallowedIPs` (WG Tunnel 5.10.0) go direct ahead of every rule, user rules included, since the tunnel drops them and WG Tunnel lets them bypass the VPN.
4. Per-app rules need Android 10+ (`ConnectivityManager.getConnectionOwnerUid`). So does upstream strict split tunneling on a routed tunnel: since 5.9.1-x.2 the generated Xray config refuses TUN connections by UID (excluded apps, or apps outside the included list, plus owners that can't be identified), the way WG Tunnel's own TUN filter does. A custom Xray config is used as written, without it.
5. APK size: the Xray core adds about 33 MB of native code per architecture.
6. The routing screen is a separate Activity, so the app lock (PIN or, since WG Tunnel 5.14.0, the device's screen lock) doesn't cover it (the rules contain no secrets).
7. If the tunnel has no IPv6, every IPv6 connection outside the local network is refused at once, so apps fall back to IPv4 right away. The VPN interface still takes IPv6 so it can't leak, and DNS answers without AAAA records anyway. Before 5.8.2-x.3 such connections were accepted and failed seconds later, and Telegram kept retrying its IPv6 servers.
8. The Russian presets send the Telegram apps (`org.telegram.messenger`, `.web`, `.beta`, Telegram X) through the tunnel by app: Telegram dials its servers by address, IPv4 and IPv6, so domain and IP lists miss part of it, and whatever goes direct is blocked. Settings saved from these presets by an older version get the rule once, when the app updates.
9. UDP reaches the tunnel through the SOCKS5 UDP relay of WG Tunnel's proxy mode. Its go-socks5 v0.1.0 crashes the whole app when a relayed UDP flow fails: `handleAssociate` calls `RemoteAddr().String()` on a nil address (fixed in go-socks5 v0.1.1). It happened once on 26.10, after a QUIC flow; the VPN was back in 7 seconds. Since 5.8.2-x.4 QUIC (UDP 443) that would enter the tunnel is refused by default (*No QUIC through the tunnel*), so it falls back to TCP and most UDP stays off the relay. The wgtunnel/core in WG Tunnel 5.9.1 and later (1.10.3, and 1.13.2 in 5.10.0) ships go-socks5 v0.1.3, which has the fix; the QUIC setting stays on by default until a routed tunnel has run with QUIC through the relay for a while without a crash.
10. In proxy mode the WireGuard socket can keep sending from the address of a network that is gone, and the tunnel stays silent until it is restarted. Upstream recovery restarts it, but not while the screen is off: on 26.10 the tunnel was down for 4 minutes after a mobile network change. Since 5.8.2-x.4 `RoutedTunnelHealer` restarts the tunnel once per network, 5 seconds after it stops answering on a network it has not worked on yet; the local proxy keeps its port and credentials, so Xray carries on. That wasn't enough on December 6: the tunnel had worked on the same mobile network, then stopped answering, and with the phone in a car (screen off) nothing restarted it for 49 minutes; a manual restart brought it back at once. So `RoutedTunnelHealer` now keeps restarting a tunnel that doesn't answer, screen on or off, with growing pauses: on a network the tunnel hasn't worked on, after 5 seconds and then 1, 2, 5 and every 10 minutes; on one it has worked on, after 1 minute (upstream recovery goes first), then 2, 5 and every 10 minutes. The pauses start over once the tunnel answers or the network changes.
11. Packet TTL (WG Tunnel 5.11.0, *Advanced*) is applied by the WireGuard backend to the tunnel's own traffic. The fork's Xray config doesn't set a TTL, so on a routed tunnel the traffic Xray sends direct most likely leaves with the system TTL and doesn't hide hotspot sharing. Not checked on a device yet.

## 6. Roadmap

**Stage 1 — first release.**

Done:
- the repository, secrets and automatic releases are set up;
- `5.8.2-x.1` came out on October 23, 2026, and `5.8.2-x.2` on October 25 (Xray in a separate process, auto-tunnel watchdog, log entries with fixed tags);
- `5.8.2-x.3` and `5.8.2-x.4` came out on October 26 (IPv6 the tunnel can't carry is refused, Telegram apps go through the tunnel; a routed tunnel stuck after a network change is restarted, QUIC is kept off the UDP relay), `5.8.2-x.5` on November 12 (new icon, Xray-core 26.10.31);
- `5.9.1-x.1` came out on November 22, the first release on a new upstream version (WG Tunnel 5.9.1; 5.9.0 was skipped), with Xray-core 26.11.9;
- `5.9.1-x.2` came out on November 22: upstream strict split tunneling also protects tunnels with domain routing;
- `5.10.0-x.1` came out on December 1 (WG Tunnel 5.10.0: Disallowed IPs, multihop, DoH authentication, auto-tunnel and recovery fixes); peer Disallowed IPs go direct on routed tunnels too;
- `5.10.0-x.2` came out on December 2: AndroidLibXrayLite 26.12.2 on the same Xray-core 26.11.9, with fixes for CVE-2026-116591 (zstd) and GO-2026-6278;
- `5.10.1-x.1` came out on December 4 (WG Tunnel 5.10.1: faster DoT lookups for encrypted tunnel DNS, encrypted DNS works with split tunneling, in-app updates no longer hang on some Android TV devices, unused permissions removed), with the same AndroidLibXrayLite 26.12.2;
- `5.11.0-x.1` came out on December 6 (WG Tunnel 5.11.0: tunnel details on the main screen, a Packet TTL setting, faster encrypted tunnel DNS, proxy settings validation, more reliable backup and restore); the fork's code was adapted to upstream splitting its general settings into separate tables;
- `5.11.0-x.2` came out on December 6: a routed tunnel that stops answering is restarted again with growing pauses, screen on or off (section 5, item 10);
- `5.12.0-x.1` came out on December 7 (WG Tunnel 5.12.0: a home screen widget to toggle tunnels, the live config of a multihop entry tunnel, encrypted tunnel DNS on high-latency links, IPv6 on Wi-Fi and DNS fixes); the widget starts tunnels through the same path as the tiles, so routed tunnels keep their routing;
- `5.13.0-x.1` came out on December 12 (WG Tunnel 5.13.0: auto-tunnel no longer starts and stops a tunnel in a loop on unusable Wi-Fi and gets a Wi-Fi stop delay, lower battery use with the screen off, confirmation before rotating keys, a fix for tunnels stuck starting with a DNS search domain, no more lost log lines); upstream moved from Timber to Kermit, and the fork's code logs through Kermit too, with the same tags. The auto-tunnel fix targets the loop seen on the December 6 drive, when a running VPN made home Wi-Fi look unusable; not yet checked on a drive;
- `5.14.0-x.1` came out on December 16 (WG Tunnel 5.14.0: app lock with a fingerprint, face or screen lock, a choice whether tiles, the widget and shortcuts need unlocking, the Block option for transit DNS covers DoT and DoQ, auto-tunnel keeps a manual start or stop after a brief disconnect), with AndroidLibXrayLite 26.12.11 on the same Xray-core 26.11.9. Upstream now applies the multihop entry tunnel's bypassed apps to the exit, but only in VPN mode, and a routed tunnel runs the backend in proxy mode; `RoutingTunnelProvider` therefore does the same merge (`MultihopApps`) for the app list of its own VPN and for strict split tunneling. Covered by unit tests, not yet checked on a device;
- `5.15.0-x.1` came out on January 2, 2027 (WG Tunnel 5.15.0: a kill switch for every mode instead of Lockdown, auto-tunnel fallback tunnels and an option to leave another VPN running, per-peer health and speed, replacing a tunnel's config, new theme options, AdGuard integration for proxy tunnels, stronger backup encryption), with Xray-core 26.12.22. The fork's code was adapted to the new backend (wgtunnel/core 2.2.2): routing gives way to the kill switch and comes back after it, a routed tunnel is reported as a VPN one, and a VPN revoke reaches auto-tunnel, so it doesn't take the VPN back. Custom Xray configs with nested proxy outbounds are converted to the flat form Xray-core 26.12.22 needs;
- `CHANGELOG.md` with every fork release, filled in by the releases themselves since November 23 (section 3);
- a manual pass on a Pixel 11 Pro XL with Android 17 (section 4).

Still to do:
- manual testing on 2–3 more devices (Android 8, 10, 13, 15/16): start/stop, Wi-Fi ↔ mobile switching, always-on VPN, auto-tunnel, an AmneziaWG config, geo database updates, an IPv6 network, per-app rules;
- measure battery and memory use with the runetfreedom database.

**Stage 2 — usability (2–4 weeks).**
- "Xray routing" status on the tunnel card, and in the notification instead of "proxy".
- Rule tester: enter a domain → see which rule matches (via Xray's `routing` API).
- Rule profiles and a profile choice per tunnel.
- Rules backed up together with the WG Tunnel backup.

**Stage 3 — extensions.**
- Routing together with the kill switch.
- Several tunnels as separate outbounds (for example, `geosite:youtube` → tunnel A, `geosite:openai` → tunnel B).
- Additional Xray outbounds (VLESS/Reality) as separate rule targets.

### Auto-tunnel in the fork

`AutoTunnelWatchdog` adds to the upstream auto-tunnel without changing its logic:

- if auto-tunnel is on in the settings but its service isn't running (the process was force-stopped, the vendor's task manager killed it, or the app crashed twice in a row and Android decided not to restart the service), the service starts again as soon as the app comes to the foreground. The fork also schedules the upstream `ServiceWorker`, which checks the same thing every 15 minutes (upstream declares it but never starts it). After a force stop, Android cancels that job too until the app is launched again, and there's no way around that;
- in release builds the upstream log has no auto-tunnel decisions (debug entries are dropped). The fork logs at INFO level with fixed tags `WgxAutoTunnel` and `WgxRouting` (R8 renames classes, so class-based tags are unreadable in release builds): the service state, the network it sees (type, first letter of the SSID, `usable`, VPN state) and every tunnel start/stop with its source (`USER` or `AUTO_TUNNEL`). Since 5.13.0-x.1 these entries go through Kermit, like upstream's, with the same tags.

## 7. Risks and how they're covered

| Risk | Mitigation |
| --- | --- |
| Upstream rewrote code next to the hooks | Hooks are applied by anchors; if an anchor is gone, an issue is opened for a manual merge |
| Upstream changed the `TunnelProvider` / backend API | The CI build fails before publishing, an issue is opened, the previous release stays current |
| A new Xray version changes the config schema | The weekly update has to pass `xray run -test` on every preset before it's committed |
| Categories disappeared from the geo databases | Validator before the tunnel starts + a clear error in the UI |
| A compromised `libv2ray.aar` | The version is pinned, SHA-256 checking is supported (`xray/libxray.sha256`), the AAR can be built from source |
| Two Go runtimes in one process | Xray runs in the `:xray` process; process death is handled on both sides |
| Leaks around the rules | All IPv4 and IPv6 traffic enters the TUN; DNS on port 53 is intercepted by Xray's DNS module |
