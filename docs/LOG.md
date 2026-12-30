# Log

What was actually run and observed. Numbers here come from real runs.

## 2026-11-02: phase 1, cluster and corpus step

### Images
- `apache/hadoop:3.3.6`: `docker manifest inspect` shows only `linux/amd64`. It runs under qemu emulation on this arm64 Mac (`platform: linux/amd64` in the compose file). Slow but works: namenode UI up in about 1 minute, datanodes in 2 to 6 minutes.
- `apache/spark:3.5.6-java17`: exists, multi-arch (arm64 native). Pulled and used.
- No credentials, no paid services.

### Cluster (verified live)
- `scripts/cluster-up.sh` brought up 1 namenode, 2 datanodes, 1 Spark master, 2 Spark workers (2 cores, 2 GB each) from `infra/compose/docker-compose.yml`.
- `curl localhost:8080/json/` listed two workers with `"state" : "ALIVE"` (172.18.0.6 and 172.18.0.7). Note: `/json` without the trailing slash returns an empty reply, use `/json/`.
- Namenode JMX at `localhost:9870/jmx` reported `NumLiveDataNodes` 2.
- Smoke job `ca.uwaterloo.ursa.corpus.ClusterSmoke` through `scripts/submit.sh` (client mode, driver in the master container): 40 lines written to `hdfs://namenode:8020/ursa/smoke` from 8 tasks and read back, 20 lines per host (`spark-worker1`, `spark-worker2`), total 40.
- `CorpusBuilder` also ran on the cluster over 2 small clones (`JakeWharton/timber`, `scopt/scopt`): 100 files seen, 33 kept, 66 dropped as other extension, 1 duplicate. Parquet written to HDFS (`corpus.parquet`, `repos.parquet`). This is a plumbing check, not a corpus result; the stats file was deleted.
- `scripts/cluster-down.sh -v` removed containers, network and volumes.

### Problems hit
- `docker compose` plugin is not installed; the standalone `docker-compose` (5.1.4) is used.
- Named volumes for HDFS dirs failed (the image runs as user `hadoop`, uid 1000, data dir `/tmp/hadoop-hadoop`). HDFS storage is now ephemeral inside the containers.
- One datanode spun at 200% CPU for 7 minutes under emulation with no log output; `docker restart` fixed it. Expect this flakiness on first start. `cluster-up.sh` waits up to 10 minutes.
- HDFS files show replication 3 because the Spark client has no `dfs.replication`; only 2 datanodes exist, so blocks are under-replicated until the client setting is added (not fixed yet).

### Clone script
- `scripts/clone.sh` tested on 2 repos only (`JakeWharton/timber`, `scopt/scopt`) with 2 jobs: both cloned, second run skipped both. The full `eval/repos.txt` (180 entries) was not cloned. Licences in that list are from memory; entries ending in `?` need a check.

### Tests
- `scripts/mvn.sh -B -q -pl ursa-batch -am test`: 5 tests passed (skip rules, licence detection, sha-256, corpus job on a temp directory in Spark local mode, existing smoke).

## 2026-11-02: pilot run on 9 real repos (end to end, local Spark)
Repos: guava, commons-lang, commons-io, commons-collections, jackson-core, scopt, cats, timber, slf4j (99 MB cloned). Ran with `scripts/run-local.sh`, no cluster.
- corpus: 7,711 files seen, 5,433 kept (49 MB), 1,326 exact duplicates dropped (`data/pilot-corpus-stats.json`).
- index: 5,433 docs, 147,841 terms, 1,393,352 postings; streaming build 20.7 s.
- compression (real index): raw 12.0 B/posting, gap+fixed 8.11, gap+VLong/VInt 2.28 B/posting (5.27x smaller than raw).
- import graph: 48,478 import statements, 16,635 resolved edges (coverage 0.343; 30,330 are external such as java.util), only 5 repo-to-repo edges among 9 repos. Repo-level PageRank needs the full corpus to mean anything. File-level PageRank looks sensible (GwtCompatible, Preconditions, IOUtils on top).
- joins: all three strategies and both input formats agree on the pilot (`results/joins.json`, label pilot-real).
- MapReduce: Hadoop StripesPMI on token lines took about 19 s locally, 272,226 output pairs; related terms for `atomic` are atomicinteger, atomicreference, atomicboolean, atomiclong.
- server: loads the batch index (147,841 terms) and answers "rate limiter" with RateLimiter.java first; warm queries 15 to 60 ms, first query after start about 286 ms.
Problems and fixes:
- Scallop 6 uses kebab-case flags (`--checkpoint-every`, `--top-k`, `--max-tokens`); agent reports used camelCase.
- Licence headers dominated the first tokens of every file, so `ExportTokens` strips the leading comment block before tokenizing.
- Guava ships `android/` and main trees that differ slightly, so exact-hash dedupe leaves near duplicates in results.
- Results tab renders raw JSON blobs for nested values; needs purpose-built views.
- ~/Desktop is iCloud synced and the disk is 97% full: files were evicted and git hung. Working copy moved to ~/Developer/ursa.

