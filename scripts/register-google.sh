#!/bin/bash
# Registers this app with Google so "Add account → Google" works, as far as Google lets a script do it.
#
#   scripts/register-google.sh <project-id> [--package NAME] [--sha1 AA:BB:..] [--app-name NAME] [--dry-run]
#
# What it does, in order:
#   1. Signs you in to Google Cloud in a browser, if you aren't already (your password never passes through here).
#   2. Creates the Cloud project <project-id>, or reuses it if it exists.
#   3. Enables the Gmail API and the Firebase APIs.
#   4. Adds Firebase to the project and registers the Android app (package name + signing SHA-1) with it.
#   5. Turns on Google sign-in through the Firebase CLI. Google then creates the consent screen and, for a
#      registered Android app, its sign-in client. This is the only route Google offers that needs no clicking;
#      it is recent and thinly documented, so step 6 checks the result instead of trusting it.
#   6. Checks whether an Android sign-in client now exists for this package and certificate, and prints what
#      (if anything) is left to do by hand, with direct links.
#
# Safe to run again: every step looks before it creates.
# Needs: gcloud, jq, curl, keytool (comes with Android Studio's JDK), and npx (Node.js) for step 5.
# See docs/gmail-setup.md.

set -euo pipefail

PACKAGE="com.example.mail.debug"
APP_NAME="Mail dev"
SHA1=""
DRY_RUN=0
PROJECT=""
GMAIL_SCOPE="https://www.googleapis.com/auth/gmail.modify"
FIREBASE="https://firebase.googleapis.com/v1beta1"

usage() { sed -n '2,20p' "$0" | sed 's/^# \{0,1\}//'; exit "${1:-0}"; }

while [ $# -gt 0 ]; do
    case "$1" in
        --package) PACKAGE="$2"; shift 2 ;;
        --sha1) SHA1="$2"; shift 2 ;;
        --app-name) APP_NAME="$2"; shift 2 ;;
        --dry-run) DRY_RUN=1; shift ;;
        -h|--help) usage 0 ;;
        -*) echo "Unknown option: $1" >&2; usage 1 ;;
        *) PROJECT="$1"; shift ;;
    esac
done
[ -n "$PROJECT" ] || { echo "Give a project ID, e.g. scripts/register-google.sh my-mail-dev-12345" >&2; exit 1; }

say() { printf '\n\033[1m%s\033[0m\n' "$*"; }
note() { printf '  %s\n' "$*"; }
die() { printf '\nStopped: %s\n' "$*" >&2; exit 1; }
# Runs a command that changes something at Google, or only prints it with --dry-run.
run() {
    if [ "$DRY_RUN" = 1 ]; then note "would run: $*"; else "$@"; fi
}

for tool in gcloud jq curl; do
    command -v "$tool" >/dev/null || die "$tool is not installed."
done

# ---- The signing certificate -------------------------------------------------------------------------------------
if [ -z "$SHA1" ]; then
    KEYTOOL="$(command -v keytool || true)"
    [ -n "$KEYTOOL" ] || KEYTOOL="/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin/keytool"
    [ -x "$KEYTOOL" ] || die "keytool not found; pass the fingerprint with --sha1."
    [ -f "$HOME/.android/debug.keystore" ] || die "No debug keystore at ~/.android/debug.keystore; build the app once, or pass --sha1."
    SHA1="$("$KEYTOOL" -list -v -keystore "$HOME/.android/debug.keystore" -alias androiddebugkey \
        -storepass android -keypass android 2>/dev/null | sed -n 's/^[[:space:]]*SHA1: //p' | head -1)"
    [ -n "$SHA1" ] || die "Couldn't read the SHA-1 from the debug keystore; pass it with --sha1."
fi
SHA1_HEX="$(printf '%s' "$SHA1" | tr -d ': ' | tr 'A-F' 'a-f')"
[ "${#SHA1_HEX}" = 40 ] || die "'$SHA1' is not a SHA-1 fingerprint (40 hex digits)."

say "Registering $PACKAGE"
note "project:     $PROJECT"
note "certificate: $SHA1"
[ "$DRY_RUN" = 1 ] && note "(dry run: nothing at Google will be changed)"

# ---- 1. Sign in --------------------------------------------------------------------------------------------------
say "1. Google sign-in"
ACCOUNT="$(gcloud config get-value account 2>/dev/null || true)"
if [ -z "$ACCOUNT" ] || [ "$ACCOUNT" = "(unset)" ]; then
    if [ "$DRY_RUN" = 1 ]; then
        note "would run: gcloud auth login   (opens a browser)"
        ACCOUNT="you@example.com"
    else
        gcloud auth login
        ACCOUNT="$(gcloud config get-value account 2>/dev/null)"
    fi
