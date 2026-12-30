#!/usr/bin/env bash
# 一键启动全部服务：bash scripts/start.sh
#   顺序：MySQL + Redis（容器）→ Elasticsearch → 向量化服务、语音识别服务（GPU，同时加载）→ Java 服务（含前端页面）
#   已经在运行的服务会跳过，可以重复执行。显卡在 .env 里配置（ASR_DEVICE、EMBED_DEVICE）
# 停止：bash scripts/stop.sh        查看状态：bash scripts/status.sh
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/common.sh

JAR=backend/target/meeting-agent-0.1.0.jar
[ -f "$JAR" ] || { echo "找不到 $JAR，先运行 bash scripts/build.sh"; exit 1; }
require docker java ffmpeg curl nvidia-smi
ES_HOME="${ES_HOME:-$HOME/opt/elasticsearch-8.19.27}"
[ -x "$ES_HOME/bin/elasticsearch" ] || { echo "找不到 Elasticsearch：$ES_HOME（见 README，或在 .env 里设置 ES_HOME）"; exit 1; }

echo "== 1. MySQL + Redis"
docker compose up -d --wait >/dev/null 2>&1 || { echo "   容器启动失败，运行 docker compose up -d 查看原因"; exit 1; }
echo "   ok"

echo "== 2. Elasticsearch"
if es_running; then echo "   已在运行"; else bash es/run.sh >/dev/null; fi

echo "== 3. 向量化服务 + 语音识别服务（加载模型约 1 分钟；第一次启动要从 ModelScope 下载约 6 GB 模型，会久一些）"
check_gpu "${EMBED_DEVICE:-cuda:0}" 4500 向量化服务
check_gpu "${ASR_DEVICE:-cuda:0}" 3000 语音识别服务
start_bg embed bash embed-service/run.sh
start_bg asr bash asr-service/run.sh

wait_http Elasticsearch es_health 120
# 超时给到 30 分钟：第一次启动要下载模型；进程如果中途退出会立刻报错，不会一直等
wait_http 向量化服务 "curl -sf $EMBED_URL/health" 1800 embed
wait_http 语音识别服务 "curl -sf $ASR_URL/health | grep -q UP" 1800 asr

echo "== 4. Java 服务"
# 在 backend 目录里启动：配置里的相对路径（../.env、../data/uploads）都以 backend 目录为基准，和开发时一致
start_bg backend bash -c "cd backend && exec java -jar target/meeting-agent-0.1.0.jar"
wait_http Java服务 "curl -sf $APP_URL/actuator/health | grep -q UP" 180 backend

echo
echo "全部启动完成。在自己电脑上打开页面："
echo "  ssh -N -L ${APP_PORT}:127.0.0.1:${APP_PORT} <你的服务器>    然后访问 http://localhost:${APP_PORT}"
