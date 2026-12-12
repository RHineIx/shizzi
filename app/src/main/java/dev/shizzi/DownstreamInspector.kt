package dev.shizzi

import android.os.SystemClock

/** What `dumpsys tethering` says about the downstreams asked about. */
sealed interface DownstreamReading {
    object None : DownstreamReading
    object Unknown : DownstreamReading
    class Tethered(val names: List<String>) : DownstreamReading
}

/** Anything short of a confirmed release is a teardown problem. */
val DownstreamReading.problem: String?
    get() = when (this) {
        DownstreamReading.None -> null
        DownstreamReading.Unknown -> "dumpsys tethering timed out; downstream state unknown"
        is DownstreamReading.Tethered -> "downstream still tethered: $names"
    }

fun readDownstream(observation: UpstreamObservation, types: Collection<TetheringType>): DownstreamReading {
    if (observation.didTimeout) return DownstreamReading.Unknown

    val tethered = typedTetheredInterfacesOrGuess(observation.rawOutput)
        .filterValues { type -> type in types }
        .keys
        .toList()

    return when {
        tethered.isEmpty() -> DownstreamReading.None
        else -> DownstreamReading.Tethered(tethered)
    }
}

private val TETHERED_STATE_PATTERN = Regex("""^\s*(\S+)\s+-\s+TetheredState\s+-""")

internal fun tetheredInterfaces(output: String): List<String> =
    output.lineSequence()
        .mapNotNull { line -> TETHERED_STATE_PATTERN.find(line)?.groupValues?.get(1) }
        .distinct()
        .toList()

class DownstreamInspector(private val inspector: UpstreamInspector = UpstreamInspector()) {

    private val ethernetClients = EthernetClients(inspector)

    private var cachedCount = 0
    @Volatile
    private var lastReadAt = 0L

    private var loggedCount = 0

    private var clientAddresses = emptyList<ClientAddress>()
    @Volatile
    private var addressesReadAt = 0L

    @Volatile
    private var clientsSnapshot: TetheredClientSnapshot? = null

    fun updateClients(snapshot: TetheredClientSnapshot) {
        clientsSnapshot = snapshot
        // Tethering sends this callback as soon as its client list changes.
        // Refresh both views on the next status poll instead of waiting for the cache window.
        lastReadAt = 0L
        addressesReadAt = 0L
    }

    fun reset() {
        cachedCount = 0
        lastReadAt = 0L
        loggedCount = 0
        clientAddresses = emptyList()
        addressesReadAt = 0L
        clientsSnapshot = null
    }

    fun findTetheredDownstream(types: Collection<TetheringType>): DownstreamReading =
        readDownstream(inspector.observe(), types)

    fun countDevices(types: Collection<TetheringType> = listOf(TetheringType.WIFI)): Int {
        val now = SystemClock.elapsedRealtime()
        if (now - lastReadAt < REFRESH_INTERVAL_MS) return cachedCount

        val wifi = if (TetheringType.WIFI in types) readWifiClients() ?: return cachedCount else 0
        val usb = if (TetheringType.USB in types) readUsbClients() ?: return cachedCount else 0
        val ethernet = if (TetheringType.ETHERNET in types) readEthernetClients() ?: return cachedCount else 0

        lastReadAt = now
        cachedCount = wifi + usb + ethernet
        logCountChange(cachedCount)
        return cachedCount
    }

    /** Neighbor tables identify a device when Android exposes its IP and MAC. */
    fun clientUsage(
        types: Collection<TetheringType>,
        trafficJson: String,
        tunnelAddresses: Set<String>,
    ): List<ClientUsage> {
        // Neighbor entries and datapath totals can outlive a disconnected device.
        if (countDevices(types) == 0) return emptyList()

        val now = SystemClock.elapsedRealtime()
        if (addressesReadAt == 0L || now - addressesReadAt >= REFRESH_INTERVAL_MS) {
            val observation = inspector.observe()
            if (!observation.didTimeout) {
                val interfaces = typedTetheredInterfacesOrGuess(observation.rawOutput)
                    .filterValues { it != null && it in types }
                val collected = mutableListOf<ClientAddress>()
                for ((name, type) in interfaces) {
                    val neighbors = inspector.observeNeighbors(name)
                    if (neighbors.didTimeout) continue
                    collected += parseNeighbors(neighbors.rawOutput)
                        .filter { it.mac != null && it.state in CLIENT_STATES }
                        .map { ClientAddress(it.address, it.mac, type) }
                }
                clientAddresses = collected
                addressesReadAt = now
            }
        }
        val presentAddresses = activeClientAddresses(clientAddresses, clientsSnapshot?.macs)
        return combineClientUsage(
            trafficJson, presentAddresses, tunnelAddresses, clientsSnapshot?.names.orEmpty(),
            includeTrafficOnlyAddresses = false,
        )
    }

    private fun readWifiClients(): Int? {
        val observation = inspector.observeWifi()
        if (observation.didTimeout) return null

        return parseDeviceCount(observation.rawOutput)
    }

    /** Each tethered USB interface is one host on the other end of the cable. */
    private fun readUsbClients(): Int? {
        val observation = inspector.observe()
        if (observation.didTimeout) return null

        return typedTetheredInterfacesOrGuess(observation.rawOutput)
            .count { (_, type) -> type == TetheringType.USB }
    }

    private fun readEthernetClients(): Int? {
        val observation = inspector.observe()
        if (observation.didTimeout) return null

        val interfaces = typedTetheredInterfacesOrGuess(observation.rawOutput)
            .filterValues { type -> type == TetheringType.ETHERNET }
            .keys
            .toList()
        return ethernetClients.count(interfaces)
    }

    private fun logCountChange(count: Int) {
        if (count == loggedCount) return

        val direction = if (count > loggedCount) "connected" else "disconnected"
        loggedCount = count
        SessionLog.info("client $direction: $count now sharing")
    }

    private fun parseDeviceCount(output: String): Int =
        CONNECTED_CLIENTS_PATTERN.findAll(output)
            .mapNotNull { match -> match.groupValues[1].toIntOrNull() }
            .maxOrNull()
            ?: 0

    private companion object {

        val CLIENT_STATES = setOf("REACHABLE", "STALE", "DELAY", "PROBE")

        private val CONNECTED_CLIENTS_PATTERN =
            Regex("""getConnectedClientList\(\)\.size\(\):\s*(\d+)""")

        private const val REFRESH_INTERVAL_MS = 3_000L
    }
}
