package com.zaneschepke.wireguardautotunnel.xray

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.wgtunnel.backend.Tunnel
import com.wgtunnel.backend.exception.BackendException
import com.wgtunnel.backend.model.BackendMode
import com.wgtunnel.backend.model.ProxyConfig
import com.wgtunnel.backend.model.dns.TunnelDnsConfig
import com.wgtunnel.backend.service.RuntimeManager
import com.wgtunnel.parser.Config
import com.wgtunnel.parser.MultihopApps
import com.wgtunnelx.xray.XrayRouting
import com.wgtunnelx.xray.config.RuleProblem
import com.wgtunnelx.xray.config.RuleValidator
import com.wgtunnelx.xray.config.SessionParams
import com.wgtunnelx.xray.config.StrictSplit
import com.wgtunnelx.xray.config.XrayConfigBuilder
import com.wgtunnelx.xray.engine.EngineState
import com.wgtunnelx.xray.engine.RoutingRequest
import com.wgtunnelx.xray.model.RoutingSettings
import com.zaneschepke.wireguardautotunnel.core.tunnel.AppProvider
import com.zaneschepke.wireguardautotunnel.core.tunnel.TunnelProvider
import java.net.InetAddress
import java.net.ServerSocket
import java.security.SecureRandom
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.wgtunnelx.xray.XLog

/**
 * WG Tunnel X: split routing on top of the upstream backend.
 *
 * When routing applies to a tunnel that is about to start in VPN mode, the tunnel is started in the
 * upstream userspace proxy mode instead (AmneziaWG + netstack, SOCKS5 on 127.0.0.1 with random
 * credentials) and [com.wgtunnelx.xray.engine.XrayVpnService] owns the VPN: Xray reads the TUN,
 * sniffs domains and sends each connection to the tunnel, direct or nowhere according to the rules.
 * Every other start is passed through unchanged, so with routing off the app behaves exactly like
 * upstream WG Tunnel.
 */
