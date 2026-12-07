<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/brand/logo-on-dark.svg">
    <img src="docs/brand/logo.svg" alt="Trupost" width="340">
  </picture>
</p>

# Trupost: private email

Trupost is an email app for Android that keeps your mail private. It works with Gmail, Outlook, Yahoo, AOL, iCloud,
Fastmail, your company's own Exchange server, and any other JMAP, IMAP or POP3 account.

| Inbox | Conversation | Tokyo Midnight theme | Encrypted mail | Settings |
|---|---|---|---|---|
| ![Inbox](docs/screenshots/inbox.png) | ![Conversation](docs/screenshots/thread.png) | ![Conversation in the Tokyo Midnight theme](docs/screenshots/thread-tokyo.png) | ![An encrypted message, opened](docs/screenshots/encrypted.png) | ![Settings](docs/screenshots/settings.png) |

The screenshots show the made-up mailbox of the local test server, not anyone's real mail.

## Install

Download the APK from [Releases](https://github.com/gprot42/trupost/releases) and open it on your phone (Android 8 or
later; allow installing from your browser or file manager when asked). Each release lists its APK's checksum and
signing certificate.

## Why Trupost

Most email apps are free because your mailbox pays for them: your mail is copied to the app maker's servers, read by
their systems, and used for analytics or advertising. Trupost works the other way round.

- **Your mail goes to your mail provider and nowhere else.** The app talks straight to Gmail, Outlook, Exchange or
  your IMAP server. There is no server of ours in between, no account with us, no analytics and no advertising.
- **It stops mail from reporting on you.** Tracking pixels are removed, remote images stay off until you ask,
  tracking tags come off links, and every message shows what was blocked and whether the sender is who they claim to be.
- **You don't have to take our word for it.** The whole app is open source under the MIT licence: read the code,
  check what it sends, build it yourself, change it, or contribute. Some promises are enforced by
  [tests](providers/gmail/src/test), such as never being able to permanently delete your Gmail.

Trupost began as a private alternative to Edison Mail, whose privacy policy describes turning the commercial email in
its users' inboxes into data provided to business subscribers. [docs/edison.md](docs/edison.md) sets this out with
sources and compares the two. Trupost is not a copy of Edison: its name, design and code are its own.

## What leaves your phone

| What | Where it goes | When |
|---|---|---|
| Your mail, drafts and changes (read, archive, send) | Your own mail provider | Always: that is what an email app does |
| Remote images in a message | The sites that host them | Only when you choose to load them |
| An unsubscribe request | The mailing list, at the web or email address it gives for unsubscribing | Only when you tap Unsubscribe |
| Text you hand to the AI assistant | The AI provider you chose, with your own key | Only when you use it; off by default |
| Requests to your masked-address service (Fastmail, SimpleLogin or addy.io), with your key | That service | Only if you connect one: to list, make and switch addresses |
| Your address book user name and password | The CardDAV server you added | Only if you add an address book; the app only reads from it |
| Your out-of-office reply and sorting rules, as a Sieve script | Your own IMAP server | Only if you set an out-of-office reply there or turn on server rules |
| A connection check | The Tor Project's check service | Only when you tap "Check the connection" |
| Anything else | Nobody | The app has no servers, trackers or crash reporters |

The app contains no closed-source code: no Google Play services, no ML Kit, no Firebase. Contacts are read only if you
switch that on, and stay on the phone.

## Features

**Accounts**
- Gmail, Outlook / Microsoft 365, Yahoo, AOL, iCloud, Fastmail and other JMAP servers, any IMAP server, and POP3 for providers without IMAP (leaving mail on the server, or removing it once it is on the phone or when you delete it here; the phone keeps a whole encrypted copy first), several at once
- Exchange on your organisation's own servers (2010 SP1 and later, through Exchange Web Services): Windows sign-in (NTLMv2) or a password, over HTTPS only
- JMAP accounts sync only what changed and get new mail pushed by the server, with no push service in between
- Google sign-in in the browser or with an app password; no Google Play services needed
- Runs on stock Android and on GrapheneOS and other de-Googled phones

