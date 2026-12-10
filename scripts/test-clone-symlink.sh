#!/usr/bin/env bash
# scripted check: a root LICENSE symlink to a file outside the sparse set must still resolve after scripts/clone.sh
# uses a local file:// repo, no network
# usage: scripts/test-clone-symlink.sh
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

# a repo owner/lib with LICENSE -> docs/legal/LICENSE.txt and one source file
src="$work/base/owner/lib.git"
mkdir -p "$src" "$work/seed/docs/legal"
git init -q "$work/seed"
printf 'Apache License\nVersion 2.0, January 2004\n' > "$work/seed/docs/legal/LICENSE.txt"
ln -s docs/legal/LICENSE.txt "$work/seed/LICENSE"
printf 'class Lib {}\n' > "$work/seed/Lib.java"
git -C "$work/seed" add -A
git -C "$work/seed" -c user.name=t -c user.email=t@example.com commit -q -m seed
git clone -q --bare "$work/seed" "$src"
git -C "$src" config uploadpack.allowFilter true
git -C "$src" config uploadpack.allowAnySHA1InWant true

printf 'owner/lib\n' > "$work/repos.txt"
URSA_GIT_BASE="file://$work/base" bash "$root/scripts/clone.sh" -j 1 -f "$work/repos.txt" -o "$work/raw" > /dev/null

dest="$work/raw/owner/lib"
[ -f "$dest/Lib.java" ] || { echo "FAIL: source file missing"; exit 1; }
[ -f "$dest/LICENSE" ] || { echo "FAIL: LICENSE symlink dangles"; exit 1; }
grep -q "Apache License" "$dest/LICENSE" || { echo "FAIL: LICENSE has the wrong text"; exit 1; }
echo "ok: LICENSE symlink resolves after a source-only clone"
