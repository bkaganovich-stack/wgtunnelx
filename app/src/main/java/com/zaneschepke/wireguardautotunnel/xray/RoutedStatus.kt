package com.zaneschepke.wireguardautotunnel.xray

import com.wgtunnel.backend.Tunnel
import com.wgtunnel.backend.model.BackendMode
import com.wgtunnel.backend.model.ProxyConfig
import com.wgtunnel.backend.model.dns.TunnelDnsConfig
import com.wgtunnel.backend.state.BackendStatus
import com.wgtunnel.parser.Config
import com.wgtunnelx.xray.model.RoutingSettings
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** The internal proxy of a routed tunnel and the config with the apps its VPN takes. */
internal class RoutedSession(val proxyConfig: ProxyConfig, val appConfig: Config)

/** The arguments of a tunnel start in VPN mode. */
internal class VpnStart(
    val tunnel: Tunnel,
    val mode: BackendMode.Vpn,
    val tunnelDnsConfig: TunnelDnsConfig?,
    val outerConfig: Config?,
)

/** Routing needs the VPN interface to itself: VPN mode, and no kill switch holding it. */
internal fun isRouted(
    mode: BackendMode,
    settings: RoutingSettings,
    tunnelId: Int,
    killSwitch: Boolean,
): Boolean = mode is BackendMode.Vpn && !killSwitch && settings.appliesTo(tunnelId)

/**
 * This status with the routed tunnel in VPN mode. It is recognized by its proxy, whose credentials
 * are random for every start, so the user's own proxy tunnels are never changed.
 */
internal fun BackendStatus.showingRoutedAsVpn(session: RoutedSession?): BackendStatus {
    if (session == null) return this
    val routed =
        activeTunnels.filterValues {
            (it.mode as? BackendMode.Proxy)?.proxyConfig == session.proxyConfig
        }
    if (routed.isEmpty()) return this
    val apps = session.appConfig.`interface`
    return copy(
        activeTunnels =
            activeTunnels +
                routed.mapValues { entry ->
                    val config = checkNotNull(entry.value.mode).config
                    val iface =
                        config.`interface`.copy(
                            includedApplications = apps.includedApplications,
                            excludedApplications = apps.excludedApplications,
                        )
                    entry.value.copy(mode = BackendMode.Vpn(config.copy(`interface` = iface)))
                },
    )
}

/** [source] seen through [transform], with an up-to-date [value] and no coroutine of its own. */
@OptIn(ExperimentalForInheritanceCoroutinesApi::class)
internal class MappedStateFlow<T, R>(
    private val source: StateFlow<T>,
    private val transform: (T) -> R,
) : StateFlow<R> {
    override val value: R
        get() = transform(source.value)

    override val replayCache: List<R>
        get() = listOf(value)

    override suspend fun collect(collector: FlowCollector<R>): Nothing {
        source.map { transform(it) }.distinctUntilChanged().collect(collector)
        awaitCancellation()
    }
}