class RoutingTunnelProvider(
    private val delegate: TunnelProvider,
    private val routing: XrayRouting,
    private val appProvider: AppProvider,
    private val context: Context,
    private val scope: CoroutineScope,
) : TunnelProvider by delegate {

    private val mutex = Mutex()
    @Volatile private var routedTunnelId: Int? = null

    init {
        routing.engine.alwaysOnHandler = { RuntimeManager.alwaysOnCallback?.alwaysOnTriggered() }
        routing.engine.revokeHandler = { id ->
            scope.launch {
                XLog.tag(TAG)
                    .w("Routing ended on its own (revoke or crash), stopping tunnel %s", id)
                if (id != null) stopTunnel(id) else stopActiveTunnels()
            }
        }
        // the backend can stop a tunnel on its own (errors, revoke of a kill switch, ...)
        scope.launch {
            delegate.backendStatus
                .distinctUntilChangedBy { it.activeTunnels.keys }
                .collect { status ->
                    val routed = routedTunnelId ?: return@collect
                    if (routed !in status.activeTunnels.keys && routing.engine.isActive) {
                        mutex.withLock {
                            if (routedTunnelId == routed) {
                                XLog.tag(TAG).i("Tunnel %d went down, stopping routing", routed)
                                routing.engine.stop()
                                routedTunnelId = null
                            }
                        }
                    }
                }
        }
    }

    override suspend fun startTunnel(
        tunnel: Tunnel,
        mode: BackendMode,
        tunnelDnsConfig: TunnelDnsConfig?,
        outerConfig: Config?,
    ): Result<Unit> = mutex.withLock {
        val settings = routing.store.current
        val routed = mode is BackendMode.Vpn && settings.appliesTo(tunnel.id)
        XLog.tag(TAG)
            .i("Starting tunnel %d (%s), routing=%s", tunnel.id, mode::class.simpleName, routed)
        if (mode !is BackendMode.Vpn || !routed) {
            stopRoutingLocked()
            return@withLock delegate.startTunnel(tunnel, mode, tunnelDnsConfig, outerConfig)
        }
        startRoutedLocked(tunnel, mode.config, settings, tunnelDnsConfig, outerConfig)
    }

    private suspend fun startRoutedLocked(
        tunnel: Tunnel,
        config: Config,
        settings: RoutingSettings,
        tunnelDnsConfig: TunnelDnsConfig?,
        outerConfig: Config?,
    ): Result<Unit> {
        routing.geo.refreshState()
        val geo = routing.geo.state.value
        val problems = RuleValidator.validate(settings, geo.geoSite?.codes, geo.geoIp?.codes)
        if (problems.isNotEmpty()) {
            return Result.failure(RoutingConfigException(problems))
        }

        val appConfig =
            withEntryApps(config, outerConfig).getOrElse {
                return Result.failure(it)
            }

        stopRoutingLocked()
        val port = freeLocalPort()
        val user = "x" + randomToken(6)
        val pass = randomToken(24)
        val proxyMode =
            BackendMode.Proxy.Standard(
                config = config,
                proxyConfig =
                    ProxyConfig(
                        socks5 =
                            ProxyConfig.Socks5(
                                host = SessionParams.LOCALHOST,
                                port = port,
                                username = user,
                                password = pass,
                            ),
                    ),
            )
        delegate.startTunnel(tunnel, proxyMode, tunnelDnsConfig, outerConfig).onFailure {
            return Result.failure(it)
        }

        val params =
            sessionParams(config, port, user, pass, settings)
                .copy(strictSplit = strictSplit(tunnel.strictSplitTunnel, appConfig))
        if (params.strictSplit != null && settings.useCustomConfig) {
            XLog.tag(TAG).w("Strict split tunneling is not added to a custom Xray config")
        }
        val json = runCatching {
            XrayConfigBuilder.build(settings, params)
        }
            .getOrElse {
                delegate.stopTunnel(tunnel.id)
                return Result.failure(it)
            }
        val request =
            RoutingRequest(
                tunnelId = tunnel.id,
                sessionName = tunnel.name,
                params = params,
                configJson = json,
                includedApps = appConfig.`interface`.allIncludedApps,
                excludedApps = appConfig.`interface`.allExcludedApps,
                metered = tunnel.isMetered,
                strictSplit = params.strictSplit != null && !settings.useCustomConfig,
                configureIntent = appProvider.createVpnConfigurePendingIntent(context),
            )
        return routing.engine
            .start(request)
            .onSuccess { routedTunnelId = tunnel.id }
            .onFailure {
                XLog.tag(TAG).e(it, "Routing failed to start, stopping tunnel %d", tunnel.id)
                delegate.stopTunnel(tunnel.id)
            }
    }

    override suspend fun stopTunnel(tunnelId: Int): Result<Unit> = mutex.withLock {
        XLog.tag(TAG).i("Stopping tunnel %d", tunnelId)
        if (routedTunnelId == tunnelId) stopRoutingLocked()
        delegate.stopTunnel(tunnelId)
    }

    override suspend fun stopActiveTunnels(): Result<Unit> = mutex.withLock {
        XLog.tag(TAG).i("Stopping all tunnels")
        stopRoutingLocked()
        delegate.stopActiveTunnels()
    }

    private suspend fun stopRoutingLocked() {
        if (routing.engine.isActive || routedTunnelId != null) routing.engine.stop()
        routedTunnelId = null
    }

    val isRouting: Boolean
        get() = routing.engine.state.value is EngineState.Running

    private fun sessionParams(
        config: Config,
        port: Int,
        user: String,
        pass: String,
        settings: RoutingSettings,
    ): SessionParams {
        val iface = config.`interface`
        val dns =
            iface.dns
                ?.split(',')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() && isIpLiteral(it) }
                .orEmpty()
        val addresses = iface.address?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
        val allowed =
            config.peers
                .flatMap { it.allowedIPs?.split(',').orEmpty() }
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        // private AllowedIPs (corporate LANs, the tunnel's own DNS) must win over the LAN bypass
        val tunnelNetworks =
            (allowed.filter(::isPrivateNetwork) + addresses.orEmpty() + dns.map { hostRoute(it) })
                .distinct()
        // the engine drops DisallowedIPs, and outside routing they bypass the VPN
        val disallowed = config.peers.flatMap { it.disallowedIPs.cidrs() }.distinct()
        val effective = config.peers.flatMap { it.effectiveAllowedIPs.cidrs() }
        val hasIpv6 = iface.hasIpv6Address && effective.any { it.contains(':') }
        if (!hasIpv6) XLog.tag(TAG).i("Tunnel has no IPv6, IPv6 connections are refused")
        val packages = settings.rules.filter { it.enabled }.flatMap { it.packages }.toSet()
        return SessionParams(
            socksPort = port,
            socksUser = user,
            socksPass = pass,
            tunnelDns = dns,
            tunnelNetworks = tunnelNetworks,
            directNetworks = disallowed,
            tunnelHasIpv6 = hasIpv6,
            packageUids = resolveUids(packages),
        )
    }

    /**
     * Upstream strict split for a routed tunnel: the same apps as the VPN builder lets in or keeps
     * out, by UID. Like upstream it needs Android 10 to look up the owner of a connection and is
     * off below it, and off when the tunnel neither includes nor excludes apps.
     */
    private fun strictSplit(enabled: Boolean, config: Config): StrictSplit? {
        if (!enabled) return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            XLog.tag(TAG).w("Strict split tunneling needs Android 10 or newer, skipping it")
            return null
        }
        val self = context.packageName
        val included = config.`interface`.allIncludedApps.filter { it != self }
        val excluded = config.`interface`.allExcludedApps.filter { it != self }
        val policy =
            when {
                included.isNotEmpty() ->
                    StrictSplit(
                        StrictSplit.Mode.INCLUDE,
                        resolveUids(included.toSet()).values.toSet(),
                    )
                excluded.isNotEmpty() ->
                    StrictSplit(
                        StrictSplit.Mode.EXCLUDE,
                        resolveUids(excluded.toSet()).values.toSet(),
                    )
                else -> null
            }
        XLog.tag(TAG).i("Strict split: %s", policy)
        return policy
    }

    private fun resolveUids(packages: Set<String>): Map<String, Int> {
        if (packages.isEmpty()) return emptyMap()
        // the owner of a connection can only be looked up from Android 10 on; without a UID the
        // rule is dropped instead of being checked, and failing, for every connection
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            XLog.tag(TAG).w("App rules need Android 10 or newer, skipping them")
            return emptyMap()
        }
        val pm = context.packageManager
        val missing = mutableListOf<String>()
        val uids =
            packages
                .mapNotNull { pkg ->
                    try {
                        pkg to pm.getApplicationInfo(pkg, 0).uid
                    } catch (e: PackageManager.NameNotFoundException) {
                        missing += pkg
                        null
                    }
                }
                .toMap()
        XLog.tag(TAG).i("App UIDs: %s; not installed: %s", uids, missing)
        return uids
    }

    private fun isIpLiteral(value: String): Boolean =
        RuleValidator.isIpOrCidr(value) && !value.contains('/')

    private fun isPrivateNetwork(cidr: String): Boolean {
        val address = cidr.substringBefore('/')
        val prefix = cidr.substringAfter('/', "").toIntOrNull()
        if (!isIpLiteral(address)) return false
        val ip = runCatching { InetAddress.getByName(address) }.getOrNull() ?: return false
        val bytes = ip.address
        val cgnat = bytes.size == 4 && bytes[0] == 100.toByte() && (bytes[1].toInt() and 0xC0) == 64
        val ula = bytes.size == 16 && (bytes[0].toInt() and 0xFE) == 0xFC
        val minPrefix = if (bytes.size == 4) 8 else 7
        return (ip.isSiteLocalAddress || cgnat || ula) && (prefix == null || prefix >= minPrefix)
    }

    private fun hostRoute(ip: String) = if (ip.contains(':')) "$ip/128" else "$ip/32"

    private fun String?.cidrs(): List<String> =
        this?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()

    private fun freeLocalPort(): Int =
        ServerSocket(0, 1, InetAddress.getByName(SessionParams.LOCALHOST)).use { it.localPort }

    private fun randomToken(length: Int): String {
        val alphabet = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val random = SecureRandom()
        return buildString(length) {
            repeat(length) { append(alphabet[random.nextInt(alphabet.length)]) }
        }
    }
}

