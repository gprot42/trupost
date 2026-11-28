# Privacy policy

> **Draft.** Replace everything in `[brackets]` before publishing, have it checked by someone qualified for
> your country, and host it at a public URL (the Play Console and Google's OAuth review both ask for one).
> It describes the app as built; update it whenever a feature changes what leaves the phone.

**[App name]** · Last updated: [date] · Contact: [privacy contact address]

## The short version

[App name] is an email app that keeps your mail on your phone. It connects straight to your email provider
(Google, Microsoft, Yahoo, AOL, iCloud or any IMAP server). **We run no servers that your mail, contacts,
passwords or usage pass through, and we never see your email.** We don't sell data, show ads, or use
analytics or crash-reporting services.

## What the app stores, and where

All of this stays on your phone, in the app's private storage:

| Data | Why |
|---|---|
| Your messages, attachments you open, drafts | So you can read and write mail, including offline. Drafts are also saved to the Drafts folder of your own mail account (at your provider, not with us) so you can finish them on another device; sending or discarding a draft removes that copy. |
| Account sign-in tokens or passwords | To connect to your provider. Gmail tokens are held by Google Play services. Other credentials are encrypted with a key kept in the phone's secure hardware. |
| Your settings, VIPs, blocked senders, screener decisions, snoozes | So the app behaves the way you set it up |
| Items the optional "Today cards" feature finds (deliveries, trips, bills) | To show them above the inbox. Off by default; worked out on the phone from mail already there, and erased when the feature is switched off. |

**Encryption keys (optional).** If you create or import an OpenPGP key or add an S/MIME certificate, its secret half is stored on the phone,
encrypted with a key held in the phone's secure hardware, and is never sent anywhere. Public keys that other people
send you are stored on the phone. Encrypted messages are decrypted only while you are reading them; the readable
text is not saved.

**Phone contacts (optional).** If you switch on "Suggest people from this phone's contacts", the app reads the names
and email addresses in your phone's contacts when you write a message, to suggest recipients. They are read on the
phone each time, not copied into the app's storage, and never sent anywhere. The setting is off by default, and
Android asks for your permission first.

Android backup is turned off for the app, so none of this is copied to a cloud backup by the app.
Uninstalling the app, or removing an account in it (Settings → the account → Remove account), deletes that
account's mail, drafts, downloaded attachments, settings and sign-in from the phone. For a Google account,
removing it also withdraws the app's access at Google. Mail on your provider's servers is not affected.

## What leaves your phone, and to whom

The app only connects to other parties for the following, and only when needed:

1. **Your email provider**, to fetch, send and organise your mail, using the access you grant when you
   sign in. Gmail: `gmail.modify` (read, organise, send; it cannot permanently delete mail), and
   `gmail.settings.basic` only if you set an out-of-office reply (asked for at that moment).
   Microsoft: `Mail.ReadWrite`, `Mail.Send`, `MailboxSettings.ReadWrite` (for the out-of-office reply),
   `offline_access`, plus basic profile to show your address.
   IMAP/SMTP accounts: the server you enter. What your provider does with your mail is covered by its own
   privacy policy.
2. **Google sign-in** (Google Play services) and **Microsoft sign-in**, when you add an account.
3. **Senders' servers, only when you ask**: loading remote images in a message you opened, opening a link,
   tracking a package, or unsubscribing from a mailing list. Remote images are blocked by default and known
   tracking pixels are removed, so senders can't tell when you read their mail unless you choose to load
   their content: for one message, always for a sender you pick, or for all mail if you turn that on in
   Settings. Known tracking pixels stay blocked even then.
4. **Google ML Kit, only if you turn on Suggested replies** (off by default). The suggestions are worked out
   on your phone and your mail text is not sent anywhere. The ML Kit library itself contacts Google to
   register an installation ID, fetch its settings and send usage and diagnostic statistics about the library.
   Turning the setting off stops the library from running.

5. **An AI provider, only if you set one up** (off by default). In Settings → AI assistant you can choose xAI
   (Grok), Google (Gemini) or OpenRouter and add your own API key. After that, when you tap an AI action
   (summarise, ask a question, write or rewrite a message), the text of that one conversation or draft,
   including sender names and addresses, is sent straight from your phone to that provider and handled under
   its terms. Attachments are not sent, nothing is sent in the background, and the app asks before the first
   time it sends to each provider. Your API key is stored encrypted on your phone and sent only to that provider.
   We never receive the text, the answers or the key.

## Google user data

[App name]'s use of information received from Google APIs adheres to the
[Google API Services User Data Policy](https://developers.google.com/terms/api-services-user-data-policy),
including the Limited Use requirements. Gmail data is used only to provide the email features you see in the
app. It is not transferred to anyone else, not used for advertising, and not read by people, except with
your explicit permission for a specific message (for example, if you send it to us for support). If you turn on
the AI assistant and use it on a Gmail conversation, that conversation's text is sent to the AI provider you
chose, at your request, to produce the summary or draft you asked for; it is not used for anything else by us.

## Children

The app is not directed at children under 13 (or the minimum age in your country).

## Changes

If this policy changes, the new version will be posted here with a new date. Material changes will also be
announced in the app's release notes.

## Contact

[Developer or company name], [postal address if required], [privacy contact address]
