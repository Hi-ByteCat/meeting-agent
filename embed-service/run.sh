#!/usr/bin/env bash
# 启动向量化 + 重排序服务：bash embed-service/run.sh（显卡在 .env 里配 EMBED_DEVICE=cuda:N）
set -euo pipefail
cd "$(dirname "$0")"
if [ -f ../.env ]; then set -a; source ../.env; set +a; fi
source ../scripts/conda.sh
activate_env meeting-embed
export EMBED_DEVICE="${EMBED_DEVICE:-cuda:0}"
exec uvicorn app:app --host 127.0.0.1 --port "${EMBED_PORT:-18620}"
