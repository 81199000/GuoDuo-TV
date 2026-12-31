#!/bin/bash
# 定时看上游绿果 lvguo-core 有没有新核心；电视版、安卓手机版、iOS 手机版都用它。有新核心就分别自动：
#   打各自补丁 → 单测 + 联网实测取片 → 编核心 → 编 App → 在各自仓库的本地 core-sync 分支提交 → 通知。
# 电视和安卓手机共用一套补丁和同一份热更新包，两边的 core/patches 必须逐字节相同。
# 记账：做成了才记「已处理」；失败只记失败时间，隔 CORE_WATCH_RETRY_HOURS 小时（默认 24）自动再试并再通知一次，
#       失败那次的完整日志另存为 fail-<端>-<版本>.log，不会被下一轮覆盖。
# 不上传、不发版：回「发」后再合进 main（电视再跑 publish_tv_core.py 热更新，手机走 release.sh 发新版）。
#   scripts/core_watch.sh          有更新就同步（定时任务用）
#   scripts/core_watch.sh --check  只看各端和上游的版本，不动手
# 输出以 NOTIFY: 开头的行是给通知用的一句话；没有更新时不输出 NOTIFY，保持安静。
# 三个仓库都是公开仓、只放 main，core-sync 分支只留本地不推。基线是各仓库本机的 main（没发版的改动也算数）。
set -u
export PATH="$HOME/.cargo/bin:$HOME/.local/bin:/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin"
export DEVELOPER_DIR="${DEVELOPER_DIR:-/Applications/Xcode.app/Contents/Developer}" LANG=en_US.UTF-8
unset PYTHONPATH
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
TV_REPO="$(cd "$(git -C "$ROOT" rev-parse --path-format=absolute --git-common-dir)/.." && pwd)"
IOS_REPO="${GUODUO_IOS_REPO:-$HOME/Projects/hongguo}"
ANDROID_REPO="${GUODUO_ANDROID_REPO:-$HOME/Projects/guoduo-android}"
STATE="${GUODUO_TV_CORE_STATE:-$HOME/.cache/guoduo/tv-core}"
SRC="$STATE/lvguo-core"
LOG="$STATE/last.log"
BRANCH="${CORE_WATCH_BRANCH:-core-sync}"
BASE="${CORE_WATCH_BASE:-main}"                       # 电视测试时可指到别的分支
IOS_BASE="${CORE_WATCH_IOS_BASE:-main}"               # iOS 测试时可指到别的分支
ANDROID_BASE="${CORE_WATCH_ANDROID_BASE:-main}"       # 安卓手机测试时可指到别的分支
ONLY="${CORE_WATCH_ONLY:-}"                           # tv / android / ios：只跑一边（测试用）
RETRY="${CORE_WATCH_RETRY_HOURS:-24}"
mkdir -p "$STATE"
exec 3>&1 >"${LOG}" 2>&1

say(){ echo "NOTIFY: $*" >&3; }
ver_of(){ git -C "$SRC" show "$1":core/Cargo.toml 2>/dev/null | grep -m1 '^version' | cut -d'"' -f2; }
# 记账。参数都是端名：tv / android / ios
done_is(){ [[ -f "$STATE/done-$1" && "$(cat "$STATE/done-$1")" == "${HEAD}" ]]; }
mark_done(){ echo "${HEAD}" > "$STATE/done-$1"; rm -f "$STATE/fail-$1"; }
failed_lately(){
  local rev at; [[ -f "$STATE/fail-$1" ]] || return 1
  read -r rev at < "$STATE/fail-$1"
  [[ "${rev}" == "${HEAD}" ]] && (( $(date +%s) - ${at:-0} < RETRY * 3600 ))
}
# 失败：参数 端名 一句话原因。不记「已处理」，留下日志，到点再试
fail(){
  local keep="$STATE/fail-$1-${NEW}.log"
  echo "${HEAD} $(date +%s)" > "$STATE/fail-$1"
  cp "${LOG}" "${keep}" 2>/dev/null
  say "$2，没提交，${RETRY} 小时后自动再试，日志 ${keep}"
}

