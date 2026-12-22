package it.maicol07.mmail.data

import android.content.Context
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import it.maicol07.mmail.db.MailDatabase
import kotlinx.coroutines.Dispatchers

/** Opens the mailbox cache in app-private storage; a null [name] creates an in-memory database. */
fun mailboxCache(context: Context, name: String?, onSaved: (String, MailboxState) -> Unit = { _, _ -> }): MailboxCache =
    MailboxCache(MailDatabase(AndroidSqliteDriver(MailDatabase.Schema, context.applicationContext, name)), Dispatchers.IO, onSaved)
