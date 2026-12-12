#!/usr/bin/env bash
# Build Rush or Rot from source and start a reusable Fabric test server in test-server/<instance>.
# macOS / Linux / WSL. Windows: test-server.cmd takes the same options.
set -euo pipefail

usage() {
    cat <<'EOF'
用法：./test-server.sh [选项]

  --instance NAME    实例名，默认 default（test-server/NAME）
  --reset world      删除存档后启动，保留配置、mods 和白名单
  --reset all        实例恢复为全新状态，只保留已下载的原版服务端和录像，不重新下载
                     两种重置都默认保留工坊草稿和导入文件夹，放回新存档
  --drop-drafts      配合 --reset 使用：工坊草稿和导入文件夹也一起删掉（单独使用会报错）
  --port PORT        服务端端口，默认 25565；不指定时若被占用，这次自动换下一个空闲端口
  --seed SEED        新存档种子，默认 3leaves（配合 --reset world/all 使用）
  --mode MODE        新一轮初始模式 normal | hardcore，默认 hardcore
  --memory SIZE      最大内存，如 2G、4096M，默认 2G
  --offline/--online 关闭／开启正版验证，默认开启
  --no-competition   关闭比赛运行时（--competition 重新开启），默认开启
  --mc VERSION       游戏版本，对应 platforms/mcXXX，默认 26.3
  --no-build         不重新构建，直接用实例里现有的模组启动（配合 --reset all 时也保留它们）

除 --reset、--drop-drafts、--no-build 外，其余选项会记在实例里，之后不用重复传。
要同时开多个测试服，给每个用不同的 --instance。
EOF
}

root=$(cd "$(dirname "$0")" && pwd)
instance=default
mc=26.3
props=()
while [ $# -gt 0 ]; do
    case "$1" in
        -h|--help) usage; exit 0 ;;
        --instance|--reset|--port|--seed|--mode|--memory|--mc)
            [ $# -ge 2 ] || { echo "$1 需要一个值" >&2; exit 2; }
            case "$1" in
                --instance) instance=$2; props+=("-PtestServerInstance=$2") ;;
                --reset) props+=("-PtestServerReset=$2") ;;
                --port) props+=("-PtestServerPort=$2") ;;
                --seed) props+=("-PtestServerSeed=$2") ;;
                --mode) props+=("-PtestServerMode=$2") ;;
                --memory) props+=("-PtestServerMemory=$2") ;;
                --mc) mc=$2 ;;
            esac
            shift 2 ;;
        --offline) props+=(-PtestServerOnlineMode=false); shift ;;
        --online) props+=(-PtestServerOnlineMode=true); shift ;;
        --competition) props+=(-PtestServerCompetition=true); shift ;;
        --no-competition) props+=(-PtestServerCompetition=false); shift ;;
        --no-build) props+=(-PtestServerNoBuild=true); shift ;;
        --drop-drafts) props+=(-PtestServerDropDrafts=true); shift ;;
        *) echo "未知选项：$1（--help 查看用法）" >&2; exit 2 ;;
    esac
done

platform="mc${mc//./}"
if [ ! -f "$root/platforms/$platform/build.gradle" ]; then
    echo "不支持的游戏版本 ${mc}：仓库里没有 platforms/${platform}" >&2
    exit 2
fi

cd "$root"
./gradlew ":platforms:$platform:prepareTestServer" ${props[@]+"${props[@]}"}
# prepareTestServer picks the port of this launch: the instance's own, or the next free one when that is taken.
exec "$root/test-server/$instance/start.sh" --port "$(cat "$root/test-server/$instance/.launch-port")"
