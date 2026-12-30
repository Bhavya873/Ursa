# Decisions

One entry per non-obvious choice: date, choice, alternatives, reason.

## 2026-11-02: no Bespin dependency; declare dependencies explicitly
- **Choice:** Maven dependencies declared explicitly in the parent `pom.xml`: Spark 3.5.6 (Scala 2.12), Hadoop 3.3.6, Scallop 6.0.1, args4j 2.33, `tl.lin:lintools-datatypes` 1.1.1, ScalaTest 3.2.19.
- **Alternatives:** keep `io.bespin:bespin:1.0.6` as the course does.
- **Reason:** `io.bespin:bespin:1.0.6` is not on Maven Central (latest there is 1.0.4, Scala 2.11), so the course `pom.xml` cannot build outside the course environment. Verified: `mvn dependency:tree` on the course project left bespin unresolved (`bespin-1.0.6.pom.lastUpdated`, HTTP 404). Bespin only supplied Spark, Hadoop, Scallop, args4j and the `tl.lin` data types, all available on Central. The Bespin `Tokenizer` is replaced by our own code-aware tokenizer in `ursa-common`.
- Scala 2.12.20, Maven and Java 1.8 target stay as in the course.

## 2026-11-02: scala-maven-plugin instead of maven-scala-plugin
- **Choice:** `net.alchim31.maven:scala-maven-plugin` 4.9.2 and `scalatest-maven-plugin` 2.2.0.
- **Alternatives:** the course's `org.scala-tools:maven-scala-plugin` 2.15.2.
- **Reason:** the 2.15.2 plugin is unmaintained and unreliable on Java 17. Scala sources live in `src/main/scala` (course keeps them under `src/main/java`); Java MapReduce sources stay in `src/main/java`. Shade plugin filters copied from the course pom.

## 2026-11-02: arm64 JDK 17 via Homebrew, wrapper script
- **Choice:** `brew install openjdk@17 maven`; all Maven calls go through `scripts/mvn.sh`, which sets `JAVA_HOME` to the arm64 JDK.
- **Reason:** the system Temurin 17 at `/Library/Java/JavaVirtualMachines/temurin-17.jdk` is x86_64 and fails with "Bad CPU type in executable" on this arm64 Mac. Bytecode target stays 1.8 (the course setting); the runtime is JDK 17 (Spark 3.5 supports it with `--add-opens` flags, set in the parent pom `test.argLine`).

## 2026-11-02: Colima for Docker
- **Choice:** `colima start --cpu 4 --memory 8 --disk 40`.
- **Reason:** Docker CLI was installed but no daemon was running. Scaling numbers are therefore single host, shared cores, and are labelled that way.

## 2026-11-02: scope (see PLAN.md)
Java and Scala corpus only; no Kafka, streaming, delta merge or YARN; MapReduce runs on Hadoop's local runner against HDFS; index format is A3's (VLong gap + VInt tf, SequenceFile); curated repo list with no GitHub API.

