package com.zaneschepke.wireguardautotunnel.xray

import com.wgtunnel.backend.model.BackendMode
import com.wgtunnel.backend.model.ProxyConfig
import com.wgtunnel.backend.state.ActiveTunnel
import com.wgtunnel.backend.state.BackendStatus
import com.wgtunnel.parser.Config
import com.wgtunnelx.xray.model.RoutingSettings
import com.zaneschepke.wireguardautotunnel.core.integration.hasProxyTunnel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RoutedStatusTest {

    private fun config(apps: String = "") =
        Config.parseQuickString(
            """
            [Interface]
            PrivateKey = AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=
            Address = 10.0.0.2/32
            $apps

            [Peer]
            PublicKey = AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=
            AllowedIPs = 0.0.0.0/0
            Endpoint = 192.0.2.1:51820
            """
                .trimIndent(),
        )

    private fun proxy(pass: String) =
        ProxyConfig(socks5 = ProxyConfig.Socks5(port = 1080, username = "u", password = pass))

    private fun status(vararg modes: BackendMode) =
        BackendStatus(
            activeTunnels =
                modes.withIndex().associate { it.index + 1 to ActiveTunnel(mode = it.value) },
        )

    private val on = RoutingSettings(enabled = true)

    @Test
    fun `a VPN tunnel is routed only without the kill switch`() {
        val vpn = BackendMode.Vpn(config())
        assertTrue(isRouted(vpn, on, 1, killSwitch = false))
        assertFalse(isRouted(vpn, on, 1, killSwitch = true))
        assertFalse(isRouted(vpn, RoutingSettings(enabled = false), 1, killSwitch = false))
        assertFalse(isRouted(BackendMode.Proxy(config(), proxy("p")), on, 1, killSwitch = false))
    }

    @Test
    fun `the routed tunnel is shown as a VPN with its apps and no proxy`() {
        val session = RoutedSession(proxy("random"), config("ExcludedApplications = a, b"))
        val shown =
            status(BackendMode.Proxy(config(), proxy("random"))).showingRoutedAsVpn(session)
        assertFalse(shown.hasProxyTunnel())
        val mode = shown.activeTunnels.getValue(1).mode as BackendMode.Vpn
        assertEquals(listOf("a", "b"), mode.config.`interface`.allExcludedApps.toList())
    }

    @Test
    fun `the user's own proxy tunnel is unchanged`() {
        val status = status(BackendMode.Proxy(config(), proxy("mine")))
        assertSame(status, status.showingRoutedAsVpn(RoutedSession(proxy("random"), config())))
        assertSame(status, status.showingRoutedAsVpn(null))
    }

    @Test
    fun `a mapped state flow has the current value and skips repeats`() = runBlocking {
        val source = MutableStateFlow(1)
        val mapped = MappedStateFlow(source) { it / 2 }
        assertEquals(0, mapped.value)
        source.value = 4
        assertEquals(2, mapped.value)
        assertEquals(listOf(2), mapped.take(1).toList())
    }
}
