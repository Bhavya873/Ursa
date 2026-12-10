#!/usr/bin/env bash
# source-only clones of every repo of a list into <out>/<owner>/<repo>; resumable, parallel, with retries, no api or token
# a clone is shallow, blobless and sparse: it holds only *.java, *.scala and the top level licence files,
# which is everything CorpusBuilder reads (sources, and LICENSE*, LICENCE*, COPYING* for licence detection)
# usage: scripts/clone.sh [-j jobs] [-f repos-file] [-o out-dir]
# defaults: 4 jobs, eval/repos.txt, data/raw
# internal: scripts/clone.sh --one owner/repo out-dir
set -uo pipefail

# sparse checkout patterns, case insensitive for the licence names because CorpusBuilder upper cases them
patterns=('*.java' '*.scala' '/[Ll][Ii][Cc][Ee][Nn][Ss][Ee]*' '/[Ll][Ii][Cc][Ee][Nn][Cc][Ee]*' '/[Cc][Oo][Pp][Yy][Ii][Nn][Gg]*')

# a licence file that is a symlink dangles when its target is outside the sparse set, and CorpusBuilder would then
# see no licence, so the target of each such root link is added to the sparse set and checked out
add_link_targets() {
  local dest="$1" link target added
  for _ in 1 2 3; do
    added=0
    for link in "$dest"/[Ll][Ii][Cc][Ee][Nn][SsCc][Ee]* "$dest"/[Cc][Oo][Pp][Yy][Ii][Nn][Gg]*; do
      if [ -L "$link" ] && [ ! -e "$link" ]; then
        target="$(readlink "$link")"
        case "$target" in
          /* | ..*) continue ;;
        esac
        git -C "$dest" sparse-checkout add "/${target#./}" 2>/dev/null && added=1
      fi
    done
    [ "$added" -eq 1 ] || return 0
    git -C "$dest" checkout --quiet HEAD 2>/dev/null || return 1
  done
}

# makes the source-only clone of one repo into $2, fails when any git step fails
# URSA_GIT_BASE replaces https://github.com, for tests with a local repo
clone_sources() {
  local repo="$1" dest="$2"
  GIT_TERMINAL_PROMPT=0 git clone --quiet --depth 1 --filter=blob:none --no-checkout "${URSA_GIT_BASE:-https://github.com}/$repo.git" "$dest" 2>/dev/null &&
    git -C "$dest" sparse-checkout set --no-cone "${patterns[@]}" 2>/dev/null &&
    git -C "$dest" checkout --quiet HEAD 2>/dev/null &&
    add_link_targets "$dest"
}

# clones one repo, skips it when it already exists, retries three times
clone_one() {
  local repo="$1" out="$2"
  local dest="$out/$repo"
  if [ -d "$dest/.git" ]; then
    echo "skip $repo"
    return 0
  fi
  mkdir -p "$(dirname "$dest")"
  for attempt in 1 2 3; do
    rm -rf "$dest.partial"
    if clone_sources "$repo" "$dest.partial"; then
      mv "$dest.partial" "$dest"
      echo "done $repo"
      return 0
    fi
    sleep $((attempt * 3))
  done
  rm -rf "$dest.partial"
  echo "FAIL $repo"
  return 1
}

if [ "${1:-}" = "--one" ]; then
  clone_one "$2" "$3"
  exit $?
fi

root="$(cd "$(dirname "$0")/.." && pwd)"
jobs=4
file="$root/eval/repos.txt"
out="$root/data/raw"
while getopts "j:f:o:" opt; do
  case "$opt" in
    j) jobs="$OPTARG" ;;
    f) file="$OPTARG" ;;
    o) out="$OPTARG" ;;
    *) echo "usage: $0 [-j jobs] [-f repos-file] [-o out-dir]" >&2; exit 2 ;;
  esac
done
mkdir -p "$out"

# drop comments, blank lines and the ? review marks
grep -v '^[[:space:]]*#' "$file" | sed 's/[[:space:]]*?[[:space:]]*$//' | grep -v '^[[:space:]]*$' > "$out/.todo"
total=$(wc -l < "$out/.todo" | tr -d ' ')
echo "cloning $total repos with $jobs jobs into $out"
xargs -P "$jobs" -I{} bash "$0" --one {} "$out" < "$out/.todo" | tee "$out/.clone.log" | sed 's/^/  /'
failed=$(grep -c '^FAIL' "$out/.clone.log" || true)
echo "finished, failed: $failed (rerun to retry them)"
[ "$failed" -eq 0 ]
