# Ursa UI and demo

Status: built and checked in Chrome on branch `simple-ui` (not merged). Anything shown with a number is measured in the browser or returned by the API, not illustrated.

## Goal

Make Ursa feel like a search engine, not an infrastructure demo. One obvious action, an immediate result, and the engineering revealed only if someone is curious.

The story: **search existing code, add something new, find it moments later.**

## The page (`/`)

A plain, quiet developer tool: white background, system font, one blue accent, thin rules instead of cards, no hero section, gradients or entrance animations. Top to bottom:

1. Small "Ursa" wordmark and one sentence, then the scope line "Keyword search across Java and Scala code", with " . Pilot collection" appended when `/api/health` reports `subset: true` (the wording comes from the API; no size is claimed).
2. A labelled search form ("Search code", text field, Search button).
3. Three example buttons: **Limit requests** (`rate limiter`), **Cache data** (`loading cache`), **Split text** (`splitter`).
4. The results list directly below. After a search, the **Match** (all words / any word) and **Language** (any / Java / Scala) controls appear just above the results.
5. Secondary buttons: **Add a searchable example** and **How it works**.
6. A quiet footer with links to the Pipeline Explorer and the Benchmark results.

The box is **keyword search** (BM25) over **Java and Scala** code. There is no semantic or natural-language search.

### Tested example queries

Tested on the pilot index (5,433 files, 9 repos), all-words mode, top 3:

| Button | Query | Top results |
|---|---|---|
| Limit requests | `rate limiter` | guava `RateLimiterTest.java`, `RateLimiter.java`, `RateLimiter.java` (android copy) |
| Cache data | `loading cache` | guava `LoadingCache.java`, `ForwardingLoadingCache.java`, `EmptyCachesTest.java` |
| Split text | `splitter` | guava `Splitter.java`, `Splitter.java` (android copy), `SplitterTest.java` |

Rejected: `retry` (top hits `Striped64`, `LongAdder`), `backoff` (no matches), `cache loader` (top hits are cache tests). Full paths are in `docs/server.md`.

## Results

A vertical list separated by thin rules. Each result: file name, `repo . path . language` (paths wrap), a highlighted snippet in its own horizontally scrolling box, and a **View on GitHub** link (`https://github.com/<repo>/blob/HEAD/<path>`, new tab, `rel="noopener noreferrer"`). Added demo examples show "Temporary demo content, no source page" instead of a link. No invented description of what code does.

States: loading ("Searching..."), empty ("No code matched. Try fewer or different words."), error, and rate limit (HTTP 429: "Too many searches in a short time. Wait a minute, then try again."); error and 429 have a "Try again" button. One shared `AbortController` slot (`api.newOperation`) cancels the in-flight request when a new search or example starts, so a slow older response cannot overwrite a newer one.

A collapsed native **Technical details** under the results holds a summary (words, mode, total, server time), a per-file table of BM25, repo rank and final score with matched words, and server status from `/api/health` (files, repos, terms).

## Add a searchable example

A short flow in a section opened by the "Add a searchable example" button:

1. A prefilled, editable function name (`ursaDemo` plus 6 random lowercase letters or digits), validated against `^[A-Za-z][A-Za-z0-9_]{2,40}$`.
2. **Add the example** posts to `POST /api/demo/add`. The page then searches for the name and highlights the hit whose `docId` equals the `docId` returned by the add call (matched by id, not by name).
3. The confirming search is retried up to 5 times with a 150 ms pause between misses. If the document still does not appear, the page says so and offers **Retry search**.
4. "Searchable after N ms, measured in this browser" is `performance.now()` from the click on Add to after the result is painted (it includes any retries; there are no artificial delays).
5. **Back to my results** restores the previous search results.

One sentence on the page says what it is: a temporary example in the server's memory, not a repository commit and not a streaming pipeline update, gone when the server restarts.

What the server does (overlay): the example is a short synthetic Java file containing the name, tokenized with the normal `Tokenizer` and added to a small in-memory overlay that every search checks together with the read-only index. It is **not** a rebuild of the main index; the Spark pipeline is not re-run. At most 50 examples are kept (oldest dropped), requests are rate limited, a duplicate name returns 409, and `URSA_DEMO_OVERLAY=false` turns the feature off (the button is then hidden). Demo results carry `demo: true`. Details and the BM25 treatment are in `docs/server.md`. This is a demo-only addition: the project's earlier decisions cut Kafka, streaming and delta segments, and nothing here brings them back. Do not describe it as incremental indexing on a resume.

## How it works (illustrated walkthrough)

A native `<dialog>` titled **Illustrated walkthrough**, opened only by the person (never automatically). It says it is an illustration, not a trace of real execution, and it shows no timing of its own.

