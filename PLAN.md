# Android Email Client: Build Plan

Goal: an Android email client with features similar to Edison Mail: unified inbox, automatic sorting (packages, travel, receipts), one-tap unsubscribe, tracker blocking, snooze, undo send and security alerts. It uses its own name and branding.

Status: Phases 0–7 and 2.5 (design pass) are done in code. IMAP features are verified end to end against a local server ([docs/dev-mail-server.md](docs/dev-mail-server.md)); the Assistant and the phishing checks are verified against test corpora (`core/assistant`, `core/safety`). Phase 7 added People and Attachments views, a home-screen widget, optional on-device suggested replies (off by default, because ML Kit contacts Google), a Settings button on every screen, the list-and-conversation layout for tablets and foldables, a 200% font and TalkBack pass, a baseline profile (cold start on the emulator: 674 ms → 145 ms median) and a 50,000-message database test. IMAP now uses IDLE while the app is open (new mail appears within about 2 seconds on the local test server, instead of up to 2 minutes) and CONDSTORE/QRESYNC when the server has them (an unchanged folder costs one STATUS command). Only the IDLE and fallback paths could be tested locally; the test server has no CONDSTORE, so that path is covered by unit tests of the sync decision and needs a check against a real server such as Fastmail, iCloud or Dovecot. CI also runs detekt with its ktlint-based formatting rules, against a baseline of existing findings. Not yet verified against real accounts: Gmail ([setup](docs/gmail-setup.md)), Microsoft ([setup](docs/microsoft-setup.md)), Yahoo, AOL and iCloud. The app lock unlock flow needs testing on a phone with a screen lock. What's left to reach Play Store open testing needs the owner's accounts: Google's restricted-scope verification and CASA assessment, Microsoft publisher verification, the real app name and package ID, signing, and the Play Console. See [docs/release-checklist.md](docs/release-checklist.md).

This app is inspired by Edison but is not a clone. It has its own design and feature set (see [README.md](README.md)).

Build locally with JDK 17–21, e.g. Android Studio's bundled JDK:
`JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" ./gradlew assembleDebug test lintDebug`

---

## 1. Key decisions (made up front)

| Decision | Recommendation | Why |
|---|---|---|
| Language / UI | Kotlin + Jetpack Compose + Material 3 | Current Android standard; dynamic color and dark mode for free |
| Where mail is processed | **On the device only** (no backend) for v1 | Edison's privacy policy says it scans users' mail and sells de-identified purchase data. Keeping mail on the device is a selling point and avoids running servers. |
| Gmail access | Gmail REST API with OAuth (AppAuth) | Incremental sync with `history.list`, labels, server-side filters |
| Outlook / Microsoft 365 | Microsoft Graph with MSAL | Covers Outlook.com, Hotmail and Exchange Online |
| Yahoo, AOL, iCloud, other | IMAP/SMTP via Jakarta/Angus Mail; XOAUTH2 where supported, app passwords otherwise | One generic engine for everything else |
| On-prem Exchange (EAS/EWS) | **Out of scope for v1** | Large effort, shrinking user base |
| Real-time push | v1: WorkManager polling + IMAP IDLE while the app is open. v2: optional push relay | Gmail push needs Pub/Sub and a server. Always-on IDLE drains the battery. |

### Problems to plan for early
- **Google restricted-scope verification.** The Gmail read/modify scopes require a yearly third-party security assessment (CASA) before public release. Budget weeks of time and real money for it. Until then, develop with up to 100 test users.
- **Microsoft publisher verification** is lighter but is still required for a multi-tenant app.
- **Return to sender (fake bounce)** is ethically grey and affects deliverability. Leave it out, or ship it last behind a warning.
- **Breach alerts** need a paid HIBP API key, which can't safely live in the app. This waits for v2, when a small backend exists.

---

## 2. Architecture

```
app/                      Compose UI, navigation, DI wiring (Hilt)
core/
  model/                  Account, Folder/Label, Thread, Message, Contact, Category
  database/               Room (+ FTS5 for search), DAOs, migrations
  sync/                   SyncEngine interface, WorkManager scheduling, outbox
  security/               Keystore-backed token storage (EncryptedDataStore)
  html/                   Sanitizer, tracker stripper, WebView renderer
providers/
  gmail/                  Gmail API engine
  graph/                  Microsoft Graph engine
  imap/                   IMAP/SMTP engine (Angus Mail)
features/
  inbox/  thread/  compose/  search/  settings/  onboarding/
  assistant/              Classifiers and extractors (packages, travel, bills…)
  subscriptions/          Unsubscribe manager
  notifications/          Channels, per-contact rules, quiet hours
widget/                   Glance home screen widget
```

**Core pattern:** the UI reads from Room only, as a single source of truth. Each provider implements one `MailEngine` interface:

