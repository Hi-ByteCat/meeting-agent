#!/usr/bin/env bash
# 启动 Elasticsearch（后台运行，127.0.0.1:18630）：bash es/run.sh
# 停止：kill $(cat data/es/es.pid)
#
# 为什么不用 Docker：服务器的 Docker 守护进程配置了一个不可用的代理，拉不了镜像，又没有权限改配置。
# 所以直接用官方安装包，以普通用户身份运行。
set -euo pipefail
cd "$(dirname "$0")/.."
if [ -f .env ]; then set -a; source .env; set +a; fi
: "${ES_PASSWORD:?请在 .env 中配置 ES_PASSWORD}"

ES_HOME="${ES_HOME:-$HOME/opt/elasticsearch-8.19.27}"
DATA="$PWD/data/es"
LOGS="$PWD/logs/es"
mkdir -p "$DATA" "$LOGS"

# 第一次启动前，把 elastic 超级用户的初始密码写进 ES 的密钥库（keystore），密码不出现在命令行和配置文件里
if ! "$ES_HOME/bin/elasticsearch-keystore" list 2>/dev/null | grep -q '^bootstrap.password$'; then
  [ -f "$ES_HOME/config/elasticsearch.keystore" ] || "$ES_HOME/bin/elasticsearch-keystore" create
  printf '%s' "$ES_PASSWORD" | "$ES_HOME/bin/elasticsearch-keystore" add -x bootstrap.password
fi

# 堆内存 1G 足够（几千个片段）；共享服务器上不要多占
export ES_JAVA_OPTS="${ES_JAVA_OPTS:--Xms1g -Xmx1g}"
exec "$ES_HOME/bin/elasticsearch" -d -p "$DATA/es.pid" \
  -Ecluster.name=meeting-agent \
  -Ediscovery.type=single-node \
  -Enetwork.host=127.0.0.1 \
  -Ehttp.port=18630 \
  -Etransport.port=18631 \
  -Epath.data="$DATA" \
  -Epath.logs="$LOGS" \
  -Enode.store.allow_mmap=false \
  -Expack.security.enabled=true \
  -Expack.security.http.ssl.enabled=false \
  -Expack.security.transport.ssl.enabled=false \
  -Expack.ml.enabled=false \
  -Eingest.geoip.downloader.enabled=false
# 说明：
#   single-node + 只监听 127.0.0.1 → ES 处于开发模式，不强制检查 vm.max_map_count（服务器上是 65530，没权限改）
#   allow_mmap=false → 不用内存映射读索引文件，避开 max_map_count 不足的问题，代价是略慢，数据量小时无感
#   开启账号密码：127.0.0.1 在共享服务器上其他用户也能访问，不设密码等于把数据公开
#   关闭 ML、GeoIP：用不到，省内存、避免它去外网下载数据库
