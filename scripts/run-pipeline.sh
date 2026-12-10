#!/usr/bin/env bash
# runs everything after the corpus build on a merged corpus, local Spark only (no cluster, no network):
#   CorpusReport, BuildIndex (streaming), measure-index (a3 vs streaming), CompressionStudy,
#   ExportTokens -> StripesPMI (Hadoop local runner) -> RelatedTerms, ImportGraph -> PageRank, EnrichJoins,
#   the server index directory (same layout as the demo index), then bench-queries.sh
# usage: scripts/run-pipeline.sh [-r repo-list] [-f failed.txt] [-m mr-metrics-name] [-p partitions] CORPUS_DIR INDEX_DIR LABEL RESULTS_DIR
#   CORPUS_DIR   merged corpus: corpus.parquet, repos.parquet and corpus-stats.json (MergeCorpus output).
#                repo_rank.tsv and text/ are written into it (EnrichJoins reads them from there)
#   INDEX_DIR    server index directory to create; it must not exist yet
#   LABEL        value of the "input" field of every results file, e.g. corpus-40-repos
#   RESULTS_DIR  where the results json files go (corpus-stats.json, compression.json, build.json, ...)
#   -r           repo list file recorded as repoList in corpus-stats.json
#   -f           failed.txt of build-corpus-batched.sh, gives reposFailed (a missing file counts as 0)
#   -m           file name of the MapReduce metrics in RESULTS_DIR (default: mr-stripes-LABEL.json)
#   -p           partitions of BuildIndex (default 8)
# intermediate data (tokens, pmi, graph, ranks, joins, step logs) goes to INDEX_DIR.work (override with WORK_DIR)
# env: JAVA_HOME (a jdk 17; run-local.sh picks the homebrew arm64 one when it exists), SPARK_MASTER (default local[4])
# each step logs to WORK_DIR/log-STEP.txt and prints "STEP name secs=N" when it finishes
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"

repo_list=""
failed=""
mr_name=""
partitions=8
while getopts "r:f:m:p:" opt; do
  case "$opt" in
    r) repo_list="$OPTARG" ;;
    f) failed="$OPTARG" ;;
    m) mr_name="$OPTARG" ;;
    p) partitions="$OPTARG" ;;
    *) echo "usage: $0 [-r repo-list] [-f failed.txt] [-m mr-metrics-name] [-p partitions] CORPUS_DIR INDEX_DIR LABEL RESULTS_DIR" >&2; exit 2 ;;
  esac
