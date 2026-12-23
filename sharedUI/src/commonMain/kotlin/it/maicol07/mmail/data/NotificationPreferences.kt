package it.maicol07.mmail.data

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Periodic sync cadence (also used as fallback when instant push drops). */
enum class SyncInterval(val minutes: Long?) {
    Instant(null),
    Minutes15(15),
    Minutes30(30),
    Minutes60(60),
    Manual(null),
}

/** Android shows at most this many buttons on a notification. */
const val MaxNotificationActions = 3

/** Quick actions available directly on new-mail notifications. */
enum class NotificationQuickAction {
    MarkRead,
    Archive,
    Delete,
    Star,
    Reply,
}

/** Live connection status for Wino-style realtime push notifications. */
enum class PushConnectionState {
    Disabled,
    Connecting,
    Connected,
    Fallback,
}

data class AccountNotificationOptions(
    val enabled: Boolean = true,
    val instantEnabled: Boolean = true,
)

data class NotificationOptions(
    val enabled: Boolean = true,
    val instantEnabled: Boolean = false,
    val syncInterval: SyncInterval = SyncInterval.Minutes15,
    val wifiOnly: Boolean = false,
    val showBodyPreview: Boolean = true,
    /** Buttons in display order, without duplicates. */
    val quickActions: List<NotificationQuickAction> = listOf(
        NotificationQuickAction.MarkRead,
        NotificationQuickAction.Archive,
    ),
    val relayUrl: String = "",
    val relayToken: String = "",
    val gmailPubSubTopic: String = "",
    val accounts: Map<String, AccountNotificationOptions> = emptyMap(),
) {
    fun forAccount(accountId: String): AccountNotificationOptions =
        accounts[accountId] ?: AccountNotificationOptions()

    fun isAccountNotificationsEnabled(accountId: String): Boolean =
        enabled && forAccount(accountId).enabled

    fun isAccountInstantEnabled(accountId: String): Boolean =
        isAccountNotificationsEnabled(accountId) && instantEnabled && forAccount(accountId).instantEnabled

    fun withAccount(accountId: String, value: AccountNotificationOptions): NotificationOptions =
        copy(accounts = accounts + (accountId to value))

    fun withoutAccount(accountId: String): NotificationOptions =
        copy(accounts = accounts - accountId)

    /** Effective WorkManager periodic interval in minutes, or null when manual-only. */
    fun effectivePeriodicMinutes(): Long? = when (syncInterval) {
        SyncInterval.Manual -> null
        SyncInterval.Instant -> 15L
        else -> syncInterval.minutes
    }
}

/** Process-wide live state of the realtime push connection, observed by UI status indicators. */
object PushConnectionRegistry {
    private val _state = MutableStateFlow(PushConnectionState.Disabled)
    val state: StateFlow<PushConnectionState> = _state.asStateFlow()

    fun update(newState: PushConnectionState) {
        _state.value = newState
    }
}

class NotificationPreferences(
    initial: NotificationOptions,
    private val save: (NotificationOptions) -> Unit,
) {
    var options: NotificationOptions by mutableStateOf(initial)
        private set

    fun update(value: NotificationOptions) {
        save(value)
        options = value
    }
}

interface PlatformNotificationActions {
    fun openAccountChannelSettings(account: MailAccount)
    fun isIgnoringBatteryOptimizations(): Boolean
    fun requestIgnoreBatteryOptimizations()
}

@Composable
expect fun rememberNotificationPreferences(): NotificationPreferences

@Composable
expect fun rememberPlatformNotificationActions(): PlatformNotificationActions