[[ -d "$SRC/.git" ]] || git clone -q https://github.com/Amor5207/lvguo-core "$SRC" || { say "绿果核心巡检：上游仓库拉不下来，日志 ${LOG}"; exit 0; }
git -C "$SRC" fetch -q origin || exit 0   # 网络抖动，下一轮再看
HEAD=$(git -C "$SRC" rev-parse origin/main)
NEW=$(ver_of "${HEAD}")
SUBJ=$(git -C "$SRC" log -1 --format=%s "${HEAD}" | cut -c1-120)

# 打补丁 + 单测 + 联网实测。参数：补丁目录。成功时 OKN=通过的取片路线数；失败时 WHY=原因
verify(){
  local dir="$1"; WHY=""; OKN=0
  git -C "$SRC" checkout -q -f "${HEAD}" && git -C "$SRC" clean -fdq core sdk
  local failed=""
  # 补丁按序叠加（后一个可能改同一文件），逐个先 check 再 apply，不能都对着裸上游 check
  for p in "$dir"/*.patch; do
    if git -C "$SRC" apply --check "$p" 2>/dev/null; then git -C "$SRC" apply "$p"; else failed="${failed} $(basename "$p" .patch)"; fi
  done
  if [[ -n "${failed}" ]]; then WHY="补丁打不上：${failed}，上游改到了我们改过的地方，要人适配"; return 1; fi
  (cd "$SRC" && cargo test -q -p lvguo-core --lib) || { WHY="打完补丁后单元测试没过"; return 1; }
  local live; live=$(cd "$SRC" && cargo test -q -p lvguo-core --lib live_playback_routes_smoke -- --ignored --nocapture 2>&1)
  echo "$live"
  OKN=$(echo "$live" | grep -c '^route=.*: OK')
  echo "$live" | grep -q 'test result: ok' || { WHY="实测取片失败（${OKN}/4 条路线通）"; return 1; }
  git -C "$SRC" checkout -q -f "${HEAD}" && git -C "$SRC" clean -fdq core sdk
}
# 在仓库的独立 worktree 上切出干净的 core-sync 分支。参数：仓库 基线 worktree 目录
fresh_wt(){
  git -C "$1" fetch -q origin || return 1
  [[ -d "$3" ]] || git -C "$1" worktree add -q -B "${BRANCH}" "$3" "$2" || return 1
  cd "$3" && git checkout -q -B "${BRANCH}" "$2" && git reset -q --hard "$2" && git clean -fdq
}

# ---------- 电视版：安装包内置 jniLibs + 热更新包 ----------
sync_tv(){
  local cur pin wt="$STATE/worktree" hot="$STATE/hot-${NEW}"
  git -C "$TV_REPO" fetch -q origin || return 0
  cur=$(git -C "$TV_REPO" show "$BASE":assets/core_version.txt | tr -d '[:space:]')
  [[ ${MODE} == check ]] && { echo "电视：我们 ${cur}，上游 ${NEW}" >&3; return 0; }
  [[ "${NEW}" == "${cur}" && -z "${CORE_WATCH_FORCE:-}" ]] && return 0
  if [[ -z "${CORE_WATCH_FORCE:-}" ]]; then done_is tv && return 0; failed_lately tv && return 0; fi
  fresh_wt "$TV_REPO" "$BASE" "$wt" || { fail tv "电视核心巡检：建工作目录失败"; return 0; }
  verify "$wt/core/patches" || { fail tv "上游绿果核心出了 ${NEW}（电视是 ${cur}），电视版${WHY}"; return 0; }
  rm -rf "${hot}"
  if ! LVGUO_CORE_SRC="$SRC" bash scripts/build_core.sh "${HEAD}" || ! LVGUO_CORE_SRC="$SRC" LVGUO_CORE_VERSION="${NEW}" CORE_OUT="${hot}" bash scripts/build_core.sh "${HEAD}"; then
    fail tv "上游绿果核心 ${NEW} 编译电视安卓核心失败"; return 0
  fi
  ANDROID_HOME="${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}" gradle assembleDebug --offline -q || {
    fail tv "上游绿果核心 ${NEW} 换上后电视版编译失败"; return 0; }
  if [[ -n "${CORE_WATCH_DRY:-}" ]]; then echo "DRY 电视：全流程通过（${OKN}/4）" >&3; git status --short >&3; return 0; fi
  git add core/LVGUO_CORE_COMMIT assets/core_version.txt jniLibs/arm64-v8a/liblvguo_core.so jniLibs/armeabi-v7a/liblvguo_core.so
  git commit -q -m "feat(核心): 同步绿果核心 ${NEW}" || { fail tv "上游绿果核心 ${NEW} 电视版提交失败"; return 0; }
  mark_done tv
  say "电视：上游绿果核心出了 ${NEW}（电视是 ${cur}）：${SUBJ}。已自动打补丁、实测取片 ${OKN}/4 条路线通、电视版编译通过，提交在 guoduo-tv 本地 ${BRANCH} 分支（${wt}）。回「发」就合进 main、上传热更新（热更新包 ${hot}），电视下次启动自动换核心。"
}

# ---------- 安卓手机版：跟电视同一套补丁、同一份热更新包；安装包内置的那份要发新版才换 ----------
sync_android(){
  local cur wt="$STATE/worktree-android"
  [[ -d "$ANDROID_REPO/.git" || -f "$ANDROID_REPO/.git" ]] || return 0
  cur=$(git -C "$ANDROID_REPO" show "$ANDROID_BASE":app/src/main/assets/core_version.txt | tr -d '[:space:]')
  [[ ${MODE} == check ]] && { echo "安卓手机：我们 ${cur}，上游 ${NEW}" >&3; return 0; }
  [[ "${NEW}" == "${cur}" && -z "${CORE_WATCH_FORCE:-}" ]] && return 0
  if [[ -z "${CORE_WATCH_FORCE:-}" ]]; then done_is android && return 0; failed_lately android && return 0; fi
  fresh_wt "$ANDROID_REPO" "$ANDROID_BASE" "$wt" || { fail android "安卓手机核心巡检：建工作目录失败"; return 0; }
  # 两端读同一份热更新清单：补丁对不上，热更新会把其中一端的修复冲掉
  local drift tvp; tvp=$(mktemp -d) && git -C "$TV_REPO" archive "$BASE" core/patches | tar -x -C "$tvp"
  drift=$(diff -rq "$wt/core/patches" "$tvp/core/patches" 2>&1); rm -rf "$tvp"
  [[ -z "${drift}" ]] || { echo "${drift}"; fail android "安卓手机和电视的核心补丁不一样了（两端共用一份热更新包），要人先对齐"; return 0; }
  verify "$wt/core/patches" || { fail android "上游绿果核心出了 ${NEW}（安卓手机是 ${cur}），安卓手机版${WHY}"; return 0; }
  LVGUO_CORE_SRC="$SRC" bash scripts/build_core.sh "${HEAD}" || { fail android "上游绿果核心 ${NEW} 编译安卓手机核心失败"; return 0; }
  JAVA_HOME="${GUODUO_ANDROID_JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}" ANDROID_HOME="${GUODUO_ANDROID_SDK:-$HOME/Android/sdk}" \
    ./gradlew :app:assembleDebug -q --console=plain || { fail android "上游绿果核心 ${NEW} 换上后安卓手机版编译失败"; return 0; }
  if [[ -n "${CORE_WATCH_DRY:-}" ]]; then echo "DRY 安卓手机：全流程通过（${OKN}/4）" >&3; git status --short >&3; return 0; fi
  git add core/LVGUO_CORE_COMMIT app/src/main/assets/core_version.txt app/src/main/jniLibs/arm64-v8a/liblvguo_core.so app/src/main/jniLibs/armeabi-v7a/liblvguo_core.so
  git commit -q -m "feat(核心): 同步绿果核心 ${NEW}" || { fail android "上游绿果核心 ${NEW} 安卓手机版提交失败"; return 0; }
  mark_done android
  say "安卓手机：上游绿果核心出了 ${NEW}（安卓手机是 ${cur}）。已自动打补丁、实测取片 ${OKN}/4 条路线通、App 编译通过，提交在 guoduo-android 本地 ${BRANCH} 分支（${wt}）。热更新包跟电视共用；回「发」就合进 main，安装包内置的核心下次发版带上。"
}

# ---------- 手机版：iOS 静态库编进 App，要发新版才生效 ----------
sync_ios(){
  local pin cur wt="$STATE/worktree-ios"
  [[ -d "$IOS_REPO/.git" || -f "$IOS_REPO/.git" ]] || return 0
  git -C "$IOS_REPO" fetch -q origin || return 0
  pin=$(git -C "$IOS_REPO" show "$IOS_BASE":Vendor/lvguo/LVGUO_CORE_COMMIT | tr -d '[:space:]')
  cur=$(ver_of "${pin}"); cur=${cur:-?}
  [[ ${MODE} == check ]] && { echo "iOS：我们 ${cur}，上游 ${NEW}" >&3; return 0; }
  [[ ( "${pin}" == "${HEAD}" || "${NEW}" == "${cur}" ) && -z "${CORE_WATCH_FORCE:-}" ]] && return 0
  if [[ -z "${CORE_WATCH_FORCE:-}" ]]; then done_is ios && return 0; failed_lately ios && return 0; fi
  fresh_wt "$IOS_REPO" "$IOS_BASE" "$wt" || { fail ios "手机核心巡检：建工作目录失败"; return 0; }
  verify "$wt/Vendor/lvguo" || { fail ios "上游绿果核心出了 ${NEW}（手机是 ${cur}），手机版${WHY}"; return 0; }
  LVCORE_SRC="$SRC" bash scripts/build_lvcore.sh "${HEAD}" || { fail ios "上游绿果核心 ${NEW} 编译手机 iOS 核心失败"; return 0; }
  if ! git diff --quiet -- Vendor/lvguo/lvguo_core.h; then
    fail ios "上游绿果核心 ${NEW} 改了对 App 的接口（lvguo_core.h），手机版要人看"; return 0
  fi
  xcodebuild -project HongGuo.xcodeproj -scheme HongGuo -sdk iphonesimulator -destination 'generic/platform=iOS Simulator' \
    -derivedDataPath "$STATE/dd-ios" build CODE_SIGNING_ALLOWED=NO -quiet || {
    fail ios "上游绿果核心 ${NEW} 换上后手机版编译失败"; return 0; }
  if [[ -n "${CORE_WATCH_DRY:-}" ]]; then echo "DRY iOS：全流程通过（${OKN}/4）" >&3; git status --short >&3; return 0; fi
  git add Vendor/lvguo/LVGUO_CORE_COMMIT Vendor/lvguo/ios/liblvguo_core.a Vendor/lvguo/sim/liblvguo_core.a
  git commit -q -m "feat(核心): 同步绿果核心 ${NEW}" || { fail ios "上游绿果核心 ${NEW} 手机版提交失败"; return 0; }
  mark_done ios
  say "手机：上游绿果核心出了 ${NEW}（手机是 ${cur}）：${SUBJ}。已自动打补丁、实测取片 ${OKN}/4 条路线通、App 编译通过，提交在 hongguo 本地 ${BRANCH} 分支（${wt}）。手机核心编进 App 里，回「发」要合进 main 再发新版才生效。"
}

MODE=run; [[ ${1:-} == --check ]] && MODE=check
[[ -n "$ONLY" && "$ONLY" != tv ]] || (sync_tv)
[[ -n "$ONLY" && "$ONLY" != android ]] || (sync_android)
[[ -n "$ONLY" && "$ONLY" != ios ]] || (sync_ios)
exit 0
