package com.zaneschepke.wireguardautotunnel.xray

import com.wgtunnel.backend.exception.BackendException
import com.wgtunnel.parser.Config
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WithEntryAppsTest {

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

    @Test
    fun `without an entry the config is unchanged`() {
        val exit = config("ExcludedApplications = a")
        assertSame(exit, withEntryApps(exit, null).getOrThrow())
    }

    @Test
    fun `apps the entry excludes are excluded too`() {
        val merged =
            withEntryApps(
                    config("ExcludedApplications = a"),
                    config("ExcludedApplications = a, b"),
                )
                .getOrThrow()
        assertEquals(listOf("a", "b"), merged.`interface`.allExcludedApps)
    }

    @Test
    fun `included apps lose the ones the entry excludes`() {
        val merged =
            withEntryApps(
                    config("IncludedApplications = a, b"),
                    config("ExcludedApplications = b"),
                )
                .getOrThrow()
        assertEquals(listOf("a"), merged.`interface`.allIncludedApps)
        assertTrue(merged.`interface`.allExcludedApps.isEmpty())
    }

    @Test
    fun `no app left fails instead of letting every app in`() {
        val result =
            withEntryApps(config("IncludedApplications = a"), config("ExcludedApplications = a"))
        assertTrue(result.exceptionOrNull() is BackendException.MultihopNoAppsLeft)
    }
}
