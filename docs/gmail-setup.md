# Setting up Gmail sign-in for development

The app gets Gmail access through Google Play services (`AuthorizationClient`). Google recognises the app by its **package name** and **signing certificate SHA-1**. There is no client ID or secret in the code, so each developer machine (or each signing key) needs an Android OAuth client registered in Google Cloud.

## The quick way: a script for the first half

`scripts/register-google.sh <project-id>` signs you in to Google Cloud in a browser, creates the project (or reuses
it) and enables the Gmail API. It then prints the two steps Google only allows in the console (sections 2 and 3
below) with direct links and the exact package name and SHA-1 to paste. Try `--dry-run` first to see what it would do.

Google has no public API for the consent screen or for Android sign-in clients; the one it had was shut down in
March 2026. The script uses no Firebase and nothing that needs a billing account.

## 1. Create the Cloud project and enable the Gmail API
1. Go to <https://console.cloud.google.com/> and create a project.
2. Open **APIs & Services → Library**, search for **Gmail API** and click **Enable**.

## 2. Configure the OAuth consent screen
1. Open **APIs & Services → OAuth consent screen** (shown as "Google Auth Platform" in newer consoles).
2. Click **Get started**, enter an app name and your email, and choose the audience: **Internal** if the project is
   in a Google Workspace organisation (everyone in it may sign in, with no list to keep), otherwise **External**
   with the publishing status **Testing**. The form is only saved by the final **Create** button.
3. Add the scope `https://www.googleapis.com/auth/gmail.modify` (read, label, archive, trash and send). The app deliberately doesn't request the full `https://mail.google.com/` scope, so it can never permanently delete mail.
4. For **External** only: under **Audience → Test users**, add each Gmail address you will sign in with. Up to 100 are allowed while in Testing.

## 3. Create an Android OAuth client
1. Open **APIs & Services → Credentials → Create credentials → OAuth client ID → Android**.
2. Give it a name you will recognise, such as `Android-Email` (only a label), and enter the package name `io.github.gprot42.trupost.debug`. Debug builds add `.debug` to the package name. Release builds use `io.github.gprot42.trupost`, which needs its own client. If the package name changes, this client has to change with it: see [package-name.md](package-name.md).
3. Enter your SHA-1 certificate fingerprint. For the debug key on this machine:

   ```bash
   keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey -storepass android -keypass android | grep SHA1
   ```
4. Save. It can take a few minutes before the client works.

## 3b. Optional: Google sign-in in the browser (phones without Google Play services)

The steps above are enough on phones with Google Play services. To let Google sign-in also work without them
(GrapheneOS without sandboxed Play, other de-Googled Android), the app can sign in on Google's page in the browser
instead, using the same Android client:

1. In the console, open the Android client from step 3, expand **Advanced settings**, tick
   **Enable custom URI scheme** and save. Without this Google refuses the browser sign-in.
2. Copy the client's **Client ID** (it ends in `.apps.googleusercontent.com`) into `local.properties`, which is
   never committed:

   ```properties
   google.clientId=1234567890-abcdefg.apps.googleusercontent.com
   ```
3. Rebuild. **Add account** then shows **Google (in your browser)**, and on a phone without Play services the
   **Google** row uses the browser by itself.

The client ID is an identifier, not a secret. With this route the app keeps the sign-in (a refresh token) itself,
encrypted on the phone, instead of Google Play services keeping it. It asks for the same two permissions (mail, and
the out-of-office setting) once, at sign-in.

## 4. Try it
Install the debug build, tap **Add account → Continue with Google**, pick a test user and approve access. The inbox should fill within a minute.

The device or emulator needs Google Play services and a Google account. On an emulator, use a system image labelled "Google APIs" or "Google Play".

## Troubleshooting

| Message in the app | Cause |
|---|---|
| "Google sign-in isn't set up for this build" | No Android OAuth client matches this package name + SHA-1 (`DEVELOPER_ERROR` or `UNREGISTERED_ON_API_CONSOLE` in the Details line). Check that the Clients page lists an Android client in the right project, check both values, and wait a few minutes after creating it. |
| "Google refused access to Gmail" | The Gmail API isn't enabled, or the account isn't a test user (HTTP 403). |
| Banner: "Sign in again to keep syncing" | Access was revoked or the scopes changed (accounts added before Phase 2 had read-only access and are asked once). Tap **Sign in**. |

## Before public release
The Gmail scopes are **restricted**. Publishing to everyone requires Google's OAuth verification and a yearly third-party security assessment (CASA). See PLAN.md → "Problems to plan for early".
