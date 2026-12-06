package com.zaneschepke.wireguardautotunnel.xray

import com.zaneschepke.wireguardautotunnel.xray.RoutedTunnelHealer.Companion.restartDelay
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import org.junit.Assert.assertEquals
import org.junit.Test

class RoutedTunnelHealerTest {

    @Test
    fun `new network restarts after the settle time, then backs off`() {
        assertEquals(5.seconds, restartDelay(0, fresh = true))
        assertEquals(1.minutes, restartDelay(1, fresh = true))
        assertEquals(2.minutes, restartDelay(2, fresh = true))
        assertEquals(5.minutes, restartDelay(3, fresh = true))
        assertEquals(10.minutes, restartDelay(4, fresh = true))
        assertEquals(10.minutes, restartDelay(20, fresh = true))
    }

    @Test
    fun `network the tunnel worked on waits a minute first, then backs off`() {
        assertEquals(1.minutes, restartDelay(0, fresh = false))
        assertEquals(2.minutes, restartDelay(1, fresh = false))
        assertEquals(5.minutes, restartDelay(2, fresh = false))
        assertEquals(10.minutes, restartDelay(3, fresh = false))
        assertEquals(10.minutes, restartDelay(50, fresh = false))
    }
}
