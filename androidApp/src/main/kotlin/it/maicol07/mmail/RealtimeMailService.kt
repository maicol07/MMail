package it.maicol07.mmail

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import it.maicol07.mmail.data.CombinedMailProvider
import it.maicol07.mmail.data.EasProvider
import it.maicol07.mmail.data.ImapProvider
import it.maicol07.mmail.data.MailAccount
import it.maicol07.mmail.data.MailProviderException
import it.maicol07.mmail.data.NotificationOptions
import it.maicol07.mmail.data.NotificationPreferencesStore
import it.maicol07.mmail.data.ProviderKind
import it.maicol07.mmail.data.PushConnectionRegistry
import it.maicol07.mmail.data.PushConnectionState
import it.maicol07.mmail.data.PushRelayClient
import it.maicol07.mmail.data.combined
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Foreground service maintaining instant push connections:
 * - Direct EAS 14.1 Ping for Exchange ActiveSync accounts
 * - Direct IMAP IDLE for IMAP accounts
 * - Self-hosted WebSocket relay + Graph subscriptions / Gmail watch for Outlook and Gmail accounts
 * Automatically reports [PushConnectionState.Fallback] when disconnected so WorkManager takes over.
 */
class RealtimeMailService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var runnerJob: Job? = null
    private val syncMutex = Mutex()
    private var relayClient: PushRelayClient? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val options = NotificationPreferencesStore.load(this)
        if (!options.enabled || !options.instantEnabled) {
            PushConnectionRegistry.clear()
            stopSelf()
            return START_NOT_STICKY
        }
        startForegroundNotification()
        registerNetworkObserver()
        restartLoops(options)
        return START_STICKY
    }

    override fun onDestroy() {
        unregisterNetworkObserver()
        relayClient?.disconnect()
        relayClient = null
        scope.cancel()
        val wasConnected = PushConnectionRegistry.states.value.isNotEmpty()
        PushConnectionRegistry.clear()
        val options = NotificationPreferencesStore.load(this)
        if (wasConnected && options.enabled && options.instantEnabled) PushConnectionRegistry.update(NETWORK_SOURCE, PushConnectionState.Fallback)
        super.onDestroy()
    }

    private fun startForegroundNotification() {
        val notification = runBlocking { MailServices.notifications(this@RealtimeMailService).realtimeServiceNotification() }
        // Not dataSync: Android 15+ stops it after 6 hours a day and does not let it start at boot.
        val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, FOREGROUND_NOTIFICATION_ID, notification, serviceType)
    }

    private fun restartLoops(options: NotificationOptions) {
        runnerJob?.cancel()
        relayClient?.disconnect()
        relayClient = null
        PushConnectionRegistry.clear()

        runnerJob = scope.launch {
            if (!isNetworkAllowed(options.wifiOnly)) {
                PushConnectionRegistry.update(NETWORK_SOURCE, PushConnectionState.Fallback)
                return@launch
            }
            val provider = MailServices.provider(applicationContext) {}
            try {
                provider.restoreAccount()
            } catch (exception: MailProviderException) {
                Log.w("MMail", "operation=realtimeRestore failure=${exception.failure}")
            }
            val instantAccounts = provider.accounts.filter { options.isAccountInstantEnabled(it.id) }
            if (instantAccounts.isEmpty()) {
                PushConnectionRegistry.clear()
                stopSelf()
                return@launch
            }

            val easAccounts = instantAccounts.filter { it.provider == ProviderKind.ExchangeActiveSync }
            val relayAccounts = instantAccounts.filter { it.provider == ProviderKind.Outlook || it.provider == ProviderKind.Google }
            val imapAccounts = instantAccounts.filter { it.provider == ProviderKind.Imap }

            easAccounts.forEach { account ->
                launch { runEasPingLoop(account, options) }
            }
            imapAccounts.forEach { account ->
                launch { runImapIdleLoop(account, options) }
            }

            if (relayAccounts.isNotEmpty()) {
                launch { runRelayLoop(provider, relayAccounts, options) }
            }
        }
    }

    private suspend fun runEasPingLoop(account: MailAccount, options: NotificationOptions) {
        var heartbeat = 480
        var backoffMs = 5_000L
        while (scope.isActive) {
            if (!isNetworkAllowed(options.wifiOnly)) {
                PushConnectionRegistry.update(account.id, PushConnectionState.Fallback)
                delay(15_000L)
                continue
            }
            val healthy = try {
                val easProvider = EasProvider(applicationContext)
                easProvider.restoreAccount()
                easProvider.selectAccount(account.id.substringAfter(':'))
                PushConnectionRegistry.update(account.id, PushConnectionState.Connected)
                val result = easProvider.pingInbox(heartbeat)
                val adjusted = result.adjustedHeartbeat(heartbeat)?.also { heartbeat = it }
                if (!result.succeeded) Log.w("MMail", "operation=easPing state=refused status=${result.status}")
                // The server reports the same changes at once until a sync collects them.
                if (result.hasChanges) syncAccountSafely(account) else result.succeeded || adjusted != null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (exception: Exception) {
                // A request interrupted by a restart must not overwrite the state of the new connection.
                currentCoroutineContext().ensureActive()
                Log.w("MMail", "operation=easPing state=failed cause=${exception.javaClass.simpleName}")
                false
            }
            if (healthy) {
                backoffMs = 5_000L
            } else {
                PushConnectionRegistry.update(account.id, PushConnectionState.Fallback)
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(60_000L)
            }
        }
    }

    /** Every connection starts with a sync, which finds what arrived while disconnected. */
    private suspend fun runImapIdleLoop(account: MailAccount, options: NotificationOptions) {
        var backoffMs = 5_000L
        while (scope.isActive) {
            if (!isNetworkAllowed(options.wifiOnly)) {
                PushConnectionRegistry.update(account.id, PushConnectionState.Fallback)
                delay(15_000L)
                continue
            }
            try {
                val imapProvider = ImapProvider(applicationContext)
                imapProvider.restoreAccount()
                imapProvider.selectAccount(account.id.substringAfter(':'))
                val supported = imapProvider.watchInbox {
                    PushConnectionRegistry.update(account.id, PushConnectionState.Connected)
                    backoffMs = 5_000L
                    syncAccountSafely(account)
                }
                if (!supported) {
                    Log.w("MMail", "operation=imapIdle state=unsupported")
                    PushConnectionRegistry.update(account.id, PushConnectionState.Fallback)
                    return
                }
            } catch (exception: MailProviderException) {
                currentCoroutineContext().ensureActive()
                Log.w("MMail", "operation=imapIdle failure=${exception.failure}")
                PushConnectionRegistry.update(account.id, PushConnectionState.Fallback)
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(60_000L)
            }
        }
    }

    private suspend fun runRelayLoop(
        provider: CombinedMailProvider,
        accounts: List<MailAccount>,
        options: NotificationOptions,
    ) {
        val relayUrl = options.relayUrl.trim()
        if (relayUrl.isEmpty()) {
            PushConnectionRegistry.update(RELAY_SOURCE, PushConnectionState.Fallback)
            return
        }

        PushConnectionRegistry.update(RELAY_SOURCE, PushConnectionState.Connecting)
        // Replaced as a whole on renewal, because events arrive on other threads.
        val active = AtomicReference(PushSubscriptions.ensure(applicationContext, provider, accounts, options))
        currentCoroutineContext().ensureActive()

        var backoffMs = 5_000L
        val reconnectSignal = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

        val client = PushRelayClient(
            onEvent = { event -> active.get().find(event)?.let { scope.launch { syncAccountSafely(it) } } },
            onStateChange = { state ->
                if (state == PushConnectionState.Connected) backoffMs = 5_000L
                PushConnectionRegistry.update(RELAY_SOURCE, state)
            },
            onClosedOrFailed = { reconnectSignal.trySend(Unit) },
        )
        client.updateRegistration(active.get().registration)
        relayClient = client

        // Renewal coroutine for Graph subscriptions & Gmail watches; a child of this loop, so it stops when the relay changes.
        CoroutineScope(currentCoroutineContext()).launch {
            while (isActive) {
                delay(RENEW_CHECK_INTERVAL_MS)
                active.set(PushSubscriptions.ensure(applicationContext, provider, accounts, options))
                client.updateRegistration(active.get().registration)
            }
        }

        while (scope.isActive) {
            if (!isNetworkAllowed(options.wifiOnly)) {
                client.disconnect()
                PushConnectionRegistry.update(RELAY_SOURCE, PushConnectionState.Fallback)
                delay(15_000L)
                continue
            }
            val started = client.connect(relayUrl, options.relayToken)
            if (!started) {
                PushConnectionRegistry.update(RELAY_SOURCE, PushConnectionState.Fallback)
                return
            }
            reconnectSignal.receive()
            delay(backoffMs)
            backoffMs = (backoffMs * 2).coerceAtMost(60_000L)
        }
    }

    /** Returns whether the changes were collected. */
    private suspend fun syncAccountSafely(account: MailAccount): Boolean =
        syncMutex.withLock {
            val provider = MailServices.provider(applicationContext) {}
            try {
                provider.restoreAccount()
                MailServices.syncAccount(applicationContext, provider, account) != null
            } catch (exception: MailProviderException) {
                Log.w("MMail", "operation=realtimeSync provider=${account.provider} failure=${exception.failure}")
                false
            }
        }

    private fun isNetworkAllowed(wifiOnly: Boolean): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
        return !wifiOnly || caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    private fun registerNetworkObserver() {
        if (networkCallback != null) return
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val options = NotificationPreferencesStore.load(this@RealtimeMailService)
                if (options.enabled && options.instantEnabled && PushConnectionRegistry.states.value.combined() == PushConnectionState.Fallback) {
                    restartLoops(options)
                }
            }

            override fun onLost(network: Network) {
                val options = NotificationPreferencesStore.load(this@RealtimeMailService)
                if (!isNetworkAllowed(options.wifiOnly)) {
                    PushConnectionRegistry.update(NETWORK_SOURCE, PushConnectionState.Fallback)
                }
            }
        }
        networkCallback = callback
        runCatching { cm.registerDefaultNetworkCallback(callback) }
    }

    private fun unregisterNetworkObserver() {
        val callback = networkCallback ?: return
        networkCallback = null
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        runCatching { cm.unregisterNetworkCallback(callback) }
    }

    companion object {
        private const val FOREGROUND_NOTIFICATION_ID = 4001
        private const val NETWORK_SOURCE = "network"
        private const val RELAY_SOURCE = "relay"
        private const val RENEW_CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L

        fun start(context: Context) {
            val intent = Intent(context.applicationContext, RealtimeMailService::class.java)
            context.applicationContext.startForegroundService(intent)
        }

        fun stop(context: Context) {
            context.applicationContext.stopService(Intent(context.applicationContext, RealtimeMailService::class.java))
            PushConnectionRegistry.clear()
        }
    }
}

/** Restarts realtime push and periodic sync after device reboot if enabled. */
class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        MailServices.applySyncConfiguration(context)
    }
}
