# Play Store listing (draft)

> Replace `[App name]` once the real name is chosen. The limits in brackets are the Play Console's.

## Title (30)
[App name]: Private Email

## Short description (80)
Email that stays on your phone. Blocks trackers, screens strangers, one inbox.

## Full description (4000)

[App name] is a fast, private email app for Gmail, Outlook, Yahoo, AOL, iCloud and any IMAP account.

**Your mail stays yours.** The app connects straight to your email provider. There's no server of ours in
between, so we never see your email, and nothing about your purchases or travel is collected or sold.

**See who's watching.** Every message shows a privacy shield: tracking pixels blocked, whether the sender
is who they say they are (SPF, DKIM and DMARC), and links whose text lies about where they go.

**Your inbox, your rules.**
• Screener: first-time senders wait until you let them in
• One-tap unsubscribe, and a list of every mailing list you're on
• Block senders and mute noisy conversations
• Snooze mail until you're ready, schedule mail to send later, and undo send

**Today, at a glance.** Deliveries arriving, upcoming flights and bills due, picked out of your mail on the
phone and shown at the top of your inbox. Tap "Why?" to see how it decided.

**Made for one hand.** Search, compose and account switching sit at the bottom of the screen. Swipe actions
are yours to choose. Tablets and foldables get the list and the conversation side by side.

**Also:** a unified inbox across accounts, People and Attachments views, a home-screen widget, app lock with
fingerprint or face, VIP notifications and quiet hours, and suggested replies (optional).

**AI if you want it, on your terms.** Add your own Grok, Gemini or OpenRouter key to summarise long
conversations and draft replies. Off by default; text is sent only when you tap, and only to the provider you chose.

No ads. No analytics. No account with us.

## Category and tags
- Category: Communication
- Tags: Email, Privacy

## Graphics to make
- App icon 512×512: [store/icon-512.png](store/icon-512.png), rendered from the launcher icon. Square with no rounded corners, because Play rounds them itself.
- Feature graphic 1024×500
- Phone screenshots (at least 4): inbox with Today strip · thread with privacy shield · screener · subscriptions
- Tablet screenshots (7" and 10"): list-and-conversation layout

## Content rating questionnaire
Communication app; user-generated content is the user's own email (not shared publicly); no violence,
gambling or purchases. Expected rating: Everyone / PEGI 3.

## Data safety form (answers for the app as built)

| Question | Answer | Notes |
|---|---|---|
| Does the app collect or share user data? | **Yes, collects** (Google counts on-device processing that is sent to a server, including the user's own mail provider, as collection) | Use Google's guidance: data sent only to the user's own provider at the user's request is still declared |
| Data types | **Personal info:** email address. **Messages:** emails. **Files:** attachments. **App info and performance:** diagnostics, *only if Suggested replies is turned on* (ML Kit) | |
| Shared with third parties? | **Check before submitting** | Transfers to the provider the user signs in to, at their direction, aren't "sharing". The optional AI assistant sends a conversation's text to xAI, Google or OpenRouter when the user taps an AI action, with their own API key. Google's form exempts user-initiated transfers where the user reasonably expects it, but confirm the current wording; if in doubt declare **Messages: emails, shared, optional, app functionality**. |
| Purpose | App functionality (and, for ML Kit's diagnostics, analytics by Google about the library) | |
| Optional? | Email and messages: required. Diagnostics: optional (setting is off by default) | |
| Encrypted in transit? | **Yes** | TLS to every provider. Release builds offer only SSL/TLS and STARTTLS (with STARTTLS required) for IMAP/SMTP; the unencrypted option exists only in debug builds for the local test server. |
| Can users ask for deletion? | **Yes** | Remove the account in the app, or uninstall. There is no server-side copy. |
| Independent security review | Will be **yes** after the CASA assessment (see release-checklist.md) | |

Before submitting, re-check the ML Kit row against what the current library version actually sends.
