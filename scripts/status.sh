#!/usr/bin/env bash
# 查看各服务状态：bash scripts/status.sh
set -uo pipefail
cd "$(dirname "$0")/.."
source scripts/common.sh

row() { printf '  %-14s %-8s %s\n' "$1" "$2" "$3"; }
ok() { eval "$1" >/dev/null 2>&1 && echo "正常" || echo "异常"; }

echo "服务            状态     说明"
for c in ma-mysql ma-redis; do
  s=$(docker inspect -f '{{.State.Health.Status}}' "$c" 2>/dev/null || echo "未运行")
  row "$c" "$([ "$s" = healthy ] && echo 正常 || echo "$s")" "容器"
done
es_running && row elasticsearch "$(ok es_health)" "pid $(cat data/es/es.pid)" || row elasticsearch 未运行 ""
for name in embed asr backend; do
  case $name in
    embed) url="$EMBED_URL/health" ;;
    asr) url="$ASR_URL/health" ;;
    backend) url="$APP_URL/actuator/health" ;;
  esac
  if running "$name"; then
    row "$name" "$(ok "curl -sf $url")" "pid $(pid_of "$name")  $(curl -s -m 3 "$url" | head -c 80)"
  else
    row "$name" 未运行 ""
  fi
done
echo
echo "显卡（本项目配置：语音识别 ${ASR_DEVICE:-cuda:0}，向量化 ${EMBED_DEVICE:-cuda:0}）"
nvidia-smi --query-gpu=index,memory.used,memory.total,utilization.gpu --format=csv,noheader 2>/dev/null | sed 's/^/  cuda:/'
