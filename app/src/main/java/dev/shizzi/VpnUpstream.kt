package dev.shizzi

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities

class VpnUpstream(
    private val context: Context,
    private val onLost: (String) -> Unit,
) {

    private var watchdog: VpnWatchdog? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    var handle = UNBOUND
        private set

    val isBound: Boolean get() = handle != UNBOUND

    private fun locator() = ConnectivityVpnLocator(context.connectivityManager())

    fun isVpnPresent(): Boolean = locator().currentVpnHandle() != UNBOUND

    fun dnsServers(): Result<List<java.net.InetAddress>> = locator().currentVpnDnsServers()

    fun follow(group: SessionResources) {
        val watcher = VpnWatchdog(locator()) { binding ->
            apply(group, binding)
        }
        watchdog = watcher

        val adopted = watcher.adoptCurrentVpn()
        if (adopted != UNBOUND) {
            group.bindDatapathTo(adopted)
            handle = adopted
            SessionLog.info("vpn present at start: datapath pinned to handle $adopted")
        }
        watcher.start()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = watcher.wake()
            override fun onLost(network: Network) = watcher.wake()
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = watcher.wake()
        }
        val manager = context.connectivityManager()
        runCatching { manager.registerDefaultNetworkCallback(callback) }
            .onSuccess { networkCallback = callback }
            .onFailure { SessionLog.warn("vpn network events unavailable, polling instead: ${it.message}") }
    }

    fun stop() {
        networkCallback?.let { callback ->
            runCatching { context.connectivityManager().unregisterNetworkCallback(callback) }
        }
        networkCallback = null
        watchdog?.stop()
        watchdog = null
        handle = UNBOUND
    }

    private fun apply(group: SessionResources, binding: VpnBinding) {
        when (binding) {
            is VpnBinding.Adopted -> {
                group.bindDatapathTo(binding.handle)
                handle = binding.handle
            }

            is VpnBinding.Lost -> {
                SessionLog.warn("vpn lost: ${binding.problem}")
                handle = UNBOUND
                onLost(binding.problem)
            }
        }
    }

    private companion object {

        const val UNBOUND = 0L
    }
}