**Privacy and safety**
- Masked addresses *(optional)*: a separate forwarding address for each website, from Fastmail Masked Email, SimpleLogin or addy.io (your own key); a message that came to one says so, with a one-tap switch to turn it off
- No servers of ours, no account with us, no analytics, no ads
- Tracking pixels removed; remote images off until you ask; once you load a message's images they are kept on the phone and shown again next time, without asking the sender's server for them again where it allows keeping them
- Tracking tags (utm_…, fbclid, mc_eid and others) removed from links before they open; long-press a link to open it unchanged *(on by default, can be switched off)*
- Privacy report on every message: trackers blocked, whether the sender is authentic (SPF, DKIM, DMARC), links that lie about where they go
- Warnings for look-alike senders and forged names, which you can dismiss per message or per trusted sender
- Sender screener: first-time senders wait until you allow them; block and mute
- Report spam in one tap, from a conversation's toolbar or for several selected conversations: the message goes to your provider's Spam (on Gmail, exactly what Gmail's own Report spam does), with Undo; Not spam puts it back
- Blocking a sender blocks them on the server too (a Gmail filter, an Outlook or Exchange inbox rule, a Sieve rule on IMAP with server rules on, or a JMAP Sieve rule on JMAP servers that offer it; Fastmail doesn't), so other apps and the web keep them out; only the app's own rules are ever changed
- App lock, and screenshots hidden while it is on
- Every connection through Tor (Orbot) or a proxy you choose *(optional)*
- The mail stored on the phone encrypted with SQLCipher *(optional)*
- Downloaded attachments stored encrypted *(optional, off by default)*: other apps read them through the app, which decrypts as they read, so the plain file is never written out
- Never able to permanently delete Gmail mail: the furthest it goes is Trash

**Encryption**
- OpenPGP: a key per account, created on the phone or imported; works with GnuPG, Thunderbird and others
- Post-quantum protection for your key *(optional)*: ML-KEM-768 with X25519
- Keys exchanged automatically with other Autocrypt mail apps (Gmail, Outlook and IMAP accounts), or saved from a message in one tap
- Passphrase-locked key backup to a file, and restore
- Security keys *(optional)*: keep your OpenPGP key on a YubiKey, Nitrokey or other OpenPGP card, over NFC or USB, so the secret key never sits on the phone. Opening and signing mail asks for the key's PIN; RSA, Curve25519, Curve448 (Ed448/X448) and NIST P-256/384 keys, version 4 and version 6
- Encrypted messages open in place and show who signed them; encrypted drafts never reach the server
- S/MIME with your organisation's certificate: read, sign and encrypt; signatures checked against the original message; certificates collected from signed mail

**Reading and sorting**
- Conversations, unified inbox across accounts, People and Updates tabs
- A coloured initial beside each sender in the inbox, so regular senders are found at a glance; nothing is looked up, and Settings → Inbox and reading turns it off
- A Gmail confidential-mode message says what it is and opens in the browser, where Google shows it (such mail can't be written from here: Google offers no way for other apps to send it)
- Your own sorting rules: by sender, subject or recipient, move, label, archive, mark read, star or delete new mail as it arrives
- Sorting rules run by your IMAP server itself *(optional, where it offers Sieve)*: mail is sorted as it arrives, even while the phone is off, and filters you made elsewhere keep working
- Make, rename and delete folders (labels on Gmail) from the app, or make one straight from "Move to"; a folder that still holds mail is never deleted
- Search on the phone and on the server, with filters for sender, attachments, unread, starred, date and account
- Calendar invitations: answer, propose a new time, add to your calendar
- Show original: every header and the message exactly as your mail server stores it, to read, copy or save as an .eml file that other mail programs open; fetched when you ask and not kept on the phone
- Previews of photos and the first page of PDFs, drawn on the phone; files are only fetched for a preview when your attachment download setting allows it, or when you tap Preview
- Snooze, star, archive, move, labels and folders, swipe actions you choose (the right-to-left swipe does nothing until you pick an action, so mail isn't archived by accident while scrolling)
- The buttons under a message (Reply, Forward, Archive, Delete) in the order you choose
- Back from Drafts or any other mailbox returns to the inbox instead of closing the app
- Light, Dark and Tokyo Midnight themes; messages shown dark in dark themes
- Larger message text by pinching or in Settings, up to 300%

**Writing**
- Bold, italic, underline, lists and links, and pictures placed in the text (sized for email; pictures sent inside messages also show in place when you read them)
- Undo send (5 to 30 seconds), send later
- Follow-up reminders *(on by default, can be switched off)*: "remind me if nobody replies by Friday"; a reply cancels it, otherwise a notification opens the conversation
- Out-of-office reply set on the server, with an end date: Gmail, Outlook, Exchange, JMAP, and IMAP servers with Sieve
- Reply, delete or archive straight from the notification, in the order of your message buttons; an encrypted conversation gets an encrypted reply
- Drafts kept in your mail account's own Drafts folder, so you can finish them anywhere
- Send-as addresses, with a signature for each account and each address
- Recipient suggestions from your mail and, if you allow it, your phone's contacts
- Address books on CardDAV servers (Fastmail, iCloud, Nextcloud, mailbox.org and others) for suggestions, kept on the phone so they work offline; read-only

**Staying up to date**
- New mail checked every 15 minutes (or 30, or hourly: Settings → Sync and storage → Check for new mail), and again each time you open or return to the app; pull down the inbox to check at once (with no network, it says so and offers to try again instead of waiting), or have it arrive instantly without any push server *(optional)*
- Notifications per account, quiet hours, a home-screen widget

**Optional extras, all off by default**
- Today cards: flights, parcels and bills picked out of your mail, on the phone; switching them off erases what was found
- AI assistant with your own key (Grok, Gemini or OpenRouter): summarise, ask, draft, translate into your language (English unless changed), offered on any message written in another language and shown as it is written; translations are kept on the phone (never for end-to-end encrypted mail) and can be cleared in Settings; it asks before the first send to each provider

**Your phone, your rules**
- See how much storage the app uses; choose how long downloaded attachments are kept
- Choose how far back mail is kept on the phone
- Back up the app's setup (settings, rules, senders, signatures, collected keys, address books, security-key accounts, masked-address services, and optionally your own keys and service keys) to one passphrase-encrypted file, and restore it on another phone; GnuPG can open it too
- Export mail to an mbox file (all of it, or one folder), fetched from the server exactly as stored there, for Thunderbird, Apple Mail and others
- Tablets and foldables: list and conversation side by side; checked at the screen sizes of the 25 most common phones, foldables and tablets, and with the largest text ([docs/screen-sizes.md](docs/screen-sizes.md))
- English, Spanish, Portuguese and German

### Limits worth knowing

- **Tor routing** covers every connection the app makes itself, and if the proxy stops nothing goes out directly.
  It can't cover pages that open in your browser, such as Google's sign-in page; for those, use Orbot's VPN mode or
  Gmail with an app password.
- **Encrypted storage** covers messages, drafts and the search index; downloaded attachments have their own switch.
  Files attached to a draft you're writing (including ones copied in when forwarding) stay as they are until it is
  sent or discarded.
- **Post-quantum protection** only helps with senders whose app supports OpenPGP's post-quantum extension
  (GnuPG's own post-quantum format is a different one). Signatures and S/MIME are not post-quantum.
- **Security keys** are used, not managed: create the keys or move them onto the card on a computer (for example
  `gpg --card-edit`). Encrypted mail from such an account is sealed and signed when you tap Send, while you hold the
  key, so a message scheduled with Send later is sealed at that moment too.
- **Exchange** support has been tested against a stand-in server, not yet against real Exchange installations;
  reports are welcome. Older Exchange (2007) and servers that only accept Kerberos sign-in aren't supported.
- **Server-side rules** need an IMAP server with ManageSieve (Dovecot, Cyrus, Stalwart and most hosts that run
  them). "Apply label" rules have no IMAP equivalent and stay on the phone.
- **Removing tracking from links** can't clean click-tracking addresses (`click.example.com/abc123`), where the
  identifier is part of the address itself. The app still shows where such a link really goes.

## Design

The aim is a calmer, clearer interface than other email apps:

1. **Content first.** Typography and spacing do the work, with a plain coloured initial for each sender and no photos. Sender, subject and first line
   read at a glance, and unread mail is obvious without relying on colour.
2. **One-handed.** Search, compose, account switching, reply and delete sit at the bottom, within thumb reach.
3. **Smart features in context.** Cards, unsubscribe and the privacy shield appear where you're already looking.
4. **Honest and quiet.** No dark patterns, upsell banners or badge spam. Automatic actions can be undone.
5. **Accessible.** Built for TalkBack and large font sizes; colours meet WCAG AA contrast, checked by tests.
6. **Its own identity.** Its own palette, type, icon and logo ([docs/brand](docs/brand/README.md)).

## Building and setting up your own copy

Do these in order. Steps 1 and 2 are enough for a debug build that works with IMAP, POP3, JMAP, Exchange and Gmail
with an app password; steps 3 to 5 add Google and Outlook sign-in and a signed release.

### 1. Tools

The Android SDK and JDK 17–21. Android Studio's bundled JDK works:

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
```

### 2. Build and test

```bash
./gradlew assembleDebug test lintDebug
```

The debug build installs as a separate app (`io.github.gprot42.trupost.debug`) with a demo mailbox
(Settings → About). The version comes from the first line of [version.md](version.md).

### 3. Google sign-in (Gmail without an app password)

Full steps: [docs/gmail-setup.md](docs/gmail-setup.md). In short:

1. In Google Cloud, create a project and enable the **Gmail API**.
2. Set up the sign-in screen (**Google Auth Platform → Branding**, app name **Trupost**) and add the
   `gmail.modify` scope.
3. Create an **Android** OAuth client for each package and signing key: `io.github.gprot42.trupost` with your
   release key's SHA-1, and optionally `io.github.gprot42.trupost.debug` with the debug key's. Under
   **Advanced settings**, tick **Enable custom URI scheme**.
4. Put the client's ID in `local.properties` (never committed): `google.clientId=….apps.googleusercontent.com`.
5. **Publish the app** (**Google Auth Platform → Audience → Publish app → Confirm**). While the project is in
   **Testing**, Google ends every Gmail sign-in after 7 days and only listed test users can sign in. Once published,
   sign in once more in the app; at Google's "hasn't verified this app" screen tap **Advanced → Go to Trupost**.
   Why, and what that warning means: [docs/gmail-setup.md, step 5](docs/gmail-setup.md#5-move-the-app-out-of-testing-or-gmail-asks-you-to-sign-in-every-week).

### 4. Outlook sign-in (optional)

Register the app with Microsoft and put its client ID in `local.properties` as `microsoft.clientId=…`:
[docs/microsoft-setup.md](docs/microsoft-setup.md). Without it, Outlook shows as "not available in this version".

### 5. A signed release

Release builds are signed with your own key. Make it once and **keep it safe for ever**: without it the app can
never be updated.

1. Create the key (it asks for a password, then a name and organisation, which anyone can read in the APK):

   ```bash
   keytool -genkeypair -v -keystore ~/trupost-upload.jks -keyalg RSA -keysize 4096 -validity 10000 -alias upload
   ```
2. Save its details in `keystore.properties` in the project folder (git ignores it). This asks for the password
   without showing it:

   ```bash
   read -rs -p "Keystore password: " p && echo && printf 'storeFile=%s\nstorePassword=%s\nkeyAlias=upload\nkeyPassword=%s\n' "$HOME/trupost-upload.jks" "$p" "$p" > keystore.properties && chmod 600 keystore.properties && unset p
   ```
3. Back up `~/trupost-upload.jks` and the password in a password manager **and** offline.
4. Add the key's SHA-1 to your Google Android client (step 3): `keytool -list -v -keystore ~/trupost-upload.jks -alias upload | grep SHA1`
5. Build: `./gradlew :app:assembleRelease`. The APK is `app/build/outputs/apk/release/app-release.apk`.

There is one build for everyone, wherever it is installed from, and it contains only open-source code. Publishing
on F-Droid is described in [docs/fdroid.md](docs/fdroid.md), and Google Play in
[docs/release-checklist.md](docs/release-checklist.md). How layouts are checked on phones, foldables and tablets is
in [docs/screen-sizes.md](docs/screen-sizes.md).

## Documentation

- [docs/gmail-setup.md](docs/gmail-setup.md) and [docs/microsoft-setup.md](docs/microsoft-setup.md): registering
  the app with Google and Microsoft
- [docs/dev-mail-server.md](docs/dev-mail-server.md): the local test mail server
- [docs/package-name.md](docs/package-name.md): the package name, how to change it, and what to update afterwards
- [docs/release-checklist.md](docs/release-checklist.md), [docs/privacy-policy.md](docs/privacy-policy.md) and
  [docs/store-listing.md](docs/store-listing.md): releasing
- [docs/edison.md](docs/edison.md): how Edison Mail handles your data, with sources
- [docs/brand](docs/brand/README.md): logo and icon files

Performance: `./gradlew :app:generateReleaseBaselineProfile` regenerates the baseline profile on a connected
device, and `./gradlew :baselineprofile:connectedBenchmarkReleaseAndroidTest` measures start-up and scrolling.

## Licence

[MIT](LICENSE). You may use, copy, modify and distribute this app, including commercially, as long as the copyright
and licence notice stay with it. The libraries it uses keep their own licences, listed in the app under
Settings → About → Open-source licences.
