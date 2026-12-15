import csv
import glob
import os
import statistics

import numpy as np

ROOT = os.path.dirname(os.path.abspath(__file__))
RES = os.path.join(ROOT, "results")


def read_jtl(path):
    rows = []
    with open(path, newline="", encoding="utf-8-sig") as f:
        for r in csv.DictReader(f):
            if not r.get("elapsed"):
                continue
            try:
                r["elapsed"] = int(r["elapsed"])
                r["timeStamp"] = int(r["timeStamp"])
            except ValueError:
                continue
            rows.append(r)
    return rows


def stats(rows):
    if not rows:
        return None
    elapsed = np.array([r["elapsed"] for r in rows])
    start = min(r["timeStamp"] for r in rows)
    end = max(r["timeStamp"] + r["elapsed"] for r in rows)
    span = max((end - start) / 1000.0, 0.001)
    errors = sum(1 for r in rows if str(r.get("success", "true")).lower() != "true")
    codes = {}
    for r in rows:
        codes[r.get("responseCode", "")] = codes.get(r.get("responseCode", ""), 0) + 1
    return {
        "samples": len(rows),
        "span_s": round(span, 2),
        "tps": round(len(rows) / span, 1),
        "avg_ms": round(float(elapsed.mean()), 1),
        "min_ms": int(elapsed.min()),
        "max_ms": int(elapsed.max()),
        "p90_ms": int(np.percentile(elapsed, 90)),
        "p95_ms": int(np.percentile(elapsed, 95)),
        "p99_ms": int(np.percentile(elapsed, 99)),
        "errors": errors,
        "error_rate": round(errors * 100.0 / len(rows), 2),
        "codes": codes,
    }


def main():
    meta = {}
    meta_path = os.path.join(RES, "read-meta.csv")
    if os.path.exists(meta_path):
        with open(meta_path, newline="", encoding="utf-8-sig") as f:
            for r in csv.DictReader(f):
                meta[r["run"]] = r

    out = []
    for path in sorted(glob.glob(os.path.join(RES, "read-*.jtl")) + glob.glob(os.path.join(RES, "login-*.jtl"))):
        name = os.path.splitext(os.path.basename(path))[0]
        if not (name.startswith("read-") and name.split("-")[-1].isdigit()) and not name.startswith("login-"):
            continue
        rows = read_jtl(path)
        if not rows:
            continue
        by_label = {}
        for r in rows:
            by_label.setdefault(r["label"], []).append(r)
        total = stats(rows)
        m = meta.get(name, {})
        out.append({
            "run": name,
            "label": "ALL",
            "threads": m.get("threads", ""),
            "cpu_pct": m.get("cpu_pct", ""),
            "ws_mb": m.get("ws_mb", ""),
            **total,
        })
        for label, lrows in by_label.items():
            s = stats(lrows)
            out.append({
                "run": name,
                "label": label,
                "threads": m.get("threads", ""),
                "cpu_pct": m.get("cpu_pct", ""),
                "ws_mb": m.get("ws_mb", ""),
                **s,
            })

    fields = ["run", "label", "threads", "cpu_pct", "ws_mb", "samples", "span_s", "tps",
              "avg_ms", "min_ms", "max_ms", "p90_ms", "p95_ms", "p99_ms", "errors", "error_rate", "codes"]
    with open(os.path.join(RES, "summary.csv"), "w", newline="", encoding="utf-8-sig") as f:
        w = csv.DictWriter(f, fieldnames=fields)
        w.writeheader()
        for row in out:
            w.writerow({k: row.get(k, "") for k in fields})

    # 打印 markdown 表（全部标签，按 run 排序）
    print("| run | label | 并发 | 样本 | TPS | 平均ms | P90 | P95 | 错误率 | CPU% | 内存MB |")
    print("|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|")
    for r in out:
        if r["label"] != "ALL":
            continue
        print(f"| {r['run']} | {r['label']} | {r['threads']} | {r['samples']} | {r['tps']} | "
              f"{r['avg_ms']} | {r['p90_ms']} | {r['p95_ms']} | {r['error_rate']}% | {r['cpu_pct']} | {r['ws_mb']} |")
    print()
    print("| run | label | 样本 | TPS | 平均ms | P95 | 错误率 | 状态码 |")
    print("|---|---|---:|---:|---:|---:|---:|---|")
    for r in out:
        if r["label"] == "ALL":
            continue
        print(f"| {r['run']} | {r['label']} | {r['samples']} | {r['tps']} | {r['avg_ms']} | "
              f"{r['p95_ms']} | {r['error_rate']}% | {r['codes']} |")


if __name__ == "__main__":
    main()