## 2026-12-10: source-only clones, batched corpus build, per-document gzip snippet text
- **Source-only clones:** `scripts/clone.sh` runs `git clone --depth 1 --filter=blob:none --no-checkout`, then `git sparse-checkout set --no-cone` with `*.java`, `*.scala` and case-insensitive top-level `LICENSE*`, `LICENCE*`, `COPYING*`, then `git checkout HEAD`. These are the only files `CorpusBuilder` reads (sources, and the first top-level file whose upper-cased name starts with LICENSE, LICENCE or COPYING). README and NOTICE are not read, so they are not fetched. Because the other files are gone, `filesSeen` and `otherExtension` shrink; kept files, bytes kept and licences are identical (checked on `scopt/scopt` and `apache/commons-text`, see `docs/LOG.md`). Alternative: keep `--depth 1` full clones; reason for the change: smaller disk use per clone.
- **Batched build:** `scripts/build-corpus-batched.sh` clones N repos (default 10), runs the unchanged `CorpusBuilder` on them, deletes the clones, and `MergeCorpus` merges the batch outputs. A batch is complete when its `stats.json` exists, which is what makes the script resumable. `MergeCorpus` dedupes by content sha across batches with the same rule as `CorpusBuilder` (smallest `(repo, path)` wins). Merged stats: `filesSeen`, `bytesSeen` and the drop reasons are sums over batches; `filesKept` is the sum of batch kept minus `crossBatchDuplicates`; `filesDropped.duplicate` includes the cross-batch copies so seen = kept + dropped still holds. Repo `fileCount` and `totalBytes` are recomputed from the merged corpus.
- **Re-creating a clone:** `repos.parquet` now has `headSha` and `lastCommit` (it did not record the commit date before), taken with `git log -1` on the clone, so a deleted clone can be re-made at the same commit.
- **Snippet text:** `content.jsonl` is replaced by `content.bin` (one gzip member per document, concatenated) plus `content.idx` (TSV `docId, offset, length`). Per-document gzip keeps random access: the server reads one byte range and unzips only that document. One gzip over the whole file compresses better (7.0 MB vs 11.4 MB for the pilot) but a snippet would need decompressing from the start. `IndexStore` falls back to `content.jsonl` when `content.bin` is absent, so old index dirs work, and `CompressContent --index <dir>` converts them (original kept). The gzip helper lives in `ursa-common` (`ContentCodec`), shared by the batch job, the server and the converter.

## 2026-12-10: UI redesign
- **Choice:** one design system and three pages: Search, How it works, Benchmarks. The walkthrough modal and the tabbed explorer (`explorer.html`, `explorer.js`, `explorer.css`, `walkthrough.js`) are removed. The index-format explorer now lives on How it works and the results on Benchmarks.
- **Alternatives:** keep the tabbed explorer; keep the walkthrough.
- **Reason:** the user found the previous UI looked machine-generated: a centred hero, boxed controls, stat-card grids, raw counter names and a modal with animation. A dense, left-aligned layout with plain tables reads as a developer tool and is easier to scan.
- **Results-file renames:** `compression-synthetic.json`, `build-synthetic.json` and `importgraph-stats-fixture.json` (the first two were `compression.json` and `build.json`). Packaging copied synthetic files over the real pilot ones of the same name, so the names now say what the data is, and the Benchmarks page labels them.

## 2026-12-28: usage question set (`eval/usage-questions`)
- **Choice:** 20 "how do people use X?" questions, each with 3 to 5 files from at least 2 of the indexed repos. `scripts/score-usage.sh <index-dir>` searches the class name alone (and mode, rank weight 1.0) and prints, per question and in total, hits in the top 10, the share of listed files found and the mean reciprocal rank.
- **How answers were chosen:** by scanning the indexed file text for imports and calls, then reading each file. Search results were not used, so the set does not simply confirm the current ranking. The set was fixed before the first scoring run; change it later only to correct a factual error.
- **What the score means:** the lists are not every good answer, so a good file that is not listed earns nothing. Use the score to compare versions of search, not as an absolute measure of quality.

## 2026-12-28: finding who uses a class (`GET /api/usages`)
- **Choice:** import lines are stored per file in `imports.tsv` and matched at query time (`UsageFinder`). `ImportGraph` keeps only file-to-file edges and drops external classes, so it cannot answer this.
- **Full names:** known from exact imports (a member or nested import is cut at the first capitalised segment) and from package plus file name of indexed files. A simple name shows the full name with the most files; two full names are never merged.
- **A file imports `p.C`** when it imports `p.C` or a member of it, has a wildcard on `p.C`, or has a wildcard on `p`, `p.C` is known and `C` is a word in the file. The last case is not credited when the file imports another `C`, declares its own `C`, its own package in the same repo has a `C`, or two of its wildcards could supply `C`. A wildcard never supplies a name its own import list hides or renames (`{C => _, _}`, `{C => D, _}`).
- **Use lines:** whole-word, case-sensitive matches of the name the file uses (the new name after a rename), skipping package, import and comment lines.
- **File order:** see the entry "usages order, short code first" below.
- **Limits:** uses in the same package and fully qualified uses are not found. Relative Scala imports, comma-separated imports and Scala 3 `as` renames are not resolved. Only the first `package` line is read. Re-exported classes count as separate names. A nested class is found by its full name, not its simple name. Strings and trailing comments can match. A statically imported member is matched by its name alone, so an unrelated `x.of(...)` counts in a file that imports `C.of`.
- **Alternative:** resolving names with a compiler front end would be exact but needs every repo's dependencies.