## 2026-11-03: phase 9, pilot on the docker cluster (HDFS + Spark standalone)
Input: the 9-repo pilot `corpus.parquet`/`repos.parquet`, copied from `~/Developer/ursa/data/pilot` and put on HDFS at `/ursa/pilot` (`hdfs dfs -put`). Cluster: 1 namenode, 2 datanodes, 1 Spark master, 2 workers (2 cores, 2 GB each) on a 4 CPU / 8 GB colima VM. Hadoop image under qemu.

### Changes
- `scripts/submit.sh`: sets `spark.hadoop.dfs.replication=2`, enables the event log (`/data/eventlog`, gitignored), and passes leading `--conf k=v` pairs to spark-submit.
- Replication verified: `hdfs fsck /` gave average block replication 2.0, 0 under-replicated, files written by Spark jobs list `repl=2`.
- Bug found by running on HDFS: `ImportGraph`, `PageRank`, `ExportTokens` used `FileSystem.get(conf)` (default `file:///`) and failed with `Wrong FS: hdfs://...`. Now `outputDir.getFileSystem(conf)`.
- Helpers: `scripts/watch_master.py` (polls `localhost:8080/json/`), `scripts/eventlog_summary.py` (executors, shuffle bytes, skew from an event log), `scripts/scaling.sh`.

### What ran (all through `scripts/submit.sh`, client mode)
- `BuildIndex --input hdfs://namenode:8020/ursa/pilot --output .../idx-stream --strategy streaming --partitions 4`: 5,433 docs, 147,841 terms (same as local), buildSeconds 67.7 (app 71.9 s). `--strategy a3`: same counts, buildSeconds 56.2.
- `ImportGraph --input .../pilot --output .../graph --stats /results/cluster-importgraph-stats.json`, then `PageRank --input .../graph/adjacency --output .../pr --ids .../graph/ids --top20 /results/cluster-pagerank-top20.csv` (GwtCompatible, Preconditions on top, as locally), `ExportTokens --max-tokens 200`.
- `StripesPMI` was run with `hadoop jar /tmp/ursa.jar ca.uwaterloo.ursa.mapreduce.StripesPMI --input hdfs://namenode:8020/ursa/tokens --output .../pmi --tempdir .../pmi-tmp --reducers 2 --threshold 10 --maxTokens 40` inside the namenode container. This is the Hadoop LOCAL runner reading and writing HDFS, not a distributed MapReduce job (no YARN). Job 1 17.3 s, job 2 36.7 s, 111,770 reduce output records (`results/cluster-pmi-metrics.json`).
- Both workers ran an executor (2 cores each, 18 tasks each for BuildIndex streaming) in every Spark job: `results/cluster-proof.json`.
- Scaling (`results/scaling.json`): BuildIndex streaming, p4, 1 worker/2 cores runs 63.2, 60.3, 43.9 s (median 60.3); 2 workers/4 cores runs 49.2, 36.5 s (median 42.9, only 2 runs). Shuffle write 31.7 vs 31.8 MB. Spread is large on shared cores, so treat the speedup as indicative, not established.

### Problems
- qemu segfaults at container start: namenode and datanode1 each exited with code 139/1 (`envtoconf.py` / `touch` segfault) on first `cluster-up.sh`; `docker restart` fixed them. datanode1 then spun at 200-290% CPU for minutes and needed another restart.
- Mid scaling run, the namenode went to a 200% CPU spin and `hdfs dfs -cat` hung; after `docker restart` it still did not answer for 20+ minutes. The remaining scaling runs (the 3rd run of 2w-p4, partitions 8 and 16) were not completed. In-partition aggregation on/off is not exposed by BuildIndex, so not measured.
- Colima clock is UTC; container timestamps differ from host time by 5 hours.

## 2026-12-10: phase 6 step 7, in-process query latency benchmark
- Added `QueryBench` (`ursa-server`), `eval/queries.txt` (51 queries) and `scripts/bench-queries.sh`. `ursa-server/pom.xml` now depends on Scallop (already managed in the parent pom) for the `Conf`.
- Ran `scripts/bench-queries.sh /Users/bhavyamodi/Developer/ursa/data/pilot-index results/query-latency.json pilot-9-repos` (JDK 17 arm64, `-Xmx1g`, 1 warm-up pass, 5 timed passes, `k=10`, AND mode): 255 samples, 51 queries, 1 zero-hit query (`backoff`, left in the list on purpose). Numbers are in `results/query-latency.json`.
- Observed: per-query median is tens of ms to a few hundred ms for queries with many hits, because `Searcher` builds a snippet per hit and `IndexStore.content` opens `content.jsonl` and seeks for each one. Not changed here.
- Measures `Searcher.search` only (parse, postings decode, BM25, rank, snippets); JSON serialisation and HTTP are not included.

