#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SDK="${ANDROID_HOME:-/opt/android-sdk}"
BUILD_TOOLS="$SDK/build-tools/35.0.0"
PLATFORM_JAR="$SDK/platforms/android-35/android.jar"

APP_DIR="$SCRIPT_DIR/app/src/main"
OUT_DIR="$SCRIPT_DIR/build_out"
GEN_DIR="$OUT_DIR/gen"
OBJ_DIR="$OUT_DIR/obj"
RES_ZIP="$OUT_DIR/res.zip"
DEX_DIR="$OUT_DIR/dex"
KEYSTORE="$SCRIPT_DIR/kashif-release.keystore"

rm -rf "$OUT_DIR"
mkdir -p "$GEN_DIR" "$OBJ_DIR" "$DEX_DIR" "$OUT_DIR/apk"

echo "[1/6] Compiling Android resources with aapt2..."
"$BUILD_TOOLS/aapt2" compile --dir "$APP_DIR/res" -o "$RES_ZIP"

echo "[2/6] Linking resources, AndroidManifest.xml & Day-1 assets/kashif_seed.db..."
"$BUILD_TOOLS/aapt2" link \
  -o "$OUT_DIR/unsigned.apk" \
  -I "$PLATFORM_JAR" \
  --manifest "$APP_DIR/AndroidManifest.xml" \
  -A "$APP_DIR/assets" \
  --java "$GEN_DIR" \
  --min-sdk-version 26 \
  --target-sdk-version 35 \
  --version-code 6 \
  --version-name "2.7.0" \
  "$RES_ZIP"

echo "[3/6] Compiling Java 11 sources..."
mapfile -t JAVA_FILES < <(find "$APP_DIR/java" "$GEN_DIR" -name "*.java")
javac -source 11 -target 11 -encoding UTF-8 \
  -classpath "$PLATFORM_JAR" \
  -d "$OBJ_DIR" \
  "${JAVA_FILES[@]}"

echo "[4/6] Translating bytecode to Dalvik Executable (classes.dex) with d8..."
mapfile -t CLASS_FILES < <(find "$OBJ_DIR" -name "*.class")
"$BUILD_TOOLS/d8" \
  --lib "$PLATFORM_JAR" \
  --min-api 26 \
  --output "$DEX_DIR" \
  "${CLASS_FILES[@]}"

echo "[5/6] Packaging classes.dex into APK & zipaligning..."
python3 - "$OUT_DIR/unsigned.apk" "$DEX_DIR/classes.dex" <<'PY'
import sys, zipfile
apk_path, dex_path = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(apk_path, "a", compression=zipfile.ZIP_DEFLATED) as zf:
    zf.write(dex_path, "classes.dex")
PY

"$BUILD_TOOLS/zipalign" -f -p 4 "$OUT_DIR/unsigned.apk" "$OUT_DIR/aligned.apk"

echo "[6/6] Signing & verifying APK..."
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -v \
    -keystore "$KEYSTORE" \
    -alias kashif_shield \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass kashif2026 -keypass kashif2026 \
    -dname "CN=Kashif Shield, OU=Mobile Security, O=Kashif, L=Cairo, C=EG" >/dev/null 2>&1
fi

FINAL_APK="$OUT_DIR/apk/kashif-shield-v2.7.0.apk"
"$BUILD_TOOLS/apksigner" sign \
  --ks "$KEYSTORE" \
  --ks-key-alias kashif_shield \
  --ks-pass pass:kashif2026 \
  --key-pass pass:kashif2026 \
  --out "$FINAL_APK" \
  "$OUT_DIR/aligned.apk"

"$BUILD_TOOLS/apksigner" verify --verbose "$FINAL_APK"
SHA256="$(sha256sum "$FINAL_APK" | awk '{print $1}')"
echo "=================================================="
echo "✅ SUCCESS! Signed installable APK built:"
echo "   Path:   $FINAL_APK"
echo "   Size:   $(du -h "$FINAL_APK" | awk '{print $1}')"
echo "   SHA256: $SHA256"
echo "=================================================="

# Publish directly into Cloudflare Pages Storefront releases directory!
mkdir -p "$SCRIPT_DIR/../storefront/public/releases"
cp "$FINAL_APK" "$SCRIPT_DIR/../storefront/public/releases/kashif-shield-v2.7.0.apk"
cp "$FINAL_APK" "$SCRIPT_DIR/../storefront/public/releases/kashif-shield-latest.apk"
echo "✅ Published v2.7.0 APK into storefront/public/releases/"