fi
# An account can be set while its session has expired; then every later command would stop to ask for a password.
if [ "$DRY_RUN" = 0 ] && ! gcloud auth print-access-token >/dev/null 2>&1 </dev/null; then
    note "your Google Cloud session has expired; signing in again in the browser"
    gcloud auth login
fi
note "signed in"

token() { gcloud auth print-access-token; }
# api METHOD URL [JSON-BODY]: prints the response body; fails with Google's message on an HTTP error.
api() {
    local method="$1" url="$2" body="${3:-}" out code
    out="$(mktemp)"
    if [ -n "$body" ]; then
        code="$(curl -sS -o "$out" -w '%{http_code}' -X "$method" "$url" -H "Authorization: Bearer $(token)" \
            -H "x-goog-user-project: $PROJECT" -H 'Content-Type: application/json' -d "$body")"
    else
        code="$(curl -sS -o "$out" -w '%{http_code}' -X "$method" "$url" -H "Authorization: Bearer $(token)" \
            -H "x-goog-user-project: $PROJECT")"
    fi
    if [ "$code" -ge 400 ]; then
        echo "HTTP $code from $url: $(jq -r '.error.message // .' "$out" 2>/dev/null || cat "$out")" >&2
        rm -f "$out"
        return 1
    fi
    cat "$out"; rm -f "$out"
}
# A project made a moment ago refuses its own owner for a few minutes (403) until Google has spread the
# permissions, and Firebase allows very few "add Firebase" requests a minute (429). Retries api through both,
# for up to about six minutes.
api_patiently() {
    local i reply told=0
    for i in $(seq 1 8); do
        if reply="$(api "$@" 2>"$ERR")"; then
            printf '%s' "$reply"
            return 0
        fi
        # Only the two answers that pass with time; a plain "does not have permission" never does.
        grep -Eq '^HTTP 429|^HTTP 403.*serviceusage' "$ERR" || break
        if [ "$told" = 0 ]; then
            note "Google isn't ready for this on a new project yet; retrying every 45 seconds (up to 6 minutes)" >&2
            told=1
        fi
        sleep 45
    done
    cat "$ERR" >&2
    return 1
}
ERR="$(mktemp)"

# Waits for one of Firebase's long-running operations and prints its result.
wait_for() {
    local name="$1" reply i
    for i in $(seq 1 60); do
        reply="$(api GET "$FIREBASE/$name")"
        if [ "$(printf '%s' "$reply" | jq -r '.done // false')" = "true" ]; then
            if [ "$(printf '%s' "$reply" | jq -r 'has("error")')" = "true" ]; then
                echo "operation failed: $(printf '%s' "$reply" | jq -r '.error.message')" >&2
                return 1
            fi
            printf '%s' "$reply" | jq '.response'
            return 0
        fi
        sleep 3
    done
    echo "timed out waiting for $name" >&2
    return 1
}

# ---- 2. Project --------------------------------------------------------------------------------------------------
say "2. Cloud project"
if gcloud projects describe "$PROJECT" >/dev/null 2>&1; then
    note "exists"
else
    # Project names allow only letters, digits, spaces, hyphens, apostrophes and exclamation marks.
    run gcloud projects create "$PROJECT" --name "$(printf '%s' "$APP_NAME" | tr -cd "A-Za-z0-9 '!-" | cut -c1-30)"
fi

# ---- 3. APIs -----------------------------------------------------------------------------------------------------
say "3. Gmail and Firebase APIs"
run gcloud services enable gmail.googleapis.com firebase.googleapis.com identitytoolkit.googleapis.com \
    --project "$PROJECT"

if [ "$DRY_RUN" = 1 ]; then
    say "4–6. Firebase app, Google sign-in, check"
    note "would add Firebase to the project, register $PACKAGE with the SHA-1 above,"
    note "run 'firebase deploy --only auth' to turn on Google sign-in, then check for the Android client."
    exit 0
fi

# ---- 4. Firebase project and Android app -------------------------------------------------------------------------
say "4. Firebase and the Android app"
if api GET "$FIREBASE/projects/$PROJECT" >/dev/null 2>&1; then
    note "Firebase already added"
