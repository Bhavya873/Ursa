# Ursa: distributed code search (data-engineering resume project)

`PLAN.md` wins over `GUIDELINE.md` where they differ. Planning only; nothing is built until the user says "start step 1".

## Problem, solution, technical solution
| | |
|---|---|
| **Problem** | Keyword search over a large code corpus means scanning every file. Raw postings take a lot of space, and plain keyword counts rank utility files above widely used libraries. |
| **Solution** | Pre-compute a compressed inverted index over open-source Java/Scala repos with a distributed batch pipeline. Rank by text relevance and by how widely a file is imported. Answer queries from the index. |
| **Technical solution** | Scala/Spark on HDFS builds a gap + variable-length encoded inverted index (A3). Hadoop MapReduce computes pairs/stripes co-occurrence and PMI for related terms (A1). Iterative PageRank runs over the import graph (A4). Spark joins enrich file metadata (A6). A thin BM25 x PageRank server and a plain HTML/CSS UI sit on top. |

## Principles
- Course-level complexity only: concepts from A0-A4 and A6, in the A1-A4 coding style (table below). No new complex machinery.
- Every number in README/resume comes from `results/`. Never invent measurements.
- No cloud spend, no credentials, no GitHub API token.
- Be honest about scale: report real corpus size; scaling runs are single host, shared cores.

## Decisions (settled in the grilling rounds)
| Topic | Decision |
|---|---|
| Languages | Java and Scala only (imports map to file paths) |
| Repos | Hand-picked ~100-200 Apache/MIT Java/Scala repos, plain `git clone --depth 1`; metadata (licence file, last commit date, file count, size) derived from the clone |
| Kafka, Structured Streaming | Cut (Kafka and streaming already on resume; A7 code unreliable) |
| Delta segments and compaction | Cut; index is rebuilt in full by a batch job |
| YARN | Cut; MapReduce runs on Hadoop's local runner against HDFS. Resume says "Hadoop MapReduce", not "on YARN" |
| Index format | A3 format only: docId gap as `VLong`, tf as `VInt`, SequenceFile. No positions, no phrase queries, no v2 format |
| Ranking | BM25 x PageRank boost, one weight in config. No learned ranker, no embeddings |
| A5 (ML at scale), A7 (streaming) | Cut |
| Cluster | `docker compose`: HDFS (1 NN + 2 DN), Spark standalone (master + 2 workers). Not deployed to Railway |
| Demo | One container on Railway: Scala server + prebuilt demo index + static HTML/CSS |

## Build steps (about 7 hours; steps 1-5 are resume-ready alone)
| # | Step | Time | Concept | Evidence in `results/` |
|---|---|---|---|---|
| 1 | Scaffold: Maven (course `pom.xml`), `ursa-common` / `ursa-batch` / `ursa-server`, compose cluster, `spark-submit` smoke test | 50 min | A0 | executors on both workers |
| 2 | Corpus: clone script, Spark clean job (skip binaries/vendor/huge/generated, dedupe by content hash), Parquet on HDFS | 40 min | A2 | files and bytes kept/dropped |
| 3 | Inverted index: `zipWithIndex` ids, `RangePartitioner`, `repartitionAndSortWithinPartitions` on (term, docId), streaming postings write (replaces A3 `.toList`/`groupBy`), global df and stats | 70 min | A3 | build time, partition memory before/after |
| 4 | Compression study: raw 8-byte ids vs gap + fixed ints vs gap + `VLong`/`VInt` | 25 min | gap encoding | index bytes per format |
| 5 | MapReduce (Hadoop local runner, HDFS): pairs vs stripes, PMI related terms, Spark cross-check; top 20 related terms per token | 45 min | A1, A2 | time, shuffle and map-output bytes |
| 6 | PageRank over file import graph (Java/Scala imports resolved by path suffix), dead-end mass, `HashPartitioner` + `cache()` | 40 min | A4 | top-20 files/repos |
| 7 | Relational enrichment: join files with repo metadata and rank; reduce-side `cogroup` vs broadcast vs SQL join | 40 min | A6 | join timings and plans |
| 8 | Scaling/tuning: 1/2 workers x cores, shuffle partitions, in-partition aggregation on/off; 3 runs, median; labelled single host | 35 min | A2 | scaling chart |
| 9 | Server (Scala `HttpServer`) + UI: Search, Pipeline Explorer, Results tabs; plain HTML/CSS, light fade/slide animation | 60 min | A3 | query p50/p99 |
| 10 | Dockerfile, `railway.toml`, README with Railway steps | 35 min | none | deployed URL |

