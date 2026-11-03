# Ursa UI and demo

Status: design agreed, build in progress on branch `simple-ui` (not merged). Items marked **(planned)** are not built or verified yet. Anything marked **(real)** is measured or computed by the server, not illustrated.

## Goal

Make Ursa feel like a search engine, not an infrastructure demo. One obvious action, an immediate result, and the engineering revealed only if someone is curious.

The story: **search existing code, add something new, find it moments later.**

## The default screen (`/`)

```text
                         URSA
           Find code without knowing where to look.

              [ Search code, e.g. rate limiter   (search) ]

              Or try an example:
       [Limit requests] [Cache data] [third example]

       Results appear here.

                 [See a live update]
                 [See how it works]
```

- One search box, three example buttons, two secondary buttons. Nothing else on the first screen: no scores, charts, dropdowns or server status.
- The box is **keyword search** (BM25) over **Java and Scala** code only. The placeholder says so. There is no "describe what you need" search, because semantic retrieval is not implemented.
- The example buttons use everyday labels ("Limit requests") but run fixed keyword queries (for example `rate limiter`). The agent tests candidates against the real index and keeps only queries whose top results are good. The tested queries and their top results are recorded in `docs/server.md` **(planned)**.

## Results

Each result shows:

```text
RateLimiter.java
google/guava · guava/src/com/google/common/util/concurrent/RateLimiter.java · java

[highlighted code snippet]

[View source]
```

- Heading is the **file name**. No invented description of what the code does.
- "View source" links to `https://github.com/<repo>/blob/HEAD/<path>` in a new tab.
- Empty state: "No code matched. Try fewer or different words." Error state shows a plain message.
- Hidden under a collapsed **Technical details**: BM25 / repo-usage / final score, matched terms, a language filter (java, scala, any), all-words or any-word mode, and server status (files and terms in the index).

## See a live update

A guided five-step stepper. Nobody has to write code, understand the backend, or refresh the page.

1. **Name it.** "Give our example function a unique name." The input is prefilled with a random identifier such as `ursaDemoa1b2c3` and can be edited.
2. **Check.** Search that name. Result: "Not found yet."
3. **Add.** Click "Add example to demo."
4. **Watch.** Show "Adding...", then automatically search again and reveal the new result.
5. **Explain.** "Your example is now searchable. No full rebuild needed."

What is **(real)**:

- The time shown ("Searchable after N ms") is measured in the browser from the click to the result appearing. There are no artificial delays.

What this actually is, and what it is not:

- The server keeps a small **in-memory overlay** on top of the read-only index. The example function (a short synthetic Java file containing the name) is tokenized and added to the overlay, and every search checks the base index and the overlay together.
- It is held in memory for this demo and **disappears when the server restarts**.
- The Spark pipeline is **not** re-run, and the main index is not changed. "No full rebuild needed" applies only to this overlay, not to the main index.
- Limits: at most 50 demo documents (oldest dropped first), the name must match `^[A-Za-z][A-Za-z0-9_]{2,40}$`, requests are rate limited, and the whole feature can be turned off with `URSA_DEMO_OVERLAY=false`.
- Demo results carry a small "demo example" badge so they are never mistaken for real corpus code.
- This is a demo-only addition. The project's earlier decisions cut Kafka, streaming and delta segments, and nothing here brings them back. Do not describe it as incremental indexing on a resume.

## See how it works (illustrated walkthrough)

A large popup, labelled **"Illustrated walkthrough"** (not "live trace"): it explains the flow and does not claim to show real execution timing.

Mechanics **(planned)**:

- Two tabs: **When you search** and **When code changes**.
- Four steps per tab, one plain sentence each, shown with SVG boxes and arrows and moving dots (CSS animation).
- Controls: Back, Pause/Play, Next, Replay, Close (X, Esc, or click outside), and a "Step N of 4" indicator.
- "Show technical details" reveals the real component names.
- Reduced-motion users get the same steps as static diagrams with Back/Next only.
- Accessible modal: focus moves in and is trapped, Esc closes, focus returns to the opener, the step sentence is announced to screen readers, fully keyboard operable, readable at about 420 px wide.

