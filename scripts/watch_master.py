#!/usr/bin/env python3
"""polls the spark master json and appends one summary line per poll (workers, cores used, active apps)
usage: scripts/watch_master.py <out.jsonl> [seconds between polls]"""
import json, sys, time, urllib.request

out, gap = sys.argv[1], float(sys.argv[2]) if len(sys.argv) > 2 else 3.0
while True:
    try:
        m = json.load(urllib.request.urlopen("http://localhost:8080/json/", timeout=5))
        line = {"t": time.time(),
                "workers": [{"host": w["host"], "state": w["state"], "cores": w["cores"], "coresUsed": w["coresused"]} for w in m["workers"]],
                "activeApps": [{"id": a["id"], "name": a["name"], "cores": a["cores"], "memPerExecutor": a.get("memoryperexecutor")} for a in m["activeapps"]]}
        with open(out, "a") as f:
            f.write(json.dumps(line) + "\n")
    except Exception as e:
        pass
    time.sleep(gap)
