package it.maicol07.mmail

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import it.maicol07.mmail.data.OutlookProvider

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val session = ViewModelProvider(this)[MailSession::class.java]
        val provider = session.provider ?: OutlookProvider(this, BuildConfig.OUTLOOK_CLIENT_ID, BuildConfig.OUTLOOK_SIGNATURE_HASH)
            .also { session.provider = it }
        provider.attachActivity(this)
        setContent { App(provider) }
    }
}

class MailSession : ViewModel() {
    var provider: OutlookProvider? = null
}
