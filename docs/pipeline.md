# Pipeline after the corpus build

`scripts/run-pipeline.sh` runs every job after the corpus build on a merged corpus (`MergeCorpus` output), in local Spark mode. It needs no cluster and no network. Every file in `results/` is written by it or by `scripts/build-corpus-batched.sh`; none is written by hand.

```
scripts/run-pipeline.sh [-r repo-list] [-f failed.txt] [-m mr-metrics-name] [-p partitions] CORPUS_DIR INDEX_DIR LABEL RESULTS_DIR
# example (the 40-repo corpus)
JAVA_HOME=/opt/homebrew/opt/openjdk@17 scripts/run-pipeline.sh -r eval/repos-40.txt -f data/corpus40/work/failed.txt \
  -m mr-stripes-corpus40.json data/corpus40/corpus data/corpus40/index corpus-40-repos results
```

- `CORPUS_DIR` holds `corpus.parquet`, `repos.parquet` and `corpus-stats.json`. `repo_rank.tsv` and `text/` are written into it, because `EnrichJoins` reads them there.
- `INDEX_DIR` is the server index directory. It must not exist; nothing is deleted.
- `LABEL` is the `input` field of every results file. `-m` names the MapReduce metrics file (default `mr-stripes-LABEL.json`), `-p` sets the BuildIndex partitions (default 8).
- Intermediate data and one log per step go to `INDEX_DIR.work` (`WORK_DIR` overrides it).
- The JDK is `JAVA_HOME`, as in `start-server.sh`. `run-local.sh` uses the homebrew arm64 JDK 17 when it exists.

## Steps, in order
Each prints `STEP name rc=0 secs=N` when it ends. The script stops at the first failing step and shows the end of its log.

| Step | Job | Output |
|---|---|---|
| build | `mvn package -DskipTests` for batch and server | jars, `cp.txt` |
| report | `CorpusReport` | `corpus-stats.json` |
| buildindex | `BuildIndex --strategy streaming --partitions 8` | the index |
| measure | `scripts/measure-index.sh` (a3 and streaming) | `build.json` |
| compression | `CompressionStudy --label` | `compression.json` |
| tokens, pmi, related | `ExportTokens`, `StripesPMI` (Hadoop local runner, `--label`), `RelatedTerms` | `mr-stripes-*.json`, `related-terms.jsonl` |
| importgraph, pagerank | `ImportGraph`, `PageRank` | `importgraph-stats.json`, `pagerank-top20.csv`, `repo_rank.tsv` |
| joins | `EnrichJoins` | `joins.json`, `join-plans/` |
| (assemble) | copies `repo_rank.tsv`, `repos.tsv`, `related-terms.jsonl` and the results the UI shows into `INDEX_DIR` | |
| bench | `scripts/bench-queries.sh` | `query-latency.json` |

`CorpusReport` takes the repo rows from `repos.parquet`, the merged counts from `corpus-stats.json`, and `reposFailed` from the line count of `failed.txt` (0 when the file is absent). `repos.tsv` (repo and licence, in rank order) is made from the same parquet rows.
