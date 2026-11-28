# The package name, and how to change it

The package name (Android calls it the application ID) is the app's permanent identity: `io.github.gprot42.trupost`.
Debug builds add `.debug`, so they install beside a release build: `io.github.gprot42.trupost.debug`.

It is not the name people see. That is "Trupost", the `app_name` text in `app/src/main/res/values*/strings.xml`.

**It can never change after the first upload to Google Play.** Until then it can, with the script below. The
`io.github.<user>.<app>` form needs no domain. If you buy a domain for the app, the convention is the domain
backwards, such as `org.example.trupost`; change to it before the first upload.

## Changing it

```
git status                                   # must be clean
scripts/rename-package.sh io.github.gprot42.trupost org.example.trupost --dry-run
scripts/rename-package.sh io.github.gprot42.trupost org.example.trupost
./gradlew clean :app:assembleDebug
git diff --stat                              # review, then commit
```

The script changes the application ID, every module's namespace, the Kotlin packages and their folders, the
saved database schemas, the baseline profile, `scripts/register-google.sh` and the docs. To undo it before
committing: `git reset --hard && git clean -fd`.

## After changing the package name

Android treats a new package name as a different app, and Google and Microsoft sign-in are registered against
the name. So three things follow.

### 1. The phone has two apps

The new build installs beside the old one and starts empty. Before removing the old app:

- **Encryption keys:** in the old app, Settings → Encryption (OpenPGP) → Back up my secret key, for each
  account that has one.
  The keys exist only on the phone; uninstalling without a backup loses them, and mail encrypted to them
  can never be read again. Do the same for an S/MIME certificate if you no longer have its .p12 file.
- Add your accounts in the new app and restore the keys from the backup files.
- Then uninstall the old one: `adb uninstall <old.package>.debug`, or from the launcher.

Mail itself is on your provider's servers and comes back when the account is added.

### 2. Google sign-in: relabel the Android client

In the Google Cloud console, open your project, then **Google Auth Platform → Clients**
(`https://console.cloud.google.com/auth/clients?project=<project-id>`).

1. Click the Android client (the one you named `Android-Email`).
2. Change **Package name** to the new name with `.debug` on the end for debug builds, for example
   `io.github.gprot42.trupost.debug`. Leave the SHA-1 as it is: the signing key has not changed.
3. Save, and wait a few minutes.

If the console won't let you edit the package name, create a second client instead: **Create client →
Android**, the new package name and the same SHA-1. `scripts/register-google.sh <project-id>` prints both
values. A new client has a new client ID: if you use sign-in in the browser, put it in `local.properties` as
`google.clientId=...`, tick **Enable custom URI scheme** on the new client and rebuild. Then delete the old client.

The name on the consent screen ("Trupost dev" or whatever you typed) is separate: **Google Auth Platform →
Branding → App name**.

A release build is signed with a different key and has no `.debug`, so it needs its own client either way.

Until this is done, Add account → Google fails with "Google sign-in isn't set up for this build". Gmail with
an app password is not affected.

### 3. Microsoft sign-in: change the redirect address

Only if you registered the app with Microsoft ([microsoft-setup.md](microsoft-setup.md)). In the Entra admin
centre: **App registrations → your app → Authentication**, and under **Mobile and desktop applications** replace
the redirect URI with `<new.package>.debug://oauth2redirect` (and `<new.package>://oauth2redirect` for release).

### 4. Nothing else

Yahoo, AOL, iCloud and other IMAP accounts use only an address and an app password, so they don't care.
