#!/usr/bin/env bash
set -euo pipefail
# Run with Git Bash on Windows, or bash on Linux/macOS. Source is FFmpeg 8.0.3.
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
NDK="${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to the Android NDK directory}"
HOST="${FFMPEG_NDK_HOST:-windows-x86_64}"
if command -v cygpath >/dev/null 2>&1; then NDK="$(cygpath -u "$NDK")"; fi
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/$HOST"
export PATH="$ROOT/.native-deps/msys-make/usr/bin:/usr/bin:$TOOLCHAIN/bin:$PATH"
HOST_CC="${FFMPEG_HOST_CC:-$ROOT/.native-deps/w64devkit/bin/gcc.exe}"
SOURCE="$ROOT/.native-deps/ffmpeg-8.0.3"
for ABI in "${@:-arm64-v8a}"; do
    case "$ABI" in
        arm64-v8a) ARCH=aarch64; TARGET=aarch64-linux-android24 ;;
        armeabi-v7a) ARCH=arm; TARGET=armv7a-linux-androideabi24 ;;
        x86_64) ARCH=x86_64; TARGET=x86_64-linux-android24 ;;
        x86) ARCH=x86; TARGET=i686-linux-android24 ;;
        *) exit 2 ;;
    esac
    BUILD="$ROOT/.native-deps/build-$ABI"
    PREFIX="$ROOT/app/src/main/cpp/ffmpeg/$ABI"
    if test -f "$PREFIX/lib/libavformat.a" && test -f "$PREFIX/lib/libavcodec.a" && test -f "$PREFIX/lib/libavutil.a"; then
        printf "FFmpeg already built for %s\\n" "$ABI"
        continue
    fi
    mkdir -p "$BUILD" "$PREFIX"
    cd "$BUILD"
    "$SOURCE/configure" --prefix="$PREFIX" --target-os=android --arch="$ARCH" \
        --enable-cross-compile --host-cc="$HOST_CC" --cc="clang --target=$TARGET" \
        --cxx="clang++ --target=$TARGET" --ar=llvm-ar --ranlib=llvm-ranlib \
        --nm=llvm-nm --strip=llvm-strip --disable-everything \
        --enable-demuxer=matroska,mov,avi,mpegts,ogg,mp3,flac,wav \
        --enable-parser=h264,hevc,aac,mpegaudio,opus,vorbis \
        --enable-bsf=h264_mp4toannexb,hevc_mp4toannexb \
        --disable-network --disable-programs --disable-doc --disable-debug \
        --disable-avdevice --disable-avfilter --disable-swscale --disable-swresample \
        --disable-autodetect --disable-asm --enable-small --enable-pic \
        --enable-static --disable-shared --extra-cflags="-fPIC" \
        --extra-ldflags="-Wl,-z,max-page-size=16384"
    make -j4
    make install
done
