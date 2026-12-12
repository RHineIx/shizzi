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

    @Test
    fun `does not present the tunnel address as a device`() {
        val traffic = """[{"address":"192.0.2.2","up":1400000,"down":13000000}]"""
        val tunnel = setOf("192.0.2.2", "2001:db8::2")
        val known = listOf(ClientAddress("10.11.40.25", "7e:36:3d:cb:5c:01", TetheringType.WIFI))

        assertEquals(true, isTrafficAggregatedAtTunnel(traffic, tunnel))
        val devices = combineClientUsage(traffic, known, tunnel)
        assertEquals(1, devices.size)
        assertEquals("10.11.40.25", devices.single().addresses.single())
        assertEquals(0L, devices.single().down)
    }

    @Test
    fun `matches the DHCP hostname to its MAC`() {
        val client = combineClientUsage(
            "[]",
            listOf(ClientAddress("10.11.40.25", "7E:36:3D:CB:5C:01", TetheringType.WIFI)),
            namesByMac = mapOf("7e:36:3d:cb:5c:01" to "Xiaomi-i12T"),
        ).single()

        assertEquals("Xiaomi-i12T", client.name)
        assertEquals("Xiaomi-i12T", parseClientUsage(org.json.JSONArray().put(client.toJson())).single().name)
    }

    @Test
    fun `old traffic cannot add a disconnected device`() {
        val traffic = """[{"address":"10.11.40.25","up":12,"down":34}]"""

        assertEquals(emptyList<ClientUsage>(), combineClientUsage(
            traffic, emptyList(), includeTrafficOnlyAddresses = false,
        ))
    }

    @Test
    fun `client callback removes stale wifi neighbors while keeping wired clients`() {
        val known = listOf(
            ClientAddress("10.11.40.25", "7e:36:3d:cb:5c:01", TetheringType.WIFI),
            ClientAddress("10.11.40.143", "4e:07:0d:27:51:b5", TetheringType.WIFI),
            ClientAddress("192.0.2.10", "aa:bb:cc:dd:ee:ff", TetheringType.ETHERNET),
        )

        assertEquals(listOf(known[1], known[2]), activeClientAddresses(known, setOf("4e:07:0d:27:51:b5")))
        assertEquals(known, activeClientAddresses(known, null))
    }
}