```kotlin
interface MailEngine {
    suspend fun initialSync(account: Account, window: Duration)
    suspend fun deltaSync(account: Account): SyncResult      // history ID / delta token / UIDNEXT+MODSEQ
    suspend fun fetchBody(messageId: MessageId): Body
    suspend fun apply(op: PendingOp)                          // archive, move, flag, label, delete…
    suspend fun send(draft: OutgoingMessage)
}
```

User actions update the local database right away and are added to a `PendingOp` queue. A WorkManager job applies them to the server and retries on failure. This makes the UI feel instant and allows offline use.

**Main libraries:** Hilt, Room, WorkManager, Kotlin Coroutines/Flow, Retrofit/OkHttp, kotlinx.serialization, AppAuth, MSAL, Angus Mail, Coil, Glance, Paging 3.

---

## 3. How each feature works

| Feature | Approach |
|---|---|
| Unified inbox | Room query across accounts, merged on `date` and paged with Paging 3 |
| Threads | Gmail `threadId`, Graph `conversationId`, IMAP: `References`/`In-Reply-To` header threading |
| Focused inbox | Heuristics: has the user replied to or sent mail to this sender, sender is a contact, no `List-Unsubscribe` header, no bulk headers. A tiny on-device model can come later. |
| **Assistant categories** | 1) schema.org JSON-LD/microdata embedded in emails (`FlightReservation`, `ParcelDelivery`, `Order`, `Invoice`). 2) Sender-domain lists (airlines, carriers, retailers). 3) Regex extractors for tracking numbers (UPS `1Z…`, USPS, FedEx, DHL) and confirmation codes. Results go in a `category` table with extracted fields for cards. |
| Package tracking | Use extracted tracking numbers to open the carrier's tracking link. Live status needs carrier APIs or an aggregator, so that waits for v2. |
| One-tap unsubscribe | `List-Unsubscribe` + `List-Unsubscribe-Post` (RFC 8058 one-click POST). Falls back to `mailto:`, then opening the URL. The subscriptions screen groups senders by volume. |
| Block sender | Local rule plus moving existing mail to trash. Also creates a server-side filter where the API allows it (Gmail filters, Graph inbox rules) so blocking works on other clients too. |
| Tracker / read-receipt blocking | Remote images off by default, or loaded through a cookie-free fetch with no referrer. Strip 1×1 pixels and known tracker domains (bundled blocklist). Ignore `Disposition-Notification-To`. Show "N trackers blocked". |
| Snooze | Neither Gmail nor Graph has a snooze API. Move the message to a `Snoozed` label/folder and set an alarm (AlarmManager exact alarm, with WorkManager as fallback) to move it back. Keep snooze state in Room *and* in the message's label/folder so it survives a reinstall. |
| Undo send / send later | The outbox holds the message for N seconds (setting: 5–30 s) before the send job runs. Send later uses the same job with a scheduled time. |
| Swipe actions | Configurable left/right actions stored in DataStore and applied through the same `PendingOp` queue |
| Smart replies | ML Kit Smart Reply (on-device) for v1 |
| Search | Local FTS5 over the subject, sender and body snippet for instant results, plus a server search (Gmail `q=`, Graph `$search`, IMAP `SEARCH`) for older mail |
| Phishing / sender verification | Read the `Authentication-Results` header (SPF/DKIM/DMARC). Flag a display name that doesn't match the domain (e.g. "PayPal" <x@random.biz>), lookalike/IDN domains and first-time senders that ask for credentials or payment. |
| Notifications | One notification channel per account. VIP (per-contact) rules, quiet hours, grouped notifications, Archive/Delete/Reply actions. |
| HTML rendering | Sandboxed WebView with JS off, file access off, a strict CSP, HTML sanitized first (jsoup Safelist) and links opened externally after a confirmation for suspicious ones |
| Widgets | Glance widget showing a list of unread or focused mail |
| Dark mode | Material 3 dynamic color. Recolor email HTML for dark mode with a CSS invert/filter heuristic, with a per-message toggle. |

---

## 4. Phases

Each phase ends with something usable. Time estimates assume one experienced Android developer.

### Phase 0: Foundation (1–2 weeks)
- Gradle multi-module project (version catalog, convention plugins), Hilt, Room, CI (GitHub Actions: build, lint, unit tests, detekt/ktlint)
- Design system: theme, typography, dark mode
- Secure token storage, logging with PII redaction
- **Done when:** the app launches to an empty inbox shell and CI is green.

### Phase 1: One provider, read-only (2–3 weeks)
- Gmail OAuth sign-in, initial sync (last 30 days), delta sync via `history.list`
- Inbox list, thread view, message rendering (sanitized WebView), attachments download/open
- **Done when:** a Gmail account can be read offline and stays in sync.

