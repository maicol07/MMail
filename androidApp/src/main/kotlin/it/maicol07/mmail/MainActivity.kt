package it.maicol07.mmail

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import it.maicol07.mmail.data.OutlookProvider
import it.maicol07.mmail.data.CombinedMailProvider
import it.maicol07.mmail.data.GoogleProvider
import it.maicol07.mmail.data.MailNotifications
import it.maicol07.mmail.data.MessageTarget
import it.maicol07.mmail.data.NotificationPreferencesStore

open class MainActivity : ComponentActivity() {
    protected open val isBubble = false
    private lateinit var session: MailSession
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        session = ViewModelProvider(this)[MailSession::class.java]
        val provider = session.provider ?: MailServices.provider(this, initialAccount = if (isBubble) MailNotifications.target(intent)?.accountId else null) {
            if (!isBubble) MailServices.saveSelectedAccount(this, it)
        }.also { session.provider = it }
        val cache = MailServices.cache(this)
        provider.registry.providers.forEach {
            when (it) {
                is OutlookProvider -> it.attachActivity(this)
                is GoogleProvider -> it.attachActivity(this)
            }
        }
        if (savedInstanceState == null) session.openRequest = MailNotifications.target(intent)
        setContent {
            App(provider, cache, openRequest = session.openRequest, onOpenRequestHandled = { session.openRequest = null },
                refreshOnStart = !isBubble,
                onAccountsChanged = { accounts ->
                    if (accounts.isNotEmpty()) {
                        MailServices.scheduleSync(this)
                        requestNotificationPermission()
                    }
                },
                onSignedOut = { accountId, remaining ->
                    MailServices.notifications(this).remove(accountId)
                    NotificationPreferencesStore.removeAccount(this, accountId)
                    if (remaining.isEmpty()) MailServices.cancelSync(this)
                    else MailServices.applySyncConfiguration(this, hasAccounts = true, replaceExisting = true)
                },
                onNotificationSettingsChanged = {
                    MailServices.applySyncConfiguration(this, hasAccounts = provider.accounts.isNotEmpty(), replaceExisting = true)
                    requestNotificationPermission()
                })
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        MailNotifications.target(intent)?.let { session.openRequest = it }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 && !session.notificationPermissionRequested &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            session.notificationPermissionRequested = true
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

/** Hosts a message inside a notification bubble, with its own session at the message's account, so the main window keeps its selection. */
class BubbleActivity : MainActivity() {
    override val isBubble = true
}

class MailSession : ViewModel() {
    var provider: CombinedMailProvider? = null
    var openRequest by mutableStateOf<MessageTarget?>(null)
    /** Asks at most once per session; Android stops showing the dialog after repeated denials. */
    var notificationPermissionRequested = false
}
