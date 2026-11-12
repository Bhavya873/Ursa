# Ursa UI and demo

Status: built and checked in Chrome on branch `simple-ui`, merged into `main` (merge commit d05521a). Anything shown with a number is measured in the browser or returned by the API, not illustrated.

## Goal

Make Ursa feel like a search engine, not an infrastructure demo. One obvious action, an immediate result, and the engineering revealed only if someone is curious.

The story: **search existing code, add something new, find it moments later.**

## The page (`/`)

Plain HTML, CSS and JavaScript: a centred column (max width 42rem), white background, dark text, system font, one blue accent, thin rules between results, no gradients, hero section, cards or entrance animations. Top to bottom:

1. "Ursa" and the sentence **"Search Java and Scala code across open-source repositories."** Below it, quietly: "Keyword search across Java and Scala code" with " . Pilot collection" added when `/api/health` reports `subset: true`, and **In the pilot index: 5,433 files in 9 repositories** (the numbers come from `numDocs` and `numRepos`; nothing is hard-coded).
2. A **Search code** label, the field (placeholder "rate limiter"), a **Search** button. Enter submits.
3. **Try an example:** three buttons that fill the field and search immediately.
4. After a search: **Match** (All words / Any word) and **Language** (Any / Java / Scala) just above the results. The query and both filters stay as chosen; changing a filter searches again.
5. Results.
6. **Add a searchable example** and **How search works** (this button reads **How this search worked** once a search has succeeded).
7. Footer: links to the Pipeline Explorer and Benchmark results, and the license note.

The box is **keyword search** (BM25) over **Java and Scala** code. There is no semantic or natural-language search. Terms such as BM25 and postings appear only under Technical details and in the walkthrough's collapsed "Technical details".

### Tested example queries

Tested on the pilot index (5,433 files, 9 repos), all-words mode, top 3:

| Button | Query | Top results |
|---|---|---|
| Limit requests | `rate limiter` | guava `RateLimiterTest.java`, `RateLimiter.java`, `RateLimiter.java` (android copy) |
| Cache data | `loading cache` | guava `LoadingCache.java`, `ForwardingLoadingCache.java`, `EmptyCachesTest.java` |
| Split text | `splitter` | guava `Splitter.java`, `Splitter.java` (android copy), `SplitterTest.java` |

Rejected: `retry` (top hits `Striped64`, `LongAdder`), `backoff` (no matches), `cache loader` (top hits are cache tests). Full paths are in `docs/server.md`.

## Results

A plain list with dividers. Each result: the **file name** (heading), the **code snippet** with matching words highlighted (the visual focus, in its own horizontally scrolling box), then small muted `repository . path . language`, then **View on GitHub** (`https://github.com/<repo>/blob/HEAD/<path>`, new tab, `rel="noopener noreferrer"`). Temporary examples show the bold label "Temporary example (not from a repository)" instead of a link.

