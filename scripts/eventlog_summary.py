#!/usr/bin/env python3
"""summarises a spark event log: wall time, executors per host, shuffle bytes, task skew
usage: scripts/eventlog_summary.py data/eventlog/app-...  (prints one json object)"""
import json, statistics, sys
from collections import defaultdict

app, start, end = None, None, None
executors, tasks, shuffle_r, shuffle_w = {}, defaultdict(list), 0, 0
for line in open(sys.argv[1]):
    e = json.loads(line)
    ev = e.get("Event")
    if ev == "SparkListenerApplicationStart":
        app, start = e["App ID"], e["Timestamp"]
    elif ev == "SparkListenerApplicationEnd":
        end = e["Timestamp"]
    elif ev == "SparkListenerExecutorAdded":
        executors[e["Executor ID"]] = {"host": e["Executor Info"]["Host"], "cores": e["Executor Info"]["Total Cores"]}
    elif ev == "SparkListenerTaskEnd" and e.get("Task Metrics"):
        m = e["Task Metrics"]
        tasks[e["Stage ID"]].append((e["Task Info"]["Executor ID"], e["Task Info"]["Finish Time"] - e["Task Info"]["Launch Time"]))
        shuffle_r += m["Shuffle Read Metrics"]["Remote Bytes Read"] + m["Shuffle Read Metrics"]["Local Bytes Read"]
        shuffle_w += m["Shuffle Write Metrics"]["Shuffle Bytes Written"]
skews = {}
for sid, ts in tasks.items():
    d = [t[1] for t in ts]
    if len(d) >= 4 and statistics.median(d) > 0:
        skews[sid] = round(max(d) / statistics.median(d), 2)
alld = [t[1] for ts in tasks.values() for t in ts]
per_exec = defaultdict(int)
for ts in tasks.values():
    for ex, _ in ts:
        per_exec[ex] += 1
print(json.dumps({"app": app, "appSeconds": (end - start) / 1000 if end and start else None,
                  "executors": executors, "tasksPerExecutor": dict(per_exec),
                  "shuffleReadBytes": shuffle_r, "shuffleWriteBytes": shuffle_w,
                  "numTasks": len(alld), "maxTaskMs": max(alld, default=None), "medianTaskMs": statistics.median(alld) if alld else None,
                  "maxStageSkew": max(skews.values()) if skews else None, "stageSkew": skews}))
