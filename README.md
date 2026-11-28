<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/brand/logo-on-dark.svg">
    <img src="docs/brand/logo.svg" alt="Trupost" width="340">
  </picture>
</p>

# Trupost: private email

Trupost is an email app for Android that keeps your mail private. It works with Gmail, Outlook, Yahoo, AOL, iCloud
and any other IMAP account.

## Features

**Accounts**
- Gmail, Outlook / Microsoft 365, Yahoo, AOL, iCloud and any IMAP server, several at once
- Google sign-in three ways: one tap (Google Play services), in the browser (no Play services needed), or with an app password
- Runs on stock Android and on GrapheneOS and other de-Googled phones

**Privacy and safety**
- No servers of ours, no account with us, no analytics, no ads: the app talks only to your mail provider
- Tracking pixels removed; remote images off until you ask
- Privacy report on every message: trackers blocked, whether the sender is authentic (SPF, DKIM, DMARC), links that lie about where they go
- Warnings for look-alike senders and forged names, which you can dismiss per message or per trusted sender
- Sender screener: first-time senders wait until you allow them; block and mute
- App lock, and screenshots hidden while it is on
- Never able to permanently delete Gmail mail: the furthest it goes is Trash

**Encryption**
- OpenPGP: a key per account, created on the phone or imported; works with GnuPG, Thunderbird and others
- Post-quantum protection for your key *(optional)*: ML-KEM-768 with X25519, so mail to you stays secret from someone who stores it for a future quantum computer
- Keys exchanged automatically with other Autocrypt mail apps, or saved from a message in one tap
- Passphrase-locked key backup to a file, and restore
- Encrypted messages open in place and show who signed them; encrypted drafts never reach the server
- S/MIME with your organisation's certificate: read, sign and encrypt; certificates collected from signed mail

**Reading**
- Conversations, unified inbox across accounts, People and Updates tabs
- Light, Dark and Tokyo Midnight themes; messages shown dark in dark themes
- Larger message text by pinching or in Settings, up to 300%
- Calendar invitations: see, answer, propose a new time, add to your calendar
- Attachments and People views; search on the phone and on the server, with filters for sender, attachments, unread, starred, date and account
- Snooze, star, archive, move, labels and folders, swipe actions you choose

**Writing**
- Bold, italic, underline, lists and links
- Undo send (5 to 30 seconds), send later, out-of-office reply
- Drafts kept in your mail account's own Drafts folder, so you can finish them anywhere
- Send-as addresses, with a signature for each account and each address
- Recipient suggestions from your mail and, if you allow it, your phone's contacts

**Staying up to date**
- New mail checked in the background, or instant notifications without any push server *(optional)*
- Notifications per account, quiet hours, a home-screen widget

**Optional extras, all off by default**
- Today cards: flights, parcels and bills picked out of your mail, on the phone
- AI assistant with your own key (Grok, Gemini or OpenRouter): summarise, ask, draft
- Suggested replies worked out on the phone

**Your phone, your rules**
- See how much storage the app uses; choose how long downloaded attachments are kept
- Choose how far back mail is kept on the phone
- Tablets and foldables: list and conversation side by side
- English, Spanish, Portuguese and German
- Open source under the MIT licence

Most email apps are free because your mailbox pays for them: your mail is copied to the app maker's servers, read by
their systems, and used for analytics or advertising. This one works the other way round.

- **Your mail goes to your mail provider and nowhere else.** The app talks straight to Gmail, Outlook or your IMAP
  server. There is no server of ours in between, no account with us, no analytics and no advertising.
- **It stops mail from reporting on you.** Tracking pixels are removed, remote images stay off until you ask, and
  every message shows what was blocked and whether the sender is who they claim to be.
- **You don't have to take our word for it.** The whole app is open source under the MIT licence: read the code, check
  what it sends, build it yourself, change it, or contribute. The [tests](providers/gmail/src/test) even enforce
  some of the promises, such as never being able to permanently delete your Gmail.

### What leaves your phone

| What | Where it goes | When |
|---|---|---|
| Your mail, drafts and changes (read, archive, send) | Your own mail provider | Always: that is what an email app does |
| A question or text you hand to the AI assistant | The AI provider you chose, with your own key | Only when you use it; off by default |
| Nothing else | Nobody | The app has no servers, trackers or crash reporters |

The optional on-device suggested replies use Google's ML Kit library; they are off by default and labelled, because
that library can contact Google. Contacts are read only if you switch that on, and stay on the phone.

See [PLAN.md](PLAN.md) for the roadmap and architecture.

| Inbox | Conversation | Tokyo Midnight theme | Encrypted mail | Settings |
|---|---|---|---|---|
| ![Inbox](docs/screenshots/inbox.png) | ![Conversation](docs/screenshots/thread.png) | ![Conversation in the Tokyo Midnight theme](docs/screenshots/thread-tokyo.png) | ![An encrypted message, opened](docs/screenshots/encrypted.png) | ![Settings](docs/screenshots/settings.png) |

