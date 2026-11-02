#!/usr/bin/env bash
# packs a demo index into ursa-demo-index.tar.gz, ready to attach to a GitHub Release.
# usage: scripts/package-demo-index.sh INDEX_DIR [OUT_FILE]
# optional extras are copied into the tarball if they exist (set the env vars to point at them):
#   RESULTS_DIR   directory with results/*.json   (default: results)
#   RELATED_TERMS related-terms.jsonl             (default: related-terms.jsonl)
#   REPO_RANK     repo_rank.tsv                   (default: repo_rank.tsv)
#   REPOS         repos.tsv                       (default: repos.tsv)
# INDEX_DIR is the directory the batch job wrote (copy it out of HDFS first, e.g. hdfs dfs -get).
set -euo pipefail

if [ $# -lt 1 ] || [ ! -d "$1" ]; then
  echo "usage: $0 INDEX_DIR [OUT_FILE]" >&2
  exit 2
fi
index_dir=$1
out=${2:-ursa-demo-index.tar.gz}
results_dir=${RESULTS_DIR:-results}
related_terms=${RELATED_TERMS:-related-terms.jsonl}
repo_rank=${REPO_RANK:-repo_rank.tsv}
repos=${REPOS:-repos.tsv}

stage=$(mktemp -d)
trap 'rm -rf "$stage"' EXIT

# the server reads everything from URSA_INDEX_DIR, so the tarball root is that directory
cp -R "$index_dir"/. "$stage"/
if ls "$results_dir"/*.json >/dev/null 2>&1; then
  mkdir -p "$stage/results"
  cp "$results_dir"/*.json "$stage/results/"
fi
for f in "$related_terms" "$repo_rank" "$repos"; do
  [ -f "$f" ] && cp "$f" "$stage/"
done

# COPYFILE_DISABLE stops macOS tar from adding ._ metadata files
COPYFILE_DISABLE=1 tar -czf "$out" -C "$stage" .
echo "wrote $out ($(du -h "$out" | cut -f1))"
cat <<MSG

next steps (not run by this script):
  gh release create demo-index-v1 "$out" --title "Ursa demo index v1" \\
    --notes "Subset demo index (see README limitations)."
  # then set the Railway build variable INDEX_URL to:
  #   https://github.com/<owner>/ursa/releases/download/demo-index-v1/$(basename "$out")
MSG
