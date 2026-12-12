package dev.shizzi

import org.junit.Assert.assertEquals
import org.junit.Test

class TetheredClientNamesTest {
    class Address(private val hostname: String?) {
        fun getHostname(): String? = hostname
    }

    class Client(private val macAddress: String, private val addresses: List<Address>) {
        fun getMacAddress(): String = macAddress
        fun getAddresses(): List<Address> = addresses
    }

    @Test
    fun `reads a DHCP hostname and normalizes its MAC`() {
        val names = tetheredClientNames(listOf(
            Client("7E:36:3D:CB:5C:01", listOf(Address(null), Address(" Xiaomi-i12T "))),
        ))

        assertEquals("Xiaomi-i12T", names["7e:36:3d:cb:5c:01"])
    }

    @Test
    fun `ignores absent and invalid names`() {
        val snapshot = tetheredClients(listOf(
            Client("7e:36:3d:cb:5c:01", listOf(Address(null))),
            Client("4e:07:0d:27:51:b5", listOf(Address("bad\nname"))),
        ))

        assertEquals(emptyMap<String, String>(), snapshot.names)
        assertEquals(setOf("7e:36:3d:cb:5c:01", "4e:07:0d:27:51:b5"), snapshot.macs)
    }
}
