package dev.shizzi

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** Forwarded TCP/UDP payload totals. These are not link-layer byte counters. */
data class ClientUsage(
    val addresses: List<String>,
    val mac: String?,
    val downstream: TetheringType?,
    val up: Long,
    val down: Long,
    val name: String? = null,
)

data class ClientAddress(val address: String, val mac: String?, val downstream: TetheringType?)

fun activeClientAddresses(known: List<ClientAddress>, activeMacs: Set<String>?): List<ClientAddress> =
    known.filter { client ->
        client.downstream != TetheringType.WIFI || activeMacs == null ||
            client.mac?.lowercase(Locale.ROOT) in activeMacs
    }

fun isTrafficAggregatedAtTunnel(trafficJson: String, tunnelAddresses: Set<String>): Boolean {
    val rows = runCatching { JSONArray(trafficJson) }.getOrNull() ?: return false
    return (0 until rows.length()).any { index ->
        val row = rows.optJSONObject(index) ?: return@any false
        row.optString("address") in tunnelAddresses &&
            (row.optLong("up") > 0 || row.optLong("down") > 0)
    }
}

fun combineClientUsage(
    trafficJson: String,
    known: List<ClientAddress>,
    tunnelAddresses: Set<String> = emptySet(),
    namesByMac: Map<String, String> = emptyMap(),
    includeTrafficOnlyAddresses: Boolean = true,
): List<ClientUsage> {
    val totals = mutableMapOf<String, Traffic>()
    val rows = runCatching { JSONArray(trafficJson) }.getOrNull() ?: JSONArray()
    for (index in 0 until rows.length()) {
        val row = rows.optJSONObject(index) ?: continue
        val address = row.optString("address").takeIf(String::isNotBlank) ?: continue
        if (address in tunnelAddresses) continue
        totals[address] = Traffic(row.optLong("up").coerceAtLeast(0), row.optLong("down").coerceAtLeast(0))
    }

    val trafficOnly = if (includeTrafficOnlyAddresses) totals.keys.map { ClientAddress(it, null, null) }
        else emptyList()
    val addresses = (known + trafficOnly)
        .filterNot { it.address in tunnelAddresses }
        .distinctBy(ClientAddress::address)
    return addresses.groupBy { it.mac?.lowercase() ?: "ip:${it.address}" }
        .values.map { group ->
            val ips = group.map(ClientAddress::address).distinct().sorted()
            ClientUsage(
                addresses = ips,
                mac = group.firstNotNullOfOrNull(ClientAddress::mac),
                downstream = group.firstNotNullOfOrNull(ClientAddress::downstream),
                up = ips.sumOf { totals[it]?.up ?: 0 },
                down = ips.sumOf { totals[it]?.down ?: 0 },
                name = group.firstNotNullOfOrNull { client ->
                    client.mac?.lowercase(Locale.ROOT)?.let(namesByMac::get)
                },
            )
        }.sortedWith(compareByDescending<ClientUsage> { it.up + it.down }.thenBy { it.addresses.firstOrNull() })
}

fun ClientUsage.toJson(): JSONObject = JSONObject().apply {
    put("addresses", JSONArray(addresses))
    put("mac", mac ?: JSONObject.NULL)
    put("downstream", downstream?.name ?: JSONObject.NULL)
    put("up", up)
    put("down", down)
    put("name", name ?: JSONObject.NULL)
}

fun parseClientUsage(array: JSONArray?): List<ClientUsage> = (0 until (array?.length() ?: 0)).mapNotNull { index ->
    val row = array?.optJSONObject(index) ?: return@mapNotNull null
    val ips = row.optJSONArray("addresses") ?: JSONArray()
    val addresses = (0 until ips.length()).mapNotNull { ips.optString(it).takeIf(String::isNotBlank) }
    if (addresses.isEmpty()) return@mapNotNull null
    ClientUsage(
        addresses,
        row.optString("mac").takeUnless { it.isBlank() || it == "null" },
        runCatching { TetheringType.valueOf(row.optString("downstream")) }.getOrNull(),
        row.optLong("up"),
        row.optLong("down"),
        row.optString("name").takeUnless { it.isBlank() || it == "null" },
    )
}