else
    if ! added="$(api_patiently POST "$FIREBASE/projects/$PROJECT:addFirebase" '{}')"; then
        note "Google won't add Firebase for this account. Almost always this means the account has never used"
        note "Firebase and must accept its terms once: open https://console.firebase.google.com , accept, and"
        note "run this script again. On Google Workspace, an admin may also need to turn Firebase on:"
        note "admin.google.com → Apps → Additional Google services → Firebase."
        note "Or skip Firebase and create the Android client by hand (about two minutes):"
        note "  https://console.cloud.google.com/auth/clients/create?project=$PROJECT"
        note "  Application type: Android    Package name: $PACKAGE    SHA-1: $SHA1"
        exit 1
    fi
    op="$(printf '%s' "$added" | jq -r '.name')"
    wait_for "$op" >/dev/null
    note "Firebase added"
fi

APP_ID="$(api GET "$FIREBASE/projects/$PROJECT/androidApps?pageSize=100" \
    | jq -r --arg p "$PACKAGE" '.apps // [] | map(select(.packageName == $p)) | .[0].appId // empty')"
if [ -z "$APP_ID" ]; then
    body="$(jq -n --arg p "$PACKAGE" --arg n "$APP_NAME" '{packageName: $p, displayName: $n}')"
    op="$(api POST "$FIREBASE/projects/$PROJECT/androidApps" "$body" | jq -r '.name')"
    APP_ID="$(wait_for "$op" | jq -r '.appId')"
    note "Android app registered"
else
    note "Android app already registered"
fi

HAVE_SHA="$(api GET "$FIREBASE/projects/$PROJECT/androidApps/$APP_ID/sha" \
    | jq -r --arg h "$SHA1_HEX" '.certificates // [] | map(select((.shaHash | ascii_downcase) == $h)) | length')"
if [ "$HAVE_SHA" = "0" ]; then
    body="$(jq -n --arg h "$SHA1_HEX" '{shaHash: $h, certType: "SHA_1"}')"
    api POST "$FIREBASE/projects/$PROJECT/androidApps/$APP_ID/sha" "$body" >/dev/null
    note "certificate added"
else
    note "certificate already added"
fi

# ---- 5. Google sign-in (consent screen and clients) --------------------------------------------------------------
say "5. Google sign-in"
STEP5="skipped"
if command -v npx >/dev/null; then
    WORK="$(mktemp -d)"
    jq -n --arg n "$APP_NAME" --arg e "$ACCOUNT" \
        '{auth: {providers: {googleSignIn: {oAuthBrandDisplayName: $n, supportEmail: $e}}}}' > "$WORK/firebase.json"
    note "running the Firebase CLI (it asks you to sign in once, in a browser, if it hasn't before)"
    if (cd "$WORK" && npx -y firebase-tools@latest login && npx -y firebase-tools@latest deploy --only auth --project "$PROJECT"); then
        STEP5="done"
    else
        STEP5="failed"
        note "the Firebase CLI could not turn on Google sign-in (see its message above)"
    fi
    rm -rf "$WORK"
else
    note "npx (Node.js) is not installed, so this step was skipped"
fi

# ---- 6. Check ----------------------------------------------------------------------------------------------------
say "6. Checking for the Android sign-in client"
sleep 5
CLIENT="$(api GET "$FIREBASE/projects/$PROJECT/androidApps/$APP_ID/config" | jq -r '.configFileContents' | base64 -d \
    | jq -r --arg p "$PACKAGE" --arg h "$SHA1_HEX" '
        [.client[]? | select(.client_info.android_client_info.package_name == $p) | .oauth_client[]?
         | select(.client_type == 1 and ((.android_info.certificate_hash // "") | ascii_downcase) == $h) | .client_id]
        | .[0] // empty')"

CONSOLE="https://console.cloud.google.com/auth"
if [ -n "$CLIENT" ]; then
    say "Done: Google created the Android sign-in client."
    note "$CLIENT"
    note "Wait a few minutes, then try Add account → Google in the app."
else
    say "Not finished: no Android sign-in client exists yet (step 5: $STEP5)."
    note "Create it by hand (about two minutes):"
    note "  $CONSOLE/clients/create?project=$PROJECT"
    note "  Application type: Android    Package name: $PACKAGE    SHA-1: $SHA1"
    note "If the page asks you to set up the consent screen first, do that here:"
    note "  $CONSOLE/branding?project=$PROJECT"
fi

say "Two settings no script can reach"
note "Who may sign in: $CONSOLE/audience?project=$PROJECT"
note "  'Internal' (Google Workspace only) lets everyone in your organisation in, with no list to keep."
note "  'External' in Testing: add each address under Test users (up to 100)."
note "Permission shown to users: $CONSOLE/scopes?project=$PROJECT"
note "  Add $GMAIL_SCOPE (needed for Google's review before a public release; sign-in for"
note "  test users works without listing it)."
