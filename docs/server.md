# Query server

Scala `com.sun.net.httpserver` server plus a static UI (`ursa-server/src/main/resources/ui/`). Read-only, no extra dependencies.

## Run
```
bash scripts/mvn.sh -B -q -pl ursa-server -am package
URSA_INDEX_DIR=/path/to/index scripts/start-server.sh
```
If a setting has a bad value, the index is missing or the port is taken, the server prints one line starting `ursa:` and exits with code 1.

A request must arrive whole within 10 seconds, or its connection is closed (`-Dsun.net.httpserver.maxReqTime=<seconds>` in `JAVA_OPTS` changes this; `JAVA_OPTS` replaces the default, so keep `-Xmx` in it).

## Environment variables
| Variable | Default | Meaning |
|---|---|---|
| `PORT` | 8080 | listen port (Railway sets it) |
| `HOST` | 0.0.0.0 | bind address |
| `URSA_INDEX_DIR` | `index` | index directory |
| `URSA_RANK_WEIGHT` | 1.0 | `w` in `final = bm25 * (1 + w * repoRank)` |
| `URSA_MAX_BODY_BYTES` | 20480 | request body cap (413 above it) |
| `URSA_TIMEOUT_MS` | 5000 | per-request work timeout (503) |
| `URSA_RATE_PER_MIN` | 120 | per-IP limit on `/api/*` except health (429); one UI search makes up to 3 requests (`/api/search` plus `/api/related` for up to two terms) |
| `URSA_TRUST_PROXY` | false | use the first `X-Forwarded-For` address as client IP |
| `URSA_MAX_K` | 50 | upper bound for `k` |
| `URSA_OWN_FOLDER` | false | set by `ursa open`: the index is the user's own folder, so health answers `ownFolder: true`, `subset: false` and the pages say "files in your folder" |
| `URSA_DEMO_OVERLAY` | true | in-memory demo overlay and `/api/demo/*` endpoints; when false they return 404 |

## Index layout read
`postings/part-*` (SequenceFile Text -> BytesWritable, `PostingsCodec`), `docs.tsv`, `content.bin` + `content.idx`, `stats.json`. Optional: `imports.tsv` (needed by `/api/usages`), `repo_rank.tsv`, `related-terms.jsonl`, `repos.tsv`, `results/*.json`. Postings are held compressed and decoded per lookup; file contents are read from `content.bin` by byte range and unzipped (one gzip member per document). An older dir with `content.jsonl` and no `content.bin` still works; convert it with `CompressContent --index <dir>`.

