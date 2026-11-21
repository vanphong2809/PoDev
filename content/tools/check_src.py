#!/usr/bin/env python3
"""Kiểm nhanh file nguồn đề thi (exNN.txt): số câu, câu chọn nhiều, câu nền tảng, số chủ đề."""
import sys, collections
for f in sys.argv[1:]:
    rows = [l.split("|") for l in open(f, encoding="utf-8").read().splitlines() if l.strip()]
    bad = [i + 1 for i, r in enumerate(rows) if len(r) != 10 or len(set(r[5:9])) != 4]
    mk = [r[0] for r in rows if len(r) > 3 and r[3] == "1"]
    mkbad = [r[0] for r in rows if len(r) > 3 and r[3] == "1" and (r[1] != "basic" or r[2] != "s")]
    print(f, "câu", len(rows), "nhiều", sum(r[2] != "s" for r in rows if len(r) > 2), "nền tảng", len(mk), mk,
          "chủ đề", len({r[0] for r in rows}), "lỗi dòng", bad, "nền tảng sai cấp", mkbad)
    print("   ", dict(collections.Counter(r[0] for r in rows)))
