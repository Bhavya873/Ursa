# Ursa

Ursa is a distributed code search engine for open-source Java and Scala. A Spark and Hadoop batch pipeline builds a compressed inverted index and an import graph, and a small Scala server answers queries ranked by text relevance and by how widely a file is imported. The corpus is 40 repos (26 Java, 14 Scala, listed in `eval/repos-40.txt`).

## Screenshots

![Search for "loading cache" with the "Why this rank" panel open](docs/screenshots/search-results.png)

Search for `loading cache`, with "Why this rank" open on a hit.

![How it works page](docs/screenshots/how.png)

The "How it works" page walks through the pipeline.

![Benchmarks page](docs/screenshots/benchmarks.png)

The Benchmarks page shows the files in `results/`.

The home page takes a class name and shows how indexed projects use it (`docs/screenshots/home.png`; this needs an index with import data). The other pages are Code search, Class usage, How it works and Benchmarks. There is a dark mode, for example `docs/screenshots/search-dark.png`.

## Problem, solution, technical solution

| | |
|---|---|
| **Problem** | Keyword search over a large code corpus means scanning every file. Raw postings take a lot of space, and plain keyword counts rank utility files above widely used libraries. |
| **Solution** | Pre-compute a compressed inverted index over open-source Java/Scala repos with a distributed batch pipeline. Rank by text relevance and by how widely a file is imported. Answer queries from the index. |
| **Technical solution** | Scala/Spark on HDFS builds a gap + variable-length encoded inverted index (A3). Hadoop MapReduce computes pairs/stripes co-occurrence and PMI for related terms (A1). Iterative PageRank runs over the import graph (A4). Spark joins enrich file metadata (A6). A thin BM25 x PageRank server and a plain HTML/CSS UI sit on top. |

## Architecture

```
git clones -> Spark corpus job -> HDFS Parquet
  -> Spark index job -> HDFS index + stats  -> demo index (GitHub Release)
  -> MapReduce related terms
  -> PageRank (import graph)
  -> Spark joins (metadata + rank)
  -> Scala server (BM25 x PageRank) -> HTML/CSS UI -> Railway
```

Modules: `ursa-common` (tokenizer, postings codecs, BM25, shared by batch and server), `ursa-batch` (Spark and MapReduce jobs), `ursa-server` (HTTP server and static UI, no Spark dependency).

## CS451 concept map

| Part of Ursa | Reuses | Concept |
|---|---|---|
| Related terms by co-occurrence and PMI (MapReduce) | A1 `PairsPMI` / `StripesPMI` | pairs vs stripes, combiners, PMI |
| Corpus cleaning, index build, tuning, Spark PMI cross-check | A2 Spark | RDDs, partitioning, shuffle |
| Inverted index, gap + `VLong` / `VInt` encoding, boolean retrieval | A3 `BuildInvertedIndexCompressed` | postings, compression, SequenceFile |
| PageRank over the file import graph | A4 `PageRank` | iterative computation, dead-end mass, `cache()` |
| File and repo metadata enrichment | A6 `Q1` / `Q5` | reduce-side `cogroup` vs broadcast vs SQL joins |

A5 (ML at scale) and A7 (streaming) are not used.

## Quick start

You need JDK 17 and Maven. The tests of the web pages also need Node 18 or later, and `scripts/test-open-folder.sh` needs `curl` and `lsof`. Docker is only needed for the cluster and the demo image. `scripts/mvn.sh` picks a JDK 17 (on Apple Silicon, an arm64 one).

```bash
git clone <this repo> ursa && cd ursa
scripts/mvn.sh -B clean package                 # build and run the Scala tests
scripts/ursa open ursa-common/src/main/scala    # index a folder (here Ursa's own code) and serve it
```

Then open <http://127.0.0.1:8080>, or in a second terminal:

```bash
scripts/ursa search tokenize         # code search
scripts/ursa usages ArrayBuffer      # how the folder uses a class
```

The other checks:

```bash
node --test ursa-server/src/test/js/*.mjs
scripts/test-open-folder.sh       # ursa open and the server's startup errors, from start to search
scripts/test-clone-symlink.sh     # the corpus clone script
```

## Search your own folder

