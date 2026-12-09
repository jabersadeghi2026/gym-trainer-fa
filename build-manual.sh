#!/usr/bin/env bash
# ساخت APK دیباگ بدون Gradle — با ابزارهای Android SDK (aapt2, d8, apksigner)
# و کامپایلر Kotlin. برای محیط‌هایی که Gradle daemon در آن‌ها کار نمی‌کند.
#
# پیش‌نیازها:
#   - JDK 17 (‏JAVA_HOME)
#   - Android SDK با platform android-34 و build-tools 34.0.0 (‏ANDROID_HOME)
#   - کامپایلر Kotlin 1.9.x روی PATH یا KOTLINC_HOME
#
# استفاده:
#   ./build-manual.sh
# خروجی: build/manual/app-debug.apk

set -euo pipefail
cd "$(dirname "$0")"

JAVA_HOME="${JAVA_HOME:-$HOME/opt/jdk17}"
ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
BUILD_TOOLS="$ANDROID_HOME/build-tools/34.0.0"
PLATFORM_JAR="$ANDROID_HOME/platforms/android-34/android.jar"

if [ -n "${KOTLIN_HOME:-}" ]; then
    KOTLINC_BIN="$KOTLIN_HOME/bin/kotlinc"
elif command -v kotlinc >/dev/null 2>&1; then
    KOTLINC_BIN="$(command -v kotlinc)"
    KOTLIN_HOME="$(dirname "$(dirname "$(readlink -f "$KOTLINC_BIN")")")"
else
    echo "خطا: kotlinc پیدا نشد؛ KOTLIN_HOME را تنظیم کنید یا kotlinc را روی PATH بگذارید." >&2
    exit 1
fi
KOTLIN_LIB="$KOTLIN_HOME/lib"

for tool in "$JAVA_HOME/bin/java" "$BUILD_TOOLS/aapt2" "$BUILD_TOOLS/d8" \
            "$BUILD_TOOLS/zipalign" "$BUILD_TOOLS/apksigner" "$KOTLINC_BIN"; do
    [ -x "$tool" ] || { echo "خطا: ابزار پیدا نشد: $tool" >&2; exit 1; }
done
[ -f "$PLATFORM_JAR" ] || { echo "خطا: android.jar پیدا نشد: $PLATFORM_JAR" >&2; exit 1; }

export PATH="$JAVA_HOME/bin:$PATH"
OUT="build/manual"
rm -rf "$OUT"
mkdir -p "$OUT/compiled-res" "$OUT/gen" "$OUT/classes" "$OUT/dex"

echo "== 1. compile resources =="
"$BUILD_TOOLS/aapt2" compile --dir app/src/main/res -o "$OUT/compiled-res.zip"

echo "== 2. link (manifest + resources + assets) =="
"$BUILD_TOOLS/aapt2" link -o "$OUT/app-unsigned.apk" \
    -I "$PLATFORM_JAR" \
    --manifest app/src/main/AndroidManifest.xml \
    --java "$OUT/gen" \
    -A app/src/main/assets \
    --auto-add-overlay \
    --min-sdk-version 24 \
    --target-sdk-version 34 \
    --version-code 1 \
    --version-name 1.0.0 \
    "$OUT/compiled-res.zip"

echo "== 3. compile Kotlin + R.java =="
R_JAVA="$(find "$OUT/gen" -name 'R.java' | head -1)"
"$KOTLINC_BIN" app/src/main/java/com/jabersadeghi/gymtrainer/MainActivity.kt "$R_JAVA" \
    -classpath "$PLATFORM_JAR" -d "$OUT/classes"

echo "== 4. dex =="
# d8 ورودی دایرکتوری نمی‌پذیرد؛ اول کلاس‌ها را jar می‌کنیم.
(cd "$OUT/classes" && jar --create --file ../app-classes.jar .)
"$BUILD_TOOLS/d8" --lib "$PLATFORM_JAR" --min-api 24 \
    --output "$OUT/dex" "$OUT/app-classes.jar" \
    "$KOTLIN_LIB/kotlin-stdlib.jar" "$KOTLIN_LIB/annotations-13.0.jar"

echo "== 5. package dex into APK =="
(cd "$OUT/dex" && zip -q "../app-unsigned.apk" classes*.dex)

echo "== 6. align + sign (debug keystore) =="
# کلید دیباگ پایدار در ‎~/.android/debug.keystore نگه داشته می‌شود تا
# نصب مجدد روی نسخه قبلی با خطای امضا روبه‌رو نشود. در ریپو ذخیره نمی‌شود.
KEYSTORE="${DEBUG_KEYSTORE:-$HOME/.android/debug.keystore}"
mkdir -p "$(dirname "$KEYSTORE")"
if [ ! -f "$KEYSTORE" ]; then
    keytool -genkeypair -keystore "$KEYSTORE" -alias androiddebugkey \
        -storepass android -keypass android \
        -dname "CN=Android Debug,O=Android,C=US" \
        -keyalg RSA -keysize 2048 -validity 10000 -noprompt
fi
"$BUILD_TOOLS/zipalign" -f -p 4 "$OUT/app-unsigned.apk" "$OUT/app-aligned.apk"
"$BUILD_TOOLS/apksigner" sign --ks "$KEYSTORE" \
    --ks-pass pass:android --key-pass pass:android \
    --out "$OUT/app-debug.apk" "$OUT/app-aligned.apk"

echo "== 7. verify =="
"$BUILD_TOOLS/apksigner" verify "$OUT/app-debug.apk"
"$BUILD_TOOLS/aapt2" dump badging "$OUT/app-debug.apk" | head -n 5 || true
ls -la "$OUT/app-debug.apk"
echo "ساخته شد: $OUT/app-debug.apk"
