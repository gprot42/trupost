# Setting up Gmail sign-in for development

The app gets Gmail access through Google Play services (`AuthorizationClient`). Google recognises the app by its **package name** and **signing certificate SHA-1**. There is no client ID or secret in the code, so each developer machine (or each signing key) needs an Android OAuth client registered in Google Cloud.

## The quick way: a script

`scripts/register-google.sh <project-id>` does as much of this as Google allows from the command line. You sign in
in a browser when it asks; it then creates the project, enables the Gmail API, registers the app's package name and
signing certificate through Firebase, asks Google to turn on Google sign-in, and checks whether the Android sign-in
client now exists. It ends by printing what is left to do by hand, if anything, with direct links. Try
`--dry-run` first to see what it would do.

Google has no public API for the consent screen's audience (Internal, or External with test users), so that one
setting is always done in the console. The manual steps below are the fallback for everything else.

## 1. Create the Cloud project and enable the Gmail API
1. Go to <https://console.cloud.google.com/> and create a project.
2. Open **APIs & Services → Library**, search for **Gmail API** and click **Enable**.

## 2. Configure the OAuth consent screen
1. Open **APIs & Services → OAuth consent screen** (shown as "Google Auth Platform" in newer consoles).
2. Set the user type to **External** and the publishing status to **Testing**.
3. Add the scope `https://www.googleapis.com/auth/gmail.modify` (read, label, archive, trash and send). The app deliberately doesn't request the full `https://mail.google.com/` scope, so it can never permanently delete mail.
4. Under **Test users**, add each Gmail address you will sign in with. Up to 100 are allowed while in Testing.

## 3. Create an Android OAuth client
1. Open **APIs & Services → Credentials → Create credentials → OAuth client ID → Android**.
2. Enter the package name `com.example.mail.debug`. Debug builds add `.debug` to the package name. Release builds use `com.example.mail`, which needs its own client.
3. Enter your SHA-1 certificate fingerprint. For the debug key on this machine:

   ```bash
   keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey -storepass android -keypass android | grep SHA1
   ```
4. Save. It can take a few minutes before the client works.

## 4. Try it
Install the debug build, tap **Add account → Continue with Google**, pick a test user and approve access. The inbox should fill within a minute.

The device or emulator needs Google Play services and a Google account. On an emulator, use a system image labelled "Google APIs" or "Google Play".

## Troubleshooting

| Message in the app | Cause |
|---|---|
| "Google sign-in isn't set up for this build" | No Android OAuth client matches this package name + SHA-1 (`DEVELOPER_ERROR`). Check both, and wait a few minutes after creating the client. |
| "Google refused access to Gmail" | The Gmail API isn't enabled, or the account isn't a test user (HTTP 403). |
| Banner: "Sign in again to keep syncing" | Access was revoked or the scopes changed (accounts added before Phase 2 had read-only access and are asked once). Tap **Sign in**. |

## Before public release
The Gmail scopes are **restricted**. Publishing to everyone requires Google's OAuth verification and a yearly third-party security assessment (CASA). See PLAN.md → "Problems to plan for early".
