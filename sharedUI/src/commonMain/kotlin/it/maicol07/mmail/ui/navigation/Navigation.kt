package it.maicol07.mmail.ui.navigation

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

@Serializable
enum class Destination : NavKey { Mailbox, Settings, Content, SwipeActions, SenderPictures, Notifications, Accounts, Signature, AddAccount, AddEasAccount, AddImapAccount }

/** The screens left together once an account is connected. */
val AddAccountDestinations: Set<NavKey> = setOf(Destination.AddAccount, Destination.AddEasAccount, Destination.AddImapAccount)
