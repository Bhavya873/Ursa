// The Benchmarks page. Every number is read from /api/results (the files in the index's results/ folder).
// Each section is a function that gets the files and returns { finding, body, source } or null when its file is missing.
import { clear, el } from "./dom.js";

// ---- number and text helpers ----
const fmt = (v, digits) => Number(v).toLocaleString("en-US", { minimumFractionDigits: digits, maximumFractionDigits: digits });
const n0 = (v) => fmt(v, 0);
const n1 = (v) => fmt(v, 1);
const n2 = (v) => fmt(v, 2);
const mb = (bytes) => n1(bytes / 1e6);
const times = (v) => (v >= 10 ? n1(v) : n2(v)) + "×";
const pct = (v) => n1(v * 100) + "%";
const seconds = (v) => n1(v);
const ms = (v) => (v < 10 ? n1(v) : n0(v));

// Plain wording for the input label a result file carries.
function inputLabel(raw, extra) {
  const text = String(raw || "");
  if (/pilot/i.test(text)) return "pilot, 9 repos";
  if (text === "synthetic-toy") return "synthetic toy corpus";
  if (text === "synthetic") return "synthetic text";
  if (text === "fixture") return "test fixture";
  return text ? text + (extra ? " (" + extra + ")" : "") : "input not recorded";
}

// ---- building blocks ----
function table(caption, headers, rows) {
  const head = el("tr", {}, headers.map((h, i) => el("th", { scope: "col", class: i > 0 && h.num !== false ? "num" : "", text: h.text || h })));
  const body = rows.map((cells) => el("tr", {}, cells.map((cell, i) => {
    if (i === 0) return el("th", { scope: "row", text: cell });
    return el("td", { class: "num", text: cell });
  })));
  const t = el("table", { class: "data" }, [el("caption", { class: "visually-hidden", text: caption }), el("thead", {}, [head]), el("tbody", {}, body)]);
  return el("div", { class: "tablewrap" + (headers.length > 3 ? " wide" : ""), tabindex: "0", role: "region", "aria-label": caption }, [t]);
}

// Horizontal bars; each row is { label, value, text }.
function bars(rows) {
  const max = Math.max(...rows.map((r) => r.value));
  const grid = el("div", { class: "bars", role: "list" });
  for (const row of rows) {
    const bar = el("div", { class: "bar" });
    bar.style.setProperty("width", Math.max(0.5, (row.value / max) * 100) + "%");
    grid.append(
      el("div", { class: "label", role: "listitem", text: row.label }),
      el("div", { class: "track" }, [el("div", { class: "barwrap", "aria-hidden": "true" }, [bar]), el("span", { class: "value", text: row.text })])
    );
  }
  return grid;
}

// "Input: ... Source: results/x.json. Caveat."
function source(input, files, caveats) {
  const p = el("p", { class: "source muted small" });
  if (input) p.append("Input: " + input + ". ");
  p.append(files.length > 1 ? "Sources: " : "Source: ");
  files.forEach((name, i) => {
    if (i > 0) p.append(", ");
    p.append(el("span", { class: "mono", text: "results/" + name }));
  });
  p.append(". ");
  for (const c of caveats.filter(Boolean)) p.append(c + " ");
  return p;
}

const get = (files, name) => (name in files ? files[name] : null);

// The real file first, then the synthetic or fixture one. Returns { data, name, fallback, other } or null.
function pick(files, real, fallback) {
  const r = get(files, real);
  const f = get(files, fallback);
  if (r) return { data: r, name: real, fallback: false, other: f ? fallback : null };
  if (f) return { data: f, name: fallback, fallback: true, other: null };
  return null;
}