`scripts/ursa open ~/code/my-project` indexes the `.java` and `.scala` files of one folder in Spark local mode, with no cluster, and serves them at `http://127.0.0.1:8080` until Ctrl-C (`PORT` changes the port; set `URSA_URL` to match for the terminal command). It prints the address and does not open a browser.

- Your code stays on this machine: the server and Spark listen on loopback only. The first run may download build dependencies, but no code is sent out.
- Skipped: other file types, `vendor`, `node_modules`, `target`, `build`, `.git`, symlinks, files over 1 MB, binary, generated and minified files, exact duplicates of another file, and files that cannot be read (their number is printed).
- The index is kept in a temporary directory and deleted on exit, so every run indexes again. Changes made while it runs are not picked up.
- Results have no GitHub links, and there are no related terms or ranking by imports.

## The full corpus

Reproduce the corpus and every file in `results/`:

```bash
# 1. clone and build the 40-repo corpus in batches (permissive licences only, resumable)
scripts/build-corpus-batched.sh -k -f eval/repos-40.txt -b 10 -w data/corpus40/work -o data/corpus40/corpus
# 2. everything after the corpus build, in local Spark mode, no cluster needed
scripts/run-pipeline.sh -r eval/repos-40.txt -f data/corpus40/work/failed.txt \
  -m mr-stripes-corpus40.json data/corpus40/corpus data/corpus40/index corpus-40-repos results
```

`scripts/run-pipeline.sh` runs the index build, compression study, MapReduce related terms, import graph, PageRank, joins and the query benchmark. The steps and outputs are in `docs/pipeline.md`.

The `cluster-*.json` and `scaling.json` results come from a local cluster (HDFS with 1 NameNode and 2 DataNodes, Spark standalone with a master and 2 workers, all in `docker compose` on one host):

```bash
scripts/cluster-up.sh                  # starts HDFS and Spark, waits until both workers are up
scripts/submit.sh <Class> [args...]    # submits a class from the shaded jar; see the header of the script
scripts/cluster-down.sh [-v]           # stops it; -v also deletes the HDFS volumes
```

A single job in Spark local mode: `scripts/run-local.sh <fully.qualified.Class> [args...]`.

## Run the server locally

`ursa open` above builds its index for one run. To serve an index you keep, such as `data/corpus40/index` from the steps above:

```bash
scripts/mvn.sh -B -q -pl ursa-server -am package -DskipTests
URSA_INDEX_DIR=data/corpus40/index PORT=8080 scripts/start-server.sh
curl localhost:8080/api/health
```

`scripts/start-server.sh` is the single place that holds the start command. Environment: `PORT` (default 8080), `HOST` (default 0.0.0.0), `URSA_INDEX_DIR` (default `./index`), `JAVA_OPTS` (default `-Xmx384m`). The server stops with one line naming the problem when a setting is bad, the index is missing or the port is taken. All settings and the HTTP API are in `docs/server.md`.

## Use it from the terminal

`ursa` asks a running server (`ursa open` or the one above) and prints repository, path, line numbers and code.

```bash
scripts/mvn.sh -B -q -pl ursa-server -am package -DskipTests
export PATH="$PWD/scripts:$PATH"
ursa search retry backoff     # code search
ursa usages Splitter          # how projects use a class, by simple or full name
ursa usages Splitter --json   # the server's answer unchanged, fields in docs/server.md
```

`URSA_URL` sets the server address (default `http://localhost:8080`). The shell removes quotes, so write a phrase as `ursa search '"new Token"'`. `usages` needs an index with import data. The exit code is 0 for an answer, also when nothing is found. Failures print one line on stderr and exit with another code.