// fixed tag: R8 renames the class, and the log must stay searchable
private const val TAG = "WgxRouting"

/** Raised before anything is started when the rules cannot work with the installed geo files. */
class RoutingConfigException(val problems: List<RuleProblem>) :
    IllegalStateException(problems.joinToString("; ") { it.describe() })

fun RuleProblem.describe(): String =
    when (this) {
        is RuleProblem.MissingGeoFile -> "$ruleName: $fileName is not downloaded"
        is RuleProblem.UnknownCategory -> "$ruleName: '$category' not found in $fileName"
        is RuleProblem.InvalidValue -> "$ruleName: invalid $field '$value'"
    }

/**
 * [exit] with the apps its multihop [entry] excludes. Upstream merges them only in VPN mode, and a
 * routed tunnel runs the backend in proxy mode while its VPN is the engine's.
 */
internal fun withEntryApps(exit: Config, entry: Config?): Result<Config> {
    if (entry == null) return Result.success(exit)
    return when (val merged = MultihopApps.merge(exit, entry)) {
        is MultihopApps.Result.Merged -> Result.success(merged.exit)
        is MultihopApps.Result.NoAppsLeft ->
            Result.failure(
                BackendException.MultihopNoAppsLeft(
                    "The multihop entry tunnel excludes every app this tunnel includes",
                    merged.included,
                ),
            )
    }
}
