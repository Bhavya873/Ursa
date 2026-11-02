# Ursa: distributed code search engine (implementation guideline)

Ursa is named after the constellation used to guide travellers. It is a distributed code search engine built on the Hadoop/Spark stack from CS 451 (Data-Intensive Distributed Computing). It indexes a large corpus of open-source code, keeps the index fresh through a streaming pipeline, serves low-latency queries from sharded nodes, ranks results with several signals, and exposes itself to LLM agents as a tool.

This file is the single source of truth for building Ursa. A coding agent (Claude Sonnet) will implement it later, one phase at a time. Read "How to use this guideline" first.

---

## 0. How to use this guideline (rules for the implementing agent)

1. Work phase by phase, in order. Do not start a phase until the previous phase's acceptance checks pass.
2. Inside a phase, do steps in order. After each step: run the tests named in the step, then `git commit` with a message `phase-N step-M: <what>`.
3. Never invent measurements. Every number that appears in README, docs or resume text must come from a file in `results/` produced by a script in this repo. If a benchmark is not run yet, write "TBD", not a guess.
4. Record every non-obvious choice in `docs/DECISIONS.md` (date, choice, alternatives, reason). Record every problem and fix in `docs/LOG.md`.
5. Verify library and tool versions at implementation time (they change). Pin what you choose in `pom.xml` / Terraform, and note it in `docs/DECISIONS.md`. Versions named below are starting points, not guarantees.
6. The user's CS 451 assignment code (A0 to A7) lives at `/Users/bhavyamodi/Developer/School Course Work/CS451/cs451-w26` (the path has spaces; quote it in shell commands) (Maven project, sources in `src/main/java/ca/uwaterloo/cs451/a0 ... a7`). In Phase 0, copy it read-only into `course-code/` (exclude `.git`). Section 2b lists every file, what it does, how much to trust it, and the coding style to follow. Adapt it where a phase says "reuse"; do not rewrite from scratch what already works. Two assignments scored poorly (A6: 39/100, A7: 6.5/30), so treat that code as untrusted: write a test before reusing any of it.
7. Stop and ask the user before any of these (do not assume approval):
   - `terraform apply`, creating any cloud resource, or anything that spends money
   - using AWS credentials, a GitHub token, or any API key (ask the user to supply them via environment variables; never write secrets to files or commits)
   - deleting data outside this repo
   - changing the scope or the stack in this file
8. Keep the code readable: small files, one responsibility each, tests next to the module. Follow the existing style of this repo once it has one.
9. Prefer measurement over assumption. Where this file gives a performance "target", it is a goal to check, not a promise. Report the real result either way.

---

## 1. Goals and non-goals

### Goals
- Index a large public code corpus with a Spark-built, compressed, positional inverted index (A3).
- Keep the index fresh within seconds of a new commit using Kafka and Spark Structured Streaming (A7 concepts).
- Serve queries from sharded, replicated nodes with scatter-gather, caching and top-k early termination (WAND).
- Rank with BM25, a dependency-graph PageRank (A4), hybrid semantic retrieval, and a learned re-ranker (A5).
- Use relational operations (A6) for repo metadata enrichment, and one Hadoop MapReduce job (A1) running on YARN.
- Prove scaling with a Spark executor-count experiment, and prove quality and speed with a benchmark against Zoekt.
- Expose search to LLM agents through an MCP server and measure whether it helps versus plain grep.
- Ship a web demo, a README with real numbers, and resume-ready bullets.

### Non-goals
- Not a replacement for GitHub search. Not regex or arbitrary substring search (Zoekt covers that; we compare against it).
- No user accounts, no write APIs for code, no private repositories.
- No claims of novelty. The value is the engineering, the measurements, and the honest comparison.

---

## 2. Decisions already made by the user

| Topic | Decision |
|---|---|
| Name | `ursa` (folder `Desktop/projects/ursa`) |
| Stack | Scala throughout the core (Spark, indexer, servers, load tools). Same toolchain as the course project: Maven, Scala 2.12.20, Java 1.8 target, the `io.bespin:bespin:1.0.6` dependency, Scallop for command-line options, log4j for logging (see section 2b). |
| Scope | Full plan (all phases below) |
| Environment | Cloud cluster. Assume AWS (EMR for Spark/YARN/HDFS, S3 for durable index, EC2 for Kafka and serving). If the user prefers another cloud, change only Phase 9 and `infra/`. |
| Small exceptions to "Scala only" | Embedding generation (Python, Phase 11), the MCP wrapper and agent evaluation harness (TypeScript or Python, Phase 13), the web UI (plain HTML/JS). Everything else is Scala. |

Development flow: build and test every phase locally first (Docker Compose, Spark local mode), then deploy to the cloud in Phase 9. Do not skip local testing to save time.

---

## 2b. Course code and coding style (reuse this)

Source: `/Users/bhavyamodi/Developer/School Course Work/CS451/cs451-w26` (verified to exist on 2026-11-02; the old `latex/cs451` path did not). Copy it into `course-code/` in Phase 0 and treat the copy as read-only reference. Ursa's own code is written in the same style, in Ursa's own packages.

