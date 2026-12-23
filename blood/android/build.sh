#!/usr/bin/env bash
# Builds the Blood library and puts it where Gradle packs it into the app.
set -euo pipefail
cd "$(dirname "$0")/.."
SDK=${ANDROID_HOME:-$HOME/Android/Sdk}
export ANDROID_NDK_HOME=${ANDROID_NDK_HOME:-$(ls -d "$SDK"/ndk/* | sort -V | tail -1)}
OUT=../android/app/src/main/jniLibs/arm64-v8a; mkdir -p "$OUT"
env -u BLOOD_CC blood build buddyclip.android --target android-arm64 --emit cdylib -o "$OUT/libbuddyclip.so"
READELF=$(ls "$ANDROID_NDK_HOME"/toolchains/llvm/prebuilt/*/bin/llvm-readelf | head -1)
# Android 15 phones load only libraries aligned to 16 KB pages.
"$READELF" -lW "$OUT/libbuddyclip.so" | awk '/LOAD/ && $NF != "0x4000" && $NF != "0x10000" { print "not 16 KB aligned: " $0; bad = 1 } END { exit bad }'
"$READELF" --dyn-syms -W "$OUT/libbuddyclip.so" | grep -q "JNI_OnLoad"