done
shift $((OPTIND - 1))
if [ $# -ne 4 ]; then
  echo "usage: $0 [-r repo-list] [-f failed.txt] [-m mr-metrics-name] [-p partitions] CORPUS_DIR INDEX_DIR LABEL RESULTS_DIR" >&2
  exit 2
fi
corpus="${1%/}"
index="${2%/}"
label="$3"
results="${4%/}"
[ -n "$mr_name" ] || mr_name="mr-stripes-$label.json"

for need in "$corpus/corpus.parquet" "$corpus/repos.parquet" "$corpus/corpus-stats.json"; do
  if [ ! -e "$need" ]; then
    echo "missing $need: CORPUS_DIR must be a merged corpus (MergeCorpus output)" >&2
    exit 1
  fi
done
if [ -e "$index" ]; then
  echo "$index exists already: give a new INDEX_DIR (nothing is deleted)" >&2
  exit 1
fi
if [ -n "$failed" ] && [ ! -f "$failed" ]; then
  echo "note: $failed not found, reposFailed will be 0" >&2
fi

work="${WORK_DIR:-$index.work}"
mkdir -p "$work" "$results"
rm -rf "$work/tokens" "$work/pmi" "$work/pmi-tmp" "$work/graph" "$work/pr" "$work/joins"

# same fallback as mvn.sh and run-local.sh: an arm64 Mac has only an x86 java on the PATH
if [ -z "${JAVA_HOME:-}" ] && [ -d /opt/homebrew/opt/openjdk@17 ]; then
  export JAVA_HOME=/opt/homebrew/opt/openjdk@17
fi
if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
  java_bin="$JAVA_HOME/bin/java"
else
  java_bin=java
fi

now() { perl -MTime::HiRes=time -e 'printf "%.0f", time'; }
# step NAME CMD...: runs CMD with its output in the step log, stops the pipeline when it fails
step() {
  local name="$1"
  shift
  local start rc
  start="$(now)"
  rc=0
  "$@" > "$work/log-$name.txt" 2>&1 || rc=$?
  echo "STEP $name rc=$rc secs=$(( $(now) - start ))"
  if [ "$rc" -ne 0 ]; then
    echo "step $name failed, see $work/log-$name.txt" >&2
    tail -20 "$work/log-$name.txt" >&2
    exit "$rc"
  fi
}
run() { bash "$root/scripts/run-local.sh" "$@"; }

step build bash "$root/scripts/mvn.sh" -B -q -pl ursa-batch,ursa-server -am package -DskipTests dependency:build-classpath -Dmdep.outputFile=target/cp.txt

report=(--input "$corpus" --output "$results/corpus-stats.json" --label "$label" --licenses "$work/licenses.tsv")
[ -z "$repo_list" ] || report+=(--repo-list "$repo_list")
[ -z "$failed" ] || report+=(--failed "$failed")
step report run ca.uwaterloo.ursa.corpus.CorpusReport "${report[@]}"

step buildindex run ca.uwaterloo.ursa.index.BuildIndex --input "$corpus" --output "$index" --strategy streaming --partitions "$partitions"
step measure bash "$root/scripts/measure-index.sh" "$corpus" "$label" "$partitions" "$results"
step compression run ca.uwaterloo.ursa.index.CompressionStudy --input "$index" --output "$results/compression.json" --label "$label"

step tokens run ca.uwaterloo.ursa.mapreduce.ExportTokens --input "$corpus" --output "$work/tokens" --max-tokens 200
# the Hadoop job needs log4j on the classpath next to the jar; take the jars from the resolved dependency list
log4j_cp="$(tr ':' '\n' < "$root/ursa-batch/target/cp.txt" | grep -E '/log4j-(1\.2-api|api|core)-[0-9.]+\.jar$' | paste -sd: -)"
step pmi "$java_bin" -cp "$root/ursa-batch/target/ursa-batch-1.0.jar:$log4j_cp" ca.uwaterloo.ursa.mapreduce.StripesPMI \
  --input "$work/tokens" --output "$work/pmi" --tempdir "$work/pmi-tmp" --reducers 2 --threshold 10 --maxTokens 40 \
  --metrics "$results/$mr_name" --label "$label"
step related run ca.uwaterloo.ursa.mapreduce.RelatedTerms --input "$work/pmi" --output "$work/related-terms.jsonl"

step importgraph run ca.uwaterloo.ursa.graph.ImportGraph --input "$corpus" --output "$work/graph" --stats "$results/importgraph-stats.json" --label "$label"
step pagerank run ca.uwaterloo.ursa.graph.PageRank --input "$work/graph/adjacency" --output "$work/pr" --ids "$work/graph/ids" \
  --top20 "$results/pagerank-top20.csv" --checkpoint-every 5
# repo ranks, best first; EnrichJoins reads the file from the corpus directory
cat "$work"/pr/repoRank/part-* | sort -t$'\t' -k2,2gr > "$work/repo_rank.tsv"
cp "$work/repo_rank.tsv" "$corpus/repo_rank.tsv"
# repos.tsv: repo and licence in rank order
awk -F'\t' 'NR == FNR { lic[$1] = $2; next } { print $1 "\t" lic[$1] }' "$work/licenses.tsv" "$work/repo_rank.tsv" > "$work/repos.tsv"
step joins run ca.uwaterloo.ursa.joins.EnrichJoins --input "$corpus" --output "$work/joins" --results "$results" --input-label "$label"

# the server index directory: the BuildIndex output plus ranks, related terms, licences and the results shown in the UI
cp "$work/repo_rank.tsv" "$work/repos.tsv" "$work/related-terms.jsonl" "$index/"
mkdir -p "$index/results"
cp "$index/build-metrics.json" "$index/results/"
cp "$results/compression.json" "$results/importgraph-stats.json" "$results/joins.json" "$results/$mr_name" "$results/corpus-stats.json" "$index/results/"

step bench bash "$root/scripts/bench-queries.sh" "$index" "$results/query-latency.json" "$label"
echo "PIPELINE DONE index=$index results=$results work=$work"
