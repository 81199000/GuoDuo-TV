#!/bin/bash
# 从绿果上游 lvguo-core 交叉编译安卓核心库到 jniLibs/（arm64-v8a + armeabi-v7a）
#   scripts/build_core.sh            用 core/LVGUO_CORE_COMMIT 里记录的提交
#   scripts/build_core.sh <commit>   换到指定提交并更新记录
#   LVGUO_CORE_VERSION=1.1.8.1 CORE_OUT=<目录> scripts/build_core.sh   打热更包：版本号写进核心，产物放 CORE_OUT，不动 jniLibs
# 依赖：rustup target aarch64-linux-android armv7-linux-androideabi；Android NDK（ANDROID_NDK_HOME 或 SDK 下 ndk/）
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PIN="$ROOT/core/LVGUO_CORE_COMMIT"
REV="${1:-$(cat "$PIN")}"
SRC="${LVGUO_CORE_SRC:-${TMPDIR:-/tmp}/lvguo-core-src}"
[[ -d "$SRC/.git" ]] || git clone -q https://github.com/Amor5207/lvguo-core "$SRC"
git -C "$SRC" fetch -q origin && git -C "$SRC" checkout -q -f "$REV" && git -C "$SRC" clean -fdq core/src
# 果多自己的核心补丁（如：电视系统 DNS 慢时改用快速 DNS）
for p in "$ROOT"/core/patches/*.patch; do [[ -f "$p" ]] && git -C "$SRC" apply "$p"; done
NDK="${ANDROID_NDK_HOME:-$(ls -d "${ANDROID_SDK_ROOT:-/opt/homebrew/share/android-commandlinetools}"/ndk/* | sort -V | tail -1)}"
TC="$(ls -d "$NDK"/toolchains/llvm/prebuilt/*/bin | head -1)"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$TC/aarch64-linux-android23-clang" CC_aarch64_linux_android="$TC/aarch64-linux-android23-clang" AR_aarch64_linux_android="$TC/llvm-ar"
export CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER="$TC/armv7a-linux-androideabi23-clang" CC_armv7_linux_androideabi="$TC/armv7a-linux-androideabi23-clang" AR_armv7_linux_androideabi="$TC/llvm-ar"
# 产物里不留本机路径：用户目录 → /home、cargo 目录 → /cargo、核心源码 → /src（rustc 取最后匹配，具体的放后面）；C / 汇编依赖走 cc 也要映射
SEP=$'\x1f'
export CARGO_ENCODED_RUSTFLAGS="--remap-path-prefix=$HOME=/home${SEP}--remap-path-prefix=${CARGO_HOME:-$HOME/.cargo}=/cargo${SEP}--remap-path-prefix=$(cd "$SRC" && pwd -P)=/src${SEP}--remap-path-prefix=$SRC=/src"
export CFLAGS="-ffile-prefix-map=$HOME=/home -fdebug-prefix-map=$HOME=/home"
(cd "$SRC" && for T in aarch64-linux-android armv7-linux-androideabi; do cargo clean -q -p ring --release --target $T; done)
for pair in aarch64-linux-android:arm64-v8a armv7-linux-androideabi:armeabi-v7a; do
  T="${pair%%:*}"; ABI="${pair##*:}"
  (cd "$SRC" && cargo build -q -p lvguo-core --release --target "$T")
  OUT="${CORE_OUT:-$ROOT/jniLibs}"
  mkdir -p "$OUT/$ABI" && cp "$SRC/target/$T/release/liblvguo_core.so" "$OUT/$ABI/"
done
VER="${LVGUO_CORE_VERSION:-$(grep -m1 '^version' "$SRC/core/Cargo.toml" | cut -d'"' -f2)}"
if [[ -n "${CORE_OUT:-}" ]]; then echo "$VER" > "$CORE_OUT/version.txt"; echo "✅ 热更核心 $VER → $CORE_OUT"; exit 0; fi
# 安装包内置核心的版本号：热更只有比它新才会被加载
echo "$VER" > "$ROOT/assets/core_version.txt"
git -C "$SRC" rev-parse HEAD > "$PIN"
echo "✅ lvguo-core $(grep -m1 '^version' "$SRC/core/Cargo.toml" | cut -d'"' -f2) @ $(cut -c1-7 "$PIN") → jniLibs/"