## Use it from an AI assistant
`ursa mcp` is a local [MCP](https://modelcontextprotocol.io) server over stdio, so an assistant can look up real code before writing its own. It asks a running Ursa server, so start one first (see above).
```
scripts/mvn.sh -B -q -pl ursa-server -am package -DskipTests
claude mcp add ursa -- /absolute/path/to/scripts/ursa mcp   # Claude Code; other MCP clients take the same command
```
It offers two read-only tools:

| Tool | Argument | Answer |
|---|---|---|
| `search` | `query` | files that match the words, with repository, path, line numbers and code |
| `usages` | `class` | how many files and repositories import the class, with example code; needs an index with import data |

The answers are the same text that `ursa search` and `ursa usages` print. A tool answer is at most 20,000 characters. A longer one is cut, and ends with a note that asks for something narrower. `URSA_URL` sets the server address (default `http://localhost:8080`); with Claude Code, add `-e URSA_URL=<address>` before the `--`.

## Demo index

The demo serves the index built from the 40-repo corpus. To package one:

```bash
scripts/package-demo-index.sh path/to/index-dir ursa-demo-index.tar.gz
# optional extras picked up if present: results/*.json, related-terms.jsonl, repo_rank.tsv, repos.tsv
gh release create demo-index-v1 ursa-demo-index.tar.gz --title "Ursa demo index v1" --notes "40-repo demo index."
```

## Deploy on Railway

One container, no database. The Docker build downloads the demo index from a public GitHub Release (`INDEX_URL`). The steps, the variables to set and a local Docker test are in `docs/deploy.md`.

## Results

Every number below comes from a file in `results/`; the Source column names it. The Input column is that file's `input` or `label` field. The files hold exact values; here times are rounded to one decimal and ratios to two decimals. Corpus-40 rows come from the 40-repo run (local Spark mode, one laptop). Rows labelled pilot (`pilot-9-repos`), synthetic or cluster were not rerun on the 40 repos and are not comparable with the corpus-40 rows.

| Measurement | Value | Input | Source |
|---|---|---|---|
| Repos in corpus | 40 cloned, 0 failed | corpus-40-repos | `corpus-stats.json` |
| Licences | 31 Apache-2.0, 7 MIT, 2 BSD | corpus-40-repos | `corpus-stats.json` |
| Files seen / kept / dropped | 22,482 / 21,012 / 1,470 (1,391 of the dropped are duplicates) | corpus-40-repos | `corpus-stats.json` |
| Corpus size, kept | 148,421,610 bytes (159,379,021 seen) | corpus-40-repos | `corpus-stats.json` |
| Index | 21,012 docs, 364,609 terms, 4,660,129 postings | corpus-40-repos | `build.json`, `compression.json` |
| Index build time, streaming strategy (8 partitions) | 45.5 s build, 46.8 s wall | corpus-40-repos | `build.json` |
| Index build time, A3 strategy (8 partitions) | 51.3 s build, 52.7 s wall | corpus-40-repos | `build.json` |
| Postings held in memory at once, A3 / streaming | 738,414 / 20,950 | corpus-40-repos | `build.json` (`maxHeldPostings`) |
| Peak execution memory, A3 / streaming | 88,655,750 / 104,854,972 bytes | corpus-40-repos | `build.json` (`peakExecutionMemoryBytes`) |
| Index size: raw 8-byte ids | 55,921,548 bytes, 12.00 bytes per posting | corpus-40-repos | `compression.json` |
| Index size: gap + fixed ints | 37,645,641 bytes, 8.08 bytes per posting, 1.49x smaller | corpus-40-repos | `compression.json` |
| Index size: gap + `VLong` / `VInt` | 10,522,137 bytes, 2.26 bytes per posting, 5.31x smaller | corpus-40-repos | `compression.json` |
| Snippet text, `content.bin` + `content.idx` vs `content.jsonl` | 11,477,588 vs 50,770,272 bytes, ratio 4.42; 1,000 random reads, median of 3 runs: 46,044 vs 5,636,523 microseconds | pilot-9-repos | `content-compression.json` |
| MapReduce stripes PMI (Hadoop local runner) | job 1 1.6 s, job 2 11.5 s; map output 407,733,731 bytes; 372,240 reduce output records | corpus-40-repos | `mr-stripes-corpus40.json` |
| MapReduce pairs vs stripes, job 2 time | pairs 19.5 s, stripes 5.6 s | synthetic (12,000 lines) | `mr-pairs-vs-stripes.json` |
| MapReduce pairs vs stripes, job 2 map-output bytes | pairs 241,816,720, stripes 134,046,610 | synthetic (12,000 lines) | `mr-pairs-vs-stripes.json` |
| MapReduce stripes PMI on the docker cluster | job 1 17.3 s, job 2 36.7 s; 111,770 reduce output records | cluster (pilot data on HDFS) | `cluster-pmi-metrics.json`, `cluster-proof.json` |
| Import graph edge coverage | 0.46: 86,515 resolved edges from 186,281 import statements (8,523 wildcard and 91,107 external imports unresolved) | corpus-40-repos | `importgraph-stats.json` |
| Import graph edge coverage, cluster run | 0.34 | pilot-9-repos | `cluster-importgraph-stats.json` |
| PageRank top 20 files | all 20 are in the file; first three: `google/guava` `GwtCompatible.java` (0.023), `assertj/assertj` `Assertions.java` (0.014), `assertj/assertj` `util/Preconditions.java` (0.011) | corpus-40-repos | `pagerank-top20.csv` |
| Query latency p50 / p95 / p99 | 17.5 / 51.9 / 108.1 ms (mean 23.0, max 108.7) | corpus-40-repos | `query-latency.json` |
| Quoted phrase latency p50 / p95 | 140.9 / 662.5 ms, was 520.3 / 2309.9 ms (44 phrases, many chosen to be slow; median of 3 runs; in-process, excludes HTTP) | corpus-40-repos | `search_speed.json` |
| Index build, 1 worker (2 cores) vs 2 workers (4 cores), 4 partitions | median 60.3 s (3 runs) vs 42.9 s (2 runs) | pilot-9-repos, cluster | `scaling.json` |

Query latency is in-process, single thread, warm JVM, and excludes HTTP and the network (the file's `note`). It covers 51 queries from `eval/queries.txt`, 1 warm-up pass and 5 timed passes (255 samples), `k` 10, AND mode, on an 8-core arm64 JVM with a 1 GB heap. It is the time of `Searcher.search`, not of a request to the deployed server.

Join timings in milliseconds (median of 3 runs) on the Parquet input (`joins.json`, corpus-40-repos, `local[4]`, 8 shuffle partitions). The same file also has a text-input run.

| Question | cogroup | broadcast | SQL |
|---|---|---|---|
| Q-A: files per licence | 139 | 60 | 102 |
| Q-B: bytes and files per repo, with rank | 50 | 55 | 95 |
| Q-C: average file size by language and licence | 68 | 50 | 105 |
| Q-D: top files by repo rank over a size threshold | 64 | 38 | 85 |

Left out: partition memory before and after in-partition aggregation (`BuildIndex` has no such switch, so the build rows above compare the A3 and streaming strategies instead), 3 runs of the 2-worker config and the 8 and 16 partition configs (`scaling.json` lists them as not run), and Docker image size and memory (see `docs/deploy.md`).

The scaling runs are on one laptop where the workers, the driver and the emulated HDFS nodes share the same cores. The run-to-run spread is large (1 worker: 43.9 to 63.2 s), so the two-worker speedup is a weak estimate and not a multi-machine result. `cluster-proof.json` records that both workers ran an executor on 2 cores and that HDFS had 2 live DataNodes at replication 2.0.

## Limitations

- The index covers 40 chosen repos, not all of open source.
- The cluster is `docker compose` on one host with shared cores, so scaling numbers are single-host and not a real multi-machine result. The scaling, cluster and snippet-compression rows use the 9-repo pilot, and the pairs vs stripes rows use synthetic input.
- No regex search.
- A quoted phrase is checked by reading the files that hold its words (the index stores no positions), so phrases of common words are the slowest searches. Part of an identifier is not matched.
- The import graph is resolved by path suffix and misses wildcard and static imports; edge coverage is 0.46 on the 40 repos.
- Java and Scala only. The index is rebuilt in full by a batch job; there is no incremental update.

## Licence and attribution

Ursa's own code is under the MIT licence (`LICENSE`). Indexed snippets keep the licences of their own repos: only repos whose licence is Apache-2.0, MIT or BSD are indexed (`MergeCorpus --permissive-only`), and search results show the repo, path, licence and a link to the source for every snippet. Ursa is a course-derived project: the index format and job structure adapt CS451 (University of Waterloo) assignment code, and adapted functions are marked in comments.
