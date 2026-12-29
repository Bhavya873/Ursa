#!/usr/bin/env bash
# runs everything after the corpus build on a merged corpus, local Spark only (no cluster, no network):
#   CorpusReport, BuildIndex (streaming), measure-index (a3 vs streaming), CompressionStudy,
#   ExportTokens -> StripesPMI (Hadoop local runner) -> RelatedTerms, ImportGraph -> PageRank, EnrichJoins,
#   the server index directory (same layout as the demo index), then bench-queries.sh
# usage: scripts/run-pipeline.sh [-r repo-list] [-f failed.txt] [-m mr-metrics-name] [-p partitions] CORPUS_DIR INDEX_DIR LABEL RESULTS_DIR
#   CORPUS_DIR   merged corpus: corpus.parquet, repos.parquet and corpus-stats.json (MergeCorpus output).
#                repo_rank.tsv and text/ are written into it (EnrichJoins reads them from there)
#   INDEX_DIR    server index directory to create; it must not exist yet
#   LABEL        value of the "input" field of every results file, e.g. corpus-40-repos; only A-Z a-z 0-9 . _ -
#   RESULTS_DIR  where the results json files go (corpus-stats.json, compression.json, build.json, ...)
#   -r           repo list file recorded as repoList in corpus-stats.json; reposFailed is the repos of this list that are
#                neither indexed nor excluded by licence
#   -f           failed.txt of build-corpus-batched.sh, counted as reposFailed only when there is no -r (a missing file counts as 0)
#   -m           file name of the MapReduce metrics in RESULTS_DIR (default: mr-stripes-LABEL.json)
#   -p           partitions of BuildIndex (default 8)
# restartable: the index is built in INDEX_DIR.tmp and the results in RESULTS_DIR.tmp; they are moved into place only
# when every step succeeded, so a failed run leaves no INDEX_DIR and no changed results (the .tmp dirs stay for a look and
# are deleted by the next run). Rerun the same command after fixing the cause.
# intermediate data (tokens, pmi, graph, ranks, joins, step logs) goes to INDEX_DIR.work (override with WORK_DIR)
# env: JAVA_HOME (a jdk 17; else scripts/lib-java.sh looks for one), SPARK_MASTER (default local[4])
# each step logs to WORK_DIR/log-STEP.txt and prints "STEP name rc=N secs=N" when it finishes
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
usage="usage: $0 [-r repo-list] [-f failed.txt] [-m mr-metrics-name] [-p partitions] CORPUS_DIR INDEX_DIR LABEL RESULTS_DIR"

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
    *) echo "$usage" >&2; exit 2 ;;
  esac
done
shift $((OPTIND - 1))
if [ $# -ne 4 ]; then
  echo "$usage" >&2
  exit 2
fi
corpus="${1%/}"
index="${2%/}"
label="$3"
results="${4%/}"
if ! [[ "$label" =~ ^[A-Za-z0-9._-]+$ ]]; then
  echo "LABEL must match ^[A-Za-z0-9._-]+\$ (it is written into json): $label" >&2
  exit 2
fi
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
if [ -n "$repo_list" ] && [ ! -f "$repo_list" ]; then
  echo "repo list $repo_list not found" >&2
  exit 1
fi
if [ -z "$repo_list" ] && [ -n "$failed" ] && [ ! -f "$failed" ]; then
  echo "note: $failed not found, reposFailed will be 0" >&2
fi

# a failed run leaves these two, the next run starts from scratch
index_tmp="$index.tmp"
results_tmp="$results.tmp"
rm -rf "$index_tmp" "$results_tmp"
work="${WORK_DIR:-$index.work}"
mkdir -p "$work" "$results_tmp"
rm -rf "$work/tokens" "$work/pmi" "$work/pmi-tmp" "$work/graph" "$work/pr" "$work/joins"

# shellcheck source=lib-java.sh
. "$root/scripts/lib-java.sh"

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
    echo "step $name failed, see $work/log-$name.txt; $index_tmp and $results_tmp are partial and removed by the next run" >&2
    tail -20 "$work/log-$name.txt" >&2
    exit "$rc"
  fi
}
run() { bash "$root/scripts/run-local.sh" "$@"; }

step build bash "$root/scripts/mvn.sh" -B -q -pl ursa-batch,ursa-server -am package -DskipTests dependency:build-classpath -Dmdep.outputFile=target/cp.txt

report=(--input "$corpus" --output "$results_tmp/corpus-stats.json" --label "$label" --licenses "$work/licenses.tsv")
[ -z "$repo_list" ] || report+=(--repo-list "$repo_list")
[ -z "$failed" ] || report+=(--failed "$failed")
step report run ca.uwaterloo.ursa.corpus.CorpusReport "${report[@]}"

