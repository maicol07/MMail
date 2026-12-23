# MMail

Android email client built with Kotlin and Compose, using Material 3 Expressive. It supports several accounts across four providers: Outlook and Microsoft 365 through Microsoft Graph v1.0, Gmail and Google Workspace through the Gmail API, Exchange servers through Exchange ActiveSync (EAS) 14.1, and any other host through IMAP and SMTP.

## Modules

- `sharedUI`: library containing the email model, provider contract, Outlook, Google, EAS, and IMAP integrations, theme, and screens. Uses the Kotlin Multiplatform plugin with Android as its only target.
- `androidApp`: Android application, minimum API 26.
- `relay-server`: optional self-hosted relay for realtime notifications, written in Rust.

## Getting started

Open the folder in Android Studio or IntelliJ IDEA. Use Android Studio's bundled JDK and configure `sdk.dir` in `local.properties`. The Android build requires SDK 37.2.

```powershell
.\gradlew.bat :androidApp:assembleDebug
```

On macOS/Linux, use `./gradlew` instead of `.\gradlew.bat`.

## Outlook setup

1. Create an application in Microsoft Entra **App registrations**. Choose accounts in any organizational directory and personal Microsoft accounts.
2. Add the **Android** platform with package `it.maicol07.mmail` and the Base64-encoded SHA-1 hash of the certificate signing your APK. Use the signature hash instructions in [Microsoft's Android registration guide](https://learn.microsoft.com/en-us/entra/identity-platform/quickstart-register-app). Debug and release certificates require their own registered redirects.
3. Add Microsoft Graph **delegated** permissions `Mail.ReadWrite`, `Mail.Send`, `User.Read`, and `People.Read` (recipient suggestions). Work/school tenants may require administrator consent. No client secret is needed or supported.
4. Add the following public registration values to the existing ignored `local.properties`, preserving `sdk.dir`:

```properties
outlook.clientId=YOUR_APPLICATION_CLIENT_ID
outlook.signatureHash=YOUR_BASE64_SHA1_SIGNATURE_HASH
```

Use the raw Base64 signature hash here, including any `+`, `/`, and trailing `=` characters. MMail constructs the encoded `msauth://it.maicol07.mmail/<signature-hash>` redirect for MSAL and the matching Android intent filter. Rebuild after changing these properties.

Without this configuration, MMail builds but shows Outlook as not available; the other providers still work. Authentication uses the system browser; [MSAL](https://github.com/AzureAD/microsoft-authentication-library-for-android) manages cached credentials and silent token renewal. Signing out removes the selected account and its cached mail from the app; it does not sign out the browser's Microsoft session.

## Google setup

1. Create a project in the [Google Cloud console](https://console.cloud.google.com/) and enable the **Gmail API** and the **People API** (recipient suggestions).
2. Configure the OAuth consent screen. Choose the **External** audience to allow accounts outside your own Workspace organization, and add your accounts as test users while the app is in testing.
3. Add the following scopes to the consent screen:

| Scope (`https://www.googleapis.com/auth/...`) | Used for | Google classification |
| --- | --- | --- |
| `gmail.modify` | Reading, changing, and sending mail | Restricted |
| `contacts.readonly` | Suggestions from saved contacts | Sensitive |
| `contacts.other.readonly` | Suggestions from people you have emailed | Sensitive |
| `directory.readonly` | Suggestions from the Google Workspace directory | Sensitive |

4. Create an OAuth client of type **Android** with package `it.maicol07.mmail` and the SHA-1 fingerprint of the certificate signing your APK, as printed by `.\gradlew.bat :androidApp:signingReport`. Debug and release certificates each need their own client.

Google matches the app by package and certificate, so there is no client ID or secret to add to `local.properties`. Google Play services are required on the device. Public release requires Google's verification of the restricted and sensitive scopes.

Mail works without the contact scopes. Accounts added before a contact permission was introduced must be added again to grant it. Directory suggestions also require the Workspace administrator to allow contact and profile sharing.

## Exchange ActiveSync setup

No registration is needed. Enter the server address, username, password, and email address when adding the account. The server must support EAS 14.1 with password sign-in over HTTPS and a trusted certificate. Servers that require device policies are not supported.

## IMAP/SMTP setup

Enter the address, username, password, and the IMAP and SMTP host, port, and encryption published by the mail provider. Connections use implicit TLS or required STARTTLS with a trusted certificate; there is no plaintext fallback. Accounts with two-step verification usually need an app password. OAuth sign-in, POP3, and automatic server discovery are not supported.

## Realtime notifications

Without further setup, MMail checks for new mail periodically, every 15 minutes by default. **Settings > Notifications > Realtime push notifications** delivers it sooner:

- EAS and IMAP accounts connect directly to their server; IMAP servers must support IDLE.
- Outlook and Gmail accounts need the self-hosted relay; Gmail also needs a Google Cloud Pub/Sub topic. See the [relay setup](relay-server/README.md).

If the realtime connection drops, periodic checks continue unless the sync interval is set to manual.

## Verification

```powershell
.\gradlew.bat :sharedUI:testAndroidHostTest :androidApp:assembleDebug :androidApp:assembleDebugAndroidTest
```

Host tests cover the mailbox model and the Graph, Gmail, EAS, and IMAP clients against mock servers, without a live account. Android UI tests use an injected test provider and cover the main mailbox, reader, and composer flows. Run them on a connected device or emulator with `:androidApp:connectedDebugAndroidTest`. The runner can uninstall the app afterwards, removing its accounts, so use a dedicated device or emulator. Live sign-in and token renewal require a configured registration and a test mailbox.

## Mail behavior and limits

The UI follows the device language, with English as the default and Italian translations. Production contains no sample mail or hardcoded account.

**Interface.** The message list and detail appear side by side from 840 dp, with permanent folder navigation from 1200 dp; smaller windows show one screen at a time. The theme follows the system, with dynamic colors on Android 12+ and the Material baseline colors on earlier versions. Swipe actions and notification buttons are configurable.

**Loading and sync.** The first load fetches up to 100 message summaries per main folder (Inbox only for Gmail and IMAP); other folders and older pages load on demand. Later refreshes and background sync fetch only changes. Folders, summaries, and opened messages are cached on the device, but opening a message always needs a connection.

**Search.** Typing filters loaded messages; submitting also searches the current folder on the server. Starred covers loaded messages only.

**Reading.** HTML messages render with remote images, styles, and JavaScript blocked by default; each can be enabled for one message or in Settings. Attachments can be opened, saved, and shared. Inline (CID) images and attachments that are links to cloud files are not supported.

**Composing.** Reply, reply all, and forward support Cc, Bcc, and attachments. Recipients and `@` mentions in the message suggest people from cached mail, then from the provider's contacts. A mention adds the person to To and is sent as text. Messages are composed in HTML by default, with an option for plain text, and each account can have a formatted signature. Forwarding in HTML keeps the original formatting.

**Drafts.** Outlook, Gmail, and IMAP save drafts to the server automatically; attachments are uploaded only when sending. EAS drafts stay in memory because EAS 14.1 cannot create them on the server.

**Sending.** Sending is never retried automatically. A successful response means the server [accepted the message](https://learn.microsoft.com/en-us/graph/api/user-sendmail), not that it was delivered. If sending cannot be confirmed, the draft remains available and an error asks you to check Sent mail before trying again.

**IMAP limits.** Message lists show no text preview until a message is opened, and unread counts cover loaded messages only. Moving messages requires the MOVE or UIDPLUS extension. A sent message is copied to Sent unless the server already did it.

**EAS limits.** Archive and other actions appear only when the server's folders support them. Unread counts cover loaded messages only. Autodiscover does not use DNS SRV records, so the server URL can also be entered manually. OAuth sign-in is not implemented.

Theme and motion reference: [Material 3 Expressive in Compose](https://android-developers.googleblog.com/2025/05/androidify-building-delightful-ui-with-compose.html).

## License

Copyright (c) 2026 Maicol Battistini.

MMail is licensed under the GNU General Public License version 3 only (`GPL-3.0-only`). See [LICENSE](LICENSE) for the full terms. Third-party dependencies and assets retain their respective licenses.
