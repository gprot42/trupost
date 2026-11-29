# Setting up Gmail sign-in

The app signs in to Gmail on Google's page in the browser (OAuth with PKCE), without Google Play services. Google
recognises the app by its **package name** and **signing certificate SHA-1**, through an Android OAuth client
registered in Google Cloud, so each signing key (each developer machine's debug key, and the release key) needs one.
Gmail with an app password needs none of this.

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
2. Give it a name you will recognise, such as `Trupost release` (only a label), and enter the package name:
   `io.github.gprot42.trupost` for release builds, or `io.github.gprot42.trupost.debug` for debug builds (they add
   `.debug`). Each needs its own client. If the package name changes, the client has to change with it: see
   [package-name.md](package-name.md).
3. Enter the SHA-1 fingerprint of the key that signs that build. For the release key:

   ```bash
   keytool -list -v -keystore ~/trupost-upload.jks -alias upload | grep SHA1
   ```

   For the debug key on this machine:

   ```bash
   keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey -storepass android -keypass android | grep SHA1
   ```
4. Expand **Advanced settings**, tick **Enable custom URI scheme** and save. Without this Google refuses the browser
   sign-in. It can take a few minutes before the client works.
5. Copy the client's **Client ID** (it ends in `.apps.googleusercontent.com`) into `local.properties`, which is
   never committed, or pass it to the build as `-Ptrupost.google.clientId=…`:

   ```properties
   google.clientId=1234567890-abcdefg.apps.googleusercontent.com
   ```

The client ID is an identifier, not a secret. The app keeps the sign-in (a refresh token) itself, encrypted on the
phone. It asks for both permissions (mail, and the out-of-office setting) once, at sign-in.

## 4. Try it
Build and install, tap **Add account → Google**, sign in on Google's page with a test user and approve access. The
inbox should fill within a minute. Any phone or emulator with a browser works; no Google Play services needed.

## 5. Move the app out of "Testing" (or Gmail asks you to sign in every week)

Every Google Cloud project's sign-in setup has a **publishing status**, shown on the **Audience** page:

| Status | Who can sign in | How long a sign-in lasts |
|---|---|---|
| **Testing** (where new projects start) | Only the Gmail addresses listed under **Test users** (up to 100) | **7 days.** Google ends the app's access to Gmail after a week, and Trupost shows "Sign in again to keep syncing". |
| **In production**, not verified | Anyone, after a warning screen; at most 100 people in total until Google verifies the app | Until you sign out or remove the app's access in your Google account |
| **In production**, verified | Anyone, with no warning | As above |

For your own use (and family or a small team), **In production without verification** is right: sign-ins stop
expiring, and the warning screen is a one-time click per account. Projects whose audience is **Internal** (a Google
Workspace organisation, for its own members) have no publishing status and no weekly expiry: nothing to do.

### How to publish

1. Open <https://console.cloud.google.com/auth/audience>, signed in with the Google account that owns the project.
2. Check the project picker at the top shows your Trupost project. Its number is the start of your Client ID
   (a Client ID `123456789012-abc….apps.googleusercontent.com` belongs to project number 123456789012).
3. Under **Publishing status** it says **Testing**. Click **Publish app**.
4. Google explains that the app will be available to any Google account and may need verification. Click
   **Confirm** (shown as **Push to production** on some consoles).
5. The status now reads **In production** and the user type **External**. A note that the app "needs verification"
   is expected; it doesn't stop it working.
6. **In the app, sign in to Gmail once more** (the account's banner, or Settings → the account → Sign in again).
   Sign-ins made while the project was in Testing still expire after 7 days; new ones don't.

At sign-in Google now shows **"Google hasn't verified this app"**. Tap **Advanced**, then **Go to Trupost
(unsafe)**, then allow access. "Unsafe" here means only that Google hasn't reviewed the app; the permissions asked
for are the same as before (read, label, archive and send mail; the out-of-office setting).

While you're in the console, the name people see at sign-in is set under **Branding → App name**.

To undo: **Audience → Back to testing**.

## Troubleshooting

| Message in the app | Cause |
|---|---|
| "Google sign-in isn't set up for this build" | No Android OAuth client matches this package name + SHA-1 (`DEVELOPER_ERROR` or `UNREGISTERED_ON_API_CONSOLE` in the Details line). Check that the Clients page lists an Android client in the right project, check both values, and wait a few minutes after creating it. |
| "Google refused access to Gmail" | The Gmail API isn't enabled, or the account isn't a test user (HTTP 403). |
| Banner: "Sign in again to keep syncing", about a week after signing in | The project is still in **Testing** (step 5). Publish it, then sign in once more. |
| Banner: "Sign in again to keep syncing", at other times | Access was removed in your Google account, or the password changed. Tap **Sign in**. |
| "Access blocked: … request is invalid" (Error 400: invalid_request) | The Android client doesn't have **Enable custom URI scheme** ticked, or the app is using another client's ID (step 3). |

## Before public release
The Gmail scopes are **restricted**. Removing the 100-user limit and the warning screen requires Google's OAuth
verification and a yearly third-party security assessment (CASA); see [release-checklist.md](release-checklist.md).