step buildindex run ca.uwaterloo.ursa.index.BuildIndex --input "$corpus" --output "$index_tmp" --strategy streaming --partitions "$partitions"
step measure bash "$root/scripts/measure-index.sh" "$corpus" "$label" "$partitions" "$results_tmp"
step compression run ca.uwaterloo.ursa.index.CompressionStudy --input "$index_tmp" --output "$results_tmp/compression.json" --label "$label"

step tokens run ca.uwaterloo.ursa.mapreduce.ExportTokens --input "$corpus" --output "$work/tokens" --max-tokens 200
# the Hadoop job needs log4j on the classpath next to the jar; take the jars from the resolved dependency list
log4j_cp="$(tr ':' '\n' < "$root/ursa-batch/target/cp.txt" | grep -E '/log4j-(1\.2-api|api|core)-[0-9.]+\.jar$' | paste -sd: - || true)"
if [ -z "$log4j_cp" ]; then
  echo "no log4j-1.2-api, log4j-api or log4j-core jar in $root/ursa-batch/target/cp.txt: the StripesPMI step needs them (rebuild with the build step, or check the dependencies of ursa-batch)" >&2
  exit 1
fi
step pmi "$java_bin" -cp "$root/ursa-batch/target/ursa-batch-1.0.jar:$log4j_cp" ca.uwaterloo.ursa.mapreduce.StripesPMI \
  --input "$work/tokens" --output "$work/pmi" --tempdir "$work/pmi-tmp" --reducers 2 --threshold 10 --maxTokens 40 \
  --metrics "$results_tmp/$mr_name" --label "$label"
step related run ca.uwaterloo.ursa.mapreduce.RelatedTerms --input "$work/pmi" --output "$work/related-terms.jsonl"

step importgraph run ca.uwaterloo.ursa.graph.ImportGraph --input "$corpus" --output "$work/graph" --stats "$results_tmp/importgraph-stats.json" --label "$label"
step pagerank run ca.uwaterloo.ursa.graph.PageRank --input "$work/graph/adjacency" --output "$work/pr" --ids "$work/graph/ids" \
  --top20 "$results_tmp/pagerank-top20.csv" --checkpoint-every 5

# repo ranks, best first (EnrichJoins reads repo_rank.tsv from the corpus directory), and repos.tsv: repo, licence and commit in rank order
make_ranks() {
  cat "$work"/pr/repoRank/part-* | sort -t$'\t' -k2,2gr > "$work/repo_rank.tsv"
  cp "$work/repo_rank.tsv" "$corpus/repo_rank.tsv"
  awk -F'\t' 'NR == FNR { lic[$1] = $2; sha[$1] = $3; next } { print $1 "\t" lic[$1] "\t" sha[$1] }' "$work/licenses.tsv" "$work/repo_rank.tsv" > "$work/repos.tsv"
}
step ranks make_ranks
step joins run ca.uwaterloo.ursa.joins.EnrichJoins --input "$corpus" --output "$work/joins" --results "$results_tmp" --input-label "$label"

# the server index directory: the BuildIndex output plus ranks, related terms, licences and every result file of this run
assemble_index() {
  cp "$work/repo_rank.tsv" "$work/repos.tsv" "$work/related-terms.jsonl" "$index_tmp/"
  mkdir -p "$index_tmp/results"
  cp "$index_tmp/build-metrics.json" "$index_tmp/results/"
  local f
  for f in "$results_tmp"/*.json "$results_tmp"/*.csv; do
    [ -f "$f" ] && cp "$f" "$index_tmp/results/"
  done
  return 0
}
step assemble assemble_index

bench_all() {
  bash "$root/scripts/bench-queries.sh" "$index_tmp" "$results_tmp/query-latency.json" "$label"
  cp "$results_tmp/query-latency.json" "$index_tmp/results/"
}
step bench bench_all

# every step worked: publish. the index first, then the results one entry at a time
if [ -e "$index" ]; then
  echo "$index appeared during the run, not replacing it; the finished index is $index_tmp" >&2
  exit 1
fi
mv "$index_tmp" "$index"
mkdir -p "$results"
for entry in "$results_tmp"/*; do
  [ -e "$entry" ] || continue
  rm -rf "${results:?}/$(basename "$entry")"
  mv "$entry" "$results/"
done
# what is left are the .crc files the Hadoop local file system writes next to a result, they are not results
rm -rf "$results_tmp"
echo "PIPELINE DONE index=$index results=$results work=$work"
