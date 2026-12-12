package dev.shizzi

import java.util.concurrent.atomic.AtomicBoolean

sealed interface VpnBinding {

    data class Adopted(val handle: Long) : VpnBinding

    data class Lost(val problem: String) : VpnBinding
}

fun interface VpnLocator {

    fun currentVpnHandle(): Long
}

class VpnWatchdog(
    private val locator: VpnLocator,
    private val onChange: (VpnBinding) -> Unit,
) {

    private val isRunning = AtomicBoolean(false)
    private val timer = CheckTimer(POLL_INTERVAL_MS)
    private var thread: Thread? = null

    private var boundHandle = UNBOUND

    private var consecutiveMisses = 0

    fun adoptCurrentVpn(): Long {
        boundHandle = locator.currentVpnHandle()
        return boundHandle
    }

    fun start() {
        if (!isRunning.compareAndSet(false, true)) return

        thread = Thread({ monitor() }, "vpn-watchdog").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        isRunning.set(false)

        val watcher = thread
        thread = null
        if (watcher != null && watcher != Thread.currentThread()) watcher.interrupt()
    }

    /** Check promptly when Android reports a default-network change. */
    fun wake() = timer.wake()

    private fun monitor() {
        while (isRunning.get()) {
            val check = runCatching { timer.await() }.getOrElse { return }
            if (!isRunning.get()) return

            val binding = evaluate(countMiss = check == CheckKind.FULL) ?: continue
            if (binding is VpnBinding.Lost) isRunning.set(false)

            onChange(binding)
            if (binding is VpnBinding.Lost) return
        }
    }

    internal fun evaluate(countMiss: Boolean = true): VpnBinding? {
        val observed = locator.currentVpnHandle()

        if (observed != UNBOUND) return adopt(observed)

        if (boundHandle == UNBOUND) return null
        // Callback bursts during a VPN handover must not exhaust the grace period.
        if (!countMiss) return null

        consecutiveMisses++
        if (consecutiveMisses < MISSES_BEFORE_TEARDOWN) {
            SessionLog.warn(
                "vpn strike $consecutiveMisses/$MISSES_BEFORE_TEARDOWN: " +
                    "no VPN present, session is bound to $boundHandle",
            )
            return null
        }
        return VpnBinding.Lost(SessionError.VPN_LOST)
    }

    private fun adopt(observed: Long): VpnBinding? {
        consecutiveMisses = 0
        if (observed == boundHandle) return null

        val previous = boundHandle
        boundHandle = observed
        SessionLog.info(adoptionMessage(previous, observed))
        return VpnBinding.Adopted(observed)
    }

    private fun adoptionMessage(previous: Long, adopted: Long): String = when (previous) {
        UNBOUND -> "vpn adopted: pinning the datapath to handle $adopted"
        else -> "vpn replaced: handle $previous is gone, re-pinning to $adopted"
    }

    private companion object {
        const val UNBOUND = 0L
        const val POLL_INTERVAL_MS = 5_000L

        const val MISSES_BEFORE_TEARDOWN = 2
    }
}