// ---- sections ----
function latency(files) {
  const d = get(files, "query-latency.json");
  if (!d || !d.latencyMs) return null;
  const l = d.latencyMs;
  const finding = "Half of the " + n0(d.samples) + " timed searches finished within " + ms(l.p50) + " ms; 95% finished within " + ms(l.p95) + " ms.";
  const rows = [
    ["Median (50% of searches)", ms(l.p50)],
    ["95th percentile", ms(l.p95)],
    ["99th percentile", ms(l.p99)],
    ["Slowest search", ms(l.max)],
    ["Mean", ms(l.mean)]
  ];
  return {
    finding,
    body: table("Search time across all timed searches", ["Statistic", { text: "Time (ms)" }], rows),
    source: source(inputLabel(d.label) + ", " + n0(d.numDocs) + " files, top " + d.k + ", " + (d.mode === "and" ? "all-words" : "any-word") + " mode",
      ["query-latency.json"],
      ["The figures cover all " + n0(d.samples) + " timed searches (" + n0(d.queryCount) + " queries, " + d.passes + " passes each), not per-query medians.",
        "Measured inside the process on a warm JVM with one thread, so it leaves out HTTP and JSON. Each search includes building a snippet for every hit.",
        d.zeroHitQueries ? n0(d.zeroHitQueries) + (d.zeroHitQueries === 1 ? " query returns" : " queries return") + " no hits and is counted." : ""])
  };
}

function compression(files) {
  const pk = pick(files, "compression.json", "compression-synthetic.json");
  const d = pk && pk.data;
  if (!d || !d.formats) return null;
  const f = d.formats;
  const order = [["rawLongs", "Raw, fixed-width values"], ["gapFixed", "Gap encoding, fixed width"], ["gapVariable", "Gap encoding, variable length"]].filter(([k]) => f[k]);
  const best = f.gapVariable;
  const finding = best
    ? "Gap + variable-length encoding is " + times(best.ratioVsRaw) + " smaller than raw fixed-width values (" + n2(best.bytesPerPosting) + " against " + n2(f.rawLongs.bytesPerPosting) + " bytes per posting)."
    : "Posting lists were measured in " + order.length + " formats.";
  const rows = order.map(([k, label]) => ({
    label,
    value: f[k].bytes,
    text: mb(f[k].bytes) + " MB · " + n2(f[k].bytesPerPosting) + " B per posting"
  }));
  const input = pk.fallback ? "synthetic toy corpus" : inputLabel(d.input);
  const otherNote = pk.other ? pk.other + " is the synthetic toy corpus and is not shown." : "";
  return {
    finding,
    body: bars(rows),
    source: source(input + ", " + n0(d.numTerms) + " terms, " + n0(d.numPostings) + " postings", [pk.name],
      ["Size of all posting lists in each format. A gap is the difference between neighbouring document ids.", otherNote])
  };
}

function build(files) {
  const pk = pick(files, "build.json", "build-synthetic.json");
  const d = pk && pk.data;
  if (!d || !d.runs || d.runs.length < 2) return null;
  const a3 = d.runs.find((r) => r.strategy === "a3");
  const st = d.runs.find((r) => r.strategy === "streaming");
  if (!a3 || !st) return null;
  const finding = "The streaming build holds at most " + n0(st.metrics.maxHeldPostings) + " postings in memory at once, " + times(a3.metrics.maxHeldPostings / st.metrics.maxHeldPostings)
    + " fewer than A3 (" + n0(a3.metrics.maxHeldPostings) + "), and takes about the same time (" + seconds(st.metrics.buildSeconds) + " s against " + seconds(a3.metrics.buildSeconds) + " s).";
  const rows = [["A3", a3], ["Streaming", st]].map(([label, r]) => [
    label, seconds(r.metrics.buildSeconds), seconds(r.wallSeconds), n0(r.metrics.maxHeldPostings), mb(r.metrics.shuffleWriteBytes), mb(r.metrics.peakExecutionMemoryBytes)
  ]);
  const pilot = get(files, "build-metrics.json");
  const pilotNote = pilot ? "The pilot index was built with the " + pilot.strategy + " strategy in " + seconds(pilot.buildSeconds) + " s from " + n0(pilot.numDocs) + " files (build-metrics.json); that file has no A3 run, so it is not in the table." : "";
  return {
    finding,
    body: table("Index build, A3 against streaming", ["Strategy", "Build time (s)", "Whole run (s)", "Most postings held in memory at once", "Shuffle written (MB)", "Peak execution memory (MB)"], rows),
    source: source((pk.fallback ? "synthetic toy corpus" : inputLabel(d.input)) + ", " + n0(st.metrics.numDocs) + " files, " + n0(st.metrics.numTerms) + " terms, " + d.partitions + " partitions", [pk.name],
      [pk.fallback ? "Small corpus, so the build times are close." : "", pilotNote])
  };
}

