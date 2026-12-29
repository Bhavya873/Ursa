# Ursa UI

Plain HTML, CSS and JavaScript served by the Scala server from `ursa-server/src/main/resources/ui/`. A home page (the wordmark), four pages in the top bar (Code search, Class usage, How it works, Benchmarks) and a full-file page opened from a hit.

## Goal

It should look like a developer tool: dense, left-aligned, the code is the content. No hero artwork, no cards, no decoration. The home page asks for a class name; Code search is keyword search (BM25) over Java and Scala code, not semantic search.

## Design rules (`style.css`, shared by every page)

- Colour tokens as CSS variables on `:root`, with a light and a dark set (`prefers-color-scheme`): `--bg`, `--text`, `--secondary`, `--muted`, `--border`, `--code-bg`, `--line-bg` (the line named by the address), `--accent`, `--mark`.
- Type: system sans at 14 px body, 16 px for headings, 13 px for secondary text, 28 px for the home heading only; two weights only (400 and 500). Monospace for paths, code and numbers; tabular numerals.
- Spacing: a 4 px scale (`--s1` to `--s6`, 4 to 32 px).
- Radius at most 6 px (`--radius`). No shadows, no gradients, no animation.
- One accent colour, used only for links, focus rings and the current state. The file page adds two quiet syntax colours (`--kw`, `--str`); comments use `--muted`.
- Visible `:focus-visible` outline on everything interactive. Native elements (`details`, `button`, `a`, `table`) first.

## Pages

**Home (`/`)**: what Ursa is for. The heading "See how real projects use it", one labelled box for a class name (a plain GET form to `/usage.html`, so it works without JavaScript), five example classes with their libraries, and one line with the file and repository counts from `/api/health` (hidden when health cannot be read). The top bar has no search field here. The examples need an index with import data; `home.test.mjs` checks that each one found an expected answer in `results/usage-score-after.json`.

**Code search (`/search.html`)**: top bar with wordmark, search field and nav; a line saying what is searched (collection numbers come from `/api/health`) and four example queries; then the result list. Controls above the list: Language (All / Java / Scala), Repository, Path, Match (all words / any word) and, when a filter is set, Clear filters.

**Class usage (`/usage.html?class=Splitter`)**: how indexed projects use one class. The top bar field takes a class name here (a plain GET form, so Back, reload and sharing need no history code). The heading is the full class name, then "Imported by N files in M repositories" (imports, not uses) and how many files are shown (10 are asked for), then up to 5 other classes with the same simple name. Each file has its path (opens the file page at the first use line), language, licence, a GitHub link at that line, Copy, and the example with line numbers and the class name marked. Shared indentation is removed on screen, and Copy puts exactly those lines on the clipboard. Where the clipboard is missing (plain HTTP outside localhost) or refuses, the code is selected and the page says to copy it with the keyboard. There is no Copy button when the line had to be cut.

| Class usage state | What shows |
|---|---|
| No class given | what to type and three example classes |
| Loading | "Finding files that import X…" |
| Unknown class | no file imports or declares it, a hint on case and full names, a link to code search |
| Known class, no file imports it | that sentence and the same link |
| Invalid name (400) | what a class name looks like |
| Index without import data (404) | says so |
| Timeout (503 or 8 s), 429, other failure | an `alert` note with Retry |

**How it works (`/how.html`)**: the pipeline diagram, a stage list, a "try the index format" box (paste code; `POST /api/explain` returns tokens, postings, gaps and encoded bytes), and "Add a file and find it" (the demo overlay, below).

**Benchmarks (`/benchmarks.html`)**: sections built from `GET /api/results`, which serves the files in the index's `results/` folder. Each section names its input and source file. A missing file is left out, and a synthetic or fixture file is labelled as such.

## Search behaviour

- Keyword search was at `/` before the home page. The server redirects `/?q=...` to `/search.html` with the same query, so old links keep working.
- URL state: `q` and `mode` (`or`; `and` is the default). Defaults are left out. Each search pushes a history entry, so Back and Forward walk through searches, and a URL can be shared.
- Filters: `lang:`, `repo:` and `path:` live in `q` itself, so there is one place that holds them. The controls follow the box as it is typed; the address and the results update when the search is submitted or a control is used. A repeated filter keeps only the last one, as the server does. A link with the older `lang=` parameter is read and rewritten. Repository takes the full `owner/name` (suggestions are the repositories seen in results so far); Path matches any part of a path; neither value can hold a space. Enter or leaving a changed field applies it.
- Folding of copies: hits with the same snippet are shown as one row (the copy with the shortest path) plus a "N more copies" line listing the others. Hits with an empty or brace-only snippet are never folded.
- Why this rank: a native `details` per hit showing text match (BM25), repo rank (PageRank), the matched words with their document frequency, and `final = bm25 x (1 + rankWeight x repoRank)`. `rankWeight` is read from `/api/health`.
- Related terms: for the first two query terms, `GET /api/related` (PMI from the MapReduce job); each is a link that searches for it.
- Snippets mark the matching words; a hit's path opens the file page and a snippet line number opens it at that line; a separate GitHub link opens in a new tab (`rel="noopener noreferrer"`), except on demo hits.

