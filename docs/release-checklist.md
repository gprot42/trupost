# Release checklist: from this repo to Play Store open testing

These are the steps that need a person with the accounts, money or legal standing to do them. Do them roughly
in this order: some take weeks (Google's restricted-scope review especially), so start those early.
Requirements change; check each linked page for the current rules before you start.

## 1. Decide the things that can't change later
- [x] **App name**: Trupost (`app_name` in `app/src/main/res/values*/strings.xml`). Still to do: a trademark
      search in the registers of the countries you will publish in, and the domain.
- [ ] **Package ID**: now `io.github.gprot42.trupost`, which needs no domain. It can never change after the
      first upload, so if you want the app's own domain in it, change it first with
      `scripts/rename-package.sh` ([package-name.md](package-name.md)).
- [ ] **Domain and support address**: you'll need a website you own for the privacy policy, OAuth
      verification and Microsoft publisher verification.

## 2. Signing
- [ ] Create an upload key: `keytool -genkeypair -v -keystore upload.jks -keyalg RSA -keysize 4096 -validity 10000 -alias upload`.
- [ ] Create `keystore.properties` in the project root (it's git-ignored):
      `storeFile=/absolute/path/upload.jks`, `storePassword=…`, `keyAlias=upload`, `keyPassword=…`.
- [ ] Keep the keystore and passwords in a password manager **and** an offline backup.
- [ ] In the Play Console, enrol in **Play App Signing** (Google holds the app signing key; you keep the upload key).
- [ ] Build: `./gradlew :app:bundlePlayRelease` → `app/build/outputs/bundle/playRelease/app-play-release.aab`.

## 3. Google: Gmail access (the long pole)
`gmail.modify` is a **restricted scope**. Any account outside your test users needs Google's verification
**and** a yearly third-party security assessment (CASA).
- [ ] Google Cloud project: OAuth consent screen set to **External**, with app name, logo, support email,
      home page, privacy policy URL (step 6) and authorised domain.
- [ ] Android OAuth client for the **release** package ID and the **Play App Signing** SHA-1 (from the Play
      Console, not your upload key). See `docs/gmail-setup.md`.
- [ ] Add `gmail.settings.basic` (a *sensitive*, not restricted, scope) to the consent screen: the app asks for it
      only when someone sets an out-of-office reply.
- [ ] Submit for verification: explain why `gmail.modify` is needed (read, archive, label, send; not
      `mail.google.com`, so the app can't permanently delete mail), plus a demo video of sign-in and each use.
- [ ] **CASA assessment** with a Google-authorised lab. Budget time and money for it. The privacy policy's
      Limited Use statement and the "no server" architecture make this simpler, but it is still required.
- [ ] Until verified: up to 100 test users can sign in (added on the consent screen); they'll see an
      "unverified app" warning.

## 4. Microsoft: Outlook / Microsoft 365 access
- [ ] API permissions: `Mail.ReadWrite`, `Mail.Send`, `MailboxSettings.ReadWrite`, `User.Read`, `offline_access`
      (delegated). `MailboxSettings.ReadWrite` is for the out-of-office reply.
- [ ] Azure app registration with the **release** redirect URI `<package-id>://oauth2redirect`
      (see `docs/microsoft-setup.md`); put its client ID in `local.properties` as `microsoft.clientId`.
- [ ] **Publisher verification**: link the registration to a verified Microsoft Cloud Partner Program
      (formerly MPN) account, with a domain you own. Without it, work and school accounts often can't
      consent and users see "unverified".
- [ ] Optional: Microsoft 365 app compliance (publisher attestation) for business customers.

## 5. Yahoo, AOL, iCloud
These use IMAP with app passwords, so there's no review to pass. Test one real account of each before release
(they're unverified so far; only the local test server has been used).

## 6. Privacy policy and listing
- [ ] Fill in `docs/privacy-policy.md` (`[brackets]`), have it reviewed, and publish it at a public URL.
- [ ] Google's Limited Use rules restrict sending Gmail data to AI models. The AI assistant sends a conversation
      only at the user's explicit request, to a provider they configured with their own key, and never for
      training by us; describe exactly this in the verification form and confirm it is acceptable **before**
      relying on it for Gmail accounts. If Google objects, hide the AI actions for Gmail accounts.
- [ ] Put that URL in `gradle.properties` as `mail.privacyPolicyUrl`, so Settings → About links to it.
- [ ] Play Console → App content: privacy policy URL, ads (none), content rating, target audience (not
      children), news app (no), Data safety form (answers in `docs/store-listing.md`).
- [ ] Store listing: text and graphics from `docs/store-listing.md`.

## 7. Before every release build
- [ ] `./gradlew check :app:verifyRoborazziDebug` (unit tests, lint, screenshots) and
      `./gradlew connectedDebugAndroidTest` on a device or emulator.
- [ ] Regenerate the baseline profile after big UI changes: `./gradlew :app:generatePlayReleaseBaselineProfile`
      (with only one device connected, or set `ANDROID_SERIAL`). Commit `app/src/release/generated/`.
- [ ] Smoke-test the **release** build on a real phone: add each account type, read, archive, undo, send,
      notifications, widget, app lock. R8 shrinking can break things the debug build doesn't show.
- [ ] Raise the version in [`version.md`](../version.md): the name on the first line and `Version code:` on the
      second (the build checks they agree).

## 8. Testing tracks
- [ ] **Internal testing** first (up to 100 testers, available within minutes).
- [ ] If this is a **new personal** developer account, Google requires a **closed test** with a minimum
      number of testers who stay opted in for a minimum number of days before you can apply for production
      or open testing. Check the current numbers in the Play Console.
- [ ] **Open testing**: Phase 7's finish line. Requires the Gmail verification (step 3) to be done, or
      Gmail sign-in fails for everyone not on the test-user list.

## Permissions Google Play asks about

- [ ] **Foreground service (special use).** "Instant notifications" runs a foreground service of type `specialUse`.
      Play Console asks for a description and a short video of the feature; the reason is in the manifest
      (`core/data/src/main/AndroidManifest.xml`).
- [ ] **Contacts.** `READ_CONTACTS` is optional and asked only when the user switches on contact suggestions;
      declare it in the Data safety form as "not collected" (read on the device only).

