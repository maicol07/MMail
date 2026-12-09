package it.maicol07.mmail

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import it.maicol07.mmail.data.OutlookProvider
import it.maicol07.mmail.data.CombinedMailProvider
import it.maicol07.mmail.data.ProviderRegistry
import it.maicol07.mmail.data.GoogleProvider
import it.maicol07.mmail.data.EasProvider
import it.maicol07.mmail.data.MailboxCache
import it.maicol07.mmail.data.mailboxCache

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val session = ViewModelProvider(this)[MailSession::class.java]
        val provider = session.provider ?: run {
            val preferences = applicationContext.getSharedPreferences("mail_provider", MODE_PRIVATE)
            val outlook = OutlookProvider(this, BuildConfig.OUTLOOK_CLIENT_ID, BuildConfig.OUTLOOK_SIGNATURE_HASH)
            val google = GoogleProvider(this)
            CombinedMailProvider(ProviderRegistry(listOf(outlook, google, EasProvider(applicationContext))),
                savedAccount = { preferences.getString("selected", null) },
                saveAccount = { preferences.edit().putString("selected", it).apply() })
        }.also { session.provider = it }
        val cache = session.cache ?: mailboxCache(this, "mailbox.db").also { session.cache = it }
        provider.registry.providers.forEach {
            when (it) {
                is OutlookProvider -> it.attachActivity(this)
                is GoogleProvider -> it.attachActivity(this)
            }
        }
        setContent { App(provider, cache) }
    }
}

class MailSession : ViewModel() {
    var provider: CombinedMailProvider? = null
    var cache: MailboxCache? = null
}
