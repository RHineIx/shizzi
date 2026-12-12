package dev.shizzi

import java.util.Locale

/** Reads DHCP hostnames exposed by TetheringManager's client callback. */
internal fun tetheredClientNames(clients: Collection<*>): Map<String, String> = buildMap {
    clients.forEach { client ->
        if (client == null) return@forEach
        val mac = runCatching {
            client.javaClass.getMethod("getMacAddress").invoke(client)?.toString()
        }.getOrNull()?.lowercase(Locale.ROOT) ?: return@forEach

        val addresses = runCatching {
            client.javaClass.getMethod("getAddresses").invoke(client) as? Collection<*>
        }.getOrNull().orEmpty()

        val hostname = addresses.firstNotNullOfOrNull { address ->
            address ?: return@firstNotNullOfOrNull null
            runCatching {
                address.javaClass.getMethod("getHostname").invoke(address) as? String
            }.getOrNull()?.trim()?.takeIf(::isUsableDeviceName)
        } ?: return@forEach

        put(mac, hostname)
    }
}

private fun isUsableDeviceName(name: String): Boolean =
    name.isNotEmpty() && name != "*" && name.length <= 64 && name.none { Character.isISOControl(it) }