It connects to what the person just did:

- After a search: **"How did Ursa find these?"** opens the search tab with their actual query, mode, matched terms, total matches and the server's measured time **(real)**.
- After a live update: **"How did this become searchable?"** opens the code-changes tab with their function name, its real tokens, and the measured time **(real)**.

### When you search (4 steps)

| Step | Plain sentence | What is shown |
|---|---|---|
| 1. Read your search | "Your search is split into words." | The real tokens (camelCase and snake_case split too) and any filters |
| 2. Look up each word | "Each word has a compressed list of the files that contain it." | Dots from each query word to its list; real document counts per word |
| 3. Keep and rank the matches | "All-words keeps files in every list; any-word keeps files in at least one. Ursa scores them by text relevance plus a small boost for how widely the repo is depended on." | The real score of the top hit |
| 4. Show the code | "You get matching code with a link to its source." | A result expanding into a highlighted snippet |

Technical details: Tokenizer, postings lists decoded from gap + VLong/VInt bytes, BM25 (k1 = 1.2, b = 0.75), repo rank from PageRank, snippet = best line plus or minus two.

### When code changes (4 steps, the demo path)

| Step | Plain sentence | What is shown |
|---|---|---|
| 1. Receive the change | "The demo sends the new example function to the server." | The user's function name |
| 2. Prepare it for search | "Its words are split and counted." | The real tokens and counts |
| 3. Make it searchable | "The words are added to a small extra index that the server checks together with the main index. It is held in memory for this demo and lost on restart." | The overlay joining the main index |
| 4. Find the new code | "Searching the name now returns it." | The measured milliseconds |

A separate, static note, **"How the main index is really built,"** shows four small steps: Spark reads the code corpus, splits and counts words, sorts and writes compressed postings (gap + variable-length bytes), and the server loads the index. It is not animated per user action.

### What the walkthrough does not show, on purpose

Ursa today is **one server holding the index in memory**. The walkthrough never draws or names search servers A and B, shards, replicas, a coordinator, a Kafka queue, a cache, or a streaming pipeline, because none exist. Showing them would misdescribe the project.

## Visual design

- System font, generous whitespace, one accent colour, no images, calm tone.
- No heavy animation. A short fade is fine, and `prefers-reduced-motion` is respected.
- Accessible: labelled controls, visible focus rings, sufficient contrast, `aria-live` for status text, keyboard-operable stepper.
- Responsive down to about 420 px.
- Removed from the default screen: live charts, ranking dropdowns, shard panels, failure buttons. No server-failure demo, since there are no replicas to fail.

## Where the rest of the work lives

The existing tabbed pages are kept, not deleted. They move to `explorer.html` and are linked from the walkthrough:

- **Pipeline Explorer:** paste code and see tokens, term frequencies, postings, gaps, the actual VLong/VInt hex bytes, and the size comparison.
- **Results:** compression, join timings, MapReduce comparison, import-graph stats and scaling, drawn as purpose-built charts. Every card names its input, and the numbers come from `results/`.

## Technical constraints

- The server serves only flat file names from the classpath `ui/` folder (letters, digits, `_`, `.`, `-`; extensions html, css, js, svg).
- Strict content-security policy: `script-src 'self'; style-src 'self'`. No inline styles or scripts, no CDNs, no frameworks. The DOM is built with `createElement` and `textContent`.
- API used by the UI: `GET /api/search`, `GET /api/related`, `POST /api/explain`, `GET /api/results`, `GET /api/health`, plus the new `POST /api/demo/add` and `GET /api/demo/status` **(planned)**. See `docs/server.md`.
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
| Search, Pipeline Explorer and Results pages (current UI) | Built, verified in Chrome |
| Search-first landing screen with examples | In progress (planned) |
| Live-update stepper and `POST /api/demo/add` overlay | In progress (planned) |
| Illustrated walkthrough popup | In progress (planned) |
| Tested example queries | To be recorded after the agent verifies them |
| Full-corpus demo index and Railway deploy | Waiting on the full-corpus approval and a GitHub repo |
