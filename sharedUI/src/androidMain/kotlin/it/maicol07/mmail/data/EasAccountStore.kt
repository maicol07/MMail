package it.maicol07.mmail.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.io.IOException
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal class EasStoredAccount(val id: String, val deviceId: String, val credentials: EasCredentials)

/** Passwords are encrypted with a non-exportable Android Keystore key; backups are disabled by the app. */
internal class EasAccountStore(context: Context) {
    private val preferences = context.getSharedPreferences("eas_accounts", Context.MODE_PRIVATE)
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("mmail-eas", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("mmail-eas", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    fun read(): List<EasStoredAccount> {
        val stored = preferences.getString("encrypted", null) ?: return emptyList()
        try {
            val parts = stored.split(':')
            if (parts.size != 2) throw MailProviderException(MailFailure.Authentication)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.getDecoder().decode(parts[0])))
            }
            val values = JSONArray(cipher.doFinal(Base64.getDecoder().decode(parts[1])).toString(Charsets.UTF_8))
            return (0 until values.length()).map { index ->
                val value = values.getJSONObject(index)
                EasStoredAccount(value.getString("id"), value.getString("deviceId"), EasCredentials(value.getString("server"),
                    value.getString("username"), value.getString("password"), value.getString("address")))
            }
        } catch (exception: GeneralSecurityException) { throw MailProviderException(MailFailure.Authentication, exception) }
        catch (exception: IOException) { throw MailProviderException(MailFailure.Authentication, exception) }
        catch (exception: JSONException) { throw MailProviderException(MailFailure.Authentication, exception) }
        catch (exception: IllegalArgumentException) { throw MailProviderException(MailFailure.Authentication, exception) }
    }
    fun write(accounts: List<EasStoredAccount>) {
        try {
            val values = JSONArray()
            for (account in accounts) values.put(JSONObject().put("id", account.id).put("deviceId", account.deviceId)
                .put("server", account.credentials.server).put("username", account.credentials.username)
                .put("password", account.credentials.password).put("address", account.credentials.address))
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
            val encrypted = cipher.doFinal(values.toString().toByteArray())
            val encoded = Base64.getEncoder().encodeToString(cipher.iv) + ":" + Base64.getEncoder().encodeToString(encrypted)
            if (!preferences.edit().putString("encrypted", encoded).commit()) throw MailProviderException(MailFailure.Rejected)
        } catch (exception: GeneralSecurityException) { throw MailProviderException(MailFailure.Authentication, exception) }
        catch (exception: IOException) { throw MailProviderException(MailFailure.Authentication, exception) }
    }
}
