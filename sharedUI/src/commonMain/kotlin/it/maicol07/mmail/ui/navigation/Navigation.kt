package it.maicol07.mmail.ui.navigation

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

@Serializable
enum class Destination : NavKey { Mailbox, Settings, Content, SwipeActions, SenderPictures, Notifications, Accounts, Signature }