- Two tabs: **When you search** and **When code changes**, four steps each, one short sentence at a time with a small SVG diagram of labelled boxes and arrows.
- Manual **Back** and **Next** by default. **Play** (becomes Pause) and **Replay** are optional; dots move along arrows only while playing. Under `prefers-reduced-motion` Play and Replay are hidden and nothing animates.
- **Technical details** is a collapsed native `<details>` with the real component names for the current step.
- Close with the button, Esc or a click on the backdrop; focus returns to the opener.
- Quiet entry points with the person's real values: **How did Ursa find these?** under search results (query, mode, words, `termStats` document counts, total, server `tookMs`, top-hit BM25 / repo rank / final) and **How did this become searchable?** after an example is added (name, real tokens and counts, browser-measured ms, server add time).
- Only components that exist are shown: one server, in-memory index, tokenizer, postings lists, BM25, repo rank, snippets, the in-memory overlay, and for the offline build Spark and HDFS. Never shown or mentioned: search servers A and B, shards, replicas, a coordinator, Kafka, a cache, or a streaming pipeline.
- The "When code changes" tab ends with a static, clearly separate note **How the main index is really built** (Spark reads the code, splits and counts words, sorts and writes compressed gap + variable-length postings, the server loads the index). "No rebuild needed" is claimed only for the demo overlay.

## Source layout (`ursa-server/src/main/resources/ui/`)

Plain ES modules, no framework, one stylesheet, flat names (the server only serves `[A-Za-z0-9_.-]+` files).

| File | Responsibility |
|---|---|
| `index.html` | stable markup for the page and the dialog |
| `style.css` | the one shared stylesheet (CSS variables for colour, spacing, type) |
| `main.js` | wiring, scope line from `/api/health` |
| `api.js` | every request, plus `newOperation()` cancellation |
| `search.js` | search form, results, states, filters, Technical details |
| `demo.js` | add-an-example flow |
| `walkthrough.js` | the dialog and its diagrams |
| `results.js`, `dom.js`, `session.js` | one hit's markup, DOM helpers, what the person has done |
| `explorer.html`, `explorer.js`, `explorer.css` | the earlier tabbed Search / Pipeline Explorer / Results UI, kept as is |

## Where the rest of the work lives

The existing tabbed pages are kept, not deleted. They move to `explorer.html` and are linked from the walkthrough:

- **Pipeline Explorer:** paste code and see tokens, term frequencies, postings, gaps, the actual VLong/VInt hex bytes, and the size comparison.
- **Results:** compression, join timings, MapReduce comparison, import-graph stats and scaling, drawn as purpose-built charts. Every card names its input, and the numbers come from `results/`.

## Technical constraints

- The server serves only flat file names from the classpath `ui/` folder (letters, digits, `_`, `.`, `-`; extensions html, css, js, svg).
- Strict content-security policy: `script-src 'self'; style-src 'self'`. No inline styles or scripts, no CDNs, no frameworks. The DOM is built with `createElement` and `textContent`.
- API used by the UI: `GET /api/search`, `GET /api/related`, `POST /api/explain`, `GET /api/results`, `GET /api/health`, plus `POST /api/demo/add` and `GET /api/demo/status`. See `docs/server.md`.
- The public deployment is read-only apart from the in-memory demo overlay, with request-size caps, timeouts and a per-IP rate limit.

## Honesty rules

- Every number on screen is measured or comes from the API or `results/`. Nothing is invented.
- The demo index is a **subset** (currently 9 repos in the pilot; the full corpus run is still pending) and is labelled as one.
- No claims of semantic search, other languages, or production-scale performance.
- Snippets come from permissively licensed repositories (Apache-2.0, MIT, BSD); each result links back to its source.

## Known limits to say out loud in a demo

- Keyword search only: use words that appear in the code.
- Usage ranking is per repository, not per file, and measures popularity, not quality.
- On the 9-repo pilot, a search whose top 20 all come from one repo shows no ranking change. A wider corpus will spread results across more repos.
- The live update is an in-memory demo overlay, not a rebuilt index.

## Build status

| Piece | Status |
|---|---|
| Plain search page, example buttons, results, states (loading, empty, error, 429) | Built, checked in Chrome (desktop, 420, 320 and 160 px wide) |
| Stale-response cancellation | Built, checked (two quick example clicks: last one wins) |
| Technical details, language and mode controls | Built, checked |
| Add a searchable example (docId highlight, bounded retry, Back to my results) and `POST /api/demo/add` overlay | Built, server tests (45 total) and browser checked |
| Illustrated walkthrough (both tabs, Back/Next/Play/Replay, Esc, focus return) | Built, checked in Chrome |
| `prefers-reduced-motion` behaviour | Implemented in CSS and JS, not exercised in a browser (no emulation available in the test tool) |
| Real screen reader pass | Not done; labels, roles, `role=status` and native dialog/details are used |
| Tested example queries | Recorded above and in `docs/server.md` |
| Full-corpus demo index and Railway deploy | Waiting on the full-corpus approval and a GitHub repo |
