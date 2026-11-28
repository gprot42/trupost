# Publishing on F-Droid

F-Droid builds apps from their source code on its own servers, signs them, and only accepts apps whose code is
all open source. This page says what is ready in this repository and what someone with the accounts has to do.

## What is ready

- **An open-source build.** The app has two builds ("flavours"):
  - **play** can use Google Play services for one-tap Gmail sign-in and ML Kit for suggested replies. Both are
    closed source, and both live in [`proprietary/google`](../proprietary/google).
  - **fdroid** leaves them out: `./gradlew :app:assembleFdroidRelease`. Gmail signs in through the browser or with
    an app password. Suggested replies are hidden, since they need ML Kit.

  The rest of the app is identical. The recipe also deletes `proprietary/`, which removes every mention of those
  libraries from the build files F-Droid's scanner reads.
- **Checked.** The fdroid build's dependency tree contains no Play services, ML Kit, Firebase or Google data
  transport, and a search of the built APK finds none of their code.
- **Reproducible.** Two clean copies of the repository in different folders produced byte-identical unsigned
  APKs. That was on one Mac with one JDK; F-Droid's Linux build server is the real test.
- **No hidden dependency list.** `dependenciesInfo.includeInApk = false`, so the APK carries no dependency
  block encrypted for Google, which F-Droid can't check.
- **Store listing** in [`fastlane/metadata/android`](../fastlane/metadata/android): English, Spanish, Portuguese
  and German, with icon, screenshots (test data only) and a changelog for version code 200. F-Droid reads it
  from the tagged commit.
- **Recipe**: [`fdroid/io.github.gprot42.trupost.yml`](fdroid/io.github.gprot42.trupost.yml), a draft for the
  fdroiddata repository.
- **Update checks.** The second line of [`version.md`](../version.md) gives the version code in a form F-Droid's
  update checker can read. The build stops with an error if it doesn't match the version name.

## What you need to do

1. **Make the repository public.** F-Droid only builds from public source. It is private now.
2. **Decide about sign-in IDs.** Without OAuth client IDs, the F-Droid build has no Google browser sign-in and
   no Outlook. Gmail still works with an app password, and so does every IMAP, POP3 and JMAP account.
   - The IDs aren't secrets: installed apps can't keep secrets, and anyone can read them from the APK.
   - To include them, uncomment `gradleprops` in the recipe and fill in `trupost.google.clientId` and
     `trupost.microsoft.clientId`.
   - Gmail's unverified-app limits apply to F-Droid users too ([release-checklist.md](release-checklist.md)).
   - If you leave them out, change "Gmail, Outlook" in the listing to say how those accounts connect.
3. **Tag the release.** Commit, then `git tag v0.2.0 && git push origin v0.2.0`. The recipe builds that tag.
4. **Submit:**
   - Fork <https://gitlab.com/fdroid/fdroiddata> and copy the recipe to `metadata/io.github.gprot42.trupost.yml`.
   - Check it with `fdroid readmeta`, `fdroid lint io.github.gprot42.trupost` and
     `fdroid build -v -l io.github.gprot42.trupost`.
   - Open a merge request. Reviewers may ask questions; answer them on the merge request.

   Without the tools installed, you can open a "Request for packaging" issue at
   <https://gitlab.com/fdroid/rfp> instead. It is slower.
5. **Optional: publish under your own signature.** By default F-Droid signs the app with its own key, so the
   F-Droid and Play versions can't update each other. Since the build is reproducible, F-Droid can ship your
   signed APK instead:
   - create the release key ([release-checklist.md](release-checklist.md));
   - attach your signed `app-fdroid-release.apk` to each GitHub release;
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