// Label, how to format it and the counter it reads.
const MR_ROWS = [
  ["Job 1 (word counts), time (s)", (j) => j.job1.wall_seconds, seconds],
  ["Job 2 (word pairs), time (s)", (j) => j.job2.wall_seconds, seconds],
  ["Map output records", (j) => j.job2.MAP_OUTPUT_RECORDS, n0],
  ["Map output (MB)", (j) => j.job2.MAP_OUTPUT_BYTES, mb],
  ["Map output after combiner (MB)", (j) => j.job2.MAP_OUTPUT_MATERIALIZED_BYTES, mb],
  ["Shuffle (MB)", (j) => j.job2.REDUCE_SHUFFLE_BYTES, mb],
  ["Reduce output records", (j) => j.job2.REDUCE_OUTPUT_RECORDS, n0]
];

function mapreduce(files) {
  const d = get(files, "mr-pairs-vs-stripes.json");
  if (!d || !d.pairs || !d.stripes) return null;
  const p = d.pairs.job2;
  const s = d.stripes.job2;
  const finding = "Stripes finished the word-pair job in " + seconds(s.wall_seconds) + " s against " + seconds(p.wall_seconds) + " s for pairs (" + times(p.wall_seconds / s.wall_seconds)
    + " faster), with " + times(p.MAP_OUTPUT_RECORDS / s.MAP_OUTPUT_RECORDS) + " fewer map output records and " + times(p.REDUCE_SHUFFLE_BYTES / s.REDUCE_SHUFFLE_BYTES) + " fewer shuffle bytes.";
  const rows = MR_ROWS.map(([label, read, format]) => {
    const a = read(d.pairs);
    const b = read(d.stripes);
    return [label, format(a), format(b), a === b ? "same" : times(a / b)];
  });
  const stripesOnly = [];
  const pmi = get(files, "cluster-pmi-metrics.json");
  if (pmi) stripesOnly.push("pilot tokens on HDFS, job 2 " + seconds(pmi.job2.wall_seconds) + " s (cluster-pmi-metrics.json)");
  const pilot = get(files, "mr-stripes-pilot.json");
  if (pilot) stripesOnly.push("pilot index, job 2 " + seconds(pilot.job2.wall_seconds) + " s (mr-stripes-pilot.json)");
  const other = stripesOnly.length ? "Stripes alone, on real code: " + stripesOnly.join("; ") + ". Those files have no pairs run, so they are not compared here." : "";
  return {
    finding,
    body: table("Pairs against stripes", ["Measure", "Pairs", "Stripes", "Pairs ÷ stripes"], rows),
    source: source(inputLabel(d.input) + ", " + n0(d.lines) + " lines, " + mb(d.input_bytes) + " MB, threshold " + d.threshold, ["mr-pairs-vs-stripes.json"],
      ["Ran on the " + d.runner.replace(/^hadoop/, "Hadoop") + ", not on YARN, so there was no network between machines.", "Job 1 counts words, job 2 counts word pairs and computes PMI.", other])
  };
}

function parseCsv(text) {
  const rows = [];
  for (const line of String(text).trim().split("\n").slice(1)) {
    const m = line.match(/^(\d+),"?(.*?)"?,([0-9.eE+-]+)$/);
    if (m) rows.push({ rank: Number(m[1]), name: m[2], score: Number(m[3]) });
  }
  return rows;
}

