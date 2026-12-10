# Query server

Scala `com.sun.net.httpserver` server plus a static UI (`ursa-server/src/main/resources/ui/`). Read-only, no extra dependencies.

## Run
```
bash scripts/mvn.sh -B -q -pl ursa-server -am package
URSA_INDEX_DIR=/path/to/index java -cp ursa-server/target/ursa-server-1.0.jar ca.uwaterloo.ursa.server.Main
```
The shaded jar has no `Main-Class` (the pom is not edited), so use `-cp` with the main class as above.

## Environment variables
| Variable | Default | Meaning |
|---|---|---|
| `PORT` | 8080 | listen port (Railway sets it) |
| `HOST` | 0.0.0.0 | bind address |
| `URSA_INDEX_DIR` | `index` | index directory |
| `URSA_RANK_WEIGHT` | 1.0 | `w` in `final = bm25 * (1 + w * repoRank)` |
| `URSA_MAX_BODY_BYTES` | 20480 | request body cap (413 above it) |
| `URSA_TIMEOUT_MS` | 5000 | per-request work timeout (503) |
| `URSA_RATE_PER_MIN` | 30 | per-IP limit on `/api/*` except health (429) |
| `URSA_TRUST_PROXY` | false | use the first `X-Forwarded-For` address as client IP |
| `URSA_MAX_K` | 50 | upper bound for `k` |
| `URSA_DEMO_OVERLAY` | true | in-memory demo overlay and `/api/demo/*` endpoints; when false they return 404 |

## Index layout read
`postings/part-*` (SequenceFile Text -> BytesWritable, `PostingsCodec`), `docs.tsv`, `content.bin` + `content.idx`, `stats.json`. Optional: `repo_rank.tsv`, `related-terms.jsonl`, `repos.tsv`, `results/*.json`. Postings are held compressed and decoded per lookup; file contents are read from `content.bin` by byte range and unzipped (one gzip member per document). An older dir with `content.jsonl` and no `content.bin` still works; convert it with `CompressContent --index <dir>`.

## API
- `GET /api/search?q=&k=&mode=and|or&lang=` : query text may hold `lang:`, `repo:`, `path:` filters. Returns `{query, mode, terms, filters, total, tookMs, hits:[{docId, repo, path, lang, license, demo, score:{bm25, repoRank, final}, matchedTerms, snippet:[{line, text, matches:[[start,end]]}]}]}`. `termStats:[{term, df}]` gives, per query term, the document count used by BM25. `demo` is true only for overlay documents.
- `GET /api/related?term=` : `{term, related:[{term, pmi}]}`.
- `POST /api/explain` : raw code text body (max 20 KB). Each non-empty line is treated as one document. Returns `tokens`, `termFrequencies`, `terms:[{term, df, postings, gaps, hex, postingHex, sizes:{rawLongs, gapFixed, gapVariable}}]`, `totals`.
- `GET /api/results` : `[{name, data}]`, one per `results/*.json` (`name` has `.json` stripped); `[]` when none. The UI recognises files by name and draws purpose-built views, falling back to a generic key/value table (nested objects as indented rows) for unknown files:
  - `compression`: horizontal bars of bytes per format, with ratio vs raw and a generated one-line summary.
  - `joins`: grouped bars (question x strategy) with a per-format toggle and a note naming the input and core count.
  - `build-metrics` / `build`: single run (`{strategy, buildSeconds, ...}`) as stat cards, or `{input, runs:[{strategy, wallSeconds, metrics}]}` as a side-by-side table.
  - `importgraph-stats`: stat cards plus a note that external imports count against coverage.
  - `mr-*`: `{tool, job1, job2}` as stat cards; `{input, pairs:{...}, stripes:{...}}` (as in `mr-pairs-vs-stripes`) as side-by-side bars of job 2 wall seconds, MAP_OUTPUT_RECORDS and MAP_OUTPUT_BYTES. Comparison is per file only, never across files with different inputs.
  - `scaling` (optional, shape defined here): `{"input": "...", "runs": [{"workers": 1, "cores": 4, "medianSeconds": 42.1, "runsSeconds": [43.0, 42.1, 41.5]}]}` drawn as a line chart of seconds vs workers with a "single host, shared cores" caveat.
  Every card is labelled with the file's `input` value (or "not recorded in file"). A file whose shape does not match its view falls back to the generic table. `scripts/dev-results-ui.sh [index-dir]` serves the UI on port 8097 for checking.
