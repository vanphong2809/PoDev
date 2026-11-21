#!/usr/bin/env bash
# Sao các file dùng chung (thuần TS, không phụ thuộc DOM/React) từ web sang mobile.
# Chạy lại sau khi sửa web/src/api/types.ts, web/src/lib/labels.ts hoặc web/src/lib/markdown.ts.
set -euo pipefail
cd "$(dirname "$0")/.."
for f in api/types.ts lib/labels.ts lib/markdown.ts; do
  { echo "// AUTO-COPY từ web/src/$f bằng scripts/sync-shared.sh — đừng sửa ở đây."; cat "web/src/$f"; } > "mobile/src/$f"
done
echo "Đã đồng bộ 3 file sang mobile/src."
