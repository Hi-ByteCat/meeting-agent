# 激活 conda 环境（被 asr-service/run.sh、embed-service/run.sh 引用）：activate_env 环境名
# conda 安装位置按顺序查找：.env 里的 CONDA_BASE → 当前 shell 的 CONDA_EXE → PATH 里的 conda
# 兼容 Anaconda、Miniconda、Miniforge 等任意安装路径
activate_env() {
  local base="${CONDA_BASE:-}"
  if [ -z "$base" ] && [ -n "${CONDA_EXE:-}" ]; then base=$(dirname "$(dirname "$CONDA_EXE")"); fi
  if [ -z "$base" ] && command -v conda >/dev/null 2>&1; then base=$(conda info --base); fi
  if [ -z "$base" ] || [ ! -f "$base/etc/profile.d/conda.sh" ]; then
    echo "找不到 conda。请安装 Anaconda / Miniconda，或在 .env 里设置 CONDA_BASE=conda 安装目录" >&2
    exit 1
  fi
  source "$base/etc/profile.d/conda.sh"
  conda activate "$1"
}
