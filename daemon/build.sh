#!/bin/sh
# Parhelion 2.0 daemon 构建（Ubuntu 侧执行）
set +e
SDK=/root/android-sdk
BT=$SDK/build-tools/34.0.0
AJ=$SDK/platforms/android-34/android.jar
cd /sdcard/parhelion2/daemon || exit 1
rm -rf build/classes build/dex build/p.jar
mkdir -p build/classes build/dex
javac -source 11 -target 11 -nowarn -encoding UTF-8 -cp "$AJ" -d build/classes $(find src -name '*.java')
if [ $? -ne 0 ]; then echo COMPILE_FAIL; exit 1; fi
jar cf build/p.jar -C build/classes .
"$BT/d8" --release --min-api 31 --lib "$AJ" --output build/dex build/p.jar
if [ $? -ne 0 ]; then echo D8_FAIL; exit 1; fi
ls -l build/dex/
echo BUILD_OK