**File (`/file.html?repo=&path=&q=#L12`)**: the whole indexed file from `GET /api/file`, with line numbers that link to their line (`#L12`) and the words of `q` marked. It opens at the first match, unless the address names a line; going Back to an address without one clears the selection. Stepping with `n` or `p` leaves `#L` in the address, so a reload opens at that line again. A bar that stays at the top has Back to results, the file name, the count (`3 of 170`, one per marked word) and Previous / Next (`p` / `n`, wrapping at both ends). A query with nothing to match (none, or only `lang:`, `repo:`, `path:`) shows no bar. Comments, strings and keywords of Java and Scala are coloured (`highlight.js`, a small lexer, not a parser); inside a match they take the text colour, and a line over 100,000 characters is left uncoloured. Every code colour is at least 4.5:1 on the backgrounds it is read on (tested). Lines are added in batches so the page stays responsive. A file that is not in the index gets a short note.

## States

Nothing found (code search and class usage): the sentence saying so, then "Close names:" with links, then on code search "Remove lang:scala" links, each with the file count the server got by running it. The first link is larger and is the one to take. "Try any word" and "Search the code for X" come after. With nothing to offer, only the sentence and the existing link or button show.

| State | What shows |
|---|---|
| Loading | results dimmed, count line says searching |
| No match | a short note, with Try any word where it applies; no related terms |
| Only filters, no word | a note asking for a word; no count |
| Error | an `alert` note with a Retry button; earlier results stay on screen |
| 429 | "Too many requests", with the wait taken from `Retry-After` |
| Timeout (8 s) | "The server took too long to answer", with Retry |

Searches and demo requests share one `AbortController` (`startRequest()` in `api.js`), so the newest request wins.

## Files (`ursa-server/src/main/resources/ui/`)

| File | Role |
|---|---|
| `index.html`, `search.html`, `how.html`, `benchmarks.html` | page markup |
| `style.css` | tokens, base, top bar, home page, search page, tables and code (all pages) |
| `how.css`, `benchmarks.css` | page-only rules |
| `home.js` | home page collection line and the `/` shortcut (pages and links tested by `home.test.mjs`) |
| `main.js` | search page start, collection line from `/api/health` |
| `collection.js` | the sentence saying what is indexed, for both (tested by `collection.test.mjs`) |
| `search.js` | history, search, filter controls, states, related terms |
| `query.js` | the address and the filters in the query text (tested by `query.test.mjs`) |
| `results.js` | one hit's markup, folding, "Why this rank" |
| `file.html`, `file.js`, `file-view.js`, `highlight.js`, `match-nav.js` | the full-file page; `file-view.js` builds the lines, `highlight.js` colours them, `match-nav.js` picks the next match (tested by `ursa-server/src/test/js/`, run with `node --test ursa-server/src/test/js/*.mjs`) |
| `usage.html`, `usage.js`, `usage-view.js` | the class usage page; `usage-view.js` has the parts without a DOM (tested by `usage-view.test.mjs`) |
| `how.js` | index-format explorer, starts the demo |
| `demo.js` | add a file and find it |
| `benchmarks.js` | draws the Benchmarks sections |
| `api.js`, `dom.js` | every request, timeout and `describeError()`; small DOM helpers |

## Constraints

- Flat file names only (`[A-Za-z0-9_.-]+`; html, css, js, svg).
- CSP: `default-src 'self'; style-src 'self'; script-src 'self'; img-src 'self' data:`. No inline scripts or styles, no CDNs, no framework. The DOM is built with `createElement` and `textContent`, never `innerHTML` with data.
- Endpoints used: `GET /api/search`, `GET /api/file`, `GET /api/usages`, `GET /api/related`, `GET /api/health`, `GET /api/results`, `POST /api/explain`, `POST /api/demo/add`, `GET /api/demo/status`. See `docs/server.md`.

## Honesty rules

- Every number on screen comes from the API or from a file in `results/`. Nothing is hard-coded or invented. This file quotes no measurements: see `results/` and the Benchmarks page.
- The demo overlay is temporary: held in memory, lost on restart, capped, and not a rebuild of the main index (no Spark run, no streaming). The page says so.
- The collection is labelled a subset when `/api/health` reports `subset: true`.
- No claims of semantic search, other languages or production-scale performance.

## Known limits

- Keyword search only: use words that appear in the code.
- GitHub links open the commit that was indexed (third column of `repos.tsv`), so a `#L` anchor points at the line shown. An index without that column, or a repo with no recorded commit, links `HEAD`, where a line may have moved since indexing. Search result and file page links open the top of the file.
- A class usage example is a window of lines chosen by position, not a whole statement or method. It can start or end in the middle of one, or include unrelated neighbouring code and comments.
- Repo rank is per repository, not per file, and measures import popularity, not quality.
- The screen reader pass has not been done; labels, `role` status and alert, and native `details` are used.
- Nothing animates, so `prefers-reduced-motion` needs no handling.
