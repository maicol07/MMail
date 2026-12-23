package it.maicol07.mmail.data

import android.content.Context
import org.json.JSONObject

internal class EasStoredAccount(val id: String, val deviceId: String, val credentials: EasCredentials)

internal class EasAccountStore(context: Context) {
    private val accounts = EncryptedAccounts(context, "eas_accounts", "mmail-eas")
    fun read(): List<EasStoredAccount> = accounts.read { value ->
        EasStoredAccount(value.getString("id"), value.getString("deviceId"), EasCredentials(value.getString("server"),
            value.getString("username"), value.getString("password"), value.getString("address")))
    }
    fun write(values: List<EasStoredAccount>) = accounts.write(values.map { account ->
        JSONObject().put("id", account.id).put("deviceId", account.deviceId)
            .put("server", account.credentials.server).put("username", account.credentials.username)
            .put("password", account.credentials.password).put("address", account.credentials.address)
    })
}
