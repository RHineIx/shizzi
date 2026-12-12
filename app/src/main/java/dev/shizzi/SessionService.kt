package dev.shizzi

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay

class SessionService : Service() {

    private val scope = CoroutineScope(SupervisorJob())
    private val controller = TetherClient()
    private val notification by lazy { SessionNotification(this) }
    private val statusPoller = SessionStatusPoller(scope, controller)

    private var lastNotificationState: NotificationState? = null
    private var lastNotificationTraffic: Traffic? = null
    private var lastNotificationAt = 0L

    private val internalState get() = sessionState

    private var isStopping = false

    private var reportTo: AutomationCommand? = null

    private var startJob: Job? = null
    private var vpnWaitJob: Job? = null

    private var generation = 0

    private val sessionLock = Mutex()

    override fun onCreate() {
        super.onCreate()
        controller.onSessionLost = ::handleSessionLost
        liveService = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        isStopping = intent?.action == ACTION_STOP
        reportTo = intent?.getStringExtra(EXTRA_REPORT_AS)
            ?.let { runCatching { AutomationCommand.valueOf(it) }.getOrNull() }
        startForeground(
            NOTIFICATION_ID,
            notification.build(
                SessionUiState(status = UiStatus.LOADING),
                isStopping,
            ),
        )

        when {
            isStopping -> stopSession()
            else -> startSession()
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startSession() {
        if (internalState.value.isBusy) {
            announceOutcome()
            return
        }
        val attempt = ++generation
        recovery.cancel()
        vpnWaitJob?.cancel()
        vpnWaitJob = null
        internalState.update {
            it.copy(
                isBusy = true,
                status = UiStatus.LOADING,
                lastError = "",
                detail = "",
                isHotspotPossiblyOn = false,
            )
        }

        startJob = scope.launch {

            val outcome = try {
                val settings = settingsStore().settings.first()
                sessionLock.withLock {
                    if (attempt != generation) return@launch
                    Result.success(controller.start(settings))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Result.failure(failure)
            }
            if (attempt != generation) return@launch

            outcome.exceptionOrNull()?.let { failure ->
                SessionLog.error(
                    "start failed in the app process: " +
                        "${failure.javaClass.name}: ${failure.message}",
                )
            }

            internalState.update { current -> current.applyOutcome(outcome) }
            publishState()
            announceOutcome()
            followStatus()
        }
    }

    private fun followStatus() = statusPoller.follow(
        isConnected = { internalState.value.status == UiStatus.CONNECTED },
        onStatus = { outcome ->
            internalState.update { current -> current.applyOutcome(outcome) }
            publishState()
            if (internalState.value.status == UiStatus.READY) finishEndedSession()
            if (internalState.value.status == UiStatus.ERROR &&
                internalState.value.lastError.startsWith(SessionError.VPN_LOST) &&
                !internalState.value.lastError.contains(SessionError.TEARDOWN_INCOMPLETE)
            ) waitForVpnReturn()
        },
    )

    private fun waitForVpnReturn() {
        if (vpnWaitJob?.isActive == true) return
        val waitingGeneration = generation
        vpnWaitJob = scope.launch {
            val enabled = runCatching { settingsStore().settings.first().autoResumeVpn }.getOrDefault(false)
            if (!enabled || waitingGeneration != generation) return@launch

            statusPoller.stop()
            internalState.update { it.asWaitingForVpn() }
            publishState()
            val locator = ConnectivityVpnLocator(getSystemService(android.net.ConnectivityManager::class.java))
            while (waitingGeneration == generation) {
                delay(VPN_RECHECK_MS)
                if (locator.currentVpnHandle() == UNBOUND) continue
                if (waitingGeneration != generation) return@launch
                vpnWaitJob = null
                internalState.update { it.asStopped() }
                startSession()
                return@launch
            }
        }
    }

    /** The session stopped on its own, as a stop would; release it the same way. */
    private fun finishEndedSession() {
        val ended = generation

        scope.launch {
            sessionLock.withLock { controller.unbindAndStopDaemon() }
            if (ended == generation) stopSelf()
        }
    }

    private fun settingsStore(): SettingsStore =
        (application as App).settingsStore

    private fun stopSession() {
        val stopped = ++generation

        val abandoned = startJob
        startJob = null

        recovery.cancel()
        vpnWaitJob?.cancel()
        vpnWaitJob = null
        statusPoller.stop()

        internalState.update {
            it.asStopped().copy(isBusy = true)
        }

        scope.launch {

            abandoned?.cancelAndJoin()

            val outcome = sessionLock.withLock {
                val result = runCatching { controller.stop() }
                    .onFailure { SessionLog.error("teardown failed: ${it.message}") }

                controller.unbindAndStopDaemon()
                result
            }

            if (stopped != generation) return@launch

            internalState.update { it.applyOutcome(outcome) }
            publishState()

            announceOutcome()

            stopSelf()
        }
    }

    private fun handleSessionLost() {
        statusPoller.stop()
        isStopping = false

        SessionLog.error("shell process died")
        recovery.onHelperLost(internalState.value.downstreams)
    }

    private val recoveryHost = object : RecoveryHost {

        override fun showReconnecting() {
            internalState.update { current -> current.asReconnecting() }
            publishState()
        }

        override fun showWaitingForShizuku() {
            internalState.update { current -> current.asWaitingForShizuku() }
            publishState()
        }

        override suspend fun restartSession(): Boolean {
            val settings = settingsStore().settings.first()
            val outcome = sessionLock.withLock {
                runCatching {
                    controller.start(settings)
                }
            }
            currentCoroutineContext().ensureActive()

            val restarted = internalState.value.applyOutcome(outcome)
            if (restarted.status != UiStatus.CONNECTED) {
                SessionLog.warn("restart did not come up: ${restarted.lastError}")
                return false
            }

            internalState.update { restarted.copy(isReconnecting = false) }
            publishState()
            followStatus()
            return true
        }

        override suspend fun endSession(end: RecoveryAction.End) {
            val problem = releaseOrphaned(end)
            problem?.let { SessionLog.error("orphan recovery failed: $it") }

            val isHotspotPossiblyOn = problem != null
            internalState.update { current ->
                current.asEnded(end.reason.message(isHotspotPossiblyOn), isHotspotPossiblyOn)
            }
            publishState()

            sessionLock.withLock { controller.unbindAndStopDaemon() }
            stopSelf()
        }
    }

    private val recovery = SessionRecoveryRunner(scope, recoveryHost)

    /** Null once the downstreams the lost helper started are down. */
    private suspend fun releaseOrphaned(end: RecoveryAction.End): String? = when {
        end.orphaned.isEmpty() -> null
        end.reason == SessionEnd.SHIZUKU_STOPPED -> "Shizuku is not running"
        else -> sessionLock.withLock { controller.releaseOrphanedDownstream(end.orphaned) }
    }

    private fun announceOutcome() {
        val command = reportTo ?: return
        reportTo = null
        AutomationResult.announce(this, command, internalState.value)
    }

    @Synchronized
    private fun publishState() {
        val state = internalState.value
        val important = NotificationState(
            state.status, isStopping, state.isVpnBound, state.isVpnBypassed,
            state.isWaitingForWired, state.isWaitingForShizuku, state.isWaitingForVpn,
            state.isReconnecting, state.clientCount, state.lastError,
        )
        val traffic = state.traffic
        val now = SystemClock.elapsedRealtime()
        if (important == lastNotificationState) {
            if (traffic == lastNotificationTraffic) return
            if (now - lastNotificationAt < NOTIFICATION_TRAFFIC_INTERVAL_MS) return
        }
        notificationManager().notify(
            NOTIFICATION_ID,
            notification.build(state, isStopping),
        )
        lastNotificationState = important
        lastNotificationTraffic = traffic
        lastNotificationAt = now
    }

    private fun notificationManager(): NotificationManager =
        getSystemService(NotificationManager::class.java)

    override fun onDestroy() {
        recovery.cancel()
        vpnWaitJob?.cancel()
        controller.onSessionLost = null
        controller.unbind()
        scope.cancel()
        liveService = null
        super.onDestroy()
    }

    companion object {
        private const val NOTIFICATION_TRAFFIC_INTERVAL_MS = 5_000L
        private const val VPN_RECHECK_MS = 2_000L
        private const val NOTIFICATION_ID = 1
        const val ACTION_STOP = "dev.shizzi.STOP_SESSION"
        const val EXTRA_REPORT_AS = "reportAs"

        private val sessionState = MutableStateFlow(SessionUiState())

        val liveState: StateFlow<SessionUiState> = sessionState.asStateFlow()

        private var liveService: SessionService? = null

        val isRunning: Boolean get() = liveService != null

        val isSessionUp: Boolean get() = liveState.value.status == UiStatus.CONNECTED

        val isSessionBusy: Boolean get() = liveState.value.status == UiStatus.LOADING

        val isSessionRecovering: Boolean get() = liveState.value.isRecovering

        fun start(context: Context, reportAs: AutomationCommand? = null) {
            context.startForegroundService(
                Intent(context, SessionService::class.java).reporting(reportAs),
            )
        }

        fun stop(context: Context, reportAs: AutomationCommand? = null) {
            context.startForegroundService(
                Intent(context, SessionService::class.java)
                    .setAction(ACTION_STOP)
                    .reporting(reportAs),
            )
        }

        private fun Intent.reporting(command: AutomationCommand?): Intent = when (command) {
            null -> this
            else -> putExtra(EXTRA_REPORT_AS, command.name)
        }
    }

    private data class NotificationState(
        val status: UiStatus,
        val isStopping: Boolean,
        val isVpnBound: Boolean,
        val isVpnBypassed: Boolean,
        val isWaitingForWired: Boolean,
        val isWaitingForShizuku: Boolean,
        val isWaitingForVpn: Boolean,
        val isReconnecting: Boolean,
        val clientCount: Int,
        val lastError: String,
    )
}