## 2026-12-10: phase 2 step 3, source-only clones, batched corpus, compressed snippet text
### What ran
- Tests: `scripts/mvn.sh -B -q test` for all modules (see commit); new specs `ContentCodecSpec`, `ContentStoreSpec` (server), `MergeCorpusSpec`, plus a git test in `CorpusBuilderSpec`. `BuildIndexSpec` now checks `content.bin`/`content.idx` instead of `content.jsonl`.
- `scripts/clone.sh -j 2` on `scopt/scopt` and `apache/commons-text` into a temp dir (source-only), and a plain `git clone --depth 1` of the same two repos into another temp dir. `CorpusBuilder` on both gave the same 248 kept files and the same sorted (repo, path, sha, size) rows, the same bytes kept (2,293,845), the same licences (Apache-2.0, MIT), HEAD shas and commit dates. Disk: commons-text 3.1 MB vs 4.3 MB, scopt 0.4 MB vs 0.5 MB. `filesSeen` 252 vs 337 and `otherExtension` 2 vs 87 (non-source files are not checked out).
- `scripts/build-corpus-batched.sh -b 1` on those two repos: two batches, clones deleted after each, rerun skipped both batches, merged corpus has the same 248 rows (same row hash as the plain clones), `crossBatchDuplicates` 0.
- `CompressContent` on a copy of `data/pilot-index` (read only, original untouched): `results/content-compression.json`. 5,433 docs, `content.jsonl` 50,770,272 bytes, `content.bin` 11,381,977 + `content.idx` 95,611 bytes (ratio 4.42). Reading 1,000 random docs, median of 3 runs: 5,636,523 us from `content.jsonl`, 46,044 us from `content.bin`. Every doc matched both ways.
- `scripts/package-demo-index.sh` on a jsonl-only copy converted it and shipped `content.bin` and `content.idx` only (tarball 14.5 MB).
### Noticed
- The old jsonl read is slow mostly because `RandomAccessFile.readLine` reads one byte at a time; the speedup is not only from compression.
- Per-document gzip is 11.4 MB where gzip of the whole file was 7.0 MB: the price of random access.
- The full repo list was not cloned; the corpus-wide effect on disk is not measured.

