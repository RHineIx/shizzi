package dev.shizzi

import java.util.Locale

/** The currently tethered MACs and DHCP hostnames exposed by Android. */
data class TetheredClientSnapshot(
    val macs: Set<String>,
    val names: Map<String, String>,
)

internal fun tetheredClients(clients: Collection<*>): TetheredClientSnapshot {
    val macs = mutableSetOf<String>()
    val names = mutableMapOf<String, String>()
    clients.forEach { client ->
        if (client == null) return@forEach
        val mac = runCatching {
            client.javaClass.getMethod("getMacAddress").invoke(client)?.toString()
        }.getOrNull()?.lowercase(Locale.ROOT) ?: return@forEach
        macs += mac

        val addresses = runCatching {
            client.javaClass.getMethod("getAddresses").invoke(client) as? Collection<*>
        }.getOrNull().orEmpty()

        val hostname = addresses.firstNotNullOfOrNull { address ->
            address ?: return@firstNotNullOfOrNull null
            runCatching {
                address.javaClass.getMethod("getHostname").invoke(address) as? String
            }.getOrNull()?.trim()?.takeIf(::isUsableDeviceName)
        } ?: return@forEach

        names[mac] = hostname
    }
    return TetheredClientSnapshot(macs, names)
}

internal fun tetheredClientNames(clients: Collection<*>): Map<String, String> = tetheredClients(clients).names

private fun isUsableDeviceName(name: String): Boolean =
    name.isNotEmpty() && name != "*" && name.length <= 64 && name.none { Character.isISOControl(it) }
