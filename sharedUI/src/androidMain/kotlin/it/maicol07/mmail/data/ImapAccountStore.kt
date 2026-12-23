package it.maicol07.mmail.data

import android.content.Context
import org.json.JSONObject

internal class ImapStoredAccount(val id: String, val credentials: ImapCredentials)

internal class ImapAccountStore(context: Context) {
    private val accounts = EncryptedAccounts(context, "imap_accounts", "mmail-imap")
    fun read(): List<ImapStoredAccount> = accounts.read { value ->
        ImapStoredAccount(value.getString("id"), ImapCredentials(value.getString("address"), value.getString("username"),
            value.getString("password"), server(value.getJSONObject("imap")), server(value.getJSONObject("smtp"))))
    }
    fun write(values: List<ImapStoredAccount>) = accounts.write(values.map { account ->
        with(account.credentials) {
            JSONObject().put("id", account.id).put("address", address).put("username", username).put("password", password)
                .put("imap", json(imap)).put("smtp", json(smtp))
        }
    })
    private fun server(value: JSONObject) = MailServer(value.getString("host"), value.getInt("port"), MailSecurity.valueOf(value.getString("security")))
    private fun json(server: MailServer) = JSONObject().put("host", server.host).put("port", server.port).put("security", server.security.name)
}
