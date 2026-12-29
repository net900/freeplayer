#!/usr/bin/env bash
# Build the unchanged Hongguo gateway from the reference checkout and run it
# from this workspace. The Go sources are read-only; only the binary, config
# and data live under runtime/gateway.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SRC="${FREEPLAYER_GATEWAY_SRC:-E:/free_player/server}"
mkdir -p "$ROOT/runtime/gateway/data/media"
( cd "$SRC" && go build -mod=readonly -o "$ROOT/runtime/gateway/gateway.exe" ./cmd/gateway )
cd "$ROOT/runtime/gateway"
exec ./gateway.exe -config config.yaml
