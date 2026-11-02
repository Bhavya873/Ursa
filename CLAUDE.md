# Ursa

Distributed code search engine on Scala, Spark, Hadoop and Kafka. `PLAN.md` is the approved scope (a cut-down, few-hours build with a distributed-computing focus) and wins over `GUIDELINE.md` wherever they differ. `GUIDELINE.md` is the full 15-phase reference: read both before doing anything, and follow its section 0 (rules for the implementing agent). Match the coding style table in `PLAN.md`.

## Quick rules
- Work phase by phase in the order given; commit after each step as `phase-N step-M: <what>`.
- Every number in docs, README or resume text must come from a file in `results/`. Never invent measurements.
- Stop and ask the user before spending money, provisioning cloud resources, using credentials or API keys, or changing scope or stack.
- Record decisions in `docs/DECISIONS.md` and problems in `docs/LOG.md`.
- The user's CS 451 assignment code goes in `course-code/`; reuse it where the guideline says "reuse".
- Follow the course code and style described in `GUIDELINE.md` section 2b (source: `/Users/bhavyamodi/Developer/School Course Work/CS451/cs451-w26`, copied to `course-code/`). Build tool is Maven, not sbt. Reuse before rewriting, but write a test first: A6 and A7 scored poorly, so do not trust them.
- Scala is the main language. Small exceptions: embeddings (Python), MCP and agent evaluation (TypeScript or Python), web UI (plain HTML/JS).