## 2026-12-28: usages order, two variants rejected, tests on request
- **Choice:** neither variant was taken (the order chosen later is in the next entry). Test files can be listed on their own (`tests=only`).
- **Test file:** a directory named `test` or `tests` or ending in `-test` or `-tests` (any case), or a file name ending in `Test` or `Tests`. `Spec` and `Suite` are not used (JavaPoet's `TypeSpec.java` is not a test), so a test outside such a directory with those names counts as code, and so do directories like `testing` or `testFixtures`.
- **Rejected:** both ranked a file by BM25 of the class token alone (idf 1), then took one file per repo in turn. Variant A listed every non-test file before any test file. Variant B used one round-robin, each repo offering its non-test files first. Both scored below the current order on all three totals (`results/usage-score-variant-a.json`, `results/usage-score-variant-b.json`, against `results/usage-score.json`). No weights were tuned to the questions.
- **Why they may lose:** seen for `LoggerFactory` under variant B, very short files with one or two use lines rank above the listed answers. The question set also lists test files as answers, which variant A pushes to the end.
- **Code of the variants:** commits `phase-11 step-1` (A) and `phase-11 step-2` (B).

## 2026-12-28: usages order, short code first
- **Choice:** one file per repo in turn, and inside a repo by how often the class token occurs, then path (both as before; a class used in only one repo is different, see below). New: within a turn, code comes before tests, then files no longer than the average indexed file (`avgDocLen`, in tokens) before longer ones, then repos by rank and name.
- **Score:** `results/usage-score-after.json` is higher than `results/usage-score.json` on all three totals.
- **How it was chosen:** by trying a number of orders against the 20 questions and keeping one that was not worse on any total. The score is therefore not independent evidence that this order is better; it only shows the listed answers were not pushed down. The other trials were throwaway code and their scores were not saved.
- **One repo:** when every file is in the same repo there is no variety to share out, so code before tests and short before long come ahead of the token count. This follows the task's ordering goal, not the score. One of the 20 questions is such a class (`TypeSpec`, used only in `google/auto`): its first listed answer moved from rank 1 to rank 2, which lowers the mean reciprocal rank of `results/usage-score-after.json`. All three totals are still above before.
- **Not applied when there are several repos:** sorting inside every repo by test, length, count, path scored `results/usage-score-in-repo.json`: mean share and mean reciprocal rank are both below `results/usage-score.json` (before). So the order inside each repo stays count then path.
- **Limits:** with several repos the two rules act only inside a turn. A repo's first file can still be a long file or a test when it has a shorter code file, and any repo's first file comes before every second file. "Short" means token count only; nothing measures how clear a file is.

## 2026-12-28: the usage example is a window of consecutive lines
- **Choice:** `/api/usages` adds `example` to each file: at most 12 consecutive lines. The window with the most use lines wins, the earliest on a tie. It starts up to 2 lines before its first use, and blank lines are trimmed from both ends. Package and import lines, and lines over 300 characters, end the window. If every use line is over 300 characters, the first is returned cut with `complete: false`. A file with no use line has no example.
- **Why:** the `lines` field holds only lines that name the class, often far apart, which cannot be copied as code.
- **Limit:** the window goes by line position, not by syntax, so it can start or end inside a statement and can carry unrelated neighbouring lines or comments.
- **Alternative:** cutting at the enclosing method or statement needs a Java and Scala parser.

## 2026-12-28: class usage page
- A separate page with a plain GET form (`/usage.html?class=`), so Back, reload and shared links work without history code.
- The count sentence says "Imported by", because that is what the API counts.

## Home page leads with class usage (2026-12-28)
- `/` asks for a class name and submits to `/usage.html`. Keyword search moved unchanged to `/search.html`.
- Links shared as `/?q=...` get a 302 to `/search.html` with the raw query, so filters and mode survive.
- The five examples are fixed in `index.html`, so the page works without JavaScript. Each had at least one expected answer in `results/usage-score-after.json` (checked by `home.test.mjs`).

## GitHub links use the indexed commit (2026-12-28)
- The commit is a third column of `repos.tsv`, so no new index file and older readers of the first two columns still work.
- The server keeps only a 40 character lower case hex id. Without one, `commit` is `null` and the page links `HEAD`, so older indexes keep working.

## 2026-12-29: close names when nothing is found
- **Spelling rule:** edit distance ignoring capitals, a swap of two neighbouring characters counting as one. Names of 3 to 5 characters may be 1 away, longer ones 2. Shorter names and names without a letter get nothing.
- **Only after a miss:** code search looks only when `total` is 0, and only at typed words that no document holds. `Searcher.search`, which `QueryBench` times, is unchanged.
- **Only offers that work:** every query or class name offered has been run and returns files. Code search tries at most 10 close terms, class usage at most 10 names (a check can read file texts for wildcard imports). Both offer at most 3.
- **Order:** code search by distance, then documents holding the term, then name. Class usage by distance, then (full names only) distance of the whole name, then exact imports, then name.
- **Filters:** each filter is tried for removal on its own, and all together only if none helps alone. A close word that finds nothing under the filters is offered without them, and the page says which were left out. The `lang=` parameter counts as a `lang:` filter.
- **Why no index change:** the terms and class names are already in memory, so a scan is enough. A spelling index would mean rebuilding.
- **Limits:** a word with punctuation (`x.Spliter`) and `repo:` or `path:` values are not corrected. A typo inside a long identifier is found only when the whole identifier is close to an indexed one. With several missing words only one query is offered, and with more than 5 none.
- **Limit:** code search suggestions are index terms, so they are shown in lower case.

## 2026-12-29: quoted phrases by checking candidate files
- **Replaces:** the `PLAN.md` line "No positions, no phrase queries". The index format is unchanged and still has no positions.
- **Choice:** the files holding every word of a phrase are narrowed by the filters, then each is read and checked. One text is held at a time, and the check stops when the request times out.
- **Quotes:** open at the start of a word, close at the next `"` before whitespace or the end. Unclosed and empty quotes behave as before.
- **Matching:** literal, case-sensitive, any whitespace for a run of whitespace, whole identifiers at both ends (the tokenizer's definition), so every match holds all the phrase's words and no file is missed.
- **Modes:** phrases are required in both; words outside quotes are then optional ranking extras.
- **Punctuation only:** `"==="` returns nothing. Beside words, it is checked in the files those words select. The whole corpus is never read.
- **No results:** filter removal keeps phrases whole. No other spelling is offered beside a phrase, since optional words cannot add files.
- **Cost:** reads grow with the number of files holding the words. An empty result with filters runs the phrase again for the removals. There is no cap and no cache; `total` stays exact.
- **Limits:** part of an identifier does not match; `count` does not match in `count-1`; a `"` followed by a space inside the phrase ends it early.
- **Alternative:** positions or n-grams would mean a larger index and a rebuild.

## 2026-12-29: terminal command over the HTTP API
- **Choice:** `ursa` (`scripts/ursa`, `UrsaCli`) is a client of `/api/search` and `/api/usages` and never opens an index, so the terminal and the website give the same answers.
- **Why in `ursa-server`:** it reuses that module's JSON reader and jar, with no new module or dependency.
- **JSON:** `--json` prints the server's body unchanged, so there is no second format. The answer is still read first, so another kind of server is reported.
- **Text:** control characters other than tab are dropped, since indexed code could carry terminal escape codes.
- **Not included:** options for result count, mode, language or tests, and GitHub links.
- **Cost:** a server must be running, and each call starts a JVM.

## 2026-12-29: `ursa open` for a local folder
- **Choice:** `scripts/ursa open <folder>` runs `CorpusBuilder --single-repo` and `BuildIndex` in Spark local mode, then the server in the foreground. No new indexing or search code.
- **Privacy:** the server gets `HOST=127.0.0.1` and Spark `SPARK_LOCAL_IP=127.0.0.1` with a `local[*]` master, whatever the shell had set. The server's own default (`0.0.0.0`) is unchanged for Docker.
- **No saved index:** the corpus, index and Spark scratch files are in one temporary directory, deleted on exit. The cost is indexing again on every run.
- **Repo name:** the bare folder name. An `owner/repo` shaped name would make the pages build GitHub links that send a private path when clicked.
- **Licences:** `--permissive-only` is not passed, since your own code may have no licence file.
- **Not included:** opening a browser, PageRank, related terms, several folders, watching for changes.

## 2026-12-29: MCP server for assistants
- **Choice:** `ursa mcp` (`UrsaMcp`) is written in Scala in `ursa-server`, over stdio, with two read-only tools. Like the terminal command it is a client of the HTTP API (`UrsaClient`, shared by both).
- **Replaces:** the `GUIDELINE.md` Phase 13 sketch (TypeScript or Python SDK, file reading, result options).
- **Why not an SDK:** the client, text and JSON code already exist, so there is no new dependency or runtime. The cost is that protocol changes must be followed by hand.
- **Protocol:** `2026-07-28` (stateless, `server/discover`) and, since clients may still open with `initialize`, `2025-11-25`, `2025-06-18` and `2024-11-05`. `2025-03-26` is not listed because it requires JSON-RPC batches.
- **Text, not JSON:** tool answers are the `CliText` lines, which are short and already drop control characters.
- **Size limit:** 20,000 characters of tool text, errors included (`UrsaMcp.maxTextChars`). The number is a design choice, not a measurement.
- **Not included:** other tools, result count or language options, an HTTP transport, and starting the Ursa server.

## 2026-12-29: limits and failures found by the production review
- **Request time:** `Main` sets the JDK server's `sun.net.httpserver.maxReqTime` to 10 seconds unless `-D` sets it. The number is a design choice. It is set in `Main`, not in the launch script, so every way of starting the server has it.
- **JSON depth:** the reader refuses more than 100 levels. Requests, index files and result files are far shallower.
- **Unreadable files:** the corpus build skips and counts them instead of failing, since one locked file should not stop `ursa open`.
- **Settings:** a value that cannot work (for example a rate limit of 0) stops the server at startup.
- **Result files:** they no longer record local paths, because `/api/results` publishes them. The path fields were removed from the three existing files that had them; no measurement was rerun.

## 2026-12-30: phrase check starts at the first word
- **Kept:** the file check of a quoted phrase tries the pattern only where `indexOf` finds the phrase's first word. Phrase p95 went from 2309.9 to 662.5 ms (gain 1647 ms, spread 31 ms) and p50 from 520.3 to 140.9 ms; search and usages moved by less than their spread, and the answers of all three kinds are identical (`results/search_speed.json`).
- **Why this cost:** the profile put most of a slow phrase in the regex, which has a lookbehind and so was tried at every character.
- **Not done:** reading and unzipping every candidate file is now the larger part. Removing it needs positions or cached texts, which are a bigger change. Snippets still use the plain pattern, since they run on at most `k` files.
