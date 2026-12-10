#!/usr/bin/env bash
# packs a demo index into ursa-demo-index.tar.gz, ready to attach to a GitHub Release.
# usage: scripts/package-demo-index.sh INDEX_DIR [OUT_FILE]
# optional extras are copied into the tarball if they exist (set the env vars to point at them):
#   RESULTS_DIR   directory with the results .json and .csv files, except *-synthetic.* and *-fixture.*   (default: results)
#   RELATED_TERMS related-terms.jsonl             (default: related-terms.jsonl)
#   REPO_RANK     repo_rank.tsv                   (default: repo_rank.tsv)
#   REPOS         repos.tsv                       (default: repos.tsv)
# snippet text ships as content.bin + content.idx (one gzip member per document). An INDEX_DIR that only has the
# older content.jsonl is converted in the staging copy with CompressContent and content.jsonl is left out of the tarball:
#   URSA_JAR      ursa-server jar used for the conversion (default: ursa-server/target/ursa-server-1.0.jar)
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
jar=${URSA_JAR:-ursa-server/target/ursa-server-1.0.jar}

stage=$(mktemp -d)
trap 'rm -rf "$stage"' EXIT

# the server reads everything from URSA_INDEX_DIR, so the tarball root is that directory
cp -R "$index_dir"/. "$stage"/
# an old index dir has content.jsonl only: make content.bin and content.idx from it, then drop the jsonl
if [ ! -f "$stage/content.bin" ] && [ -f "$stage/content.jsonl" ]; then
  if [ ! -f "$jar" ]; then
    echo "need $jar to convert content.jsonl (run: scripts/mvn.sh -B -q -pl ursa-server -am package -DskipTests)" >&2
    exit 1
  fi
  java -cp "$jar" ca.uwaterloo.ursa.server.CompressContent --index "$stage"
fi
# the snippet text must ship as a non-empty content.bin and content.idx
if [ ! -s "$stage/content.bin" ] || [ ! -s "$stage/content.idx" ]; then
  echo "content.bin and content.idx must both exist and be non-empty in $index_dir (or provide a content.jsonl to convert)" >&2
  exit 1
fi
rm -f "$stage/content.jsonl" "$stage/.content.jsonl.crc" "$stage/.content.bin.crc" "$stage/.content.idx.crc"
# every results .json and .csv ships (the Benchmarks page reads the csv tables too), except the synthetic and fixture
# files: the page prefers the real files and fixtures are only for tests
mkdir -p "$stage/results"
for f in "$results_dir"/*.json "$results_dir"/*.csv; do
  [ -f "$f" ] || continue
  case "$(basename "$f")" in
    *-synthetic.* | *-fixture.*) continue ;;
  esac
  cp "$f" "$stage/results/"
done
rmdir "$stage/results" 2>/dev/null || true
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