If time runs short, cut in this order: step 8 tuning sweep, then step 7, then step 6. Never cut steps 1-5.

## Demo (WLP4-style)
- Layout copied from `WLP4/`: `Dockerfile`, `railway.toml` (builder DOCKERFILE, healthcheck `/`), server honours `PORT`.
- **Search tab**: ranked results with BM25 and PageRank breakdown, snippet, repo, path, licence, source link; related terms from the MapReduce output.
- **Pipeline Explorer tab**: paste code, see tokens, postings, gaps, variable-length hex bytes, and size vs raw ids. Uses the same tokenizer/codec classes as the batch job (`ursa-common`), in-process, no Spark at request time.
- **Results tab**: scaling chart, join timings, compression table (recorded outputs from `results/`).
- Demo index: built from a subset (~20-30 repos), published as a GitHub Release asset, downloaded in the Docker build, labelled as a subset.
- Safety: request size cap, timeouts, per-IP rate limit, read-only, permissive licences only.
- Check Railway memory limits and pricing at deploy time; do not quote from memory.

## Architecture
```
git clones -> Spark corpus job -> HDFS Parquet
  -> Spark index job -> HDFS index + stats  -> demo index (GitHub Release)
  -> MapReduce related terms
  -> PageRank (import graph)
  -> Spark joins (metadata + rank)
  -> Scala server (BM25 x PageRank) -> HTML/CSS UI -> Railway
```

## Tests (course-style, simple)
1. 50-file toy corpus: index postings equal a naive in-memory index; BM25 top-10 equals a naive scorer.
2. Gap/`VLong` round trip on random sorted lists (single posting, huge gap, empty list).
3. Spark PMI equals MapReduce PMI on a small input.
4. PageRank equals a hand-computed small graph.
5. Tokenizer golden tests (`getHttpResponse_v2`).

## Coding style (match the CS451 assignments, seen in A3 and A5)
| Area | Convention |
|---|---|
| Structure | One `object` per job with `def main(argv: Array[String])`; `main` only wires small named helpers (`getFreq`, `buildPosting`, `postCompression`) |
| Options | Nested `class Conf(args: Seq[String]) extends ScallopConf(args)`, `mainOptions`, `opt[String](descr = "...", required = true)`, defaults via `Some(...)`, `verify()` last; shared options in one `Config.scala` (A2) |
| Logging | `val log = Logger.getLogger(getClass().getName())`; `log.info("Input: " + args.input())` per argument |
| Spark setup | `new SparkConf().setAppName("...")`, `new SparkContext(conf)`, `sc.setLogLevel("warn")`; executor options only `if (args.numExecutors.isSupplied)` |
| Output hygiene | Delete the output path at the start of `main` |
| Comments | Short plain lowercase sentences above each step, e.g. `//gets the frequency of a string` |
| Naming/flow | Descriptive vals (`wordFreqMap`, `sortedPostingIdFreq`); plain `if / else` and `case (a, b) =>` |
| Hadoop (Java) | `extends Configured implements Tool`, nested static Mapper/Combiner/Reducer, args4j `@Option`, `Logger LOG` (A1) |
| Fix vs course code | Config values not hard-coded temp paths, `log` not `println`, no duplicated blocks, add tests |
| Provenance | Adapted function keeps its name plus a comment, e.g. `//adapted from course A3 BuildInvertedIndexCompressed.postCompression` |

## Reuse (course root)
`/Users/bhavyamodi/Developer/School Course Work/CS451/cs451-w26/src/main/java/ca/uwaterloo/cs451/`
- `a3/BuildInvertedIndexCompressed.scala`, `a3/BooleanQuery.scala`, `a3/BooleanRetrievalCompressed.scala`
- `a1/StripesPMI.java`, `a1/PairsPMI.java`, `a2/StripesPMI.scala`, `a2/Config.scala`
- `a4/PageRank.scala`
- `a6/Q1.scala`, `a6/Q5.scala` only (others scored 0; rewrite with tests)
- course-root `pom.xml`
Test before reuse. Maven, Scala 2.12.20, Java 1.8 target, `io.bespin:bespin:1.0.6`. Run `mvn dependency:tree` in step 1 to pin the Spark/Hadoop versions that Bespin brings in.

## Open risks to watch
- Bespin's transitive Spark/Hadoop versions must be compatible with the Docker images chosen for the cluster (check in step 1).
- Corpus may be only a few GB; report real size and do not call it big data if it is not.
- Import resolution by path suffix may miss edges (wildcard and static imports); report coverage in `results/`.
