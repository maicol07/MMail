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
import it.maicol07.mmail.data.GoogleProvider
import it.maicol07.mmail.data.ImapProvider
import it.maicol07.mmail.data.MailAccount
import it.maicol07.mmail.data.MailProviderException
import it.maicol07.mmail.data.NotificationOptions
import it.maicol07.mmail.data.NotificationPreferencesStore
import it.maicol07.mmail.data.OutlookProvider
import it.maicol07.mmail.data.ProviderKind
import it.maicol07.mmail.data.PushConnectionRegistry
import it.maicol07.mmail.data.PushConnectionState
import it.maicol07.mmail.data.PushRelayClient
import it.maicol07.mmail.data.RelayPushEvent
import it.maicol07.mmail.data.RelayRegistration
import it.maicol07.mmail.data.relayWebhookUrl
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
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
    private val subscriptionToAccount = ConcurrentHashMap<String, MailAccount>()
    private val gmailToAccount = ConcurrentHashMap<String, MailAccount>()
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val options = NotificationPreferencesStore.load(this)
        if (!options.enabled || !options.instantEnabled) {
            PushConnectionRegistry.update(PushConnectionState.Disabled)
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
        if (PushConnectionRegistry.state.value != PushConnectionState.Disabled) {
            val options = NotificationPreferencesStore.load(this)
            PushConnectionRegistry.update(
                if (options.enabled && options.instantEnabled) PushConnectionState.Fallback else PushConnectionState.Disabled,
            )
        }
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
        subscriptionToAccount.clear()
        gmailToAccount.clear()

        runnerJob = scope.launch {
            if (!isNetworkAllowed(options.wifiOnly)) {
                PushConnectionRegistry.update(PushConnectionState.Fallback)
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
                PushConnectionRegistry.update(PushConnectionState.Disabled)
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
            } else if (easAccounts.isNotEmpty()) {
                PushConnectionRegistry.update(PushConnectionState.Connected)
            }
        }
    }

    private suspend fun runEasPingLoop(account: MailAccount, options: NotificationOptions) {
        var heartbeat = 480
        var backoffMs = 5_000L
        while (scope.isActive) {
            if (!isNetworkAllowed(options.wifiOnly)) {
                PushConnectionRegistry.update(PushConnectionState.Fallback)
                delay(15_000L)
                continue
            }
            try {
                val easProvider = EasProvider(applicationContext)
                easProvider.restoreAccount()
                easProvider.selectAccount(account.id.substringAfter(':'))
                PushConnectionRegistry.update(PushConnectionState.Connected)
                val result = easProvider.pingInbox(heartbeat)
                backoffMs = 5_000L
                result.suggestedHeartbeatSeconds?.let { heartbeat = it.coerceIn(60, 3540) }
                if (result.hasChanges) {
                    syncAccountSafely(account)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (exception: Exception) {
                Log.w("MMail", "operation=easPing state=failed cause=${exception.javaClass.simpleName}")
                PushConnectionRegistry.update(PushConnectionState.Fallback)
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
                PushConnectionRegistry.update(PushConnectionState.Fallback)
                delay(15_000L)
                continue
            }
            try {
                val imapProvider = ImapProvider(applicationContext)
                imapProvider.restoreAccount()
                imapProvider.selectAccount(account.id.substringAfter(':'))
                val supported = imapProvider.watchInbox {
                    PushConnectionRegistry.update(PushConnectionState.Connected)
                    backoffMs = 5_000L
                    syncAccountSafely(account)
                }
                if (!supported) {
                    Log.w("MMail", "operation=imapIdle state=unsupported")
                    PushConnectionRegistry.update(PushConnectionState.Fallback)
                    return
                }
            } catch (exception: MailProviderException) {
                Log.w("MMail", "operation=imapIdle failure=${exception.failure}")
                PushConnectionRegistry.update(PushConnectionState.Fallback)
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
            PushConnectionRegistry.update(PushConnectionState.Fallback)
            return
        }

        val graphWebhookUrl = relayWebhookUrl(relayUrl, "webhooks/graph")
        val subPrefs = applicationContext.getSharedPreferences(SUBSCRIPTION_PREFS, Context.MODE_PRIVATE)
        val subscriptionIds = mutableSetOf<String>()
        val gmailAddresses = mutableSetOf<String>()

        suspend fun ensureSubscriptions() {
            subscriptionIds.clear()
            gmailAddresses.clear()
            subscriptionToAccount.clear()
            gmailToAccount.clear()

            for (account in accounts) {
                when (account.provider) {
                    ProviderKind.Outlook -> {
                        if (graphWebhookUrl == null) continue
                        val outlook = provider.registry.provider(ProviderKind.Outlook) as? OutlookProvider ?: continue
                        try {
                            outlook.selectAccount(account.id.substringAfter(':'))
                            val savedId = subPrefs.getString("graph_id:${account.id}", null)
                            // A subscription keeps notifying the relay it was created for, so replace it when the relay changes.
                            val existingId = savedId?.takeIf { subPrefs.getString("graph_url:${account.id}", null) == graphWebhookUrl }
                            if (savedId != null && existingId == null) {
                                try {
                                    outlook.deleteSubscription(savedId)
                                } catch (exception: MailProviderException) {
                                    Log.w("MMail", "operation=graphUnsubscribe failure=${exception.failure}")
                                }
                            }
                            val existingExpiry = subPrefs.getLong("graph_exp:${account.id}", 0L)
                            val now = System.currentTimeMillis()
                            val sub = when {
                                existingId != null && existingExpiry - now > RENEW_THRESHOLD_MS ->
                                    existingId to existingExpiry
                                existingId != null -> try {
                                    val renewed = outlook.renewSubscription(existingId)
                                    renewed.id to renewed.expirationEpochMs
                                } catch (_: MailProviderException) {
                                    val clientState = UUID.randomUUID().toString()
                                    val created = outlook.createInboxSubscription(graphWebhookUrl, clientState)
                                    created.id to created.expirationEpochMs
                                }
                                else -> {
                                    val clientState = UUID.randomUUID().toString()
                                    val created = outlook.createInboxSubscription(graphWebhookUrl, clientState)
                                    created.id to created.expirationEpochMs
                                }
                            }
                            subPrefs.edit()
                                .putString("graph_id:${account.id}", sub.first)
                                .putLong("graph_exp:${account.id}", sub.second)
                                .putString("graph_url:${account.id}", graphWebhookUrl)
                                .apply()
                            subscriptionIds.add(sub.first)
                            subscriptionToAccount[sub.first] = account
                        } catch (exception: MailProviderException) {
                            Log.w("MMail", "operation=graphSubscription failure=${exception.failure}")
                        }
                    }

                    ProviderKind.Google -> {
                        val topic = options.gmailPubSubTopic.trim()
                        if (topic.isEmpty()) continue
                        val google = provider.registry.provider(ProviderKind.Google) as? GoogleProvider ?: continue
                        try {
                            google.selectAccount(account.id.substringAfter(':'))
                            val existingExpiry = subPrefs.getLong("gmail_exp:${account.id}", 0L)
                            val topicChanged = subPrefs.getString("gmail_topic:${account.id}", null) != topic
                            if (topicChanged || existingExpiry - System.currentTimeMillis() <= RENEW_THRESHOLD_MS) {
                                // Gmail allows one watched topic at a time.
                                if (topicChanged && existingExpiry > 0L) google.stopWatch()
                                val watch = google.watchInbox(topic)
                                subPrefs.edit()
                                    .putLong("gmail_exp:${account.id}", watch.expirationEpochMs)
                                    .putString("gmail_topic:${account.id}", topic)
                                    .apply()
                            }
                            gmailAddresses.add(account.address.lowercase())
                            gmailToAccount[account.address.lowercase()] = account
                        } catch (exception: MailProviderException) {
                            Log.w("MMail", "operation=gmailWatch failure=${exception.failure}")
                        }
                    }

                    ProviderKind.ExchangeActiveSync, ProviderKind.Imap -> Unit
                }
            }
        }

        ensureSubscriptions()
        val registration = RelayRegistration(subscriptionIds = subscriptionIds, gmailAddresses = gmailAddresses)

        var backoffMs = 5_000L
        val reconnectSignal = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

        val client = PushRelayClient(
            onEvent = { event -> handleRelayEvent(event) },
            onStateChange = { state ->
                if (state == PushConnectionState.Connected) backoffMs = 5_000L
                PushConnectionRegistry.update(state)
            },
            onClosedOrFailed = { reconnectSignal.trySend(Unit) },
        )
        relayClient = client

        // Renewal coroutine for Graph subscriptions & Gmail watches; a child of this loop, so it stops when the relay changes.
        CoroutineScope(currentCoroutineContext()).launch {
            while (isActive) {
                delay(RENEW_CHECK_INTERVAL_MS)
                ensureSubscriptions()
                client.updateRegistration(RelayRegistration(subscriptionIds.toSet(), gmailAddresses.toSet()))
            }
        }

        while (scope.isActive) {
            if (!isNetworkAllowed(options.wifiOnly)) {
                client.disconnect()
                PushConnectionRegistry.update(PushConnectionState.Fallback)
                delay(15_000L)
                continue
            }
            val started = client.connect(relayUrl, options.relayToken, registration)
            if (!started) {
                PushConnectionRegistry.update(PushConnectionState.Fallback)
                return
            }
            reconnectSignal.receive()
            delay(backoffMs)
            backoffMs = (backoffMs * 2).coerceAtMost(60_000L)
        }
    }

    private fun handleRelayEvent(event: RelayPushEvent) {
        val account = when (event.provider) {
            ProviderKind.Outlook -> event.subscriptionId?.let { subscriptionToAccount[it] }
                ?: subscriptionToAccount.values.firstOrNull()
            ProviderKind.Google -> event.emailAddress?.lowercase()?.let { gmailToAccount[it] }
                ?: gmailToAccount.values.firstOrNull()
            ProviderKind.ExchangeActiveSync, ProviderKind.Imap -> null
        } ?: return
        scope.launch { syncAccountSafely(account) }
    }

    private suspend fun syncAccountSafely(account: MailAccount) {
        syncMutex.withLock {
            val provider = MailServices.provider(applicationContext) {}
            try {
                provider.restoreAccount()
                MailServices.syncAccount(applicationContext, provider, account)
            } catch (exception: MailProviderException) {
                Log.w("MMail", "operation=realtimeSync provider=${account.provider} failure=${exception.failure}")
            }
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
                if (options.enabled && options.instantEnabled && PushConnectionRegistry.state.value == PushConnectionState.Fallback) {
                    restartLoops(options)
                }
            }

            override fun onLost(network: Network) {
                val options = NotificationPreferencesStore.load(this@RealtimeMailService)
                if (!isNetworkAllowed(options.wifiOnly)) {
                    PushConnectionRegistry.update(PushConnectionState.Fallback)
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
        private const val STATUS_CHANNEL_ID = "mail_realtime_status"
        private const val FOREGROUND_NOTIFICATION_ID = 4001
        private const val SUBSCRIPTION_PREFS = "push_subscriptions"
        private const val RENEW_THRESHOLD_MS = 12 * 60 * 60 * 1000L
        private const val RENEW_CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L

        fun start(context: Context) {
            val intent = Intent(context.applicationContext, RealtimeMailService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.applicationContext.startForegroundService(intent)
            } else {
                context.applicationContext.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.applicationContext.stopService(Intent(context.applicationContext, RealtimeMailService::class.java))
            PushConnectionRegistry.update(PushConnectionState.Disabled)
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
