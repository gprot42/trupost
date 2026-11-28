#!/bin/bash
# Changes the app's package name everywhere: the application ID, every module's namespace, the Kotlin packages
# and their folders, the saved database schemas, the baseline profile, the scripts and the docs.
#
#   scripts/rename-package.sh <old.package> <new.package> [--dry-run]
#   scripts/rename-package.sh io.github.gprot42.trupost org.example.trupost
#
# Run it from a clean git checkout, so `git diff` shows exactly what it did and `git checkout . && git clean -fd`
# undoes it. Afterwards: build, then follow "After changing the package name" in docs/package-name.md, because
# Google and Microsoft sign-in are registered against the package name.
#
# The application ID can never change after the first upload to Google Play.

set -euo pipefail

usage() { sed -n '2,12p' "$0" | sed 's/^# \{0,1\}//'; exit "${1:-0}"; }
[ $# -ge 2 ] || usage 1
OLD="$1"; NEW="$2"; DRY_RUN=0
[ "${3:-}" = "--dry-run" ] && DRY_RUN=1

valid='^[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*)+$'
[[ "$OLD" =~ $valid ]] || { echo "'$OLD' is not a package name." >&2; exit 1; }
[[ "$NEW" =~ $valid ]] || { echo "'$NEW' is not a package name: use lowercase words joined by dots, each starting with a letter." >&2; exit 1; }
[ "$OLD" != "$NEW" ] || { echo "The two names are the same." >&2; exit 1; }

cd "$(git rev-parse --show-toplevel)"
if [ "$DRY_RUN" = 0 ] && [ -n "$(git status --porcelain)" ]; then
    echo "Commit or stash your changes first, so this rename can be reviewed and undone on its own." >&2
    exit 1
fi

OLD_PATH="$(printf "%s" "$OLD" | tr . /)"; NEW_PATH="$(printf "%s" "$NEW" | tr . /)"
SELF="scripts/rename-package.sh"

# ---- 1. File contents: the dotted form (code, manifests, docs) and the slashed form (baseline profiles) ----------
FILES="$(git grep -lI -e "$OLD" -e "$OLD_PATH" -- . ":!$SELF" || true)"
COUNT="$(printf '%s\n' "$FILES" | grep -c . || true)"
echo "1. Text: $COUNT files mention $OLD"
if [ "$DRY_RUN" = 0 ] && [ -n "$FILES" ]; then
    printf '%s\n' "$FILES" | while IFS= read -r file; do
        OLD="$OLD" NEW="$NEW" OLD_PATH="$OLD_PATH" NEW_PATH="$NEW_PATH" perl -pi -e \
            's/\Q$ENV{OLD}\E(?![a-z0-9_])/$ENV{NEW}/g; s/\Q$ENV{OLD_PATH}\E(?![a-z0-9_])/$ENV{NEW_PATH}/g' "$file"
    done
fi

# ---- 2. Source folders: src/main/kotlin/<old/path> and the like ---------------------------------------------------
DIRS="$(git ls-files | grep "/$OLD_PATH/" | sed "s|/$OLD_PATH/.*|/$OLD_PATH|" | sort -u || true)"
echo "2. Folders: $(printf '%s\n' "$DIRS" | grep -c . || true) source folders to move"
if [ "$DRY_RUN" = 0 ] && [ -n "$DIRS" ]; then
    printf '%s\n' "$DIRS" | while IFS= read -r dir; do
        base="${dir%/$OLD_PATH}"
        mkdir -p "$base/__moving"
        git mv "$dir" "$base/__moving/pkg"          # out of the way first: the new path may sit inside the old
        mkdir -p "$(dirname "$base/$NEW_PATH")"
        git mv "$base/__moving/pkg" "$base/$NEW_PATH"
        rmdir "$base/__moving"
        # Remove the old parent folders that are now empty (com/example, com).
        parent="$(dirname "$dir")"
        while [ "$parent" != "$base" ] && rmdir "$parent" 2>/dev/null; do parent="$(dirname "$parent")"; done
    done
fi

# ---- 3. Files and folders named after a class, such as Room's schemas/<package>.MailDatabase/ --------------------
NAMED="$(git ls-files | grep -F "$OLD." | sed -E "s|(.*/[^/]*$(printf '%s' "$OLD" | sed 's/\./\\./g')\.[^/]*).*|\1|" | sort -u || true)"
echo "3. Names: $(printf '%s\n' "$NAMED" | grep -c . || true) files or folders named after a class"
if [ "$DRY_RUN" = 0 ] && [ -n "$NAMED" ]; then
    printf '%s\n' "$NAMED" | while IFS= read -r path; do
        name="$(basename "$path")"
        git mv "$path" "$(dirname "$path")/${name/$OLD/$NEW}"
    done
fi

if [ "$DRY_RUN" = 1 ]; then
    echo "Dry run: nothing was changed."
    exit 0
fi

LEFT="$(git grep -lI -e "$OLD" -e "$OLD_PATH" -- . ":!$SELF" || true)"
[ -z "$LEFT" ] || { echo "Still mentioning $OLD:"; printf '  %s\n' $LEFT; }

echo
echo "Done. Next:"
echo "  ./gradlew clean :app:assembleDebug        (old build output refers to the old name)"
echo "  then the sign-in steps in docs/package-name.md"
