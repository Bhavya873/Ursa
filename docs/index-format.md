# Index format

Written by `ca.uwaterloo.ursa.index.BuildIndex`, read by `IndexReader`, `LocalSearch`, `CompressionStudy` and the server.

## Input

`<in>/corpus.parquet` with columns `repo, path, sha, lang, sizeBytes, content` (Java and Scala files).

Corpus stats (`filesSeen`, `filesDropped.otherExtension`) from runs on source-only clones (`scripts/clone.sh` since phase 2 step 3) no longer count non-source files, because those files are not checked out. They are not comparable with stats from full clones, such as the 9-repo pilot (7,711 files seen). Kept files, bytes kept and licences are the same either way.

## Output directory

| Path | Content |
|---|---|
| `postings/` | Hadoop SequenceFile(s), `part-*`. Key `Text` term, value `BytesWritable` postings. One record per term over the whole directory. |
| `docs.tsv` | one line per document in docId order: `docId<TAB>repo<TAB>path<TAB>lang<TAB>tokenLen` |
| `content.bin` | the text of each document as its own gzip member (UTF-8), members concatenated in docId order |
| `content.idx` | TSV, one line per document: `docId<TAB>offset<TAB>length`, the byte range of its member in `content.bin` |
| `imports.tsv` | package and import lines, in docId order: `docId<TAB>kind<TAB>name<TAB>localName<TAB>startLine<TAB>endLine` (`ImportCodec`). `kind` is `exact` (`name` is the imported name, `localName` what the file calls it), `wildcard` (`name` is the prefix), `package` or `excluded` (`localName` is a class hidden or renamed in the list whose wildcard has prefix `name` and the same start line). A leading `_root_.` is dropped. Optional for the server: without it `/api/usages` answers 404 |
| `stats.json` | `{"numDocs":..,"totalTokens":..,"avgDocLen":..,"numTerms":..,"generation":1}` |
| `build-metrics.json` | strategy, build seconds, memory proxies (not part of the server contract) |

Older index dirs hold `content.jsonl` (one line per document: `{"docId":N,"content":"..."}`) instead. The server still reads it when `content.bin` is absent, and `ca.uwaterloo.ursa.server.CompressContent --index <dir>` writes `content.bin` and `content.idx` from it without deleting it. Each document is a separate gzip member so the server can read and unzip one document by byte range; one gzip over the whole file would be smaller but has no random access.

## Document ids

Files are sorted by `(repo, path)` and numbered `0..numDocs-1` with `zipWithIndex`, so ids are dense Longs.

## Terms

- `Tokenizer.tokenize(content)`: lowercase subtokens plus the whole identifier (see the common library).
- `p:<token>` for every token of `Tokenizer.tokenize(path)`.
- `s:<name>` (lowercased, not split) for each match of `(class|interface|trait|object|enum)\s+(\w+)` in the content.
- tf of a term in a document counts all three sources.
- `tokenLen` is the number of `Tokenizer.tokenize(content)` tokens only, without the `p:` and `s:` tokens. `totalTokens` is the sum of `tokenLen`; `avgDocLen = totalTokens / numDocs`. BM25 uses `tokenLen` as document length.

## Postings byte layout (A3 format)

The value of one term is a concatenation of postings sorted by docId, with no header and no length prefix:

```
posting := VLong(docId - previousDocId)  VInt(tf)
```

- `previousDocId` is 0 for the first posting, so the first gap is the docId itself.
- `VLong` and `VInt` are Hadoop `WritableUtils.writeVLong` / `writeVInt`: values from -112 to 127 take one byte; larger values take a length byte (-113 down to -120 for positive numbers) followed by the big-endian magnitude bytes.
- Decoding: read gap, `docId += gap`, read tf, until the byte array ends. df is the number of postings.
- Implementation: `ca.uwaterloo.ursa.common.PostingsCodec`.

The `BytesWritable` backing array may be longer than its valid length; readers must use `getLength` (`IndexReader` copies exactly the valid bytes).

## Build strategies

- `a3`: course A3 adapted. Range partition by docId, per partition `toList` and `groupBy`, then partial postings of the same term from different partitions are merged and encoded. Memory needed per task: the whole partition.
- `streaming` (default): `((term, docId), tf)` with tf already summed per document, partition by term range, `repartitionAndSortWithinPartitions`, then one pass per sorted partition that emits a term when its run ends. Memory per task: one term's postings.

Both strategies produce byte-identical `postings` content (checked in `BuildIndexSpec`); record order across part files differs.
