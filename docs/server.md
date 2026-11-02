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

## Index layout read
`postings/part-*` (SequenceFile Text -> BytesWritable, `PostingsCodec`), `docs.tsv`, `content.jsonl`, `stats.json`. Optional: `repo_rank.tsv`, `related-terms.jsonl`, `repos.tsv`, `results/*.json`. Postings are held compressed and decoded per lookup; file contents are read from `content.jsonl` by byte offset.

## API
- `GET /api/search?q=&k=&mode=and|or&lang=` : query text may hold `lang:`, `repo:`, `path:` filters. Returns `{query, mode, terms, filters, total, tookMs, hits:[{docId, repo, path, lang, license, score:{bm25, repoRank, final}, matchedTerms, snippet:[{line, text, matches:[[start,end]]}]}]}`.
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
- `GET /api/health` : `{status, numDocs, numTerms, generation, subset}`.
- `GET /` and `/style.css`, `/app.js` : static UI.

Errors are `{"error": "..."}` with no stack traces; details go to the log.
