#!/usr/bin/env bash
# builds the corpus in batches so only one batch of clones is on disk at a time
# per batch: source-only clone (scripts/clone.sh), CorpusBuilder into <work>/batches/<n>, delete the clones
# then MergeCorpus joins the batches (dedupe by content sha across batches) into <out>/corpus.parquet, repos.parquet, corpus-stats.json
# resumable: a batch is skipped when <work>/batches/<n>/stats.json exists (CorpusBuilder writes it last, atomically) and
# <n>/repos.list, saved after the build, equals the batch's repo list; otherwise the batch is rebuilt from scratch
# repos.parquet records every repo's HEAD sha
# a repo that cannot be cloned stops the run; with -k it is logged to <work>/failed.txt (emptied at the start of every run,
# it is only a log: the report derives failed repos from the repo list) and the batch goes on without it
# licences: only repos detected as Apache-2.0, MIT or BSD are kept. A repo with no top level licence file (none) or an
# unrecognised one (other, e.g. GPL) is excluded: CorpusBuilder drops its files before its duplicate check (so a permissive repo
# keeps a file it shares with an excluded one) and MergeCorpus does it again for batches built without it. Excluded repos
# are listed as excludedRepos in the stats. With several licence files the permissive one counts (LICENSE-APACHE + LICENSE-MIT).
# -a keeps every repo (no licence filter anywhere)
# a batch built earlier with other licence options is rebuilt (the options are saved as build.opts next to repos.list)
# usage: scripts/build-corpus-batched.sh [-k] [-a] [-f repos-file] [-b batch-size] [-w work-dir] [-o out-dir] [-j clone-jobs]
# defaults: eval/repos.txt, 10, data/batched-work, data/batched, 4
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
file="$root/eval/repos.txt"
size=10
work="$root/data/batched-work"
out="$root/data/batched"
jobs=4
keep_going=0
permissive="--permissive-only"
while getopts "kaf:b:w:o:j:" opt; do
  case "$opt" in
    k) keep_going=1 ;;
    a) permissive="" ;;
    f) file="$OPTARG" ;;
    b) size="$OPTARG" ;;
    w) work="$OPTARG" ;;
    o) out="$OPTARG" ;;
    j) jobs="$OPTARG" ;;
    *) echo "usage: $0 [-k] [-a] [-f repos-file] [-b batch-size] [-w work-dir] [-o out-dir] [-j clone-jobs]" >&2; exit 2 ;;
  esac
done

: "${work:?work dir must not be empty}"
: "${out:?out dir must not be empty}"

# splits the repo list into batch lists lists/batch-001, lists/batch-002, ...
split_batches() {
  rm -rf "$work/lists"
  mkdir -p "$work/lists"
  # grep exits 1 on an empty list, which is checked below
  { grep -v '^[[:space:]]*#' "$file" | sed 's/[[:space:]]*?[[:space:]]*$//' | grep -v '^[[:space:]]*$' || true; } > "$work/repos.todo"
  split -a 3 -l "$size" "$work/repos.todo" "$work/lists/batch-"
}

# clones one batch into $1; without -k a failed repo stops the run, with -k failures go to failed.txt
clone_batch() {
  local list="$1" raw="$2"
  if ! bash "$root/scripts/clone.sh" -j "$jobs" -f "$list" -o "$raw"; then
    if [ "$keep_going" -eq 1 ]; then
      grep '^FAIL' "$raw/.clone.log" | sed 's/^FAIL //' >> "$work/failed.txt" || true
      echo "some repos failed, listed in $work/failed.txt, going on without them"
    else
      echo "clone failed, rerun to retry (the finished batches are kept) or use -k to skip failed repos" >&2
      return 1
    fi
  fi
}

# clones, builds and cleans up one batch, skips it when its output is complete for the same repo list
run_batch() {
  local list="$1"
  local name="${list##*/batch-}"
  local raw="$work/raw/$name"
  local dest="$work/batches/$name"
  if [ -f "$dest/stats.json" ] && cmp -s "$list" "$dest/repos.list" && [ "$(cat "$dest/build.opts" 2>/dev/null)" = "permissive=$permissive" ]; then
    echo "skip batch $name (already built)"
    return 0
  fi
  # an output from another repo list, or an unfinished one, is rebuilt from scratch
  rm -rf "$raw" "$dest"
  echo "batch $name: $(wc -l < "$list" | tr -d ' ') repos"
  clone_batch "$list" "$raw"
  "$root/scripts/run-local.sh" ca.uwaterloo.ursa.corpus.CorpusBuilder --input "$raw" --output "$dest" --stats "$dest/stats.json" $permissive
  # stats.json is complete, so remember which repos this batch holds, then the clones are no longer needed
  echo "permissive=$permissive" > "$dest/build.opts"
  cp "$list" "$dest/repos.list"
  rm -rf "$raw"
}

mkdir -p "$work/batches"
: > "$work/failed.txt"
split_batches
if ! ls "$work"/lists/batch-* > /dev/null 2>&1; then
  echo "no repos in $file" >&2
  exit 1
fi
echo "building from $file in batches of $size, work dir $work"
for list in "$work"/lists/batch-*; do
  run_batch "$list"
done

echo "merging batches into $out"
"$root/scripts/run-local.sh" ca.uwaterloo.ursa.corpus.MergeCorpus --input "$work/batches" --output "$out" --stats "$out/corpus-stats.json" $permissive
echo "done: $out/corpus.parquet, $out/repos.parquet, $out/corpus-stats.json"
