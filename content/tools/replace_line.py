#!/usr/bin/env python3
"""Thay một dòng trong file nguồn đề thi: replace_line.py FILE "tiền tố dòng cũ" "dòng mới" (lặp nhiều cặp)."""
import sys
f = sys.argv[1]; L = open(f, encoding="utf-8").read().splitlines(); pairs = sys.argv[2:]
for old, new in zip(pairs[::2], pairs[1::2]):
    hits = [i for i, l in enumerate(L) if l.startswith(old)]
    assert len(hits) == 1, (f, old, len(hits))
    L[hits[0]] = new
open(f, "w", encoding="utf-8").write("\n".join(L) + "\n")
