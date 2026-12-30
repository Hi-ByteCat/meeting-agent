# 启停脚本的公共部分（被 start.sh / stop.sh / status.sh 引用，不单独执行）
# 进程号记在 run/<服务名>.pid；ES 自己写 data/es/es.pid
[ -f "$HOME/opt/env.sh" ] && source "$HOME/opt/env.sh"   # JDK 21、Maven、Docker API 版本
[ -f .env ] || { echo "缺少 .env（见 README）"; exit 1; }
set -a; source .env; set +a

RUN=run
mkdir -p "$RUN" logs
APP_PORT="${APP_PORT:-18600}"
APP_URL="http://127.0.0.1:$APP_PORT"
ASR_URL="http://127.0.0.1:${ASR_PORT:-18610}"
EMBED_URL="http://127.0.0.1:${EMBED_PORT:-18620}"
ES_URL="http://127.0.0.1:18630"

pid_of() { [ -f "$RUN/$1.pid" ] && cat "$RUN/$1.pid"; }
running() { local p; p=$(pid_of "$1") && kill -0 "$p" 2>/dev/null; }
es_running() { [ -f data/es/es.pid ] && kill -0 "$(cat data/es/es.pid)" 2>/dev/null; }

# ES 开了账号密码。密码通过标准输入交给 curl，不出现在命令行里（ps 能看到别人进程的命令行）
es_health() { printf 'user = "elastic:%s"\n' "$ES_PASSWORD" | curl -sf -K - "$ES_URL/_cluster/health" >/dev/null; }

# 后台启动：start_bg 名字 命令...（日志写 logs/名字.log）
start_bg() {
  local name=$1; shift
  if running "$name"; then echo "   $name 已在运行（pid $(pid_of "$name")）"; return; fi
  # 日志追加写入：重启后还能看到上一次运行的日志（排查问题要用）
  echo "===== $(date "+%F %T") 启动 =====" >> "logs/$name.log"
  if command -v setsid >/dev/null 2>&1; then
    setsid "$@" >> "logs/$name.log" 2>&1 < /dev/null &
  else
    nohup "$@" >> "logs/$name.log" 2>&1 < /dev/null &
  fi
  echo $! > "$RUN/$name.pid"
  echo "   $name 已启动（pid $!，日志 logs/$name.log）"
}

# 等待服务就绪：wait_http 显示名 检查命令 超时秒数 [进程名]
#   给了进程名时，进程中途退出（比如缺依赖、显存不足）立刻报错并打印日志结尾，不用等到超时
wait_http() {
  local name=$1 cmd=$2 timeout=$3 proc=${4:-} i
  for ((i = 0; i < timeout; i += 3)); do
    if eval "$cmd" >/dev/null 2>&1; then echo "   $name 就绪（${i}s）"; return; fi
    if [ -n "$proc" ] && ! running "$proc"; then
      echo "   $name 启动失败，日志 logs/$proc.log 最后 15 行："; tail -n 15 "logs/$proc.log" | sed 's/^/     /'; exit 1
    fi
    sleep 3
  done
  echo "   $name 在 ${timeout}s 内没有就绪，看日志 logs/ 下对应文件"; exit 1
}

# 启动前检查依赖是否安装
require() {
  local missing=() c
  for c in "$@"; do command -v "$c" >/dev/null 2>&1 || missing+=("$c"); done
  if [ ${#missing[@]} -gt 0 ]; then echo "缺少依赖：${missing[*]}（见 README「快速开始 → 前置要求」）"; exit 1; fi
}

# 共享服务器：启动前看一眼显卡剩余显存，不够就提示换卡（只提示，不阻止）
check_gpu() {
  local dev=$1 need=$2 name=$3 idx free
  idx=${dev#cuda:}
  free=$(nvidia-smi --id="$idx" --query-gpu=memory.free --format=csv,noheader,nounits 2>/dev/null | tr -d ' ') || return 0
  if [ -n "$free" ] && [ "$free" -lt "$need" ]; then
    echo "   ⚠ $name 配置在 $dev，剩余显存 ${free} MiB，可能不够（约需 ${need} MiB）。可以在 .env 里换一张空闲的卡"
  fi
}

# 优雅停止：先 TERM，等最多 30 秒（Java 服务要等 SSE 连接关闭、语音识别要等当前请求跑完），还不退出再 KILL
stop_pid() {
  local name=$1 pid=$2 i
  kill -0 "$pid" 2>/dev/null || { echo "   $name 没有运行"; return; }
  kill "$pid"
  for ((i = 0; i < 30; i++)); do kill -0 "$pid" 2>/dev/null || { echo "   $name 已停止"; return; }; sleep 1; done
  kill -9 "$pid" 2>/dev/null && echo "   $name 30 秒内没有退出，已强制停止"
}
