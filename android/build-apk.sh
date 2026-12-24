#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APP_DIR="${ROOT_DIR}/android/app"
BUILD_DIR="${ROOT_DIR}/android/build"
OUT_APK="${ROOT_DIR}/public/download/zapsticker-som.apk"

SDK_DIR="/opt/android-sdk"
BUILD_TOOLS="${SDK_DIR}/build-tools/35.0.0"
PLATFORM_JAR="${SDK_DIR}/platforms/android-35/android.jar"

KEYSTORE="/home/antigravity/.android/zapsticker-signing.jks"
KEY_ALIAS="zapstickersom"
KEY_PASS="zapsticker123"

rm -rf "${BUILD_DIR}"
mkdir -p "${BUILD_DIR}/compiled" "${BUILD_DIR}/gen" "${BUILD_DIR}/classes" "${BUILD_DIR}/dex" "$(dirname "${OUT_APK}")"

# 1. Create persistent signing keystore if missing
if [ ! -f "${KEYSTORE}" ]; then
  mkdir -p "$(dirname "${KEYSTORE}")"
  keytool -genkeypair -noprompt \
    -keystore "${KEYSTORE}" \
    -alias "${KEY_ALIAS}" \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass "${KEY_PASS}" \
    -keypass "${KEY_PASS}" \
    -dname "CN=ZapSticker Som, O=Advansoftware, C=BR"
fi

# 2. Compile Android resources
"${BUILD_TOOLS}/aapt2" compile \
  --dir "${APP_DIR}/res" \
  -o "${BUILD_DIR}/compiled/res.zip"

# 3. Link resources, manifest, and uncompressed assets (-0 webp -0 opus -0 png)
"${BUILD_TOOLS}/aapt2" link \
  -o "${BUILD_DIR}/unaligned.apk" \
  -I "${PLATFORM_JAR}" \
  --manifest "${APP_DIR}/AndroidManifest.xml" \
  -A "${APP_DIR}/assets" \
  -0 webp -0 opus -0 png \
  --min-sdk-version 26 \
  --target-sdk-version 34 \
  --auto-add-overlay \
  --java "${BUILD_DIR}/gen" \
  "${BUILD_DIR}/compiled/res.zip"

# 4. Compile Java sources + generated R.java
mapfile -t JAVA_FILES < <(find "${APP_DIR}/src" "${BUILD_DIR}/gen" -name "*.java" | sort)
javac -source 11 -target 11 -encoding UTF-8 \
  -classpath "${PLATFORM_JAR}" \
  -d "${BUILD_DIR}/classes" \
  "${JAVA_FILES[@]}"

# 5. Convert bytecode to Dalvik classes.dex
mapfile -t CLASS_FILES < <(find "${BUILD_DIR}/classes" -name "*.class" | sort)
"${BUILD_TOOLS}/d8" \
  --min-api 26 \
  --lib "${PLATFORM_JAR}" \
  --output "${BUILD_DIR}/dex" \
  "${CLASS_FILES[@]}"

# 6. Bundle classes.dex into APK
python3 - "${BUILD_DIR}/unaligned.apk" "${BUILD_DIR}/dex/classes.dex" <<'EOF'
import sys, zipfile
apk_path, dex_path = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(apk_path, "a", compression=zipfile.ZIP_DEFLATED) as z:
    z.write(dex_path, arcname="classes.dex")
EOF

# 7. Align on 4-byte boundaries
"${BUILD_TOOLS}/zipalign" -f -p 4 "${BUILD_DIR}/unaligned.apk" "${BUILD_DIR}/aligned.apk"

# 8. Sign with apksigner (v1 + v2 + v3 schemes)
"${BUILD_TOOLS}/apksigner" sign \
  --ks "${KEYSTORE}" \
  --ks-key-alias "${KEY_ALIAS}" \
  --ks-pass "pass:${KEY_PASS}" \
  --key-pass "pass:${KEY_PASS}" \
  --out "${OUT_APK}" \
  "${BUILD_DIR}/aligned.apk"

# 9. Verify signature & manifest
echo "=== APK SIZE ==="
ls -lh "${OUT_APK}"
echo "=== APKSIGNER VERIFY ==="
"${BUILD_TOOLS}/apksigner" verify --verbose "${OUT_APK}"
echo "=== BADGING ==="
"${BUILD_TOOLS}/aapt2" dump badging "${OUT_APK}" | head -n 20
echo "=== MANIFEST PROVIDER & QUERIES ==="
"${BUILD_TOOLS}/aapt2" dump xmltree --file AndroidManifest.xml "${OUT_APK}" | grep -E "package=|StickerContentProvider|com.whatsapp"