## API
- `GET /api/search?q=&k=&mode=and|or&lang=` : query text may hold `lang:`, `repo:`, `path:` filters and quoted phrases (see Quoted phrases). Returns `{query, mode, terms, filters, total, tookMs, hits:[{docId, repo, path, lang, license, commit, demo, score:{bm25, repoRank, final}, matchedTerms, snippet:[{line, text, matches:[[start,end]]}]}]}`. `termStats:[{term, df}]` gives, per query term, the document count used by BM25. `demo` is true only for overlay documents. `suggestions:[{query, total}]` (at most 3) and `withoutFilter:[{removed, query, total}]` are filled only when `total` is 0 and there are search terms: `suggestions` are queries with a missing word replaced by a close index term, `withoutFilter` is the same query without the filter words in `removed`. Every `query` offered returns `total` files in the same `mode`; it carries all the filters it needs, so it is sent without `lang=`. `commit` (here and below) is the indexed commit of the repo from `repos.tsv`, a 40 character id, or `null` when the index does not record one and for demo files.
- `GET /api/file?repo=&path=&q=` : `{repo, path, lang, license, commit, demo, lines:[text], matches:[[line, [[start,end]]]]}`. The whole text of one indexed (or demo overlay) file; `q` is optional and only sets the matches; a quoted phrase is marked as a whole. 404 when `(repo, path)` is not in the index. Nothing is read by file system path.
- `GET /api/usages?class=&k=&tests=` : which files import a class and the lines that use it. `class` is a simple name (`Splitter`) or a full name (`com.google.common.base.Splitter`). Returns `{class, name, matches:[{name, files, repos}], totalFiles, suggestions:[{name, files, repos}], repos:[{repo, files}], files:[{repo, path, lang, license, commit, importLine, wildcard, totalLines, lines:[{line, text, matches:[[start,end]]}], example:{lines:[{line, text, matches:[[start,end]]}], complete}}]}`. `matches` lists every full name behind a simple name; `name` is the one with the most files (ties by name) and is the only one `totalFiles`, `repos` and `files` describe (`null` when the class is unknown). `totalFiles` and `repos` cover every importing file, `files` holds the first `k` (default 10, capped by `URSA_MAX_K`). Each file has at most 20 lines, cut to 300 characters; `totalLines` is the full count. `example` is a run of at most 12 consecutive lines to copy (rule in `DECISIONS.md`), `complete` is false when its one line had to be cut at 300 characters, and `example` is `null` when no line uses the class. `suggestions` is filled only when `totalFiles` is 0: at most 3 names spelled like `class` that some file imports, simple names for a simple `class` and full names for a full one, each with the `totalFiles` and repository count that asking for it returns. `wildcard` is true when only a wildcard import brings the class in. Errors: 400 for a missing, overlong or invalid name, 404 when the index has no import data. Demo overlay files are left out. `files` takes one file per repo in turn; inside a repo files go by how often the class token occurs, then path. When only one repo imports the class, its non-test files come first, then within those and within the tests, files no longer than the average indexed file before longer ones, then the token count, then path. Within a turn, code comes before tests, then files no longer than the average indexed file before longer ones, then repos by rank and name. `tests=only` keeps just the test files in that order (`totalFiles`, `repos` and `matches` still count every file); any other non-empty `tests` value is a 400. Matching rules and limits are in `DECISIONS.md`.
- `GET /api/related?term=` : `{term, related:[{term, pmi}]}`.
- `POST /api/explain` : raw code text body (max 20 KB). Each non-empty line is treated as one document. Returns `tokens`, `termFrequencies`, `terms:[{term, df, postings, gaps, hex, postingHex, sizes:{rawLongs, gapFixed, gapVariable}}]`, `totals`.
- `GET /api/results` : `[{name, file, data}]`, one per `.json` or `.csv` file in the index's `results/`, or `[]`. For JSON, `name` has `.json` stripped and `data` is the parsed file; for CSV, `name` is the file name and `data` is `{csv: text}`. The Benchmarks page draws one section for each file it knows (see `benchmarks.js`) and ignores the rest.
- `GET /api/health` : `{status, numDocs, numTerms, numRepos, rankWeight, generation, subset, ownFolder}` (`numRepos` = distinct repos in `docs.tsv`).
- `POST /api/demo/add` `{"name":"<identifier>"}` : demo only, see below. `GET /api/demo/status` : `{enabled, overlayDocs, max}`.
- Static UI (flat file names only): `/` (`index.html`), `/search.html`, `/usage.html`, `/how.html`, `/benchmarks.html` and `/file.html`, with `style.css`, `how.css`, `benchmarks.css` and the ES modules `home.js`, `main.js`, `api.js`, `dom.js`, `results.js`, `search.js`, `query.js`, `file.js`, `file-view.js`, `highlight.js`, `match-nav.js`, `demo.js`, `how.js`, `benchmarks.js`, `usage.js`, `usage-view.js`, `collection.js`. See `UI.md`. A GET or HEAD on `/` or `/index.html` with a `q` parameter is a 302 to `/search.html` with the same query.

Errors are `{"error": "..."}` with no stack traces; details go to the log.

## Demo overlay (demo only)
A deliberate, small addition for "Add a file and find it" on the How it works page. The base index stays read-only; the overlay is an in-memory set of synthetic example files **held in memory for this demo**. It is per process, never written to disk, and lost on restart. It is not Kafka, streaming or delta segments, and the Spark pipeline is not re-run.
- `POST /api/demo/add` body `{"name":"ursaDemoab12cd"}`. The name must match `^[A-Za-z][A-Za-z0-9_]{2,40}$` (else 400). The server builds a fixed Java template (class `ExampleFromDemo` with `public static int <name>(int x) { return x * 2; }` and a one-line comment), tokenizes it with the same `Tokenizer`, and adds it. The document has docId = largest base docId + 1 + n (this equals base `numDocs` + n when docIds are 0..N-1, as in the pilot index, and never collides with hashed docIds), repo `ursa/demo-example`, path `demo/<name>.java`, lang `java`, license `demo`, repoRank 0.0. A duplicate name returns **409**. Response `{added, docId, tookMs, nameTokens, tokens:[{term,count}]}` (real tokenizer output). Rate limit and body-size cap apply as for other endpoints.
- The overlay holds at most 50 documents; the oldest is dropped first (FIFO). Adds are serialized and searches use an immutable snapshot, so concurrent use is safe.
- `Searcher` merges overlay postings with base postings at query time (AND/OR, `lang:`/`repo:`/`path:` filters, snippets from the in-memory text). BM25: `N` and `avgDocLen` come from the **base index only**; `df` is base df plus overlay df. Therefore a query that matches no overlay document scores exactly as before (regression test `DemoOverlaySpec`). Overlay hits carry `"demo":true`, shown as a "demo example" badge in the UI.
- Searching the identifier: the UI sends the name as typed. Lowercasing alone would lose the camelCase split points (e.g. `ursaDemoQ1` -> `ursa`, `demo`, `q`, `1` plus the full token `ursademoq1`), so the AND query would miss.

