#!/usr/bin/env bash
# 停止服务：bash scripts/stop.sh          停止 Java、语音识别、向量化、ES（释放显卡），MySQL 和 Redis 容器保留
#          bash scripts/stop.sh --all    连 MySQL 和 Redis 容器一起停（数据在 Docker 卷里，不会丢）
#          bash scripts/stop.sh backend  只停某个服务（backend / asr / embed / es），再执行 start.sh 就是只重启它
# 只停本项目自己启动的进程（按 run/*.pid），不会误杀服务器上别人的程序
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/common.sh

case "${1:-}" in
  ""|--all) targets=(backend asr embed es) ;;
  backend|asr|embed|es) targets=("$1") ;;
  *) echo "用法：bash scripts/stop.sh [--all | backend | asr | embed | es]"; exit 1 ;;
esac
for name in "${targets[@]}"; do
  if [ "$name" = es ]; then
    if es_running; then stop_pid elasticsearch "$(cat data/es/es.pid)"; else echo "   elasticsearch 没有运行"; fi
  elif p=$(pid_of "$name"); then stop_pid "$name" "$p"; rm -f "run/$name.pid"
  else echo "   $name 没有运行"; fi
done

if [ "${1:-}" = "--all" ]; then
  docker compose stop >/dev/null && echo "   MySQL、Redis 容器已停止"
fi