function importgraph(files) {
  const cluster = get(files, "cluster-importgraph-stats.json");
  const pk = cluster ? { data: cluster, name: "cluster-importgraph-stats.json", fallback: false } : pick(files, "importgraph-stats.json", "importgraph-stats-fixture.json");
  if (!pk) return null;
  const d = pk.data;
  const usedName = pk.name;
  const otherName = ["importgraph-stats.json", "importgraph-stats-fixture.json"].find((n) => n !== usedName && get(files, n));
  const otherNote = otherName ? otherName + " is a different input (" + inputLabel(get(files, otherName).input) + ", " + n0(get(files, otherName).files) + " files) and is not shown." : "";
  const finding = n0(d.resolvedEdges) + " of " + n0(d.importStatements) + " import statements (" + pct(d.coverage) + ") point at a file in the corpus; "
    + n0(d.unresolvedExternal) + " point at external libraries.";
  const rows = [
    ["Files", n0(d.files)],
    ["Import statements", n0(d.importStatements)],
    ["Resolved to a file in the corpus", n0(d.resolvedEdges)],
    ["Not resolved: external library", n0(d.unresolvedExternal)],
    ["Not resolved: wildcard import", n0(d.unresolvedWildcard)],
    ["Not resolved: ambiguous", n0(d.unresolvedAmbiguous)],
    ["Self imports", n0(d.selfImports)],
    ["Distinct file-to-file edges", n0(d.distinctFileEdges)],
    ["Distinct repo-to-repo edges", n0(d.distinctRepoEdges)],
    ["Share of imports resolved", pct(d.coverage)]
  ];
  const body = el("div", {}, [table("Import graph counts", ["Measure", "Count"], rows)]);
  const csvName = cluster ? "cluster-pagerank-top20.csv" : "pagerank-top20-fixture.csv";
  const top = get(files, csvName) ? parseCsv(get(files, csvName).csv).slice(0, 5) : [];
  let rankFile = [];
  if (top.length) {
    const t = table("Top PageRank files", ["Top files by PageRank", "Score"], top.map((r) => [r.rank + ". " + r.name, fmt(r.score, 4)]));
    t.querySelectorAll("th[scope=row]").forEach((th) => th.classList.add("mono"));
    body.append(t);
    rankFile = [csvName];
  }
  return {
    finding,
    body,
    source: source((pk.fallback ? "test fixture" : inputLabel(d.input)) + ", " + n0(d.files) + " files", [usedName].concat(rankFile),
      ["Only " + n0(d.distinctRepoEdges) + " edges link different repos, so a repo-level rank would say little here; the file-level rank is the useful one.", otherNote])
  };
}

const JOIN_QUESTIONS = {
  "Q-A": "Files per licence",
  "Q-B": "Bytes and files per repo, with rank",
  "Q-C": "Average file size by language and licence",
  "Q-D": "Top files by repo rank above a size limit"
};
const JOIN_STRATEGIES = [["cogroup", "RDD cogroup"], ["broadcast", "Broadcast join"], ["sql", "Spark SQL"]];

function joins(files) {
  const d = get(files, "joins.json");
  if (!d || !d.results) return null;
  const find = (q, fmtName, s) => d.results.find((r) => r.question === q && r.format === fmtName && r.strategy === s);
  const questions = Array.from(new Set(d.results.map((r) => r.question)));
  const formats = Array.from(new Set(d.results.map((r) => r.format)));
  // Winner per question on parquet (or the first format).
  const mainFormat = formats.includes("parquet") ? "parquet" : formats[0];
  const wins = {};
  let low = Infinity;
  let high = 0;
  for (const q of questions) {
    const cells = JOIN_STRATEGIES.map(([s]) => find(q, mainFormat, s)).filter(Boolean);
    if (cells.length < 2) continue;
    const fastest = cells.reduce((a, b) => (b.medianMs < a.medianMs ? b : a));
    const slowest = cells.reduce((a, b) => (b.medianMs > a.medianMs ? b : a));
    wins[fastest.strategy] = (wins[fastest.strategy] || 0) + 1;
    low = Math.min(low, slowest.medianMs / fastest.medianMs);
    high = Math.max(high, slowest.medianMs / fastest.medianMs);
  }
  const top = Object.keys(wins).sort((a, b) => wins[b] - wins[a])[0];
  const topLabel = (JOIN_STRATEGIES.find(([s]) => s === top) || [top, top])[1];
  const finding = top
    ? "On " + (mainFormat === "parquet" ? "Parquet" : mainFormat) + " input, " + topLabel + " was the fastest of the three strategies on " + wins[top] + " of " + questions.length
      + " questions; the slowest strategy took " + times(low) + " to " + times(high) + " as long."
    : "Join strategies were timed on " + questions.length + " questions.";
  const rows = [];
  for (const q of questions) {
    for (const f of formats) {
      const cells = JOIN_STRATEGIES.map(([s]) => find(q, f, s));
      if (cells.every((c) => !c)) continue;
      rows.push([(JOIN_QUESTIONS[q] || q) + " (" + (f === "parquet" ? "Parquet" : f === "text" ? "text" : f) + ")"].concat(cells.map((c) => (c ? ms(c.medianMs) : "-"))));
    }
  }
  const rc = d.rowCounts || {};
  return {
    finding,
    body: table("Join times in milliseconds", ["Question (input format)"].concat(JOIN_STRATEGIES.map(([, label]) => label + " (ms)")), rows),
    source: source(inputLabel(d.input) + ", " + n0(rc.files) + " files", ["joins.json"],
      ["Median of " + d.runsPerMeasurement + " runs, Spark " + d.sparkVersion + " on " + d.master + " (one machine, not the cluster).", "The size limit for Q-D is " + n0(d.sizeThresholdBytes) + " bytes."])
  };
}

