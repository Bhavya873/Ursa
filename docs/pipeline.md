# Pipeline after the corpus build

`scripts/run-pipeline.sh` runs every job after the corpus build on a merged corpus (`MergeCorpus` output), in local Spark mode. It needs no cluster and no network. Every file in `results/` is written by it or by `scripts/build-corpus-batched.sh`; none is written by hand.

```
scripts/run-pipeline.sh [-r repo-list] [-f failed.txt] [-m mr-metrics-name] [-p partitions] CORPUS_DIR INDEX_DIR LABEL RESULTS_DIR
# example (the 40-repo corpus)
JAVA_HOME=/opt/homebrew/opt/openjdk@17 scripts/run-pipeline.sh -r eval/repos-40.txt -f data/corpus40/work/failed.txt \
  -m mr-stripes-corpus40.json data/corpus40/corpus data/corpus40/index corpus-40-repos results
```

- `CORPUS_DIR` holds `corpus.parquet`, `repos.parquet` and `corpus-stats.json`. `repo_rank.tsv` and `text/` are written into it, because `EnrichJoins` reads them there.
- `INDEX_DIR` is the server index directory. It must not exist; nothing in it is deleted.
- `LABEL` is the `input` field of every results file; it must match `^[A-Za-z0-9._-]+$`. `-m` names the MapReduce metrics file (default `mr-stripes-LABEL.json`), `-p` sets the BuildIndex partitions (default 8).
- Intermediate data and one log per step go to `INDEX_DIR.work` (`WORK_DIR` overrides it).
- The JDK: a set `JAVA_HOME` wins; otherwise `scripts/lib-java.sh` (sourced by `run-local.sh`, `mvn.sh`, `measure-index.sh`, `run-pipeline.sh`, `bench-queries.sh`) takes the first JDK 17 that runs from `/usr/libexec/java_home -v 17`, `/opt/homebrew/opt/openjdk@17` or `/usr/local/opt/openjdk@17`, then `java` on the PATH. `start-server.sh` has its own copy of that logic (the Docker image holds only that script).
- Restartable: the index is built in `INDEX_DIR.tmp` and the results in `RESULTS_DIR.tmp`, and both are moved into place only after every step succeeded. A failed run leaves no `INDEX_DIR` and no changed results; rerun the same command (the next run deletes the `.tmp` dirs). The index's `results/` holds every `.json` and `.csv` of the run.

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

`CorpusReport` takes the repo rows from `repos.parquet` and the merged counts and `excludedRepos` from `corpus-stats.json`:
- `reposIndexed` is the repos in `repos.parquet`, `reposExcluded` the repos left out by the licence filter, `reposCloned` = indexed + excluded.
- `reposFailed` is the repos of the `-r` repo list that are neither indexed nor excluded, so it does not grow when the build is rerun. `failed.txt` is only a log (emptied at the start of each `build-corpus-batched.sh` run); `-f` is counted only when there is no `-r`.
- `licenseCounts` counts the indexed repos; the excluded repos are counted in `excludedLicenseCounts`.

`repos.tsv` (repo, licence and commit, tab separated, in rank order) is made from the same parquet rows. The commit is the `HEAD` of the clone the corpus was built from, empty when it could not be read; the server uses it for GitHub links. An existing merged corpus already holds it, so no new clone is needed.

## Licences
Only repos detected as Apache-2.0, MIT or BSD are kept (`--permissive-only`, on by default in `build-corpus-batched.sh`, `-a` turns it off). A repo with no top level `LICENSE*`, `LICENCE*` or `COPYING*` file (`none`) or with a licence the detector does not recognise (`other`, e.g. GPL) is excluded, and listed with its licence and file count under `excludedRepos` in the stats. With several licence files the permissive one counts, so LICENSE-APACHE plus LICENSE-MIT is Apache-2.0. `CorpusBuilder` applies the filter before its duplicate check, so a permissive repo keeps a file it shares with an excluded repo of the same batch; `MergeCorpus` applies it again for batches built without it (a file such a batch gave to an excluded repo is already lost).