## 2026-12-10: phase 2 step 3, review fixes
- Corpus stats from source-only clones are not comparable with earlier results: `filesSeen` and `filesDropped.otherExtension` no longer count non-source files (the pilot's 7,711 files seen came from full clones). Kept files, bytes kept and licences are identical on the two repos checked.
- `build-corpus-batched.sh`: a batch is skipped only when `stats.json` exists and `repos.list` equals the batch's list, otherwise it is rebuilt; `-k` logs failed repos to `<work>/failed.txt` and goes on. `repos.list` is written after `stats.json`, so a crash between the two just rebuilds the batch. `stats.json` is written to a temp file and renamed.
- `clone.sh` adds the target of a root licence symlink to the sparse set (`scripts/test-clone-symlink.sh`, local `file://` repo; the same script fails with that step removed).
- `IndexStore.content` returns None on a truncated or corrupt `content.bin`; the hit stays without a snippet.
- `ExportTokens` drops comment lines holding `@author` before tokenizing (Guava's "charles", "fry" under `cache`). The PMI job was not rerun.

## 2026-12-10: phase 6 step 11, old UI removed
- Removed `explorer.html`, `explorer.js`, `explorer.css`, `walkthrough.js` and the broken `docs/screenshots/benchmarks-dark.png`. `healthApi` in `api.js` is no longer exported (only `cachedHealth` uses it). `UI.md` rewritten, `docs/server.md` static-UI list updated, `.claude/worktrees/` added to `.gitignore`. Screenshots are regenerated in a later step.
- `scripts/mvn.sh -B -q test` passes for all modules.

## 2026-12-10: phase 7 step 1, 40-repo corpus run (local Spark, no cluster)
Input `eval/repos-40.txt` (26 Java, 14 Scala), anonymous https clones, data under `data/corpus40/` (gitignored). Disk free: 12 GB before, 11 GB after (never below 11 GB in the second run); `data/corpus40` is 252 MB with the 45 MB tarball.
### First run and the licence bug
The first run (corpus 06854bd) detected `qos-ch/slf4j` as licence `other` and left it out of the index (39 repos, 20,728 files). That was a detector bug, not a licence problem: slf4j's `LICENSE.txt` has "free  of charge" with two spaces, and `CorpusBuilder.detectLicense` matched exact substrings. The numbers of that run were replaced by the rerun below.
### Fixes (second run)
- `detectLicense` collapses every run of whitespace to one space before matching. Tests: slf4j's first lines (double space) are MIT, an MIT text wrapped over lines and tabs is MIT, Apache and BSD still match, unknown text is `other`.
- `MergeCorpus --permissive-only` (`Conf.permissiveOnly`, on by default in `scripts/build-corpus-batched.sh`, `-a` turns it off) drops the files of repos whose licence is not Apache-2.0, MIT or BSD before the duplicate check, adds an `excludedLicense` drop reason and lists `excludedRepos` (repo, licence, files) in the merged stats. Test in `MergeCorpusSpec`. This replaces the throwaway helper that wrote `corpus-permissive` (deleted).
- `CompressionStudy --label` sets the `input` field; `results/compression.json` now says `corpus-40-repos`.
- `scripts/start-server.sh` runs `$JAVA_HOME/bin/java` when it is executable, else `java` from the PATH. The Dockerfile runs on `eclipse-temurin:17-jre`, which has `java` on the PATH and sets JAVA_HOME to the same JDK, so it still starts.
### What ran (second run)
- Deleted only batch `aac` (the one with slf4j); `scripts/build-corpus-batched.sh -f eval/repos-40.txt -b 10 -k` re-cloned and rebuilt it, skipped the other three batches, and merged with `--permissive-only` (18 s wall). 40 of 40 repos cloned, 0 failed. 22,482 files seen, 21,012 kept (148,421,610 bytes), 1,391 duplicates, 0 cross-batch duplicates, `excludedRepos` empty. Licences: 31 Apache-2.0, 7 MIT, 2 BSD (`results/corpus-stats.json`, with per-repo licences). The first batch run took about 2 minutes (the earlier "4 minutes" estimate was wrong).
- BuildIndex streaming, 8 partitions: 21,012 docs, 364,609 terms, 22,506,585 tokens, build 41.4 s (43 s wall). `scripts/measure-index.sh ... corpus-40-repos 8` (145 s): a3 71.0 s, streaming 54.5 s build time (`results/build.json`). Compression: 4,660,129 postings, raw 12.0 B/posting, gap+fixed 8.08, gap+VLong/VInt 2.26 (5.31x) (`results/compression.json`).
- ExportTokens 7 s (`--max-tokens 200`). StripesPMI (Hadoop local runner, `--threshold 10 --maxTokens 40 --reducers 2`) 15 s: job 1 2.7 s, job 2 11.4 s, 372,240 reduce output records (`results/mr-stripes-corpus40.json`, `input` added after the job wrote it, counters untouched). RelatedTerms: 4,416 terms; the related terms for `cache` hold no author names.
- `scripts/run-mr-compare.sh` skipped: it only generates a synthetic input, so there is no `mr-pairs-vs-stripes-corpus40.json`.
- ImportGraph 9 s: 186,281 import statements, 86,515 resolved edges (coverage 0.465), 77,752 distinct file edges, 120 distinct repo-to-repo edges (the pilot had 5). PageRank (20 iterations) 9 s, `repo_rank.tsv` has 40 repos, top file guava `GwtCompatible.java`.
- EnrichJoins (`--input-label corpus-40-repos`) 17 s: `results/joins.json` (21,012 files, 40 repos, 40 ranks).
- Index dir assembled as for the pilot with `content.bin`/`content.idx`: 63 MB.
- `scripts/bench-queries.sh`, 51 queries, 255 samples, 0 zero-hit queries: p50 20.3 ms, p95 62.7 ms, p99 120.9 ms (`results/query-latency.json`).
- Server on port 8094 (started with the new `start-server.sh` and `JAVA_HOME`) answered the six sanity queries; stopped afterwards. Tarball `ursa-demo-index.tar.gz` 45,055,446 bytes, not uploaded.
### Problems
- `scripts/start-server.sh` used the x86 system `java` ("Bad CPU type"): fixed above.
- `package-demo-index.sh` copies the whole worktree `results/` into the tarball, including synthetic and fixture files; left alone.
- `pagerank-top20.csv` has no label field (csv).

## Phase 9 step 5: local docker test of the demo image
- Started colima (`colima start --cpu 4 --memory 8 --disk 40`), served a copy of `ursa-demo-index.tar.gz` with `python3 -m http.server 8999`, built with `INDEX_URL=http://host.lima.internal:8999/...`. Image 667 MB, build context 548 kB. Details and commands in `docs/deploy.md`.
- Ran the image with `-e URSA_RATE_PER_MIN=100000`: all endpoints answered, healthcheck healthy, 51 queries x 3 passes: server tookMs p50 21.4 ms, p95 61.0 ms; memory 335 MiB idle, 386 MiB after; no OutOfMemoryError.
### Problems
- With the default `URSA_RATE_PER_MIN=30` the query run got HTTP 429 after 30 requests (expected; limited per client IP).
- Behind Railway's proxy the rate limit would apply to the proxy address unless `URSA_TRUST_PROXY=true`; added to `docs/deploy.md`, untested on Railway.
- An empty `INDEX_URL` image crash-looped (`missing stats.json`), contradicting the Dockerfile comment and README. Fixed: the build now fails with a message when `INDEX_URL` is empty; README line updated.
- The local docker CLI has no buildx (legacy builder), so `--progress` is not available.

## 2026-12-10: phase 7 step 2, run-pipeline.sh and CorpusReport
The steps after the batched corpus build had been run by throwaway scripts, and `results/corpus-stats.json` came from a scratch script with `reposFailed` typed in. Now they are repo code.
- `CorpusReport` (Spark, `ursa-batch`) writes `corpus-stats.json` from `repos.parquet`, the merged `corpus-stats.json` of `MergeCorpus` and (optionally) `failed.txt` for `reposFailed`. Unit test `CorpusReportSpec` on a three-repo fixture.
- `StripesPMI` and `PairsPMI` take `--label`, which becomes the `input` field of the metrics file (it was added by hand).
- `scripts/measure-index.sh` takes an optional results dir as 4th argument (it always wrote to the repo's `results/`).
- `scripts/run-pipeline.sh CORPUS_DIR INDEX_DIR LABEL RESULTS_DIR` runs: build, CorpusReport, BuildIndex (streaming, 8 partitions), measure-index, CompressionStudy, ExportTokens, StripesPMI (Hadoop local runner), RelatedTerms, ImportGraph, PageRank, EnrichJoins, assembles the index dir, bench-queries. Usage in `docs/pipeline.md`.
- First try failed at the PMI step: the script used the x86 `java` on the PATH. Fixed with the same homebrew `JAVA_HOME` fallback as `mvn.sh` and `run-local.sh`. The rerun was done after deleting the half-built index dir.
### Rerun on the 40-repo corpus (`data/corpus40/corpus`, new index dir, results to a temp dir)
Step wall times (s): build 15, report 3, buildindex 36, measure 111, compression 1, tokens 6, pmi 14, related 1, importgraph 8, pagerank 7, joins 10, bench 9.
Compared with the committed results of step 1: corpus-stats (all fields), compression, importgraph-stats, MapReduce counters, build.json counts, joins row counts, `stats.json`, `docs.tsv`, `content.bin`/`content.idx`, `repo_rank.tsv`, `repos.tsv` and `related-terms.jsonl` are identical. Only timings, `generatedAt`, the `indexDir` path, the expression ids in `join-plans/*.txt` and the sequence-file sync markers in `postings/part-*` (same total size) differ. The rerun's results files replaced the committed ones; `data/corpus40/index` is now the rerun (the old one is `index-prev`), tarball regenerated.
Latency (rerun): p50 17.5 ms, p95 51.9 ms, p99 108.1 ms (step 1 run: 20.3, 62.7, 120.9).

## 2026-12-10: phase 8 step 1, UI check on the 40-repo index
Ran the server on a scratch copy of `data/corpus40/index` (the index's own `results/` holds only 6 files; the copy has the repo `results/` added). Checked all three pages at 1280, 768 and 375 px, light and dark, plus keyboard.
- Intro line said "(pilot index)" whenever `/api/health` reports `subset: true`; now "(a subset, not all of GitHub)".
- `benchmarks.js` mapped every input label containing "pilot" to "pilot, 9 repos", so the 40-repo files were labelled right by luck and a `corpus-40-repos` input showed raw. The label is now built from the file's `input` (`pilot-9-repos` -> "pilot, 9 repos", `corpus-40-repos` -> "40 repos").
- Import graph section preferred the 9-repo cluster file over the 40-repo `importgraph-stats.json`; now it shows the 40-repo file and notes the cluster file as a different input. PageRank top five is read from `pagerank-top20.csv`.
- Build note called the served index "the pilot index"; it now says "the index served on this site".
- Stripes-only note pointed at the missing `mr-stripes-pilot.json`; it now lists `mr-stripes-corpus40.json`.
- Added the example query "IO effect" (Scala hits) next to the three Guava ones.
- Not fixed: the 9-repo inputs of `scaling.json`, `content-compression.json` and `cluster-importgraph-stats.json` are real and stay labelled "pilot, 9 repos".
- Screenshots in `docs/screenshots/` retaken with headless Chrome at 1280x800. `search-results.png` and `search-dark.png` were taken with a scratch override of `main.js` (not committed) that opens the first "Why this rank".

## 2026-12-10: phase 9 step 6, rate limit default and docker-smoke.sh
- `URSA_RATE_PER_MIN` default raised from 30 to 120: one UI search makes up to 3 rate-limited requests (`/api/search` plus `/api/related` for up to two terms), so 30 allowed about 10 searches a minute. `ServerConfigSpec` asserts the default; `docs/server.md` and `docs/deploy.md` updated.
- `results/.compression.json.crc` (a Hadoop checksum side file) was tracked; removed from the index and `results/.*.crc` added to `.gitignore` (CompressionStudy writes through the Hadoop local filesystem, which creates these).
- `scripts/docker-smoke.sh` replaces the hand-run docker numbers: it writes `results/docker-local.json`; `docs/deploy.md` now quotes only that file. Run on a copy of the corpus-40 tarball, one run on colima.
- `docker image inspect` and `docker images` give different sizes on this containerd store (204.7 MB compressed content vs 667MB unpacked); both are recorded and labelled.
- `docker stats --no-stream` takes about 1 to 2 s, so the 153-request run got 3 memory samples.
- Deleted the old local image `ursa:empty` (`ursa:empty2` did not exist).

## 2026-12-10: phase 7 step 3, fixes from the pipeline review
- Licence filter: `CorpusBuilder --permissive-only` now drops the files of non-permissive repos before its dedupe, so a permissive repo keeps a file it shares with an excluded repo in the same batch (it lost it before). `build-corpus-batched.sh` passes the flag to both jobs (default on, `-a` off) and rebuilds a batch built with other options (`build.opts`). The merge keeps its own filter. Excluded repos are recorded in the batch stats (`excludedRepos`, written only when non-empty, so a build without one is byte identical) and carried into the merged stats. The MergeCorpus test now builds its fixture through `CorpusBuilder`.
- `CorpusReport`: `reposFailed` = repo list minus indexed minus excluded (it was inflated by a rerun appending to `failed.txt`); `reposCloned` = `reposIndexed` + `reposExcluded`; excluded licences are in a new `excludedLicenseCounts` (`licenseCounts` still counts the indexed repos).
- `none` and `other` repos are excluded; documented in the script usage, `Config`, `docs/pipeline.md`. `repoLicense` picks the permissive licence when several licence files exist.
- `run-pipeline.sh` builds into `INDEX_DIR.tmp` and `RESULTS_DIR.tmp` and moves them into place only when every step passed; the copies are inside logged steps; the index `results/` gets every `.json` and `.csv`; a clear error when no log4j jar is in `cp.txt`. `measure-index.sh` cleans its work dir and prints the BuildIndex log on failure. `LABEL` is validated. `scripts/lib-java.sh` is the one JDK choice. `MergeCorpus` escapes repo and licence in its json. Tests for the `--label` of `StripesPMI` and `CompressionStudy`.
- `package-demo-index.sh` ships every results `.json` and `.csv` except `*-synthetic.*` and `*-fixture.*`.

- Verified: `run-pipeline.sh` on `data/corpus40/corpus` (scratch dirs) gives the same counts as the committed results (only timings and paths differ). A run with `-p abc` failed at buildindex and left no INDEX_DIR and no results dir; the rerun succeeded. `results/corpus-stats.json` got `reposIndexed: 40`, `reposExcluded: 0` and an empty `excludedLicenseCounts` from rerunning `CorpusReport`; nothing else in it changed.

## 2026-12-28: first score of `/api/usages`
- Index rebuilt from `data/corpus40/corpus` into a scratch directory (`data/usage-index`); its `docs.tsv` is byte identical to the served index. `repo_rank.tsv` and `repos.tsv` were copied over. The live index has no `imports.tsv` yet, so it answers 404 on `/api/usages` until it is rebuilt.
- `results/usage-score.json` (top 10): a listed file for 15 of 20 questions, mean share of listed files 0.508, mean reciprocal rank 0.386. The order and the question set were not changed after this run.
- The five misses: `Stream` shows `java.util.stream.Stream` while the listed files import `fs2.Stream`. `Resource` shows `cats.effect.Resource` while three listed files import `cats.effect.kernel.Resource` (a re-export). Two of the four `ObjectMapper` files import the `com.fasterxml` class and the shown name is the `tools.jackson` one. For `ImmutableList` and `Gen` the right name is shown and the listed files are matched, but ranked below 10 (the score file only records the top 10; checked by asking `/api/usages` for every file with `URSA_MAX_K` raised).

Reproduce:
```
bash scripts/mvn.sh -B -q -pl ursa-batch,ursa-server -am package dependency:build-classpath -Dmdep.outputFile=target/cp.txt
bash scripts/run-local.sh ca.uwaterloo.ursa.index.BuildIndex --input <corpus40>/corpus --output "$PWD/data/usage-index" --partitions 8
cp <corpus40>/index/repo_rank.tsv <corpus40>/index/repos.tsv data/usage-index/
scripts/score-usage.sh data/usage-index --method usages --label corpus-40-repos --output results/usage-score.json
```
`BuildIndex` deletes its `--output` directory first, so never point it at an index in use.

## 2026-12-28: hidden and renamed Scala names were credited through the wildcard
- `import a.b.{C => _, _}` and `{C => D, _}` leave `C` out of the wildcard, but the index kept no record of that, so a file using another `C` was listed under `a.b.C`. `imports.tsv` now has an `excluded` line for each such name; an index built before this needs a rebuild.
- After the rebuild and the reproduce steps above, `results/usage-score.json` came out byte identical.

## 2026-12-28: a better usages order was not found
Top 10, the same index and question set for every run.

| Order | Questions with a hit | Mean share | Mean reciprocal rank | File |
|---|---|---|---|---|
| before | 15 of 20 | 0.508 | 0.386 | `usage-score.json` |
| variant A (rejected) | 14 of 20 | 0.370 | 0.351 | `usage-score-variant-a.json` |
| variant B (rejected) | 14 of 20 | 0.398 | 0.333 | `usage-score-variant-b.json` |
| after | 15 of 20 | 0.508 | 0.386 | `usage-score-after.json` |

- The index was rebuilt with the reproduce steps above and the "before" score came out byte identical.
- Both ranked orders were worse, so the default order was put back; the "after" file is byte identical to "before". See `DECISIONS.md`.
- Rerun the "after" score with the reproduce steps, writing `--output results/usage-score-after.json`.

## 2026-12-28: usages order changed after review
The review failed the unchanged order: the task asks for short, clear, non-test code first. Same index and question set as the runs above.

The order was changed. The table first recorded here was superseded and has been removed; the current score is in the next entry.

- Several orders were tried to find it; see "usages order, short code first" in `DECISIONS.md`.


## 2026-12-28: the usages rules inside a repo
The second review found that a repo's own files were still ordered by token count and path. Same index and question set as the runs above.

| Order | Questions with a hit | Mean share | Mean reciprocal rank | File |
|---|---|---|---|---|
| before | 15 of 20 | 0.508 | 0.386 | `usage-score.json` |
| rules inside every repo (rejected) | 16 of 20 | 0.435 | 0.294 | `usage-score-in-repo.json` |
| after | 16 of 20 | 0.533 | 0.424 | `usage-score-after.json` |

- The rules now apply inside a repo only when the class is used in one repo. This "after" replaces the ones in the entries above.
- The one question it changes is `TypeSpec`, used only in `google/auto`: its first listed answer moved from rank 1 to rank 2.

## 2026-12-28: class usage page, blank lines lost in a hand selection
- Selecting a code block by script or by hand skipped empty lines, because an empty grid cell adds no newline to the selection. The usage page puts a `<br>` in each empty line. The search snippets and the file page were not changed.
- The 40-repo index still has no `imports.tsv`, so the page shows "built without import data" there until it is rebuilt. It was checked on a scratch copy built with the steps under "first score of `/api/usages`".

## 2026-12-28: a cut example line linked to the import line
- When every line using a class is over 300 characters and the name starts past the cut, the example line has no marks, and the file and GitHub links opened the import line. They now use the example's first line.
- Also fixed: focus dropped to the page while Retry ran, and an empty status message was hidden from screen readers.

## Home page (2026-12-28)
- Checked on a scratch index built from the 40-repo corpus (`data/usage-index`, not committed), in headless Chromium at 1280 and 375 px, light and dark, and by keyboard: home (normal, health failed, focused, empty submit), code search (idle, results), class usage from each example.
- The served 40-repo index has no `imports.tsv`. On it every home example answers "built without import data". It has to be rebuilt before this page goes live.
- Weak: on wide screens the right half of the home page is empty; "it" in the heading has no referent until the next sentence.
- Weak (usage page, not changed): the second `CacheBuilder` result has no usage line; a long class name breaks mid-word at 375 px.
- Not done: screen reader pass.

## 2026-12-28: GitHub links at the indexed commit
- Tests passed: `scripts/mvn.sh -B -q -pl ursa-batch,ursa-server -am test` (44, 55 and 94 tests in the three modules), `node --test ursa-server/src/test/js/*.mjs` (43) and `bash -n scripts/run-pipeline.sh`.
- No test covers the awk line of `make_ranks`. Run by hand on two made-up repos, it wrote `repos.tsv` in rank order with three columns, and an empty third column for the repo with no commit.
- Not checked: a full pipeline run, and opening a link in a browser.
- The current 40-repo index has two columns in `repos.tsv`, so its links stay on `HEAD` until it is rebuilt.

## 2026-12-29: close names when nothing is found
- Tests passed: `scripts/mvn.sh -B -q -pl ursa-server -am test` and `node --test ursa-server/src/test/js/*.mjs`.
- Run read-only on `data/index-with-imports` (the 40-repo corpus with import data). First suggestion for typos in code search: `tokne` to `token`, `respnse` to `response`, `imutablelist` to `immutablelist`, `loggerfactroy` to `loggerfactory`, `retyr backof` to `retry backoff`. In class usage: `Spliter` to `Splitter`, `Optoinal` to `Optional`, `Futur` to `Future`, `Stirng` to `String`. `getHttpRespnse` and `zzqxjvwk` got none. Every request tried answered within 1 s.
- Seen in headless Chrome at 1280 and 375 px, light and dark: typo, filter miss, typo with filter, dropped filter, no suggestion, class typo, wrong capitals, full class name. By keyboard: Tab reaches the first offer, Enter follows it and focus moves to the search box, Back restores the offers.
- Weak: after a typo the lower offers can be rare words that are close only in spelling (`towne` for `tokne`). Offers for a dropped filter repeat the same note on every row. Class usage can list both `String` and `string`. The count line still says "0 files" above "No files match". The first offer is 14 Tab presses from the top of the page.
- Not done: screen reader pass.

## 2026-12-29: quoted phrases
- Tests passed: `scripts/mvn.sh -B -q -pl ursa-server -am test` and `node --test ursa-server/src/test/js/*.mjs`.
- Measured with `scripts/bench-queries.sh` on the 40-repo index into `results/phrase-latency.json`. The load on the machine was high from other work. A second run under even higher load was stopped before it wrote the file.
- Served the 40-repo index with `scripts/start-server.sh` (read only): every phrase tried answered 200. File sizes and modification times under the index were the same before and after.
- Not done: the search page was not looked at in a browser.

## 2026-12-29: terminal command
- Tests passed: `scripts/mvn.sh -B -q -pl ursa-server -am test`.
- Ran `scripts/ursa` from another directory against local servers: search on the 40-repo index, usages on the local index with import data, and both commands with the server stopped. File sizes and modification times under both indexes were the same before and after.
- The 40-repo index has no import data, so `ursa usages` there prints the server's "no import data" message.
- Not done: no run against a remote or HTTPS server.

## 2026-12-29: terminal command, review fixes
- A class that no file imports now lists the server's close names, as the web page does.
- Removed the `ursa usages` sample from the README: no file in `results/` held its counts.
- Tests passed: `scripts/mvn.sh -B -q -pl ursa-server -am test`.
- Ran `scripts/ursa` again: search on the 40-repo index, the "no import data" message for usages, and the message with the server stopped.

## 2026-12-29: ursa open
- A background job in a shell script ignores Ctrl-C, so the script gives each child its own process group and stops the group on INT, TERM or HUP.
- `mktemp -d` on macOS can ignore `TMPDIR`, so the template names it.
- Tests passed: `scripts/mvn.sh -B -q clean package`, `node --test ursa-server/src/test/js/*.mjs`, `scripts/test-open-folder.sh`.
- Not done: no run on Linux, and no run on a large folder, so there are no timings.

## 2026-12-29: MCP server
- Tests passed: `scripts/mvn.sh -B -q -pl ursa-server -am package`.
- Ran `scripts/ursa mcp` with piped `initialize`, `tools/list` and `tools/call` messages against local servers, once from another directory: `search` on the 40-repo index, the "no import data" error for `usages` there, `usages` on the local index with import data, and the error with no server. File sizes and modification times under both indexes were the same before and after.
- Not done: no real assistant or MCP client was connected, so the tools were not tried by a model. The stateless `2026-07-28` messages are covered by tests only.

## 2026-12-29: production review
- Tests passed: `scripts/mvn.sh -B clean package`, `node --test ursa-server/src/test/js/*.mjs`, `scripts/test-open-folder.sh`, `scripts/test-clone-symlink.sh`.
- `scripts/score-usage.sh` on the local index with import data gave the same file before and after, for `--method usages` (also identical to `results/usage-score-after.json`) and `--method search`. The index was only read.
- Each new test was run against the old code first and failed there.
- `results/explain-latency.json` compares `/api/explain` on the old and new server jar.
- README from a fresh local clone: build, both script checks, page tests, `ursa open ursa-common/src/main/scala`, the home page, a search and a usages query. The Maven cache was not empty.
- Not done: no page was looked at in a browser, no Docker build, no cluster run, no run on Linux.

## 2026-12-29: production review, fix round 1
- `results/phrase-latency.json` still named a local index folder; the field is removed and `PublishedResultsSpec` checks every result file.
- Also fixed: a folder that can be listed but not entered stopped the corpus build; a `stats.json` that is not an object ended in a stack trace; a very large `URSA_TIMEOUT_MS` was refused.
- The tests for the result file, the folder and the timeout failed before their fix. The `stats.json` test was written with its fix and was not run against the old code.
- Passed: `scripts/mvn.sh -B clean package`, the page tests, both script checks. `scripts/score-usage.sh --method usages` on the local index with import data: 16 of 20, 0.533, 0.424, as in `usage-score-after.json`.

## 2026-12-30: search speed
- `scripts/search-speed.sh` on the 40-repo index with import data, `before` on 86e7810 and `after` on e194aaf, 3 repeats each. Numbers, machine and load averages are in `results/search_speed.json`.
- Phrases had the highest p95 before (about 2.3 s; usages about 0.18 s, search about 0.05 s).
- Profile: temporary timers in a throwaway program, warm second round, one thread, not committed and not a result file. For `"the return of"`, `"class public"`, `"if (this == o)"`, `"return this;"` and `"Exception"`, each with about 10,000 to 12,000 candidate files: regex 1.2 to 1.65 s, unzip about 0.27 s, file open and read 0.16 to 0.22 s, postings decode under 5 ms. `"the"` differs: it matches near the start of most files, so read and unzip dominate. Scoring and snippets were not timed on their own.
- Looking for the first word with `indexOf` and trying the pattern there took 40 to 75 ms for the five slow phrases, with the same hit counts.
- Load average at the start of a repeat was 2.9 to 5.1 before and 4.3 to 6.8 after, from other programs. The higher load after works against the change, so the runs were not repeated.
- `scripts/score-usage.sh` gave the same file before and after for `--method search` and `--method usages`. File sizes and modification times in the index did not change.