function scaling(files) {
  const d = get(files, "scaling.json");
  if (!d || !d.runs || !d.runs.length) return null;
  const sorted = d.runs.slice().sort((a, b) => a.workers - b.workers);
  const base = sorted[0];
  const last = sorted[sorted.length - 1];
  const finding = sorted.length > 1
    ? last.workers + " workers (" + last.cores + " cores) took a median of " + seconds(last.medianSeconds) + " s against " + seconds(base.medianSeconds) + " s for " + base.workers + " worker ("
      + base.cores + " cores), " + times(base.medianSeconds / last.medianSeconds) + " faster."
    : "The build took a median of " + seconds(base.medianSeconds) + " s.";
  const rows = sorted.map((r) => [
    r.workers + (r.workers === 1 ? " worker" : " workers") + ", " + r.cores + " cores, " + r.partitions + " partitions",
    seconds(r.medianSeconds), r.runsSeconds.map(seconds).join(", "), mb(r.shuffleWriteBytes), n2(r.taskSkew)
  ]);
  const spread = base.runsSeconds.length > 1 ? "The " + base.workers + "-worker runs ranged from " + seconds(Math.min(...base.runsSeconds)) + " to " + seconds(Math.max(...base.runsSeconds)) + " s. " : "";
  const fewRuns = sorted.filter((r) => r.runsSeconds.length < 3).map((r) => r.runsSeconds.length + " runs for " + r.workers + " workers");
  return {
    finding,
    body: table("Index build time by cluster size", ["Cluster", "Median time (s)", "Every run (s)", "Shuffle written (MB)", "Task skew (slowest ÷ median)"], rows),
    source: source(inputLabel(d.input) + ", streaming build", ["scaling.json"],
      ["Run on " + d.platform + ".", spread + (fewRuns.length ? "Only " + fewRuns.join(" and ") + ", so treat the speedup as a rough guide." : ""),
        "More partitions were not measured: the HDFS namenode stopped answering during the runs."])
  };
}

function cluster(files) {
  const d = get(files, "cluster-proof.json");
  if (!d || !d.applications) return null;
  const ran = d.applications.filter((a) => Object.keys(a.executorsPerWorkerIp || {}).length > 0);
  const failed = d.applications.length - ran.length;
  const workerCount = Object.keys(d.peakCoresUsedPerWorkerWhileAnAppWasActive || {}).length;
  const onAll = ran.filter((a) => Object.keys(a.executorsPerWorkerIp).length === workerCount).length;
  const h = d.hdfs || {};
  const finding = n0(onAll) + " of " + n0(ran.length) + " Spark jobs ran an executor on every one of the " + workerCount + " workers; HDFS had " + h.liveDatanodes + " live datanodes, average block replication "
    + n1(h.fsckAverageBlockReplication) + " and " + n0(h.underReplicatedBlocks) + " under-replicated blocks.";
  const rows = ran.map((a) => [
    a.job, seconds(a.appSeconds), String(Object.keys(a.executorsPerWorkerIp).length),
    Object.keys(a.tasksPerExecutor).sort().map((k) => a.tasksPerExecutor[k]).join(" + ")
  ]);
  const pmi = get(files, "cluster-pmi-metrics.json");
  const pmiNote = pmi ? "The PMI job (stripes) took " + seconds(pmi.job1.wall_seconds) + " s and " + seconds(pmi.job2.wall_seconds) + " s for its two jobs on pilot tokens; it ran on the Hadoop local runner against HDFS, not on YARN, so it did not use the workers." : "";
  return {
    finding,
    body: table("Spark jobs on the cluster", ["Job", "Time (s)", "Workers used", "Tasks per executor"], rows),
    source: source("docker cluster, one laptop; " + d.master, ["cluster-proof.json"].concat(pmi ? ["cluster-pmi-metrics.json"] : []),
      [failed ? n0(failed) + " earlier attempts that failed before reaching an executor are not listed." : "", "Built from Spark event logs and the master's status page. Containers share one machine's cores.", pmiNote])
  };
}