## Quoted phrases
Put code in double quotes to find it exactly, for example `"new Token("x")"`.
- A phrase opens with `"` at the start of a word and closes at the next `"` followed by whitespace or the end of the query, so inner quotes need no escaping. An unclosed quote and `""` are read as plain words.
- Matching is literal and case-sensitive, punctuation included. The ends are trimmed, and a run of whitespace matches any run of whitespace, line breaks included. An end that is a letter, digit, `_` or `-` must not have another one next to it in the file.
- Every phrase is required in both modes. Words outside the quotes are then optional and only add to the rank. `lang:`, `repo:` and `path:` work as usual; inside quotes they are text.
- `total` is exact. The snippet is centred on the first phrase match; a match over several lines is marked line by line.
- The index has no positions: files holding every word of the phrase are read and checked on each request.
- Not found: part of an identifier (`count` does not match in `count-1`). A `"` followed by a space inside the phrase ends it early. A phrase with no searchable word, such as `"==="`, returns nothing.

Timing is under Search speed below. A request is cut off with 503 after `URSA_TIMEOUT_MS` (5000 by default).

## Query latency
`QueryBench` loads an index in-process and times a fixed query list (`eval/queries.txt`: 1 warm-up pass, then 5 timed passes, single thread) through the same `Searcher.search` path as `/api/search`, snippets included. It excludes HTTP and JSON writing.
```
bash scripts/mvn.sh -B -q -pl ursa-server -am package -DskipTests
scripts/bench-queries.sh /path/to/index results/query-latency.json pilot-9-repos
```
Extra options (`--queries`, `--passes`, `--warmup`, `--k`, `--mode`) can follow the label. The output has p50/p95/p99/max/mean over all timed samples, per-query median and hit total, the zero-hit query count and JVM details; the pilot run is in `results/query-latency.json`.

## Search speed
Times search, quoted phrases and usages in-process on an index that has import data, and compares a run from before a change with one from after it:
```
scripts/search-speed.sh /path/to/index before
scripts/search-speed.sh /path/to/index after
```
Run each on the commit it measures, with nothing else busy on the machine. The script refuses uncommitted changes to the code, `eval/` or `scripts/`, builds the jar and runs 3 repeats, each a fresh JVM (`-Xmx1g`) with 1 warm-up pass and 5 timed passes, `k` 10. It writes `results/search_speed.json`, or the file named as a third argument, and keeps the other phase's section. Searching and reading only: the index is not written.

| Kind | Queries |
|---|---|
| `search` | the class names of the 20 questions and the words in `eval/common-words.txt` |
| `phrases` | each of those in quotes, and `eval/phrase-queries.txt` |
| `usages` | the class names and the capitalised common words |

Each repeat has p50 and p95 over all timed samples, the median and total of each query, a SHA-256 of the answers (totals, files in order, scores, snippets and use lines) and the load average at its start. When both sections have 3 repeats on the same machine and index, `comparison` gives per kind the gain (median repeat before minus median repeat after), the spread (the larger range of repeats in either section) and whether the answers match.

Not measured: HTTP, writing the JSON response, and the first call after a start, which builds lookup tables (the warm-up pass absorbs it).

From `results/search_speed.json`, the median of the 3 repeats in milliseconds, on the 40-repo index (21,012 files, Apple M1 Pro). "Before" is the code that tried the phrase pattern at every character of a candidate file; "after" tries it only where the phrase's first word is.

| Kind | p50 before / after | p95 before / after |
|---|---|---|
| `search` | 20.0 / 20.1 | 48.6 / 47.5 |
| `phrases` | 520.3 / 140.9 | 2309.9 / 662.5 |
| `usages` | 9.0 / 9.3 | 177.5 / 176.5 |

The `search` and `usages` differences are within the spread of the repeats. The machine had other programs open; the load averages are in the file.
