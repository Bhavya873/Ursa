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