function snippets(files) {
  const d = get(files, "content-compression.json");
  if (!d || !d.read1000RandomDocs) return null;
  const packed = d.contentBinBytes + d.contentIdxBytes;
  const r = d.read1000RandomDocs;
  const finding = "Compressed snippet text is " + times(d.ratio) + " smaller (" + mb(d.contentJsonlBytes) + " MB down to " + mb(packed) + " MB) and reading 1,000 random documents is "
    + times(r.contentJsonlMedianMicros / r.contentBinMedianMicros) + " faster (" + ms(r.contentBinMedianMicros / 1000) + " ms against " + ms(r.contentJsonlMedianMicros / 1000) + " ms).";
  const rows = [
    ["Plain text (content.jsonl)", mb(d.contentJsonlBytes), ms(r.contentJsonlMedianMicros / 1000)],
    ["Compressed (content.bin and index)", mb(packed), ms(r.contentBinMedianMicros / 1000)]
  ];
  return {
    finding,
    body: table("Snippet text storage", ["Storage", "Size (MB)", "Read 1,000 docs (ms)"], rows),
    source: source(inputLabel(d.input) + ", " + n0(d.docs) + " files", ["content-compression.json"],
      ["Median of " + r.runs + " runs on a copy of the index, one JVM, files in the operating system cache.",
        "The plain-text read is slow mostly because it reads each line one byte at a time, not because of decompression."])
  };
}

const SECTIONS = [
  { id: "latency", title: "Query latency", build: latency, required: true },
  { id: "compression", title: "Postings compression", build: compression, required: true },
  { id: "build", title: "Index build: A3 and streaming", build: build, required: true },
  { id: "mapreduce", title: "Pairs and stripes (MapReduce)", build: mapreduce, required: true },
  { id: "importgraph", title: "Import graph and PageRank", build: importgraph, required: true },
  { id: "joins", title: "Joins", build: joins, required: true },
  { id: "scaling", title: "Scaling", build: scaling, required: true },
  { id: "cluster", title: "Cluster run", build: cluster, required: true },
  { id: "snippets", title: "Snippet text compression", build: snippets, required: false }
];

// ---- page ----
function render(files) {
  const sections = document.querySelector("#sections");
  const contents = document.querySelector("#contents");
  clear(sections);
  clear(contents);
  for (const s of SECTIONS) {
    let result = null;
    let failed = false;
    try {
      result = s.build(files);
    } catch (err) {
      failed = true;
    }
    if (!result && !s.required) continue;
    const section = el("section", { class: "bench", id: s.id, "aria-labelledby": s.id + "-title" }, [el("h2", { id: s.id + "-title", text: s.title })]);
    if (result) {
      section.append(el("p", { class: "finding", text: result.finding }), result.body, result.source);
    } else {
      section.append(el("p", { class: "missing muted", text: failed ? "This result file could not be read." : "Not measured yet." }));
    }
    sections.append(section);
    contents.append(el("a", { href: "#" + s.id, text: s.title }));
  }
  contents.hidden = false;
}

function scrollToHash() {
  if (!location.hash) return;
  const target = document.getElementById(decodeURIComponent(location.hash.slice(1)));
  if (target) target.scrollIntoView();
}

async function load() {
  const status = document.querySelector("#status");
  try {
    const response = await fetch("/api/results");
    if (!response.ok) throw new Error("status " + response.status);
    const items = await response.json();
    const files = {};
    for (const item of items) files[item.file || item.name + ".json"] = item.data;
    render(files);
    status.textContent = "";
    scrollToHash();
  } catch (err) {
    status.textContent = "Could not load the result files. Reload the page to try again.";
  }
}

window.addEventListener("hashchange", scrollToHash);
load();
