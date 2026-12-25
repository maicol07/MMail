package it.maicol07.mmail.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import it.maicol07.mmail.data.NotificationOptions
import it.maicol07.mmail.data.NotificationPreferencesStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test

class RelayTokenStorageTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val settings = context.getSharedPreferences("notification_preferences", Context.MODE_PRIVATE)
    private val credentials = context.getSharedPreferences("relay_credentials", Context.MODE_PRIVATE)

    @Before @After fun clear() {
        settings.edit().clear().commit()
        credentials.edit().clear().commit()
    }

    @Test
    fun aPlainTextTokenIsEncryptedOnFirstRead() {
        settings.edit().putString("relay_token", "old-token").commit()
        assertEquals("old-token", NotificationPreferencesStore.load(context).relayToken)
        assertFalse(settings.contains("relay_token"))
        assertEquals("old-token", NotificationPreferencesStore.load(context).relayToken)
    }

    @Test
    fun theTokenIsNeverStoredInPlainTextAndCanBeRemoved() {
        NotificationPreferencesStore.save(context, NotificationOptions(relayToken = " new-token "))
        assertEquals("new-token", NotificationPreferencesStore.load(context).relayToken)
        assertFalse((settings.all.values + credentials.all.values).any { "new-token" in it.toString() })
        NotificationPreferencesStore.save(context, NotificationOptions())
        assertEquals("", NotificationPreferencesStore.load(context).relayToken)
    }
}
