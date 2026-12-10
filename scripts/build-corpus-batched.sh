#!/usr/bin/env bash
# builds the corpus in batches so only one batch of clones is on disk at a time
# per batch: source-only clone (scripts/clone.sh), CorpusBuilder into <work>/batches/<n>, delete the clones
# then MergeCorpus joins the batches (dedupe by content sha across batches) into <out>/corpus.parquet, repos.parquet, corpus-stats.json
# resumable: a batch whose <work>/batches/<n>/stats.json exists is skipped; repos.parquet records every repo's HEAD sha
# usage: scripts/build-corpus-batched.sh [-f repos-file] [-b batch-size] [-w work-dir] [-o out-dir] [-j clone-jobs]
# defaults: eval/repos.txt, 10, data/batched-work, data/batched, 4
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
file="$root/eval/repos.txt"
size=10
work="$root/data/batched-work"
out="$root/data/batched"
jobs=4
while getopts "f:b:w:o:j:" opt; do
  case "$opt" in
    f) file="$OPTARG" ;;
    b) size="$OPTARG" ;;
    w) work="$OPTARG" ;;
    o) out="$OPTARG" ;;
    j) jobs="$OPTARG" ;;
    *) echo "usage: $0 [-f repos-file] [-b batch-size] [-w work-dir] [-o out-dir] [-j clone-jobs]" >&2; exit 2 ;;
  esac
done

# splits the repo list into batch lists lists/batch-001, lists/batch-002, ...
split_batches() {
  rm -rf "$work/lists"
  mkdir -p "$work/lists"
  grep -v '^[[:space:]]*#' "$file" | sed 's/[[:space:]]*?[[:space:]]*$//' | grep -v '^[[:space:]]*$' > "$work/repos.todo"
  split -a 3 -l "$size" "$work/repos.todo" "$work/lists/batch-"
}

# clones, builds and cleans up one batch, skips it when its output is complete
run_batch() {
  local list="$1"
  local name="${list##*/batch-}"
  local raw="$work/raw/$name"
  local dest="$work/batches/$name"
  if [ -f "$dest/stats.json" ]; then
    echo "skip batch $name (already built)"
    return 0
  fi
  echo "batch $name: $(wc -l < "$list" | tr -d ' ') repos"
  bash "$root/scripts/clone.sh" -j "$jobs" -f "$list" -o "$raw"
  "$root/scripts/run-local.sh" ca.uwaterloo.ursa.corpus.CorpusBuilder --input "$raw" --output "$dest" --stats "$dest/stats.json"
  # the batch output is complete, so the clones are no longer needed
  rm -rf "$raw"
}

mkdir -p "$work/batches"
split_batches
echo "building from $file in batches of $size, work dir $work"
for list in "$work"/lists/batch-*; do
  run_batch "$list"
done

echo "merging batches into $out"
"$root/scripts/run-local.sh" ca.uwaterloo.ursa.corpus.MergeCorpus --input "$work/batches" --output "$out" --stats "$out/corpus-stats.json"
echo "done: $out/corpus.parquet, $out/repos.parquet, $out/corpus-stats.json"
