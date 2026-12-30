#!/usr/bin/env bash
# 启动语音识别服务：bash asr-service/run.sh
# 用哪张显卡在 .env 里配置 ASR_DEVICE=cuda:7（先用 nvidia-smi 看哪张卡空闲）
set -euo pipefail
cd "$(dirname "$0")"

# 读取项目根目录的 .env（和 Java 服务共用一份配置）
if [ -f ../.env ]; then set -a; source ../.env; set +a; fi

source ../scripts/conda.sh
# Fun-ASR-Nano 需要较新的 PyTorch：ASR_MODEL=nano ASR_CONDA_ENV=meeting-asr-nano bash asr-service/run.sh
activate_env "${ASR_CONDA_ENV:-meeting-asr}"

export ASR_DEVICE="${ASR_DEVICE:-cuda:0}"
export ASR_ALLOWED_ROOT="${ASR_ALLOWED_ROOT:-../data/uploads}"
exec uvicorn app:app --host 127.0.0.1 --port "${ASR_PORT:-18610}"
