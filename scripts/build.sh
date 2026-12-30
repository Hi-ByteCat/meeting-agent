#!/usr/bin/env bash
# 打包：前端（Vue）→ 输出到后端静态资源目录 → Maven 打成一个 jar（含页面和接口）
#   bash scripts/build.sh               跑单元测试
#   bash scripts/build.sh --skip-tests  不跑测试（只改了前端时）
set -euo pipefail
cd "$(dirname "$0")/.."
[ -f "$HOME/opt/env.sh" ] && source "$HOME/opt/env.sh"

echo "== 前端"
(cd frontend && { [ -d node_modules ] || npm ci --no-audit --no-fund; } && npm run build)

echo "== 后端"
cd backend
if [ "${1:-}" = "--skip-tests" ]; then mvn -q package -DskipTests; else mvn -q package; fi
ls -lh target/meeting-agent-0.1.0.jar
echo "完成。只重启 Java 服务即可生效：bash scripts/stop.sh backend && bash scripts/start.sh"
