#!/bin/bash
# Registers this app with Google so "Add account → Google" works, as far as Google lets a script do it.
#
#   scripts/register-google.sh <project-id> [--package NAME] [--sha1 AA:BB:..] [--app-name NAME] [--dry-run]
#
# What it does, in order:
#   1. Signs you in to Google Cloud in a browser, if you aren't already (your password never passes through here).
#   2. Creates the Cloud project <project-id>, or reuses it if it exists.
#   3. Enables the Gmail API.
#   4. Prints the two things Google only lets you do by hand in the Cloud console (the consent screen and the
#      Android sign-in client), with direct links and the exact values to paste.
#
# Google has no public API for step 4: its old one was shut down in March 2026. Nothing here uses Firebase or
# anything that costs money; the project needs no billing account.
#
# Safe to run again: every step looks before it creates.
# Needs: gcloud, and keytool (comes with Android Studio's JDK) unless you pass --sha1.
# See docs/gmail-setup.md.

set -euo pipefail

PACKAGE="io.github.gprot42.trupost.debug"
APP_NAME="Trupost dev"
SHA1=""
DRY_RUN=0
PROJECT=""
GMAIL_SCOPE="https://www.googleapis.com/auth/gmail.modify"

usage() { sed -n '2,18p' "$0" | sed 's/^# \{0,1\}//'; exit "${1:-0}"; }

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

for tool in gcloud; do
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

# ---- 2. Project --------------------------------------------------------------------------------------------------
say "2. Cloud project"
if gcloud projects describe "$PROJECT" >/dev/null 2>&1; then
    note "exists"
else
    # Project names allow only letters, digits, spaces, hyphens, apostrophes and exclamation marks.
    run gcloud projects create "$PROJECT" --name "$(printf '%s' "$APP_NAME" | tr -cd "A-Za-z0-9 '!-" | cut -c1-30)"
fi

# ---- 3. API -----------------------------------------------------------------------------------------------------
say "3. Gmail API"
run gcloud services enable gmail.googleapis.com --project "$PROJECT"

# ---- 4. What is left ---------------------------------------------------------------------------------------------
CONSOLE="https://console.cloud.google.com/auth"
say "4. Two steps to do by hand (about five minutes)"
note "Sign in to the console as the same Google account, and check the project name at the top."
note ""
note "a) Consent screen: $CONSOLE/overview?project=$PROJECT"
note "   Click 'Get started'. App name: $APP_NAME. Support and contact email: yours."
note "   Audience: 'Internal' if you use Google Workspace (everyone in your organisation may sign in),"
note "   otherwise 'External', then add each address under Audience → Test users (up to 100)."
note "   Finish with the 'Create' button, or nothing is saved."
note ""
note "b) Android client: $CONSOLE/clients/create?project=$PROJECT"
note "   Application type: Android   (a fixed choice in Google's list)"
note "   Name:             Android-Email   (your own label; any name works)"
note "   Package name:     $PACKAGE"
note "   SHA-1:            $SHA1"
note ""
note "Then wait a few minutes and try Add account → Google in the app."
note "Before a public release, also list $GMAIL_SCOPE under Data Access;"
note "sign-in for your own organisation or test users works without it."
