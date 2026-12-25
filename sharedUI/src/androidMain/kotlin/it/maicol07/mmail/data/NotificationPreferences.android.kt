package it.maicol07.mmail.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.NotificationManagerCompat
import org.json.JSONException
import org.json.JSONObject

object NotificationPreferencesStore {
    private const val PREFS_NAME = "notification_preferences"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_INSTANT = "instant_enabled"
    private const val KEY_INTERVAL = "sync_interval"
    private const val KEY_WIFI_ONLY = "wifi_only"
    private const val KEY_SHOW_BODY = "show_body_preview"
    /** Unordered set written by earlier versions. */
    private const val KEY_LEGACY_ACTIONS = "quick_actions"
    private const val KEY_ACTIONS = "quick_actions_order"
    private const val KEY_RELAY_URL = "relay_url"
    /** Plain text written by earlier versions. */
    private const val KEY_LEGACY_RELAY_TOKEN = "relay_token"
    private const val KEY_GMAIL_TOPIC = "gmail_pubsub_topic"
    private const val KEY_ACCOUNTS = "accounts_json"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(context: Context): NotificationOptions {
        val storage = prefs(context)
        val interval = storage.getString(KEY_INTERVAL, null)
            ?.let { name -> SyncInterval.entries.find { it.name == name } }
            ?: SyncInterval.Minutes15
        val actions = storage.getString(KEY_ACTIONS, null)?.let(::decodeActions)
            ?: storage.getStringSet(KEY_LEGACY_ACTIONS, null)
                ?.let { names -> NotificationQuickAction.entries.filter { it.name in names } }
            ?: NotificationOptions().quickActions
        val accounts = decodeAccounts(storage.getString(KEY_ACCOUNTS, null))
        return NotificationOptions(
            enabled = storage.getBoolean(KEY_ENABLED, true),
            instantEnabled = storage.getBoolean(KEY_INSTANT, false),
            syncInterval = interval,
            wifiOnly = storage.getBoolean(KEY_WIFI_ONLY, false),
            showBodyPreview = storage.getBoolean(KEY_SHOW_BODY, true),
            quickActions = actions,
            relayUrl = storage.getString(KEY_RELAY_URL, "").orEmpty(),
            relayToken = loadRelayToken(context),
            gmailPubSubTopic = storage.getString(KEY_GMAIL_TOPIC, "").orEmpty(),
            accounts = accounts,
        )
    }

    fun save(context: Context, options: NotificationOptions) {
        prefs(context).edit()
            .putBoolean(KEY_ENABLED, options.enabled)
            .putBoolean(KEY_INSTANT, options.instantEnabled)
            .putString(KEY_INTERVAL, options.syncInterval.name)
            .putBoolean(KEY_WIFI_ONLY, options.wifiOnly)
            .putBoolean(KEY_SHOW_BODY, options.showBodyPreview)
            .putString(KEY_ACTIONS, encodeActions(options.quickActions))
            .remove(KEY_LEGACY_ACTIONS)
            .putString(KEY_RELAY_URL, options.relayUrl.trim())
            .putString(KEY_GMAIL_TOPIC, options.gmailPubSubTopic.trim())
            .putString(KEY_ACCOUNTS, encodeAccounts(options.accounts))
            .apply()
        val token = options.relayToken.trim()
        if (token != loadRelayToken(context)) saveRelayToken(context, token)
    }

    private fun relayCredentials(context: Context) = EncryptedAccounts(context.applicationContext, "relay_credentials", "mmail_relay_credentials")

    private fun loadRelayToken(context: Context): String {
        val legacy = prefs(context).getString(KEY_LEGACY_RELAY_TOKEN, null)
        if (!legacy.isNullOrEmpty()) {
            saveRelayToken(context, legacy)
            return legacy
        }
        return try {
            relayCredentials(context).read { it.getString("token") }.firstOrNull().orEmpty()
        } catch (exception: MailProviderException) {
            // An unreadable token must be typed again; the other settings remain usable.
            Log.w("MMail", "operation=relayToken state=unreadable failure=${exception.failure}")
            ""
        }
    }

    /** Keeps the plain-text copy of an earlier version until the encrypted one is written. */
    private fun saveRelayToken(context: Context, token: String) {
        try {
            relayCredentials(context).write(listOf(JSONObject().put("token", token)))
            prefs(context).edit().remove(KEY_LEGACY_RELAY_TOKEN).apply()
        } catch (exception: MailProviderException) {
            Log.w("MMail", "operation=relayToken state=notSaved failure=${exception.failure}")
        }
    }

    fun removeAccount(context: Context, accountId: String) {
        val current = load(context)
        if (accountId in current.accounts) {
            save(context, current.withoutAccount(accountId))
        }
    }

    internal fun encodeActions(actions: List<NotificationQuickAction>): String = actions.joinToString(",") { it.name }

    internal fun decodeActions(encoded: String): List<NotificationQuickAction> =
        encoded.split(",").mapNotNull { name -> NotificationQuickAction.entries.find { it.name == name } }.distinct()

    internal fun encodeAccounts(accounts: Map<String, AccountNotificationOptions>): String {
        val root = JSONObject()
        for ((id, value) in accounts) {
            root.put(
                id,
                JSONObject()
                    .put("enabled", value.enabled)
                    .put("instantEnabled", value.instantEnabled),
            )
        }
        return root.toString()
    }

    internal fun decodeAccounts(raw: String?): Map<String, AccountNotificationOptions> {
        if (raw.isNullOrBlank()) return emptyMap()
        return try {
            val root = JSONObject(raw)
            val result = mutableMapOf<String, AccountNotificationOptions>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val item = root.optJSONObject(id) ?: continue
                result[id] = AccountNotificationOptions(
                    enabled = item.optBoolean("enabled", true),
                    instantEnabled = item.optBoolean("instantEnabled", true),
                )
            }
            result
        } catch (_: JSONException) {
            emptyMap()
        }
    }
}

@Composable
actual fun rememberNotificationPreferences(): NotificationPreferences {
    val context = LocalContext.current.applicationContext
    return remember(context) {
        NotificationPreferences(
            initial = NotificationPreferencesStore.load(context),
            save = { NotificationPreferencesStore.save(context, it) },
        )
    }
}

@Composable
actual fun rememberPlatformNotificationActions(): PlatformNotificationActions {
    val context = LocalContext.current
    return remember(context) {
        object : PlatformNotificationActions {
            override fun openAccountChannelSettings(account: MailAccount) {
                val app = context.applicationContext
                val channelId = MailNotifications.channelIdFor(account.id)
                NotificationManagerCompat.from(app).createNotificationChannel(
                    NotificationChannel(channelId, account.address, NotificationManager.IMPORTANCE_DEFAULT),
                )
                val intent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, app.packageName)
                    .putExtra(Settings.EXTRA_CHANNEL_ID, channelId)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    context.startActivity(intent)
                } catch (_: ActivityNotFoundException) {
                    val fallback = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, app.packageName)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(fallback) }
                }
            }

            override fun isIgnoringBatteryOptimizations(): Boolean {
                val powerManager = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
                return powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true
            }

            override fun requestIgnoreBatteryOptimizations() {
                val request = Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:${context.packageName}"),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    context.startActivity(request)
                } catch (_: ActivityNotFoundException) {
                    val fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(fallback) }
                }
            }
        }
    }
}