- `GET /api/health` : `{status, numDocs, numTerms, numRepos, generation, subset}` (`numRepos` = distinct repos in `docs.tsv`).
- `POST /api/demo/add` `{"name":"<identifier>"}` : demo only, see below. `GET /api/demo/status` : `{enabled, overlayDocs, max}`.
- Static UI (flat file names only): `/` (`index.html`, `style.css`, ES modules `main.js`, `api.js`, `dom.js`, `session.js`, `results.js`, `search.js`, `demo.js`, `walkthrough.js`) is the plain search page; `/explorer.html` (`explorer.js`, `explorer.css`) holds the earlier tabbed Search / Pipeline Explorer / Results UI, and `/explorer.html#results` opens its Results tab.

Errors are `{"error": "..."}` with no stack traces; details go to the log.

## Demo overlay (demo only)
A deliberate, small addition for the "See a live update" interaction on the landing page. The base index stays read-only; the overlay is an in-memory set of synthetic example files **held in memory for this demo**. It is per process, never written to disk, and lost on restart. It is not Kafka, streaming or delta segments, and the Spark pipeline is not re-run.
- `POST /api/demo/add` body `{"name":"ursaDemoab12cd"}`. The name must match `^[A-Za-z][A-Za-z0-9_]{2,40}$` (else 400). The server builds a fixed Java template (class `ExampleFromDemo` with `public static int <name>(int x) { return x * 2; }` and a one-line comment), tokenizes it with the same `Tokenizer`, and adds it. The document has docId = largest base docId + 1 + n (this equals base `numDocs` + n when docIds are 0..N-1, as in the pilot index, and never collides with hashed docIds), repo `ursa/demo-example`, path `demo/<name>.java`, lang `java`, license `demo`, repoRank 0.0. A duplicate name returns **409**. Response `{added, docId, tookMs, nameTokens, tokens:[{term,count}]}` (real tokenizer output). Rate limit and body-size cap apply as for other endpoints.
- The overlay holds at most 50 documents; the oldest is dropped first (FIFO). Adds are serialized and searches use an immutable snapshot, so concurrent use is safe.
- `Searcher` merges overlay postings with base postings at query time (AND/OR, `lang:`/`repo:`/`path:` filters, snippets from the in-memory text). BM25: `N` and `avgDocLen` come from the **base index only**; `df` is base df plus overlay df. Therefore a query that matches no overlay document scores exactly as before (regression test `DemoOverlaySpec`). Overlay hits carry `"demo":true`, shown as a "demo example" badge in the UI.
- Searching the identifier: the UI sends the name as typed. Lowercasing alone would lose the camelCase split points (e.g. `ursaDemoQ1` -> `ursa`, `demo`, `q`, `1` plus the full token `ursademoq1`), so the AND query would miss.

## Landing page example queries (tested)
Tested on the pilot index (5,433 docs, 9 repos), AND mode, top 3 by final score. The box is keyword (BM25) search, not semantic search.
| Button | Query | Top results |
|---|---|---|
| Limit requests | `rate limiter` | guava `RateLimiterTest.java` (android/guava-tests/...), `RateLimiter.java` (guava/src/...), `RateLimiter.java` (android/guava/src/...) |
| Cache data | `loading cache` | guava `LoadingCache.java`, `ForwardingLoadingCache.java`, `EmptyCachesTest.java` (all under .../common/cache) |
| Split text | `splitter` | guava `Splitter.java` (guava/src/...), `Splitter.java` (android/guava/src/...), `SplitterTest.java` |
Rejected: `retry` (top hits `Striped64`, `LongAdder`), `backoff` (no matches), `cache loader` (top hits are cache tests).

## Illustrated walkthrough
The "How it works" dialog (one step at a time with Back, Next, Replay and Close; never opens by itself) is an illustration of the search and demo-update flows, filled with the person's real values from `/api/search` (query, mode, terms, `termStats`, total, `tookMs`, top-hit score) and `/api/demo/add` (name tokens, counts) plus the browser-measured time. It does not show real execution timing.

## Query latency
`QueryBench` loads an index in-process and times a fixed query list (`eval/queries.txt`: 1 warm-up pass, then 5 timed passes, single thread) through the same `Searcher.search` path as `/api/search`, snippets included. It excludes HTTP and JSON writing.
```
bash scripts/mvn.sh -B -q -pl ursa-server -am package -DskipTests
scripts/bench-queries.sh /path/to/index results/query-latency.json pilot-9-repos
```
Extra options (`--queries`, `--passes`, `--warmup`, `--k`, `--mode`) can follow the label. The output has p50/p95/p99/max/mean over all timed samples, per-query median and hit total, the zero-hit query count and JVM details; the pilot run is in `results/query-latency.json`.
