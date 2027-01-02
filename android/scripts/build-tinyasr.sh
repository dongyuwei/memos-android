#!/usr/bin/env bash
# 交叉编译 tinyasr（Rust，GPL-3.0，见仓库根 README）为 Android arm64 静态库，
# 供 app/src/main/cpp 的 CMake JNI 桥链接。产物不进 git（.a 约 26MB，strip 后 2.8MB）。
#
# 依赖：rustup target aarch64-linux-android（缺失时本脚本自动装，走 proxychains4）、
#       Android NDK（ndkVersion 见 app/build.gradle.kts）。
# 环境变量：TINYASR_SRC（默认 ../../inputmethod/tinyasr，即 ../.. 仓库旁的 inputmethod 检出）
#
# Gradle 的 buildTinyAsr 任务会调本脚本：.a 已存在且 rust 源码未变（stamp 比对）时直接跳过。
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
LIBS_DIR="$SCRIPT_DIR/../app/src/main/cpp/libs/arm64-v8a"
STAMP="$LIBS_DIR/.stamp"
ABI="arm64-v8a"
TRIPLE="aarch64-linux-android"
API=30 # = app minSdk

# tinyasr 检出位置：默认 app/../.. = memos-android 仓库的上级里的 inputmethod/tinyasr
TINYASR_SRC="${TINYASR_SRC:-$(cd "$SCRIPT_DIR/../../../inputmethod/tinyasr" 2>/dev/null && pwd)}"
if [ ! -d "$TINYASR_SRC/src" ]; then
  echo "tinyasr source not found (set TINYASR_SRC=/path/to/tinyasr); tried: $TINYASR_SRC" >&2
  exit 1
fi

# NDK：取 ANDROID_HOME 下版本最大的
NDK="${NDK_HOME:-}"
if [ -z "$NDK" ]; then
  SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Library/Android/sdk}}"
  NDK="$(ls -d "$SDK"/ndk/* 2>/dev/null | sort -V | tail -1)"
fi
if [ ! -d "$NDK" ]; then echo "Android NDK not found (set NDK_HOME=/path/to/ndk)" >&2; exit 1; fi
# prebuilt 目录名按宿主机：macOS 两种架构都用 darwin-x86_64（bin 是通用二进制），Linux 是 linux-x86_64
case "$(uname -s)" in
  Darwin) HOST_TAG=darwin-x86_64 ;;
  Linux) HOST_TAG=linux-x86_64 ;;
  *) echo "unsupported host: $(uname -s)" >&2; exit 1 ;;
esac
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/$HOST_TAG"

# stamp：无产物或 rust 源码/本脚本比产物新时才重建
needs_build=0
if [ ! -f "$LIBS_DIR/libtinyasr.a" ] || [ ! -f "$STAMP" ]; then
  needs_build=1
else
  if [ -n "$(find "$TINYASR_SRC/src" "$TINYASR_SRC/Cargo.toml" -newer "$STAMP" -print -quit 2>/dev/null)" ] \
     || [ "$SCRIPT_DIR/$(basename "$0")" -nt "$STAMP" ]; then
    needs_build=1
  fi
fi
if [ "$needs_build" = 0 ]; then
  echo "tinyasr static lib up to date: $LIBS_DIR/libtinyasr.a"
  exit 0
fi

# rust 目标缺失则安装（rustup 需要网络，走 proxychains4——见仓库 AGENTS.md）
if ! rustup target list --installed 2>/dev/null | grep -q "^$TRIPLE$"; then
  echo "installing rustup target $TRIPLE ..."
  proxychains4 rustup target add "$TRIPLE"
fi

TARGET_DIR="$SCRIPT_DIR/../app/build/tinyasr-rust" # 不污染 tinyasr 检出（它自己的 target/ 是 mac 构建）
mkdir -p "$LIBS_DIR"

echo "building tinyasr ($TRIPLE) from $TINYASR_SRC ..."
(cd "$TINYASR_SRC" && \
  CARGO_TARGET_DIR="$TARGET_DIR" \
  CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$TOOLCHAIN/bin/${TRIPLE}${API}-clang" \
  cargo build --release --features c-api --target "$TRIPLE")

cp "$TARGET_DIR/$TRIPLE/release/libtinyasr.a" "$LIBS_DIR/libtinyasr.a"
# 只剥调试信息——整表 strip 会把链接需要的符号表也剥掉，静态库就链不上了
"$TOOLCHAIN/bin/llvm-strip" --strip-debug "$LIBS_DIR/libtinyasr.a"
touch "$STAMP"
ls -lh "$LIBS_DIR/libtinyasr.a"
