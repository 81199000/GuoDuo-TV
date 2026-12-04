#!/bin/bash
# 定时看上游绿果 lvguo-core 有没有新核心；有就自动：打补丁 → 实测取片 → 编安卓核心 → 在 core-sync 分支提交，然后通知。
# 不上传、不推到电视：要回「发」后手动跑 publish_tv_core.py。
#   scripts/core_watch.sh          有更新就同步（定时任务用）
#   scripts/core_watch.sh --check  只看有没有新版本，不动手
# 输出以 NOTIFY: 开头的行是给通知用的一句话；没有更新时不输出 NOTIFY，保持安静。
set -u
export PATH="$HOME/.cargo/bin:$HOME/.local/bin:/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin"
unset PYTHONPATH
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
REPO="$(git -C "$ROOT" rev-parse --path-format=absolute --git-common-dir)/.."
STATE="${GUODUO_TV_CORE_STATE:-$HOME/.cache/guoduo/tv-core}"
SRC="$STATE/lvguo-core"
WT="$STATE/worktree"
LOG="$STATE/last.log"
BRANCH=core-sync
BASE="${CORE_WATCH_BASE:-origin/main}"   # 测试时可指到别的分支
mkdir -p "$STATE"
exec 3>&1 >"${LOG}" 2>&1

say(){ echo "NOTIFY: $*" >&3; }

[[ -d "$SRC/.git" ]] || git clone -q https://github.com/Amor5207/lvguo-core "$SRC" || { say "电视核心巡检：上游仓库拉不下来，日志 ${LOG}"; exit 0; }
git -C "$SRC" fetch -q origin || exit 0   # 网络抖动，下一轮再看
git -C "$REPO" fetch -q origin || exit 0
PIN=$(git -C "$REPO" show "$BASE":core/LVGUO_CORE_COMMIT | tr -d '[:space:]')
CUR=$(git -C "$REPO" show "$BASE":assets/core_version.txt | tr -d '[:space:]')
HEAD=$(git -C "$SRC" rev-parse origin/main)
NEW=$(git -C "$SRC" show origin/main:core/Cargo.toml | grep -m1 '^version' | cut -d'"' -f2)

# 上游只改了核心以外的东西（电视端界面、PC 端），核心版本号没变 → 不动
[[ "${NEW}" == "${CUR}" && -z "${CORE_WATCH_FORCE:-}" ]] && exit 0
# 已经同步过同一个上游提交（等老板发）→ 不重复通知
[[ -f "$STATE/done" && "$(cat "$STATE/done")" == "${HEAD}" ]] && exit 0
if [[ ${1:-} == --check ]]; then echo "上游核心 ${NEW}（${HEAD}），我们 ${CUR}（${PIN}）" >&3; exit 0; fi

# 在独立 worktree 的本地 core-sync 分支上干活（公开仓只放 main，这个分支不推），不碰任何人的工作目录
if [[ ! -d "${WT}" ]]; then git -C "$REPO" worktree add -q -B "${BRANCH}" "${WT}" "$BASE" || { say "电视核心巡检：建工作目录失败，日志 ${LOG}"; exit 0; }; fi
cd "${WT}" || exit 0
git checkout -q -B "${BRANCH}" "$BASE" && git reset -q --hard "$BASE" && git clean -fdq

git -C "$SRC" checkout -q -f "${HEAD}" && git -C "$SRC" clean -fdq
FAILED=""
for p in "$PWD"/core/patches/*.patch; do git -C "$SRC" apply --check "$p" 2>/dev/null || FAILED="${FAILED} $(basename "$p" .patch)"; done
if [[ -n "${FAILED}" ]]; then
  echo "${HEAD}" > "$STATE/done"
  say "上游绿果核心出了 ${NEW}（我们是 ${CUR}），但我们的补丁打不上：${FAILED}。上游改到了我们改过的地方，要人适配。"
  exit 0
fi
for p in "$PWD"/core/patches/*.patch; do git -C "$SRC" apply "$p"; done

# 实测：核心自带单测 + 联网取片（4 条取片路线 + 最终播放）
if ! (cd "$SRC" && cargo test -q -p lvguo-core --lib); then
  echo "${HEAD}" > "$STATE/done"; say "上游绿果核心 ${NEW} 打完补丁后单元测试没过，没提交，日志 ${LOG}"; exit 0
fi
LIVE=$(cd "$SRC" && cargo test -q -p lvguo-core --lib live_playback_routes_smoke -- --ignored --nocapture 2>&1)
echo "$LIVE"
OKN=$(echo "$LIVE" | grep -c '^route=.*: OK')
if ! echo "$LIVE" | grep -q 'test result: ok'; then
  echo "${HEAD}" > "$STATE/done"; say "上游绿果核心 ${NEW} 实测取片失败（${OKN}/4 条路线通），没提交，日志 ${LOG}"; exit 0
fi

# 编安卓核心：安装包内置 jniLibs + 热更新包
git -C "$SRC" checkout -q -f "${HEAD}" && git -C "$SRC" clean -fdq core/src
HOT="$STATE/hot-${NEW}"; rm -rf "${HOT}"
if ! LVGUO_CORE_SRC="$SRC" bash scripts/build_core.sh "${HEAD}" || ! LVGUO_CORE_SRC="$SRC" LVGUO_CORE_VERSION="${NEW}" CORE_OUT="${HOT}" bash scripts/build_core.sh "${HEAD}"; then
  echo "${HEAD}" > "$STATE/done"; say "上游绿果核心 ${NEW} 编译安卓核心失败，没提交，日志 ${LOG}"; exit 0
fi
ANDROID_HOME="${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}" gradle assembleDebug --offline -q || {
  echo "${HEAD}" > "$STATE/done"; say "上游绿果核心 ${NEW} 换上后电视版编译失败，没提交，日志 ${LOG}"; exit 0; }

if [[ -n "${CORE_WATCH_DRY:-}" ]]; then echo "DRY: 全流程通过（${OKN}/4），不提交" >&3; git status --short >&3; exit 0; fi
git add core/LVGUO_CORE_COMMIT assets/core_version.txt jniLibs/arm64-v8a/liblvguo_core.so jniLibs/armeabi-v7a/liblvguo_core.so
git commit -q -m "feat(核心): 同步绿果核心 ${NEW}"   # 公开仓只放 main，分支留本地
echo "${HEAD}" > "$STATE/done"
SUBJ=$(git -C "$SRC" log -1 --format=%s "${HEAD}" | cut -c1-120)
say "上游绿果核心出了 ${NEW}（我们是 ${CUR}）：${SUBJ}。已自动打补丁、实测取片 ${OKN}/4 条路线通、编译通过，提交在 guoduo-tv 本地 ${BRANCH} 分支（${WT}）。回「发」就合进 main、上传热更新，电视下次启动自动换核心。热更新包：${HOT}"
