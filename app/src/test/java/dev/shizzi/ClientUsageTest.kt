package dev.shizzi

import org.junit.Assert.assertEquals
import org.junit.Test

class ClientUsageTest {
    @Test
    fun `combines ipv4 and ipv6 traffic for the same device`() {
        val traffic = """[{"address":"192.0.2.10","up":10,"down":20},{"address":"2001:db8::10","up":3,"down":4}]"""
        val known = listOf(
            ClientAddress("192.0.2.10", "AA:BB:CC:DD:EE:FF", TetheringType.WIFI),
            ClientAddress("2001:db8::10", "aa:bb:cc:dd:ee:ff", TetheringType.WIFI),
        )

        val client = combineClientUsage(traffic, known).single()

        assertEquals(13L, client.up)
        assertEquals(24L, client.down)
        assertEquals(2, client.addresses.size)
        assertEquals(TetheringType.WIFI, client.downstream)
    }

    @Test
    fun `keeps traffic visible when the neighbor table lacks a client`() {
        val clients = combineClientUsage("""[{"address":"192.0.2.20","up":5,"down":7}]""", emptyList())

        assertEquals("192.0.2.20", clients.single().addresses.single())
        assertEquals(null, clients.single().mac)
    }
}