The screenshots show the made-up mailbox of the local test server ([docs/dev-mail-server.md](docs/dev-mail-server.md)), not anyone's real mail.

## Inspired by Edison, not a clone

Edison Mail showed that a free email app can sort your mail for you, with packages, travel and receipts surfaced automatically and one-tap unsubscribe. We liked that idea and asked what it would look like **without anyone else reading your mail**.

This project is not a copy of Edison:
- **Its own name, branding, design and code.** It uses none of Edison's code, artwork, icons, layouts or wording.
- **Its own feature set.** Some features overlap, because any modern email app has a unified inbox, snooze and undo send. The features below are what make this app different. Items marked *planned* are on the roadmap and not built yet.

| Feature | What it does |
|---|---|
| **On-device everything** | Sorting, search and extraction run on the phone. There is no account with us and nothing to opt out of. |
| **Privacy report on every message** *(built)* | A small shield on each email shows how many trackers were blocked, whether the sender passed authentication (SPF/DKIM/DMARC), and any suspicious links. |
| **Today cards** *(built, optional)* | Packages arriving, flights, bills due and events shown as cards at the top of the inbox. Off by default: the app does not read into your mail unless you ask it to, and switching it off erases anything it found. |
| **Sender screener** *(built)* | First-time senders wait in a screener until you allow them. Blocked senders never reach the inbox. |
| **"Why is this here?"** *(built)* | Every automatic category or importance decision can be explained and corrected in one tap. |
| **Undo for everything** *(built)* | Archive, delete and send can all be undone. Sending waits 5–30 seconds (you choose) before anything leaves your phone. |
| **Suggested replies that stay on the phone** *(built, optional)* | Short replies under conversations with people, worked out on the device. Off by default and clearly labelled, because the ML Kit library it uses checks in with Google. |
| **AI with your own key** *(built, optional)* | Summarise a conversation, ask a question about it, or draft and rewrite messages with Grok (including Heavy thinking), Gemini or OpenRouter. Off by default. This is the one feature that sends mail text off the phone: only the conversation or draft you use it on, only when you tap, straight to the provider you chose with your own API key (for Grok, optionally your SuperGrok or SuperGrok Heavy sign-in instead of a key). The app asks before the first send to each provider. |
| **Formatted writing and drafts everywhere** *(built)* | Bold, italic, underline, lists and links when you write. Unfinished messages are saved to your mail account's own Drafts folder, so you can finish them in any mail app, and drafts started elsewhere appear here. |
| **People and Attachments, no contacts permission** *(built)* | Everyone who writes to you and every file they sent, built from mail already on the phone. Suggesting recipients from the phone's contacts is a separate switch, off by default. |
| **Encrypted mail (OpenPGP)** *(built)* | Create or import a key per account, save the public keys people send you, and send mail only its recipients can read. Encrypted messages you receive open in place, with the signer shown. Works with GnuPG and other OpenPGP mail apps; keys never leave the phone. |
| **Post-quantum protection** *(built, optional)* | Adds a second encryption key to yours using ML-KEM-768 together with X25519, from OpenPGP's post-quantum extension. Mail apps that support it encrypt to that key, so what they send you can't be read later by someone who recorded it and waited for a quantum computer; other apps keep using your ordinary key, and GnuPG still works with the upgraded key. The limits: both sides need an app that supports the extension (GnuPG's own post-quantum format is a different one), signatures are not post-quantum, and S/MIME is not covered. |
| **S/MIME** *(built)* | For organisations that issue certificates: add your .p12 file, and mail to anyone whose certificate you have collected is signed and encrypted. Works with OpenSSL-compatible mail systems. |
| **Automatic key exchange (Autocrypt)** *(built)* | Your public key travels in the headers of your normal mail, and keys arriving the same way are remembered, so encryption with other Autocrypt apps needs no setup. Keys from mail that fails sender checks are refused. |
| **Themes and readable mail** *(built)* | Light, Dark and Tokyo Midnight. Messages can be shown dark too, and pinching a message (or a setting) enlarges its text for easier reading. |
| **Instant notifications without a push server** *(built, optional)* | A small service on the phone listens to IMAP servers and checks Gmail and Outlook every minute, so new mail arrives promptly with no server of ours involved. Off by default, because it uses more battery. |
| **Storage in your hands** *(built)* | See how much space the app uses, choose how long downloaded attachments are kept, and clear them in one tap. |
| **Remote images off by default** *(built)* | Email HTML is sanitised and shown with scripts and network access disabled. You choose when to load images. |

## Design direction

The goal is a calmer, clearer interface than other email apps, not a reskin of one:

1. **Content first.** Typography and spacing do the work, so there's no avatar clutter by default. The sender, subject and first line are readable at a glance, and the unread state is obvious without colour alone.
2. **One-handed.** Search, compose and account switching sit at the bottom of the screen within thumb reach.
3. **Smart features in context.** Assistant cards, unsubscribe and the privacy shield appear where you're already looking, not behind extra tabs.
4. **Honest and quiet.** No dark patterns, no upsell banners, no badge spam. Every automatic action can be undone.
5. **Accessible by default.** It works with TalkBack, supports 200% font scaling, meets WCAG AA contrast, and every swipe action has a visible label and an undo.
6. **A distinct identity.** It has its own palette, type scale, icon and motion. It never borrows Edison's colours, logo or screen layouts.

The current screens are functional Material 3 placeholders. A dedicated design pass replaces them before the inbox-management features land (see the plan).

## Why build another email app? What Edison does with your data

Edison Mail is a popular free email app with features similar to the ones this project wants. Its business model works differently, though. The summary below comes from Edison's own [privacy policy](https://www.edisonmail.com/privacy) (last revised 23 September 2026), mostly paraphrased. Policies change, so read the current version yourself before relying on this. This is not legal advice.

### Edison processes your mail, not just your phone
- When you connect an account, the policy says you authorize Edison to access and process the email in it. Edison also collects the content you receive.
- The policy says the mobile app connects directly to your mail provider. It does **not** say whether push notifications, the Assistant or cross-device sync run through Edison's servers. It also does not say whether your login tokens are stored on those servers.
- It mentions outside service providers for hosting and data storage. Data is encrypted in transit and at rest, and may be kept for as long as your account is active.

### It extracts purchase data from your email and sells it
- Edison scans your mail to find commercial messages: purchases, receipts, bills, subscriptions, boarding passes and package shipments.
- Information from those emails is de-identified and used for analytics and research. It is provided to Edison's affiliates, including the research firm **YipitData**, and sold to business subscribers.
- The policy says Edison doesn't try to re-identify the data it sells to business subscribers.

### What you can opt out of, and what you can't
- The **Manage Privacy** page in the app's settings lets you ask Edison to stop providing your information to business subscribers.
- That opt-out only stops the data from being passed on. The policy does not offer a way to stop the scanning itself. Opting out also doesn't remove information already included in the de-identified data.
- Residents of the EU, UK and Switzerland have extra rights to object to this processing.
- The policy describes no "local only" or on-device mode.

### Gmail-specific terms
- Edison's Gmail section says it won't transfer Gmail data to others unless that is needed to provide or improve its features. These restrictions don't apply to accounts connected with an app password. The policy doesn't explain how this fits with the purchase-data sharing described above.

### Past incident
- In May 2020, a server-side bug briefly let some Edison iOS users see and send mail from other people's accounts ([MacRumors report](https://forums.macrumors.com/threads/edison-mail-sync-bug-allowing-access-to-other-users-email-accounts-updated.2236378/post-28475843)). Edison fixed it within a day. It shows the risk of any design where a company's servers can read your mail.

### How this app is different

| | Edison Mail | This app |
|---|---|---|
| Who reads your email | The app, plus Edison's processing for features and commercial data | Only the app on your phone |
| Purchase or receipt data sold | Yes (de-identified), with an opt-out from sharing only | Never: there is no server to send it to |
| Assistant categories (packages, travel, receipts) | Processed by Edison | Computed on your device |
| Login tokens | Storage location not stated | Gmail: held by Google Play services. Other accounts: encrypted on your device with a key kept in the phone's secure hardware. |
| Backups | n/a | Mail and tokens are excluded from Android cloud backup |

## Building

Requires the Android SDK and JDK 17–21. Android Studio's bundled JDK works:

```bash
JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" ./gradlew assembleDebug test lintDebug
```

Gmail works two ways. **Gmail (app password)** in Add account needs no setup by the developer: the user turns on
2-Step Verification, makes an app password at myaccount.google.com/apppasswords and types it in; mail then goes over
IMAP and SMTP. **Google** (one-tap sign-in, Gmail API) needs an OAuth client registered once by whoever builds the app:
see [docs/gmail-setup.md](docs/gmail-setup.md).

The app runs on stock Android and on GrapheneOS and other phones without Google Play services. Only the **Google**
one-tap sign-in needs Play services (sandboxed Play on GrapheneOS is enough); without them that row says so and points
to **Gmail (app password)**. Sync, notifications, IMAP, Outlook and the assistant don't use Play services.

Performance: `./gradlew :app:generateReleaseBaselineProfile` regenerates the baseline profile on a connected
device or emulator, and `./gradlew :baselineprofile:connectedBenchmarkReleaseAndroidTest` measures start-up
and scrolling with and without it.

Releasing: [docs/release-checklist.md](docs/release-checklist.md) (signing, Google and Microsoft verification,
Play Console), [docs/privacy-policy.md](docs/privacy-policy.md) and [docs/store-listing.md](docs/store-listing.md).

The package name is `io.github.gprot42.trupost`; [docs/package-name.md](docs/package-name.md) explains how to change it
and what to update at Google and Microsoft afterwards. Logo and icon files: [docs/brand](docs/brand/README.md).

## Licence

[MIT](LICENSE). You may use, copy, modify and distribute this app, including commercially, as long as the copyright
and licence notice stay with it. The libraries it uses keep their own licences, listed in the app under
Settings → About → Open-source licences.
