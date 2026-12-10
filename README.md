# Ursa

Ursa is a distributed code search engine for open-source Java and Scala. A Spark and Hadoop batch pipeline builds a compressed inverted index and an import graph, and a small Scala server answers queries ranked by text relevance and by how widely a file is imported.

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

Prerequisites: JDK 17, Maven, Docker (the repo uses `scripts/mvn.sh` to pick an arm64 JDK on Apple Silicon).

```bash
scripts/mvn.sh -B clean package        # build and test all modules
```

Local cluster and batch jobs (HDFS with 1 NameNode and 2 DataNodes, Spark standalone with a master and 2 workers, all in `docker compose` on one host):

```bash
scripts/cluster-up.sh                  # see scripts/ for the exact options
scripts/submit.sh                      # see scripts/ for the available jobs
```

`cluster-up.sh` and `submit.sh` are written alongside the batch jobs; read the headers of the files in `scripts/` for current usage.

## Run the server locally

```bash
scripts/mvn.sh -B -q -pl ursa-server -am package -DskipTests
URSA_INDEX_DIR=/path/to/index PORT=8080 scripts/start-server.sh
curl localhost:8080/api/health
```

`scripts/start-server.sh` is the single place that holds the start command. Environment: `PORT` (default 8080), `HOST` (default 0.0.0.0), `URSA_INDEX_DIR` (default `./index`), `JAVA_OPTS` (default `-Xmx384m`).

## Demo index

The demo serves an index built from a subset of the corpus. To package one:

```bash
scripts/package-demo-index.sh path/to/index-dir ursa-demo-index.tar.gz
# optional extras picked up if present: results/*.json, related-terms.jsonl, repo_rank.tsv, repos.tsv
gh release create demo-index-v1 ursa-demo-index.tar.gz --title "Ursa demo index v1" --notes "Subset demo index."
```

## Deploy on Railway

This repo is ready for Railway's web UI. One container, no database.

1. Build the demo index and attach it to a GitHub Release (see "Demo index"). The release must be public so the Docker build can download it without credentials.
2. Push the repo to GitHub.
3. In Railway, choose **New Project**, then **Deploy from GitHub**, and pick this repo. Railway reads `railway.toml` and builds the `Dockerfile` (Maven build of `ursa-server`, then a slim JRE 17 runtime image).
4. Under the service **Variables**, add `INDEX_URL` set to the release asset URL, for example `https://github.com/<owner>/ursa/releases/download/demo-index-v1/ursa-demo-index.tar.gz`. It is declared as a Docker `ARG`, so Railway passes it as a build variable and the index is downloaded at build time. Redeploy after changing it. If it is empty the image build fails with a message, because the server cannot start without an index.
5. Generate a public domain under **Settings, Networking**. Railway's `PORT` is used automatically, and the healthcheck is `GET /api/health`.

Optional: set `JAVA_OPTS` (default `-Xmx384m`). Check the memory limit of your Railway plan at deploy time and keep the heap below it.

Test the image locally first:

```bash
docker build --build-arg INDEX_URL=<release asset url> -t ursa .
docker run --rm -p 8080:8080 ursa
```

## Results

Every number below comes from `results/` once the pipeline has run. Until then they are `TBD`; nothing here is estimated.

| Measurement | Value |
|---|---|
| Repos in corpus | TBD |
| Files kept / dropped | TBD |
| Corpus size (bytes) | TBD |
| Index build time | TBD |
| Partition memory before / after | TBD |
| Index size: raw 8-byte ids | TBD |
| Index size: gap + fixed ints | TBD |
| Index size: gap + `VLong` / `VInt` | TBD |
| MapReduce pairs vs stripes: time | TBD |
| MapReduce pairs vs stripes: map-output bytes | TBD |
| PageRank: import-graph edge coverage | TBD |
| PageRank: top-20 files | TBD |
| Join timings (cogroup / broadcast / SQL) | TBD |
| Scaling, 1 vs 2 workers (single host) | TBD |
| Query latency p50 | TBD |
| Query latency p99 | TBD |

## Limitations

- The hosted demo index covers a subset of the corpus, not all repos.
- The cluster is `docker compose` on one host with shared cores, so scaling numbers are single-host and not a real multi-machine result.
- No regex search.
- No phrase queries (the index stores no positions).
- The import graph is resolved by path suffix and misses wildcard and static imports; coverage is reported in `results/`.
- Java and Scala only. The index is rebuilt in full by a batch job; there is no incremental update.

## Licence and attribution

Search results show the repo, path, licence and a link to the source for every snippet. Only repos with permissive licences (Apache, MIT) are indexed, and their notices stay with the source. Ursa is a course-derived project: the index format and job structure adapt CS451 (University of Waterloo) assignment code, and adapted functions are marked in comments. Add a `LICENSE` file for Ursa's own code before publishing.
