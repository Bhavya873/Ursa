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
- `GET /api/results` : `[{name, data}]`, one per `results/*.json`; `[]` when none. The UI draws arrays of objects as a table (plus a bar chart when there is a string and a number column) and flat number maps as a bar chart.
- `GET /api/health` : `{status, numDocs, numTerms, generation, subset}`.
- `GET /` and `/style.css`, `/app.js` : static UI.

Errors are `{"error": "..."}` with no stack traces; details go to the log.