### Phase 2: Actions + compose (2–3 weeks)
- `PendingOp` queue: archive, delete, mark read, star, move/label
- Compose, reply, reply-all, forward, attachments, drafts, signatures
- Outbox with **undo send**
- Swipe gestures
- **Done when:** Gmail works for everyday use.

### Phase 2.5: Design system & UI pass (2 weeks)
Do this before the screen count grows, so later phases are built on the final design rather than restyled.
- Own visual identity: palette, type scale, app icon, motion. Nothing borrowed from Edison or other clients.
- Interactive prototypes of inbox, thread, compose, Today strip and privacy shield. Test them with 5 users.
- Rebuild `core:designsystem` with tokens and components (message row, cards, banners, swipe backgrounds), plus screenshot tests in light, dark and 200% font.
- One-handed layout: bottom search, compose and account switcher.
- **Done when:** the inbox, thread and add-account screens use the new components and pass an accessibility check (TalkBack, contrast, font scaling).

### Phase 3: More accounts + unified inbox (3–4 weeks)
- IMAP/SMTP engine (CONDSTORE/QRESYNC when available, IDLE in the foreground), with Yahoo/AOL/iCloud presets
- Microsoft Graph engine
- Unified inbox, per-account view, folder list
- Local + server search
- **Done when:** five providers work side by side.

### Phase 4: Inbox management (2–3 weeks)
- Snooze and send later
- One-tap unsubscribe + subscriptions manager
- Block sender (rule applied on this device on every sync; server-side filters would need extra Gmail/Microsoft permissions)
- Mute threads
- **Sender screener**: first-time senders wait for approval
- Notification system (channels, VIP, quiet hours, actions)
- **Done when:** snooze, unsubscribe, blocking, the screener and notifications work for every account type.

### Phase 5: Assistant (3–4 weeks)
- Category pipeline that runs when new mail arrives (WorkManager)
- Extractors for schema.org data, tracking numbers, flights/hotels, receipts/bills
- **Today strip** at the top of the inbox (packages arriving, flights, bills due) instead of a separate tab
- **"Why is this here?"**: explain and correct any automatic category
- Focused inbox heuristics
- **Done when:** the Packages, Travel and Receipts views fill in correctly for a test corpus.

### Phase 6: Privacy & security (2 weeks)
- Tracker-pixel stripping + "trackers blocked" badge, remote-image policy
- Read receipt suppression
- Phishing/sender-verification warnings
- **Privacy report shield** on every message: trackers blocked, SPF/DKIM/DMARC result, suspicious links
- App lock (BiometricPrompt)
- **Done when:** the security panel shows the checks for each message.

### Phase 7: Polish & release (2–3 weeks)
- Widgets, smart replies, contacts and attachments views
- Accessibility (TalkBack, font scaling), tablet/foldable layouts
- Performance: baseline profiles, inbox list of 50k messages scrolls smoothly
- Google CASA assessment, Microsoft verification, privacy policy, Play Store listing
- **Done when:** the app is in Play Store open testing.

**Total: about 4½–6½ months** for one developer to reach v1.

### v2 ideas (needs a small backend)
- Push relay (Gmail Pub/Sub, Graph webhooks), so new mail arrives instantly without polling
- Breach alerts (HIBP)
- Live package status
- Optional AI features (summaries, drafting) with an on-device model, or a cloud LLM the user opts into
- Paid subscription tier

---

## 5. Testing strategy
- **Unit:** parsers, extractors and classifiers, tested against a bundled corpus of anonymized sample emails (`.eml` fixtures)
- **Integration:** GreenMail (an embedded IMAP/SMTP server) for the IMAP engine; MockWebServer with recorded responses for the Gmail and Graph APIs
- **Sync correctness:** property tests for the `PendingOp` queue (conflicts, retries, offline then online)
- **UI:** Compose UI tests for inbox/thread/compose; screenshot tests (Roborazzi/Paparazzi) for light and dark themes
- **Security:** a test suite that feeds malicious HTML (script injection, CSS exfiltration, tracker variants) through the renderer

---

## 6. Risks

| Risk | Mitigation |
|---|---|
| Google's CASA assessment cost and delay | Start the paperwork in Phase 3. Fall back to Gmail over IMAP with OAuth if needed (this still needs a restricted scope, so it's not a full escape). |
| Background sync limits (Doze, OEM task killers) | WorkManager + exact alarms only for snooze; guidance shown in the app for aggressive OEMs |
| IMAP server quirks | Provider presets, CAPABILITY-driven fallbacks, a large fixture library |
| Email HTML rendering is a security hole | Sanitize first, render in a sandbox, JS off, fuzz tests |
| Assistant accuracy | Start with high-precision rules (schema.org, known senders) before broad heuristics; let users correct categories |

---

## 7. First steps
1. Pick an app name and package ID (e.g. `com.<you>.mail`).
2. Register an OAuth client in Google Cloud and an app in Azure.
3. Scaffold Phase 0.