Above the list: "Showing 8 of 42 matching files" (or "Showing 5 results" when all are shown; `total` is the API's real count) and **Search time: N ms** (`tookMs`, measured inside the server, so it excludes the network; the caveat is in Technical details).

States, each visually distinct and with a next action:

| State | What the person sees |
|---|---|
| Loading | "Searching..." and the current list dimmed |
| No matches | grey box "No matches. Try fewer words." with **Edit search** (focuses and selects the field) |
| Error | red-bordered box "Error: ..." with **Retry** |
| Rate limit (HTTP 429) | "Error: Too many requests. Try again in about N seconds." (N from `Retry-After`) with Retry |
| Timeout (8 s) | "Error: The server took too long to answer." with Retry |

A failed search never clears earlier results: they stay, with "The results below are from your previous search." next to the error. Stale responses are cancelled: searches and demo requests share one `AbortController` (`startRequest()` in `api.js`), so the newest request always wins.

A collapsed native **Technical details** holds the words searched, the mode, the total, a per-file table (text score BM25, repo rank, final score, matched words) and server status (files, repositories, terms).

## Add a searchable example

Opened by **Add a searchable example**. If the server has the overlay switched off (`/api/demo/status` is 404 or not enabled) the button is disabled and the page says "Adding examples is turned off on this server." One visible note: **"Temporary example. It is removed when the server restarts."**

Three stages, one primary action each:

1. **Choose a name.** Prefilled with `ursaDemo` plus 6 random lowercase letters or digits. The page checks the name automatically (a search, debounced 500 ms) and says "Name is free." or "That name is already used." with **Use a new name**. Names are validated against `^[A-Za-z][A-Za-z0-9_]{2,40}$`.
2. **Add example.** Posts to `POST /api/demo/add`. A 409 (name taken in the meantime) offers a new name; a 429, timeout or other error shows a message and **Retry**.
3. **Find it.** Automatically searches for the name, up to 5 tries 150 ms apart, and confirms the hit by the returned `docId` (not by name). On success: "Success: your example was added and found. It is highlighted in the results.", the result is shown with an accent border, and the buttons **How did this work?** and **Back to search** appear. If it never appears the page says so and offers **Retry search**.

Measured outcome, two numbers with units and labels: **Added and found in N ms** (browser `performance.now()` from the click on Add until the result is painted, including the network round trip) and **the server itself needed M ms to add it** (`tookMs` from the add response). No artificial delays.

What the server does (overlay): the example is a short synthetic Java file containing the name, tokenized with the normal `Tokenizer` and added to a small in-memory overlay that every search checks together with the read-only index. It is **not** a rebuild of the main index; the Spark pipeline is not re-run; it is not a repository commit and not a streaming pipeline update. At most 50 examples are kept (oldest dropped), requests are rate limited, a duplicate name returns 409, and `URSA_DEMO_OVERLAY=false` turns the feature off. Demo hits carry `demo: true`. Details and the BM25 treatment are in `docs/server.md`. Do not describe this as incremental indexing on a resume.

## How search works (illustrated walkthrough)

A native `<dialog>` titled **Illustrated walkthrough**, opened only by the person, never automatically. It says it is "an illustration of how Ursa works, not a live view of the server" and shows no timing of its own. One step is visible at a time: a step list with the current step highlighted, a basic SVG diagram of labelled boxes and arrows (a dot moves along the arrows; no motion under `prefers-reduced-motion`), a heading, one sentence, one line with the person's own values, and a collapsed **Technical details**. Controls: **Back**, **Next**, **Replay**, **Close** (also Esc or a click outside); the count reads "Step 2 of 4". Focus returns to the opener on close. It is tied to the search that opened it (or, from **How did this work?**, to the example that was added).

Search steps (exact names): **Read your search** -> **Find matching files** -> **Rank matches** -> **Show code**. Technical details hold the Tokenizer rules, postings lists (gap + VLong/VInt bytes), BM25 (k1 = 1.2, b = 0.75), repo rank (PageRank, computed offline with Spark) and the snippet rule.

Example steps: **Send the example** -> **Split into words** -> **Add to the extra index** -> **Find it** (real tokens and counts, the browser-measured time and the server time). The tab ends with a separate note, **How the main index is really built** (Spark reads the code, splits and counts words, sorts and writes compressed postings, the server loads the index). "No rebuild needed" is claimed only for the temporary overlay.

Only components that exist are drawn: one server, the in-memory index, tokenizer, postings lists, BM25, repo rank, snippets, the overlay, and (offline) Spark and HDFS. Never shown or mentioned: search servers A and B, shards, replicas, a coordinator, Kafka, a cache, or a streaming pipeline.

## Source layout (`ursa-server/src/main/resources/ui/`)

Plain ES modules (no classes, no framework), one stylesheet, flat file names (the server only serves `[A-Za-z0-9_.-]+`).

| File | Responsibility |
|---|---|
| `index.html` | all static markup, including the dialog |
| `style.css` | the one stylesheet for the page (a few variables, simple class selectors) |
| `main.js` | starts the page, collection info from `/api/health` |
| `api.js` | every request, timeout, cancellation, `describeError()` |
| `search.js` | `searchCode()`, `renderResults()`, states, filters, Technical details |
| `demo.js` | `addDemoExample()` and the three stages |
| `walkthrough.js` | `showWalkthrough()`, the steps as plain arrays of objects, SVG drawing |
| `results.js`, `dom.js`, `session.js` | one hit's markup, small helpers, what the person has done |
| `explorer.html`, `explorer.js`, `explorer.css` | the earlier tabbed Search / Pipeline Explorer / Results UI, restyled to match the landing page (same plain tokens, no animations, dark mode via `prefers-color-scheme`); functionality unchanged |

## Where the rest of the work lives

The existing tabbed pages are kept, not deleted. They move to `explorer.html` and are linked from the walkthrough:

- **Pipeline Explorer:** paste code and see tokens, term frequencies, postings, gaps, the actual VLong/VInt hex bytes, and the size comparison.
- **Results:** compression, join timings, MapReduce comparison, import-graph stats and scaling, drawn as purpose-built charts. Every card names its input, and the numbers come from `results/`.

## Technical constraints

- The server serves only flat file names from the classpath `ui/` folder (letters, digits, `_`, `.`, `-`; extensions html, css, js, svg).
- Strict content-security policy: `default-src 'self'; style-src 'self'; script-src 'self'; img-src 'self' data:`. No inline styles or scripts, no CDNs, no frameworks. The DOM is built with `createElement` and `textContent`.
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
| Search page, examples, results, loading / no-match / error / 429 / timeout states | Built, checked in Chrome (1000, 420, 320 and 160 px wide, no sideways page scroll) |
| Previous results kept on error; stale responses cancelled | Built, checked (failed refetch keeps 5 hits and shows Retry; two quick example clicks: last wins) |
| Technical details, Match and Language controls | Built, checked |
| Add a searchable example (auto name check, collision offer, docId highlight, bounded retry, Back to search) and `POST /api/demo/add` overlay | Built, server tests (45 total) and browser checked |
| Demo disabled state (`URSA_DEMO_OVERLAY=false`) | Server returns 404 (tested); the disabled button and note are in the code but were not exercised in the browser |
| Illustrated walkthrough (both flows, Back/Next/Replay, Esc, focus return) | Built, checked in Chrome |
| `prefers-reduced-motion` | In CSS (dot animation off); not exercised in a browser (the test tool cannot emulate it) |
| Screen reader pass | Not done; labels, `role=status` / `alert`, native dialog and details are used |
| Results page (`explorer.html#results`) | Unchanged: names its input on every card, compression headline cites `results/pilot-compression.json` (5.27x vs raw longs on the pilot index); `results/compression.json` is the toy index (5.486x); a pairs-versus-stripes comparison is in `results/mr-pairs-vs-stripes.json`, built from synthetic input; its generic stat cards (up to 6 per section) were not trimmed |
| Tested example queries | Recorded above and in `docs/server.md` |
| Full-corpus demo index and Railway deploy | Waiting on the full-corpus approval and a GitHub repo |
