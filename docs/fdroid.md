# Publishing on F-Droid

F-Droid builds apps from their source code on its own servers, signs them, and only accepts apps whose code is
all open source. This page says what is ready in this repository and what someone with the accounts has to do.

## What is ready

- **One open-source build.** The app has a single build, the same one on F-Droid, Google Play and GitHub:
  `./gradlew :app:assembleRelease`. It contains no closed-source code. Gmail signs in through the browser or with
  an app password.
- **Checked.** The build's dependency tree contains no Play services, ML Kit, Firebase or Google data
  transport, and a search of the built APK finds none of their code.
- **Builds without private files.** A fresh copy of tag `v0.2.8`, with no `local.properties` or signing key,
  builds an unsigned release APK (14.2 MB) with no OAuth client ID in it, as F-Droid will.
- **Reproducible.** Two clean copies of the repository in different folders produced byte-identical unsigned
  APKs. That was on one Mac with one JDK; F-Droid's Linux build server is the real test.
- **Checked for private data before going public** (29 Nov 2026): every commit's author is
  `gprot42 <gprot42@example.com>`; no keystores, `local.properties`, `keystore.properties` or databases were ever
  committed; a search of the whole history for API keys, tokens, private keys, personal names, addresses and
  machine paths found only test fixtures and help text; screenshots show only the test mailbox. The release APK
  carries the Google client ID (not a secret, and absent from F-Droid's build) and the commit it was built from.
- **No hidden dependency list.** `dependenciesInfo.includeInApk = false`, so the APK carries no dependency
  block encrypted for Google, which F-Droid can't check.
- **Store listing** in [`fastlane/metadata/android`](../fastlane/metadata/android): English, Spanish, Portuguese
  and German, with icon, screenshots (test data only) and changelogs for version codes 200 to 208. F-Droid reads it
  from the tagged commit.
- **Recipe**: [`fdroid/io.github.gprot42.trupost.yml`](fdroid/io.github.gprot42.trupost.yml), a draft for the
  fdroiddata repository.
- **Update checks.** The second line of [`version.md`](../version.md) gives the version code in a form F-Droid's
  update checker can read. The build stops with an error if it doesn't match the version name.

## What you need to do

1. **Make the repository public.** F-Droid only builds from public source. It is private now.
2. **Sign-in IDs: left out (decided).** The F-Droid build has no OAuth client IDs, so no Google browser sign-in and
   no Outlook. Gmail works with an app password, and so does every IMAP, POP3, JMAP and Exchange account. The
   project's Google sign-in is set to its own organisation only (Internal), so it couldn't serve F-Droid users
   anyway. The listing says so.
   - The IDs aren't secrets: installed apps can't keep secrets, and anyone can read them from the APK.
   - To include them, uncomment `gradleprops` in the recipe and fill in `trupost.google.clientId` and
     `trupost.microsoft.clientId`.
   - Gmail's unverified-app limits apply to F-Droid users too ([release-checklist.md](release-checklist.md)).
   - If you leave them out, change "Gmail, Outlook" in the listing to say how those accounts connect.
3. **Tag the release.** The recipe builds the tag it names (now `v0.2.8`; 0.2.7 was the first with the up-to-date listing). F-Droid reads the listing and changelogs
   from that tag, so a listing change only reaches F-Droid with the next tagged release.
4. **Submit:**
   - Fork <https://gitlab.com/fdroid/fdroiddata> and copy the recipe to `metadata/io.github.gprot42.trupost.yml`.
   - Check it with `fdroid readmeta`, `fdroid lint io.github.gprot42.trupost` and
     `fdroid build -v -l io.github.gprot42.trupost`.
   - Open a merge request. Reviewers may ask questions; answer them on the merge request.

   Without the tools installed, you can open a "Request for packaging" issue at
   <https://gitlab.com/fdroid/rfp> instead. It is slower.
5. **Optional: publish under your own signature.** By default F-Droid signs the app with its own key, so the
   Copies signed by F-Droid and by you can't update each other. Since the build is reproducible, F-Droid can ship your
   signed APK instead:
   - create the release key ([release-checklist.md](release-checklist.md));
   - attach your signed `app-release.apk` to each GitHub release;
   - add `Binaries:` and `AllowedAPKSigningKeys:` to the recipe.

## Things reviewers may raise

- **The AI assistant** sends text to xAI, Google or OpenRouter, with the user's own key, when they tap an AI
  action. It is off by default. F-Droid may want the `NonFreeNet` anti-feature for it. Accept that, or argue
  that it is optional and user-configured.
- **Gmail and Outlook** are non-free services, but email apps that connect to them (K-9, FairEmail) carry no
  anti-feature for it.

## Each release

1. Raise both lines of `version.md`.
2. Add `fastlane/metadata/android/<language>/changelogs/<code>.txt`.
3. Tag `v<version>`.

F-Droid picks up the new tag on its own (`AutoUpdateMode: Version`).
