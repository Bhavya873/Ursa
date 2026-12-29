# Production review

A review of the Scala, Java, script and page code before release, done on 2026-12-29 from commit `94105f3`. Problems are listed worst first. The first ten are fixed; the rest say why they can wait.

In file names, `server/` is `ursa-server/src/main/scala/ca/uwaterloo/ursa/server/`.

## Fixed

| # | Problem and effect | File | Test that failed before the fix | Behaviour change |
|---|---|---|---|---|
| 1 | Eight connections that never finish their request hold all eight HTTP threads, and the site stops answering | `server/Main.scala` | `scripts/test-open-folder.sh`: an unfinished request is closed | Bug fix. A request must arrive within 10 s |
| 2 | One file that cannot be read stops `ursa open` and the corpus build | `ursa-batch/.../corpus/CorpusBuilder.scala`, `scripts/open-folder.sh` | `CorpusBuilderSpec`, `scripts/test-open-folder.sh` | Bug fix. The file, also one in a folder that can be listed but not entered, is skipped, counted as `unreadable` in the stats and reported by `ursa open`. An unreadable licence file counts as `other` |
| 3 | Deeply nested JSON overflows the stack: `ursa mcp` exits, `/api/demo/add` answers 500 | `server/Json.scala` | `UrsaMcpSpec`, `HttpSmokeSpec` | Bug fix. JSON nested deeper than 100 is refused (parse error, or 400) |
| 4 | A usages request that has timed out keeps reading files and holds a worker | `server/UsageFinder.scala` | `UsageFinderSpec`: a cancelled request stops | Bug fix |
| 5 | Public `/api/results` answers show a home directory path | `server/QueryBench.scala`, `ursa-batch/.../joins/EnrichJoins.scala`, `results/query-latency.json`, `results/phrase-latency.json`, `results/joins.json` | `QueryBenchSpec`, `JoinsSpec`, `PublishedResultsSpec` | `indexDir` and `inputPath` are gone from the output. No measurement changed. `QueryBenchSpec` used to require `indexDir`; it now requires that it is absent |
| 6 | A bad setting, missing index or busy port ends in a stack trace; `PORT=abc` does not name the variable; the launcher wrongly said an empty index "will return no results" | `server/ServerConfig.scala`, `server/Main.scala`, `scripts/start-server.sh` | `ServerConfigSpec`, `IndexStoreSpec`, `scripts/test-open-folder.sh` | One line and exit code 1. Numbers of 0 or less for the body cap, timeout, rate limit and `URSA_MAX_K`, and a negative rank weight, are now refused at startup |
| 7 | `/api/explain` does quadratic work, so one 20 KB request costs far more than it should (`results/explain-latency.json`: median 567 ms before and 42 ms after for one term on many lines, 881 ms and 20 ms for many terms) | `server/Explainer.scala` | `ExplainerSpec`: a long postings list finishes in time | None, the answer is the same |
| 8 | Two dev scripts hard-code a JDK path, and one a personal folder | `scripts/run-ui-dev.sh`, `scripts/dev-results-ui.sh` | none, deleted | Use `scripts/start-server.sh` |
| 9 | Dead code (`Version`, `compressedBytes`, `OverlaySnapshot.isEmpty`, a test-only constructor and `Json.quote`, an unused import), a copy of `focusSearchOnSlash`, and a comment above the wrong method | several | none, no behaviour to test | None. The two tests that only checked `Version` went with it |
| 10 | README and server docs did not match the code: Docker listed as needed for everything, no mention of the page tests, no quick way to get an index, an old `/api/results` shape and Benchmarks page description, stale example queries | `README.md`, `docs/server.md` | README followed from a fresh clone (`docs/LOG.md`) | None |

## Left for later

| Problem | File | Why it can wait |
|---|---|---|
| With `URSA_TRUST_PROXY=true` a client may be able to send its own `X-Forwarded-For` and dodge the rate limit | `server/QueryServer.scala` | The right fix depends on how Railway's proxy sets the header, which has not been tested |
| A client that reads a large answer very slowly may still hold an HTTP thread; only the request side has a time limit | `server/Main.scala` | Not reproduced. `sun.net.httpserver.maxRspTime` is the setting to try |
| A folder that cannot be listed is skipped with no message or count | `ursa-batch/.../corpus/CorpusBuilder.scala` | The rest of the folder is still indexed |
| An invalid `k` or `mode` silently falls back to the default | `server/QueryServer.scala` | Changing it would break callers that rely on the fallback |
| JSON escaping is written four times in the batch module, and the joins copy does not escape control characters; the import stats put the label in without escaping | `CorpusReport`, `EnrichJoins`, `BuildIndex`, `RelatedTerms`, `ImportGraph` | Only an operator's own label or path could break the JSON |
| Two index readers, each with its own `IndexStats` | `index/IndexReader.scala`, `server/IndexStore.scala` | Both are tested; sharing them means moving Hadoop reading into `ursa-common` |
| `run-joins.sh`, `run-mr-compare.sh` and `package-demo-index.sh` do not use `lib-java.sh`, and the first two name a Homebrew JDK or Maven repository paths | `scripts/` | Used only to rebuild results and packages, on the author's machine |
| Spark's join plans hold local paths | `results/join-plans/*.txt` | Raw Spark output that `/api/results` does not serve |
| Git history and any demo index packaged before this change still hold the paths of item 5 | `results/` | Repackage the demo index before the next release. History holds a user name and folder names |
| The header comment of the search page lists queries tried on an old 9-repo index | `ui/search.js` | A comment only |
| `SmokeSpec` in the batch module tests Spark, not Ursa | `ursa-batch/src/test/.../batch/SmokeSpec.scala` | Harmless |
| The timings behind item 7 have no script or recorded inputs, so they cannot be rerun | `results/explain-latency.json` | `ExplainerSpec` still fails if the quadratic cost returns |
| Import matching has known limits | `server/UsageFinder.scala` | Already listed in `docs/DECISIONS.md` |