### Build facts (from the course `pom.xml`)
- Maven, `groupId ca.uwaterloo.cs451`. Scala 2.12.20. Java source/target 1.8.
- `maven-scala-plugin` compiles Scala (the course keeps Scala files under `src/main/java/...`; Ursa should use `src/main/scala/...`, same plugin).
- `maven-shade-plugin` builds one fat jar at `package`, with the signature/license `excludes` filter (needed on macOS, keep it).
- The only declared dependency is `io.bespin:bespin:1.0.6`. It brings Spark, Hadoop, Scallop, log4j, the Bespin `Tokenizer` and the `tl.lin` data structures (for example `HMapStFW`) in transitively. In Phase 0, run `mvn dependency:tree` and record the exact Spark and Hadoop versions in `docs/DECISIONS.md`, then choose an EMR release that matches them.
- Jobs run with `spark-submit --class <fully.qualified.Object> target/<jar> --input ... --output ...`; the Hadoop job (A1) runs with `hadoop jar` / `yarn jar`.
- Ursa uses a parent `pom.xml` with three modules: `ursa-common` (tokenizer, codecs, shared types), `ursa-batch` (all Spark and Hadoop jobs, shaded jar, same pom setup as the course), and `ursa-server` (shards, coordinator, API; no Spark dependency, so its dependencies do not clash with Spark's). Package root: `ca.uwaterloo.ursa.<area>`.

### What is in the course code

| Assignment | Files | What it does | Used in Ursa | Course grade (trust level) |
|---|---|---|---|---|
| A0 | `WordCountSimple.java`, `PerfectX.java` | Hadoop warm-up | Phase 0 smoke test | 20/20 |
| A1 | `PairsPMI.java`, `StripesPMI.java` | Hadoop MapReduce PMI; two chained jobs (job 1 counts, job 2 reads job 1's output as side data in the reducer's `setup`); combiners; args4j options | Phase 4 | 35/35 |
| A2 | `Config.scala`, `PairsPMI.scala`, `StripesPMI.scala`, `ComputeBigramRelativeFrequency*.scala` | Same ideas in Spark RDDs; broadcast of word counts; shared `Conf` with `numExecutors`, `executorCores`, `executorMemory` options applied to `SparkConf` | Phases 4, 9 | 40/40 |
| A3 | `BuildInvertedIndexCompressed.scala`, `BooleanRetrievalCompressed.scala`, `BooleanQuery.scala`, `CheckPostingFormat.scala` | Inverted index: docId via `zipWithIndex`, `RangePartitioner` + `repartitionAndSortWithinPartitions`, postings as (docId gap `VLong`, term frequency `VInt`) bytes, saved as a SequenceFile of `Text -> BytesWritable`. Query side: `Expr` AST (`Term`, `And`, `Or`), `PostfixParser`, query broadcast, `mapPartitions` over index partitions, set intersect/union. | Phases 2, 3, 6 | 50/50 |
| A4 | `PageRank.scala`, `PersonalizedPageRank.scala` | Iterative PageRank on adjacency lists; `HashPartitioner` + `cache()`; dead-end mass redistributed; personalised version with source nodes | Phase 5 | 40/40 |
| A5 | `TrainSpamClassifier.scala`, `ApplySpamClassifier.scala`, `ApplyEnsembleSpamClassifier.scala` | SGD logistic regression on a single learner partition (dummy key `451`, `groupByKey(1)`), optional shuffle, model saved as text; ensemble apply | Phase 12 | 60/60 |
| A6 | `Q1` to `Q6.scala`, `Q5-*.csv` | TPC-H questions with RDD `cogroup` joins (reduce-side), text vs Parquet input, `sortBy`, `collect` | Phase 5b | 39/100. Per the marks file only Q1 and Q5 passed (Q1 5/5 pts, Q5 7/7); Q2, Q3, Q4, Q6 and Q7 scored 0 on both Linux and Datasci, in text and Parquet. Treat only Q1 and Q5 as reusable; rewrite the rest against known TPC-H answers. |
| A7 | `EventCount`, `RegionEventCount`, `TrendingArrivals.scala` | Spark Streaming (DStream): `queueStream` mock input with `ManualClock`, `reduceByKeyAndWindow`, `mapWithState`, checkpointing, a `StreamingListener` that stops after N batches | Phase 7 (concepts only; rewritten in Structured Streaming) | 6.5/30 (do not trust) |

### Coding style to follow (observed in the course code)
- One `object` per runnable job with `def main(argv: Array[String])`. Package declared at the top.
- Logging: `val log = Logger.getLogger(getClass().getName())` (log4j 1.x), and `log.info(...)` once per command-line argument at the start of `main`.
- Options: a nested `class Conf(args: Seq[String]) extends ScallopConf(args)` with `mainOptions = Seq(...)`, `opt[String](descr = "...", required = true)`, defaults with `default = Some(...)`, and `verify()` last. Shared options go in a shared `Conf` (as `a2/Config.scala` does). Executor options are applied to `SparkConf` only `if (args.numExecutors.isSupplied)`.
- Spark setup: `new SparkConf().setAppName("...")`, `new SparkContext(conf)`, `sc.setLogLevel("warn")`.
- Output hygiene: delete the output directory at the start with `FileSystem.get(sc.hadoopConfiguration).delete(new Path(args.output()), true)`.
- RDD API with pair RDDs: `flatMap`, `reduceByKey`, `mapPartitions`, `partitionBy(new HashPartitioner(n))`, `cache()` / `unpersist()`, `broadcast`, `cogroup`, `RangePartitioner`, `repartitionAndSortWithinPartitions`, `sortBy(...).take(n)`.
- Structure: small named helper functions at object level (each does one thing: parse, build a posting, compress, query one partition), with `main` only wiring them together.
- Comments: plain lowercase sentences above each step (`//get the postings of the query words`). Pattern matching with `case (a, b) =>`. `if / else` blocks rather than clever one-liners. Descriptive variable names (`wordFreqMap`, `sortedPostingIdFreq`, `partitionedDocs`).
- Hadoop (Java) jobs: `extends Configured implements Tool`, nested `private static final class` Mapper/Combiner/Reducer, `args4j` `@Option` fields, `Logger LOG`, chained jobs with an HDFS temp path for side data, job memory settings set on the job configuration.
- Use the Bespin helpers: `object X extends Tokenizer` for text; `HMapStFW` for stripes.

### What NOT to copy
- The course code has no tests. Ursa adds tests (ScalaTest) for everything it reuses, before changing it.
- Duplicated blocks (for example A6 `Q5` repeats the whole join chain for text and Parquet). Factor shared logic into one function.
- A3 index build collects a whole partition into memory (`.toList`, `groupBy`). Fine for the course data, not for a large corpus; Phase 3 replaces it with a sorted, streaming merge (see Phase 3).
- A3 query path runs a full Spark job per query. That is fine for a demo of boolean retrieval but cannot give millisecond latency, so Ursa serves from dedicated shard servers instead (Phase 6) and keeps the Spark query path only as a correctness oracle.
- Hard-coded names like `temp-a1-b3modi`, `println` used for diagnostics, and typos in comments or log strings. Use config values and `log`.
- When a function is copied or adapted, keep its name where sensible and add a one-line comment, for example `// adapted from course A3 BuildInvertedIndexCompressed.postCompression`. Add the origin to `docs/DECISIONS.md`.

### Conflicts between the course code and this plan, and how they are resolved
| Topic | Course code | Resolution |
|---|---|---|
| Build tool | Maven | Maven (the earlier sbt plan is dropped) |
| Streaming | Spark Streaming (DStream), A7 | User decision: use Structured Streaming (Phase 7). A7 is a concept reference only (micro-batches, checkpoints, mock input), not code to copy. |
| Index format | VLong gap + VInt tf, SequenceFile, no positions | Ship this as format v1 first. Build the blocked, positional, memory-mapped format v2 afterwards and benchmark v1 against v2 (sections 5, Phases 6 and 10). Phrase queries need positions, so they work on v2 only. |
| Tokenizer | Bespin `Tokenizer` (English text) | Write a code-aware tokenizer in `ursa-common` (Phase 2); keep Bespin's for plain text and the MapReduce job. |
| Query language | Postfix boolean (`a b AND`) | Keep the `Expr` AST and `PostfixParser` for the CLI and tests; add a user-facing parser that builds the same AST (Phase 6). |

---

## 3. Architecture

```
BACKGROUND PIPELINE
 GitHub (corpus clone + live events)
   -> Kafka (topics: file-changes, index-manifest)
   -> Spark: batch builder (full index) + Structured Streaming (delta segments)
   -> HDFS (working data on EMR) -> S3 (durable index segments + manifest)

QUERY PATH
 Browser -> API/Coordinator (cache, parse, fan-out)
         -> N shards x R replicas (mmap segments, WAND top-k)
         -> Coordinator merges, re-ranks (PageRank, hybrid, LTR), fetches snippets
         -> Browser shows hits + latency + shard health
```

Key design choices (record in `docs/DECISIONS.md` on Phase 0):
- Document-partitioned index: a file is assigned to shard `abs(docKey) % numShards`. Every query goes to every shard (scatter-gather); each shard returns its local top candidates. Simple, and fails gracefully (a down shard loses a slice of results, not whole terms).
- `docKey` = stable 64-bit hash of `repo + "/" + path`. It is the document's identity across segments. A newer segment's version of a `docKey` supersedes older ones; deletes are tombstones.
- Global BM25 statistics (N, average length, per-term document frequency) are computed once in Spark and embedded in each segment, so scores are comparable across shards.
- Segments are immutable. Shards load a `manifest` that lists the active base segment plus delta segments. Compaction produces a new base generation and an atomic manifest switch.
- Path and symbol tokens go in the same postings file with prefixes `p:` (path tokens) and `s:` (declared symbol names) so there is one index structure, not several fields.

Component table:

| Component | Module | Language | Runs on |
|---|---|---|---|
| Shared code (tokenizer, codecs, segment IO) | `common` | Scala | everywhere |
| Corpus fetcher and ingest tools | `tools` | Scala | laptop / EC2 |
| Batch index builder, stats, enrichment | `indexer` | Scala (Spark) | EMR |
| Co-occurrence MapReduce job | `mapreduce` | Scala/Java (Hadoop) | EMR (YARN) |
| Dependency graph and PageRank | `graph` | Scala (Spark) | EMR |
| Streaming delta builder | `streaming` | Scala (Spark Structured Streaming) | EMR or EC2 Spark |
| Shard server, coordinator, REST API | `server` | Scala | EC2 |
| Re-ranker training and features | `ranker` | Scala (Spark MLlib) | EMR |
| Load generator, eval harness, benchmarks | `tools` | Scala | EC2 / laptop |
| Embedding generation | `embeddings/` | Python | GPU or CPU instance |
| MCP server and agent eval | `mcp/`, `agent-eval/` | TypeScript or Python | laptop |
| Web UI | `ui/` | HTML/JS | served by API |
| Infra | `infra/` | Terraform, Docker Compose | n/a |

---

## 4. Repository layout (create in Phase 0)

```
ursa/
  GUIDELINE.md  CLAUDE.md  README.md
  pom.xml                        # parent Maven pom (same setup as the course project)
  ursa-common/  ursa-batch/  ursa-server/      # Maven modules; packages ca.uwaterloo.ursa.<area>
                                 # areas: common, indexer, graph, mapreduce, streaming, server, ranker, tools
  embeddings/  mcp/  agent-eval/  ui/
  infra/terraform/  infra/compose/
  scripts/                       # bash entry points, one per task
  eval/                          # query sets, relevance labels
  results/                       # JSON/CSV outputs of every benchmark (committed)
  docs/                          # DECISIONS.md, LOG.md, architecture.md, index-format.md
  course-code/                   # user's A1..A7 code (reference)
  data/                          # gitignored; local corpus and indexes
```

`results/` files are the only allowed source for numbers in README and resume text.

---

## 5. Index format specification (used by Phases 2, 3, 6, 7)

Write this into `docs/index-format.md` in Phase 2 and keep it in sync.

Format versions: **v1** is the course (A3) format, a SequenceFile of `Text term -> BytesWritable postings`, where postings are a run of (docId gap as Hadoop `VLong`, term frequency as Hadoop `VInt`), with no positions. Build and serve v1 first, because the course code already does most of it. **v2** is the format specified below (blocked, positional, memory-mapped, with skip data and block maxima). Build v2 after v1 works end to end, put both behind one `IndexReader` trait, and benchmark them against each other. Everything below this note describes v2.

All integers little-endian. Variable-length integers use the standard 7-bit varint (high bit = continuation).

A segment is a directory `seg-<generation>-<kind>-<shardId>/` where `kind` is `base` or `delta`:

| File | Contents |
|---|---|
| `meta.json` | generation, kind, shardId, numDocs, totalTokens, built-at, format version, checksums |
| `terms.dict` | Sorted terms. Each entry: term length (varint), UTF-8 bytes, `df` (varint, local), `globalDf` (varint), postings offset (varlong), postings byte length (varint). Loaded by mmap + an in-memory sparse index (every 64th term) then linear scan inside the bucket. |
| `postings.bin` | Per term, blocks of up to 128 documents (see below). |
| `docs.tbl` | Fixed-width records indexed by local docId: `docKey` (8B), `repoId` (4B), `pathOffset` (4B into strings.bin), `lang` (1B), `tokenLen` (4B), `repoRank` (4B float), `storedOffset` (8B), `storedLen` (4B). |
| `strings.bin` | Length-prefixed UTF-8 repo names and paths. |
| `stored.bin` | File contents in GZIP-compressed blocks (about 64 KB uncompressed each) for snippets. |
| `tombstones.bin` | Delta segments only: sorted `docKey`s that are deleted or superseded. |

Postings block layout:
- header: `lastDocId` (int), `numDocs` (varint), `maxImpact` (float: upper bound of this block's BM25 contribution for this term), byte lengths of the three sections (varints)
- section 1: docId gaps (varint, first gap relative to previous block's `lastDocId`)
- section 2: term frequencies (varint)
- section 3: positions, per document: gap-encoded varints (first position absolute, then gaps)
- Skip pointers are the block headers: a reader can jump over whole blocks by comparing `lastDocId`.

Global stats file (per generation) `stats-<gen>.json`: total documents N, total tokens, average document length, number of shards.

BM25: `k1 = 1.2`, `b = 0.75`. idf uses `globalDf` and N: `ln(1 + (N - df + 0.5) / (df + 0.5))`.

---

## 6. Phases

Each phase lists: goal, course link, steps, and acceptance checks. Time estimates are rough (one focused person).

### Phase 0. Scaffold and tooling (0.5 day)

Goal: an empty, buildable multi-module project with CI-style scripts.

Steps:
1. `git init` in the project folder. Add `.gitignore` (ignore `data/`, `target/`, `.idea/`, `*.log`, secrets, `.env`).
2. Create the Maven build from the course `pom.xml` (copy its Scala plugin, compiler plugin and shade plugin setup): a parent pom with modules `ursa-common`, `ursa-batch`, `ursa-server`, packages under `ca.uwaterloo.ursa`. Keep `io.bespin:bespin:1.0.6` and Scala 2.12.20. Add ScalaTest with a Maven test plugin, and a small JSON library for the server module. First run `mvn dependency:tree` on the course project to learn which Spark and Hadoop versions Bespin brings in, record them in `docs/DECISIONS.md`, and pick an EMR release that matches.
3. Create `scripts/` with `build.sh`, `test.sh`. Create `docs/DECISIONS.md`, `docs/LOG.md`, and `docs/architecture.md` (copy the architecture block from section 3).
4. Create `infra/compose/docker-compose.yml` with Kafka (KRaft mode, single broker) and optionally MinIO as a local S3. Spark runs in local mode for development.
5. Copy the course code into `course-code/` (read-only, no `.git`). Add one trivial test per module so `mvn test` runs green. Run one course job (A0 `WordCountSimple`) on a tiny input as a smoke test of the toolchain.

Acceptance: `mvn clean package` and `mvn test` pass; `docker compose up` starts Kafka; `docs/` files exist; first commit made.

### Phase 1. Corpus acquisition (1 to 2 days)

Goal: a reproducible local corpus stored as Parquet.

Steps:
1. Ask the user for a GitHub token (read-only, public data) via the `GITHUB_TOKEN` environment variable. Never store it.
2. In `tools`, write `RepoLister`: use the GitHub search API to list popular repositories per language (start with Go, Python, Java, Scala, Rust, TypeScript). The search API caps results per query, so split queries by star ranges and creation dates. Record `repo, stars, language, license, pushed_at, default_branch, size` to `data/repos.parquet`.
3. Filter to permissive licenses only (MIT, Apache-2.0, BSD-2/3-Clause, ISC). Write the license rule in `docs/DECISIONS.md`. Reason: we index and display snippets, so avoid copyleft/unlicensed code.
4. Write `scripts/clone.sh` / a Scala `RepoCloner`: `git clone --depth 1` each listed repo into `data/raw/<owner>/<repo>`, with rate limiting, retries and a resume file, running a fixed number of clones in parallel.
5. Write `CorpusExtractor` (Spark, local mode OK): walk cloned repos and write `data/corpus.parquet` with columns `repo, path, sha, lang, sizeBytes, content`. Skip: files over 1 MB, binaries (null bytes), `vendor/`, `node_modules/`, `.git/`, generated code (header contains "Code generated" / "DO NOT EDIT"), minified files (very long lines), lockfiles. Detect language from the extension. Also skip repos flagged as forks, and drop exact duplicate files across repos (vendored copies, mirrors) by keeping one file per SHA-256 of the content, preferring the repo with the most stars. Record how many files were dropped. Without this, duplicates flood results and distort BM25 statistics and PageRank.
6. Start with a small dev corpus (about 200 repos, 1 to 3 GB). The larger cloud corpus is produced in Phase 9 by the same code.
7. Test: unit tests for the skip rules and language detection. Write a small stats script that prints files per language and bytes.

Acceptance: `corpus.parquet` exists with the columns above; stats printed; skip rules tested.

### Phase 2. Common library: tokenizer, codecs, segment IO (2 to 3 days)

Goal: correct, well-tested building blocks that every later phase uses.

Steps:
1. `Tokenizer` in `common`: split text into Unicode letter/digit runs. For each identifier, also split by camelCase, snake_case, kebab-case and digit boundaries into subtokens. Emit lowercase subtokens at increasing positions; if an identifier split into several parts, also emit the full lowercase identifier at the position of its first part. Max token length 64. Provide `tokenizePath` (prefix `p:`) and `extractSymbols` (prefix `s:`; regex for `func`, `def`, `class`, `fn`, `struct`, `interface`, `trait`, `object` per language, tree-sitter is a stretch goal).
2. `PostingsCodec` v1 (course format): lift `postCompression` and `postDecompression` from A3 into `ursa-common` (Hadoop `WritableUtils.writeVLong` for docId gaps, `writeVInt` for term frequency). Add property tests: round trip for random sorted docId lists, including a single posting, very large gaps, and an empty list. v2 has its own varint, built with the v2 writer below.
3. (v2; build this after the v1 path works end to end in Phase 6) `PostingsWriter` / `PostingsReader`: encode the block format from section 5, including `maxImpact` computed with a supplied scoring function. Reader exposes an iterator with `advanceTo(docId)` that uses block headers to skip.
4. (v2, same timing) `SegmentWriter` / `SegmentReader`: write and mmap-read all segment files from section 5. Reader exposes `lookup(term)`, `docs(localId)`, `stored(localId)`.
5. `Sharder`: `shardOf(docKey, numShards)` and `docKey(repo, path)` (stable 64-bit hash, e.g., MurmurHash3 128 truncated or xxHash; document the choice).
6. Write `docs/index-format.md` from section 5.
7. Tests: round trips, a tiny hand-built index with known postings, tokenizer golden tests (e.g., `getHTTPResponse_v2` -> `get`, `http`, `response`, `v`, `2`, plus the full identifier), skip correctness (`advanceTo` equals a linear scan on random data).

Acceptance: all tests pass; a 3-document hand-built segment can be written and read back with identical postings.

### Phase 3. Batch index builder in Spark (3 to 4 days) [A2, A3]

Goal: build a sharded base index from `corpus.parquet`, plus a single-node query CLI to prove correctness.

Reuse (A3 `BuildInvertedIndexCompressed`): `zipWithIndex` to number documents, `RangePartitioner` + `repartitionAndSortWithinPartitions` so each partition holds a contiguous docId range (this makes the gap encoding small), the `buildPosting` / `postCompression` helpers, and `saveAsSequenceFile` for the v1 output. Add a `--format v1|v2` option to the job (Scallop, same style) and finish v1 first.

Known weakness to fix (distributed computing point): the A3 build calls `.toList` and `groupBy` on a whole partition, so a partition must fit in memory. At corpus scale, emit `((term, docId), tf)` pairs, partition by term range and sort within partitions with `repartitionAndSortWithinPartitions` on the `(term, docId)` key, then walk each sorted partition once with `mapPartitions` and write each term's postings as the run ends. Measure memory use and runtime of the A3 approach versus the streaming approach on the same input and record it in `results/tuning.json`.

Steps:
1. `Analyze` job: read the corpus; compute `docKey`, tokenize content, path tokens and symbols; emit `(term, docKey, tf, positions)` records. Use in-partition aggregation (in-mapper combining) before shuffling.
2. Compute global stats with Spark: N, total tokens, average length, and per-term `globalDf` (`reduceByKey`). Write `stats-<gen>.json`. Broadcast the df map only if small enough; otherwise join (record which you chose and why in `DECISIONS.md`).
3. Partition postings by shard so each shard gets all postings for its own documents. Within each shard partition, sort by (term, docId). Local docIds must exist before postings are built, so add a document pass first: for each shard, sort documents by `docKey`, assign dense local docIds (for example `zipWithIndex` over the sorted shard partition), and record each document's token length. Carry the local docId in every postings record, and join the document lengths in before writing, because `maxImpact` needs both term frequency and document length.
4. For format v2: in `mapPartitions` / `foreachPartition`, stream sorted postings into `SegmentWriter` and write the segment directory to the output path through the Hadoop `FileSystem` API (works for local, HDFS and S3 paths).
5. Write `docs.tbl`, `strings.bin`, `stored.bin` in the same pass (join with the corpus content for stored fields).
6. Command-line entry: `spark-submit --class ursa.indexer.BuildIndex ... --input corpus.parquet --output <dir> --shards N --generation G`.
7. Build `tools/LocalSearch`: a CLI that opens all shard segments from a directory and answers boolean AND queries (intersection using skip) and ranked BM25 queries (exhaustive scoring, used as the correctness oracle later). Prints top 10 with snippets.
8. Tests: build an index on a 50-file toy corpus and assert (a) every term's postings equal a naive in-memory index, (b) BM25 top-10 for fixed queries equals a naive scorer.

Acceptance: toy-corpus equality tests pass; dev corpus indexes successfully; `LocalSearch "rate limiter"` returns sensible hits.

### Phase 4. Hadoop MapReduce job on YARN (1 to 2 days) [A1]

Goal: include a real Hadoop MapReduce job in the pipeline.

Job: term co-occurrence with the stripes approach (and optionally pairs for comparison) using in-mapper combining. Input: identifier tokens per file. Output: for each token, its most frequent co-occurring tokens within a window. Purpose: "related terms" suggestions in the UI.

Steps:
1. Reuse A1 `StripesPMI.java` (and `PairsPMI.java` for the comparison): the two-job structure (job 1 counts lines and per-token document counts, job 2 builds stripes and reads job 1's output as side data in the reducer's `setup`), the combiner, the args4j options, and the PMI calculation with a threshold. Change the input to one line per file containing its identifier tokens (a text export from the corpus on HDFS/S3). Replace the hard-coded temp path with a command-line option. Also keep the Spark version (A2 `StripesPMI.scala`) as a cross-check: both must produce the same PMI values on a small input.
2. Add a driver and `scripts/run-mr.sh` (`hadoop jar` / `yarn jar`).
3. Compare pairs vs stripes: record job time, shuffle bytes, and map output bytes in `results/mr-pairs-vs-stripes.json`.
4. Post-process: keep the top 20 related terms per token (by PMI or count with a minimum threshold; document which) and write `related-terms.json`.
5. Test locally with the Hadoop local runner on a tiny input.

Acceptance: job runs locally; results file written; related terms look sensible for 5 hand-picked tokens (e.g., `mutex` -> `lock`, `unlock`, ...).

### Phase 5. Dependency graph and PageRank (2 to 3 days) [A4]

Goal: a per-repo importance score from how widely a repo is depended on.

Steps:
1. Build a package registry: scan every repo's own manifest to learn the package names it publishes: `go.mod` (module path, which is usually the repo URL), `package.json` (`name`), `pyproject.toml`/`setup.py` (`name`), `pom.xml`/`build.sbt` (group + artifact), `Cargo.toml` (`name`). Output `package -> repo`.
2. Extract dependencies from the same manifests (`require`, `dependencies`, `libraryDependencies`, etc.). Output `repo -> dependency package`.
3. Join dependencies against the registry to get edges `repo A -> repo B` (A depends on B). Use a broadcast join if the registry is small; compare against sort-merge join and record timings (feeds A6 evidence).
4. PageRank in Spark: iterate 20 times (or until the change falls under a threshold), handling dangling nodes by redistributing their mass uniformly each iteration, damping 0.85. Reuse A4 `PageRank.scala` (`buildAdjList`, `HashPartitioner` + `cache()`, the join / `reduceByKey` / dead-end mass loop, `unpersist` of the previous ranks); its input is one line per node, `node neighbor neighbor ...`, with integer ids, so first assign integer ids to repos with `zipWithIndex` and keep the id-to-repo table. A4 `PersonalizedPageRank.scala` can later produce "related repositories" for a given repo (stretch). Make the iteration code cache the graph and checkpoint periodically to avoid long lineage.
5. Normalize: `repoRank = log(1 + pagerank * N)` scaled to [0, 1]. Write `data/repo_rank.parquet`.
6. Write a validation test on a small known graph (compare with a hand-computed or a networkx result stored as a fixture).
7. Make the builder from Phase 3 join `repoRank` into `docs.tbl` (this is the relational enrichment step: also join `stars`, `license`, `pushed_at` from `repos.parquet`).
8. Report the top 20 repos by PageRank in `results/pagerank-top20.csv` and sanity check them by eye.

Acceptance: PageRank test passes; top repos look plausible (widely imported libraries rank high); `docs.tbl` contains `repoRank`.

Scale note (be honest): a graph of a few thousand repos is tiny, and PageRank on it runs in seconds, even on one machine. Do not describe it as a large-scale graph job in the README or resume. Two ways to make it meaningful, pick one and record the choice: (a) extend the graph to file/package-level import edges (Go import paths map directly to repos, so file-to-repo edges are cheap to extract), which gives millions of edges; or (b) keep the repo-level graph and present it as a correct, tested ranking signal, not a scaling result. The scaling evidence for Spark comes from the index build (Phase 9), not from PageRank.

### Phase 5b. Relational analytics with Spark SQL (1 day) [A6]

Goal: show relational-data skills with measured join strategies.

Steps:
1. Write 4 to 5 analytic queries over the corpus and metadata (examples: top identifiers per language, files per license, average file size by language, most-depended-on repos by language, stale-repo share). Implement each in DataFrame/SQL.
2. Follow the A6 approach (RDD joins on keyed tables, text versus Parquet input) and compare, for at least two queries, the reduce-side join (`cogroup`, as in A6 `Q5`) against a map-side join (broadcast the small table and look it up inside `map`), and against the DataFrame/SQL version with sort-merge join and (if useful) bucketed tables. First re-verify the A6 queries against known TPC-H answers; the course grade for A6 was 39/100. Record runtimes and the query plans (`explain`) in `results/joins.json`.
3. Test: result sanity checks against a small sample computed with plain Scala collections.

Acceptance: `results/joins.json` exists; `docs/` explains which join strategy wins and why.

### Phase 6. Serving: shard, coordinator, query engine, UI (5 to 7 days)

Goal: a working local search service with a web page.

Order of work: get the whole path (shards, coordinator, UI) working on index format v1 first. A v1 shard loads the SequenceFile postings into memory (term to compressed bytes, decoded with the A3 codec) and answers with the A3 `queryMatch` set logic plus BM25 scoring. Then do steps 2a to 2d on format v2 (memory-mapped segments, skip data, phrase queries, block-max WAND), keep both readers behind one `IndexReader` trait, and compare them in Phase 10. Phrase queries exist on v2 only, because v1 stores no positions.

Steps:
1. Query parser (`server`): reuse the A3 `Expr` AST (`Term`, `And`, `Or`; add `Not` and `Phrase`) and keep `PostfixParser` for the CLI and tests. Add a user-facing parser that produces the same AST: it supports plain terms, quoted phrases, `lang:go`, `repo:owner/name`, `path:foo`, a leading `-` for exclusion, and a mode flag `and` (default) / `or`. Normalize the query with the same tokenizer as indexing.
2. Shard server: sync the segments listed in the manifest from the segment store (local path, HDFS or S3) to the shard's local disk, then mmap them (never mmap a remote filesystem); implement `search(query, k)` returning candidates with their features. Implement in this order, testing each against `LocalSearch` as the oracle:
   a. AND intersection with skip (block header jumps)
   b. BM25 scoring
   c. Phrase matching using positions
   d. Block-max WAND for OR/top-k with early termination
3. Property test: for 1,000 random queries on the dev index, WAND top-k equals exhaustive scoring top-k (same docKeys and scores within tolerance).
4. Candidate payload from a shard: `docKey`, BM25 score, matched-term count, repoRank, stars, lang, term proximity (min span from positions, if phrase/near), path match flags. Keep it small; no snippets yet.
5. Snippets: a separate `fetchSnippets(docKeys, queryTerms)` call. Load the stored block, pick the line with the most term hits, return lines +-2 and match offsets.
6. Shard transport: gRPC (ScalaPB + grpc-netty) between coordinator and shards. Define `proto/ursa.proto` with `Search`, `Snippets`, `Health` RPCs.
7. Coordinator + REST API (Pekko HTTP or http4s; pick one, note in `DECISIONS.md`):
   - `GET /search?q=&lang=&repo=&k=10&mode=and|or&rank=bm25|prank|hybrid|ltr&explain=false`
   - `GET /file?repo=&path=`, `GET /usages?symbol=`
   - `GET /related?term=` (reads `related-terms.json`)
   - `GET /health`, `GET /metrics` (Prometheus text), `POST /admin/inject` (demo, Phase 7)
   - Response: hits (repo, path, lang, score, signals, snippet) plus stats (latencyMs, shardsQueried, shardsOk, partial, cacheHit, generation).
8. Fan-out: send the query to one replica of every shard in parallel, per-shard timeout (default 150 ms, configurable), collect top `3k` candidates per shard, merge, fetch snippets for the final `k` only.
9. Caching: Caffeine LRU on normalized query + filters + generation; the key includes the manifest generation so a new generation never serves stale results.
10. Ranking v1: `final = bm25_norm * w1 + repoRank * w2 + ...` with weights in config. (Replaced by LTR in Phase 12.)
11. Metrics: HdrHistogram for latency at the coordinator and per shard; expose p50/p95/p99, QPS, cache hit rate, shard health.
12. Web UI (`ui/`, plain HTML/CSS/JS served by the API): search box with filter chips, results with highlighted snippets and a repo link, a "ranking signals" toggle, a latency/shard badge, a related-terms sidebar, a shard-health panel, and a live latency chart from `/metrics`.
13. `infra/compose`: add services so `docker compose up` starts Kafka, 2 shards x 2 replicas, and the coordinator against the dev index.

Acceptance: WAND property test passes; searching in the browser works against the dev index; shard and coordinator metrics visible.

### Phase 7. Streaming updates and compaction (4 to 5 days) [A7]

Goal: a new or changed file becomes searchable within seconds.

Steps:
1. Kafka topics: `file-changes` (key = docKey; value = `{op: upsert|delete, repo, path, sha, lang, content, ts}`) and `index-manifest` (value = manifest JSON with generation and segment list).
2. Event sources:
   a. `tools/CommitInjector`: a CLI that writes a synthetic file change to `file-changes` (used in demos and tests).
   b. `tools/GitHubEventFeeder`: polls the public events feed (or replays GH Archive hourly files), fetches changed files via the API within rate limits, and publishes to `file-changes`. Treat this as best-effort; the injector is the reliable path.
3. Spark Structured Streaming job `streaming.DeltaBuilder`. The course (A7) used DStreams, so this is new code that keeps the A7 ideas: a fixed micro-batch interval, a checkpoint directory, a mock input for tests, and a clean stop after N batches. Same code style as the rest of Ursa (one `object`, `main`, Scallop `Conf`, `log.info` for each argument). Details:
   - Read `file-changes` with `spark.readStream.format("kafka")` (artifact `spark-sql-kafka-0-10`; its version must match the Spark version from `mvn dependency:tree`). Parse the JSON value with an explicit schema.
   - `trigger(Trigger.ProcessingTime("5 seconds"))` (5 to 10 seconds, configurable) and `option("checkpointLocation", ...)`.
   - Write with `foreachBatch { (batch, batchId) => ... }` and a custom segment writer (the built-in sinks cannot write our format). Name each segment with the `batchId` so a replayed batch overwrites the same path instead of duplicating. Run a single query as the only manifest publisher.
   - Per-key state (the A7 `mapWithState` idea) is only needed for "latest version per `docKey`"; do it inside `foreachBatch` by keeping the row with the newest `ts` per `docKey` (`reduceByKey` or a window function), not with arbitrary state.
   - For tests, use `MemoryStream` (or a small file-source directory) in place of Kafka, and `query.processAllAvailable()` to stop deterministically, the same job the A7 `StreamingListener` did.
   - A7 scored 6.5/30 in the course, so do not copy its window or state logic. Write the freshness test below first and build until it passes.
   For each micro-batch group by shard, tokenize, and write one delta segment per shard (with `tombstones.bin` for every upserted/deleted `docKey`). Write segments to the segment store (HDFS/S3/local), then publish the new manifest. Use a checkpoint location and idempotent output paths so replays do not duplicate segments. Document late and out-of-order event handling in `DECISIONS.md` (the newest `ts` per `docKey` wins).
4. Manifest publication: write `manifest-<n>.json` plus update a `CURRENT` pointer file last (atomic on S3 by writing the pointer after segments are complete), and publish the same content to `index-manifest`.
5. Shards: subscribe to `index-manifest` (or poll `CURRENT`), mmap new delta segments, and apply tombstones. Query order: newest segment wins per `docKey`. Never block queries during a reload; swap an immutable segment list atomically.
6. IDF for delta segments uses the base generation's `globalDf` (an approximation; document it). Compaction recomputes exact stats.
7. Compaction: a Spark batch job `indexer.Compact` that merges the base plus all deltas into a new base generation (dropping superseded docs), writes it, and publishes a manifest switching to the new base and removing merged deltas. Run it on a schedule (for example hourly) or when the delta count exceeds a threshold.
8. Freshness metric: the injector stamps the event time; shards record time-to-searchable. Expose `freshness_seconds` histogram. Save a run in `results/freshness.json`.
9. Tests: inject a file containing a unique nonsense word, assert zero hits, wait, assert one hit; inject a delete, assert it disappears; inject twice, assert one hit (supersede); compaction yields identical search results to base+deltas (compare on 200 random queries).

Acceptance: the unique-word test passes locally; compaction equivalence test passes; freshness percentiles recorded.

### Phase 8. Replication, fault tolerance, partial results (2 days)

Steps:
1. Shard replicas: each shard group has R replicas (default 2) serving the same segments. The coordinator picks a replica (round robin or least in-flight).
2. Health checks: coordinator pings `Health` RPC; unhealthy replicas are removed from rotation and re-added after recovery.
3. Retries and hedging: on timeout or error, retry on the other replica; optionally hedge (send to the second replica after the shard's observed p95).
4. If both replicas of a shard are down, return results from the remaining shards with `partial: true` and `shardsOk < shardsQueried`.
5. Chaos script `scripts/chaos.sh`: runs a steady query load, kills one replica, then a whole shard group, then restores, and records error rate and latency over time to `results/chaos.json`.
6. Tests: unit-test the coordinator with fake shards (timeouts, errors, slow replicas).

Acceptance: killing one replica produces no failed queries; killing a whole shard gives partial results, not errors; recovery is automatic. Chart saved.

### Phase 9. Cloud deployment and scaling experiment (4 to 6 days)

Stop and ask the user before this phase starts (money, credentials). Provide a cost estimate based on current pricing, not memory, and agree on a budget and AWS budget alerts first.

Steps:
1. Terraform in `infra/terraform`: VPC and security groups (only expose the API port publicly, restrict SSH to the user's IP), an S3 bucket (segments, manifests, corpus), IAM roles with least privilege, an EC2 instance for Kafka (Docker, KRaft), EC2 instances for shard replicas and the coordinator, and an EMR cluster definition (YARN, HDFS, Spark; master plus core nodes, optional spot task nodes). Tag every resource `project=ursa` for cost tracking.
2. Scripts: `scripts/cloud-up.sh`, `cloud-down.sh` (destroy compute, keep S3), `emr-submit.sh` (submit Spark steps). Prefer transient EMR clusters: create, run, terminate. Never leave clusters running between sessions; the teardown script must be run at the end of every working session.
3. Build the full corpus (target: as large as the budget sensibly allows; the guide's goal is thousands of repos and tens of GB, report the actual number). Run `RepoLister`, cloning, and `CorpusExtractor` on a big EC2 instance or EMR; store Parquet on S3 and HDFS.
4. Run the pipeline on EMR: indexing (Phase 3), PageRank (Phase 5), enrichment, MapReduce on YARN (Phase 4). Copy final segments to S3 (`s3-dist-cp`), since shards read from S3 into local disk.
5. Deploy shards and coordinator; point the UI at the coordinator.
6. Scaling experiment (the key Spark evidence; use the A2 `Conf` pattern so `--numExecutors`, `--executorCores` and `--executorMemory` are command-line options applied to `SparkConf`): run the index build on the same corpus with 1, 2, 4 and 8 executors (or core nodes). Record wall-clock, shuffle read/write bytes (from the Spark history server or event log), and task skew. Save `results/scaling.json` and a chart `results/scaling.png`. Run each configuration at least 3 times and report the median.
7. Tuning experiments (each measured before and after, recorded in `results/tuning.json`): number of shuffle partitions, in-partition aggregation vs plain shuffle, Kryo serialization, broadcast of the df map vs join, and compression codec for shuffle files. Keep only changes that help, and document the ones that did not.

Acceptance: the end-to-end pipeline runs on the cluster; scaling and tuning results saved with charts; the system is reachable; teardown script verified.

### Phase 10. Evaluation set, Zoekt benchmark, load tests (3 to 4 days)

Steps:
1. Query set `eval/queries.jsonl` (about 200 queries): (a) real-feeling developer queries written by hand for 50 of them, with judged relevant files (label them manually using the corpus); (b) CodeSearchNet-style synthetic queries: take a function's docstring first sentence as the query and the file containing the function as the relevant document (only for files in the corpus). Document how each set was built.

   Bias warning for set (b): the docstring is usually part of the indexed file, so BM25 will match it almost trivially and every metric will look inflated. Mitigate by building the evaluation index from a copy of the corpus with docstrings and comments stripped from the files used for these queries (or by paraphrasing queries), and label results from set (b) as "synthetic, optimistic" in every table. Use the hand-labeled set (a) as the headline quality number. The learned re-ranker trained on set (b) must also be tested on set (a).
2. Metrics code in `tools`: MRR, nDCG@10, Recall@50, precision@10. Unit-test on tiny known examples.
3. Ranking ablation table in `results/ranking-ablation.csv`: BM25 only; BM25 + PageRank; + hybrid (Phase 11); + LTR (Phase 12). Fill rows as phases complete; leave "TBD" until then.
4. Zoekt baseline: install Zoekt (open source), index the same repos, and run the same queries through its search API. Where Zoekt does substring or regex matching and Ursa does token matching, compare only queries both support, and state this limitation in the report. Compare latency, throughput and index size with Zoekt; do not compare relevance quality with it, because the matching semantics differ.
5. Load testing: write or use a coordinated-omission-safe tool (wrk2, vegeta, or a Scala open-loop generator). Test at 1, 8, 32, 128 concurrent clients, and an open-loop QPS sweep. Record p50/p95/p99, max QPS before p99 exceeds 100 ms, and error rate for both Ursa and Zoekt on equal hardware. Save to `results/latency-ursa.json` and `results/latency-zoekt.json`.
6. Index size comparison: raw corpus bytes, Ursa index bytes (with and without stored fields), Zoekt index bytes. Add a postings compression comparison (uncompressed ints vs the v1 course format vs the v2 blocked format) in `results/compression.json`, and compare v1 and v2 query latency on the same shard through the two `IndexReader` implementations.
7. Write `docs/benchmark.md`: methodology, hardware, caveats, and results, whichever side wins.

Acceptance: metrics code tested; baseline and Ursa numbers both recorded; report written honestly.

Re-run steps 3 and 5 after Phases 11 and 12 land, because hybrid retrieval and re-ranking add latency. The final latency numbers in the README must be for the configuration the demo actually uses (state which `rank=` mode), and the bm25-only numbers are reported separately.

Performance targets to check (report actuals, do not tune the report to hit them): p99 under 100 ms at 32 concurrent clients on the full index; index freshness p95 under 30 seconds; no failed queries when one replica is killed.

### Phase 11. Hybrid retrieval with embeddings (4 to 5 days)

Steps:
1. Chunking: split each file into overlapping windows aligned to function/class boundaries when the symbol extractor finds them, otherwise about 40 lines with 10-line overlap. Cap the chunk count per file.
2. `embeddings/` (Python): embed chunks with an open code-embedding model (choose and verify a current one with a model card showing code retrieval quality; record in `DECISIONS.md`). Run on a GPU instance if available; CPU is acceptable for a subset. Write `chunk_id, docKey, vector` to Parquet on S3. Use a smaller corpus subset if the budget demands it, and say so in the results.
3. Vector index: build an HNSW index per shard (use a JVM HNSW library such as hnswlib-java; verify license and maintenance), persisted next to the segment as `vectors.hnsw`. Streaming deltas: embed new chunks in micro-batches, or mark delta documents "keyword only" until compaction (choose and document).
4. Shard API: `searchVector(queryVector, k)`. The coordinator embeds the query (call the same model through a small embedding service or an in-process ONNX model; choose and document) and calls both paths.
5. Fusion: Reciprocal Rank Fusion with `k = 60` (configurable): `score(d) = sum 1/(k + rank_i(d))`. Expose `rank=hybrid`.
6. Evaluate with the Phase 10 harness; add rows to the ablation table. Report whether hybrid helped; if it did not, say so.

Acceptance: hybrid queries return results; ablation shows measured MRR and nDCG for BM25 vs hybrid.

### Phase 12. Learned re-ranker (3 to 4 days) [A5]

Steps:
1. Features per (query, candidate) from the shard payload: BM25, matched-term count/fraction, path match, symbol match, exact-identifier match, repoRank, log stars, recency of last push, file length, proximity span, language match, vector similarity (when hybrid).
2. Training data: the CodeSearchNet-style queries from Phase 10 plus the hand-labeled set. Generate candidates by running the first-stage retriever (top 100). Label relevant = 1, others = 0. Split train/validation/test by repository to avoid leakage; record the split in `eval/`.
3. Train: start with the A5 approach as the pointwise baseline: `TrainSpamClassifier` trains SGD logistic regression on a single learner partition (all examples keyed to one dummy key and `groupByKey(1)`), with an optional shuffle flag; `ApplyEnsembleSpamClassifier` combines several models. A5 features are sparse and binary; Ursa's are real-valued, so change the update to `weight(f) += (label - prob) * delta * x_f` and the score to `sum(weight(f) * x_f)`, and add a unit test comparing against a hand-computed step. Record in the results that single-learner SGD is sequential (it does not scale out), then compare it with Spark MLlib models: gradient-boosted trees (`GBTClassifier`). If a pairwise/LambdaMART model is wanted, evaluate XGBoost4J-Spark as an option and note the dependency decision.
4. Export the model so the coordinator can score without Spark: for logistic regression, a weight vector; for GBT, serialize the tree ensemble to JSON and implement a small evaluator in `server`. Unit-test that the evaluator reproduces Spark predictions on fixed examples.
5. Wire `rank=ltr` into the coordinator: re-rank the top 100 candidates. Measure the added latency.
6. Evaluate on the held-out test split; add rows to the ablation table; keep feature-importance output in `results/ltr-features.csv`.

Acceptance: exported model reproduces Spark scores; nDCG@10 on the test split reported against BM25 baseline; added latency measured.

### Phase 13. MCP server and agent evaluation (3 to 4 days)

Steps:
1. MCP server in `mcp/` (use the official MCP SDK for TypeScript or Python; verify the current API). Tools:
   - `ursa_search(query, language?, repo?, top_k?)` returns hits with snippets and signals
   - `ursa_get_file(repo, path, start_line?, end_line?)`
   - `ursa_find_usages(symbol, language?)`
   Keep tool descriptions precise so a model chooses them correctly. Add input validation and request timeouts. The server calls the Ursa REST API.
2. Register it with Claude Code and test manually with a few questions.
3. `agent-eval/`: a harness that runs the same questions against two agent configurations: (A) grep/glob/read tools over a local checkout of the corpus, and (B) the Ursa MCP tools. Use the current Claude API through the SDK (check the `claude-api` skill or docs for model ids and the tool-use loop).
4. Question set `eval/agent-questions.jsonl` (30 to 50): cross-repo questions such as "how do Go projects usually implement a token bucket rate limiter?", "show examples of retry with exponential backoff in Java", "which popular libraries implement a LRU cache in Rust?". For each, write a rubric of facts the answer must contain, and the expected repos/files if applicable.
5. Scoring: LLM-as-judge against the rubric (record the judge model and prompt; use a different model than the one being evaluated, hide which configuration produced each answer, and spot-check at least 10 judgments by hand), plus the objective counts: number of tool calls, input/output tokens, wall-clock time. Run each question at least 3 times per configuration and use medians.
6. Save raw transcripts and scores to `results/agent-eval/`. Write `docs/agent-eval.md` with the method and an honest conclusion, including cases where grep did as well or better.

Acceptance: both configurations run end to end; results table exists with correctness, tool calls, tokens, time; conclusion states what was and was not shown.

### Phase 14. Demo, documentation, resume (2 to 3 days)

Steps:
1. `README.md`: what Ursa is (two sentences), architecture diagram, a GIF at the top, quick start (local compose), cloud instructions, results tables pulled from `results/`, limitations, and a "what I learned" section.
2. Demo script `docs/demo.md` (2 to 3 minutes): (a) search "token bucket rate limiter" and show ranked results with signals; (b) freshness demo: search a nonsense word (zero hits), run `CommitInjector`, search again after a few seconds (one hit); (c) kill a replica, keep searching, show no errors, then kill a shard and show the partial badge; (d) show the p50/p99 panel and the scaling chart; (e) ask Claude Code a cross-repo question using the MCP tool.
3. Record the GIF/screen recording. Consider a small hosted read-only demo on a limited index (cost-aware; shows snippets with links back to the source repo).
4. Resume bullets in `docs/resume.md`: write 4 to 6 bullets, plain words, strong leadership verbs, in the "accomplished X, as measured by Y, by doing Z" shape. Use only numbers that exist in `results/`. If a number is missing, leave a visible placeholder and do not guess. Example shapes to fill with real numbers:
   - Built a distributed code search engine on Spark, HDFS and Kafka that indexes <N> files from <M> repos, with p99 query latency of <X> ms at <C> concurrent clients.
   - Cut index build time by <P>% (from <A> to <B> minutes) by tuning shuffle partitions and in-partition aggregation, and measured scaling from 1 to <E> executors.
   - Designed a streaming index update path (Kafka and Spark Structured Streaming) that makes new commits searchable in <T> seconds at p95.
   - Improved ranking quality by <Q> nDCG points using a dependency-graph PageRank signal and a learned re-ranker, measured on <Z> labeled queries.
   - Benchmarked against Zoekt on equal hardware; <result stated honestly>.
   - Exposed the engine to LLM agents through an MCP tool; agents used <D>% fewer tool calls than grep on <Y> questions (only if true).
5. Run the teardown (`cloud-down.sh`), confirm in the console that no compute is running, and note the final cloud spend in `docs/LOG.md`.

Acceptance: README results tables match `results/` exactly; demo script rehearsed; resume bullets contain no unmeasured numbers; cloud torn down.

---

## 7. Course concept coverage

| Assignment | Concept | Where in Ursa |
|---|---|---|
| A0 | Environment, basics | Phase 0 |
| A1 | MapReduce, pairs/stripes, in-mapper combining | Phase 4 (YARN job), Phase 3 (in-partition aggregation) |
| A2 | Spark RDD/DataFrame | Phases 1, 3, 5, 5b |
| A3 | Inverted index, boolean retrieval, compression | Phases 2, 3, 6 |
| A4 | PageRank | Phase 5 |
| A5 | Machine learning at scale | Phase 12 (and Phase 11 data prep) |
| A6 | Relational data, joins | Phases 5, 5b |
| A7 | Streaming | Phase 7 |

---

## 8. Quality gates (check before calling anything done)

- Tests: `mvn test` green; WAND property test green; compaction equivalence test green.
- Correctness oracle: `LocalSearch` exhaustive scoring agrees with the shard server on random queries.
- Reproducibility: `scripts/` entries reproduce every file in `results/` from a clean checkout and a stated corpus snapshot (record the corpus date and list of repos in `data/corpus-manifest.json`, committed).
- Security: no secrets in the repo; the public API only exposes read endpoints; admin endpoints (`/admin/*`) require a token or run only on localhost; security groups are locked down.
- Cost: AWS budget alert set before Phase 9; `cloud-down.sh` run at the end of every session. Include S3 storage and transfer, GPU time for embeddings, and idle EC2 in the estimate, not just EMR.
- Licensing and terms: every displayed snippet shows repo, path, license and a link to the source (MIT/Apache/BSD require notices to be preserved when code is redistributed). Respect GitHub's API terms and rate limits when cloning and polling. If a public demo is hosted, add per-IP rate limiting and keep it read-only.
- Honesty: README and resume text cite only `results/`; limitations section lists what Ursa does not do (regex search, semantic accuracy limits, delta IDF approximation).

---

## 9. Suggested schedule

The phase estimates above add up to roughly 40 to 55 working days, so the full plan is about 8 to 11 weeks full time (longer part time). A 6-week version is only possible with the cuts listed below.

| Week (full time) | Phases |
|---|---|
| 1 | 0, 1, 2 |
| 2 | 3, 4 |
| 3 | 5, 5b, start 6 |
| 4 | finish 6 |
| 5 | 7 |
| 6 | 8, start 9 |
| 7 | finish 9 |
| 8 | 10 |
| 9 | 11 |
| 10 | 12 |
| 11 | 13, 14 |

If phases land at the low end of their estimates, this compresses to about 8 weeks.

If time is short, cut in this order: Phase 12, then Phase 11, then the agent evaluation in Phase 13. Phases 3, 5, 6, 7, 9 and 10 are the core of the story and should not be cut.

---

## 10. Open items to resolve while implementing

- Final language list and corpus size (depends on the cloud budget).
- Which embedding model and HNSW library to use (check maintenance and license at implementation time).
- Whether to host a public demo (cost and license considerations).
- Exact EMR release and Spark/Scala versions (take them from `mvn dependency:tree` on the course project, then verify compatibility before Phase 0 is closed).
- Streaming API: decided. The user chose Structured Streaming over DStreams (recorded in `docs/DECISIONS.md` in Phase 0).
