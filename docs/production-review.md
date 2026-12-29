# Production review

A review of the whole codebase before release. Problems are listed worst first. At most ten were to be fixed; the rest say why they can wait.

| # | Problem | File | Status |
|---|---|---|---|
| 1 | Eight connections that never finish their request hold all eight HTTP threads and the site stops answering | `ursa-server/.../server/Main.scala` | to fix |
| 2 | One file that cannot be read stops `ursa open` and the corpus build | `ursa-batch/.../corpus/CorpusBuilder.scala` | to fix |
| 3 | Deeply nested JSON overflows the stack: `ursa mcp` exits, `/api/demo/add` answers 500 | `ursa-server/.../server/Json.scala` | to fix |
| 4 | A usages request that has timed out keeps reading files | `ursa-server/.../server/UsageFinder.scala` | to fix |
| 5 | Public `/api/results` answers show a home directory path | `QueryBench.scala`, `EnrichJoins.scala`, `results/` | to fix |
| 6 | A bad setting, missing index or busy port ends in a stack trace | `ServerConfig.scala`, `Main.scala`, `scripts/start-server.sh` | to fix |
| 7 | `/api/explain` does quadratic work | `ursa-server/.../server/Explainer.scala` | to fix |
| 8 | Two dev scripts hard-code a JDK path and a personal folder | `scripts/run-ui-dev.sh`, `scripts/dev-results-ui.sh` | to fix |
| 9 | Dead code, copied code and a misplaced comment | several | to fix |
| 10 | README and server docs do not match the code | `README.md`, `docs/server.md` | to fix |
