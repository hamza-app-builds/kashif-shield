#!/usr/bin/env bash
set -euo pipefail

# Kashif Shield v2.8.0 — Hardened APK Build & Signing Pipeline
# SECURITY POLICY:
#  - ZERO hardcoded passwords or secrets in this script!
#  - Production release builds (KASHIF_RELEASE_MODE=1) REQUIRE external signing credentials
#    via environment variables / GitHub Secrets:
#      KASHIF_KEYSTORE_PATH, KASHIF_KEYSTORE_PASS, KASHIF_KEY_ALIAS, KASHIF_KEY_PASS
#  - Local dev builds without production secrets use a randomly generated, chmod-600
#    local secret file (.local-signing.env, excluded by .gitignore) — never hardcoded!

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SDK="${ANDROID_HOME:-/opt/android-sdk}"
BUILD_TOOLS="$SDK/build-tools/35.0.0"
PLATFORM_JAR="$SDK/platforms/android-35/android.jar"

VERSION_CODE="7"
VERSION_NAME="2.8.0"

APP_DIR="$SCRIPT_DIR/app/src/main"
OUT_DIR="$SCRIPT_DIR/build_out"
GEN_DIR="$OUT_DIR/gen"
OBJ_DIR="$OUT_DIR/obj"
RES_ZIP="$OUT_DIR/res.zip"
DEX_DIR="$OUT_DIR/dex"

RELEASE_MODE="${KASHIF_RELEASE_MODE:-0}"
KEYSTORE_PATH="${KASHIF_KEYSTORE_PATH:-}"
KEYSTORE_PASS="${KASHIF_KEYSTORE_PASS:-}"
KEY_ALIAS="${KASHIF_KEY_ALIAS:-}"
KEY_PASS="${KASHIF_KEY_PASS:-}"

if [ "$RELEASE_MODE" = "1" ]; then
  if [ -z "$KEYSTORE_PATH" ] || [ -z "$KEYSTORE_PASS" ] || [ -z "$KEY_ALIAS" ] || [ -z "$KEY_PASS" ]; then
    echo "ERROR: Production signing requires KASHIF_KEYSTORE_PATH, KASHIF_KEYSTORE_PASS, KASHIF_KEY_ALIAS, and KASHIF_KEY_PASS." >&2
    exit 1
  fi
  if [ ! -f "$KEYSTORE_PATH" ]; then
    echo "ERROR: Configured KASHIF_KEYSTORE_PATH does not exist: $KEYSTORE_PATH" >&2
    exit 1
  fi
else
  # Local developer signing (non-production): load or generate random high-entropy secret file
  LOCAL_ENV="$SCRIPT_DIR/.local-signing.env"
  if [ -z "$KEYSTORE_PATH" ]; then
    if [ -f "$LOCAL_ENV" ]; then
      # shellcheck disable=SC1090
      source "$LOCAL_ENV"
    else
      GEN_PASS="$(python3 -c 'import secrets; print(secrets.token_urlsafe(24))')"
      KEYSTORE_PATH="$SCRIPT_DIR/kashif-local-dev.keystore"
      KEY_ALIAS="kashif_shield_dev"
      KEYSTORE_PASS="$GEN_PASS"
      KEY_PASS="$GEN_PASS"
      umask 077
      cat > "$LOCAL_ENV" <<EOF
KEYSTORE_PATH="$KEYSTORE_PATH"
KEY_ALIAS="$KEY_ALIAS"
KEYSTORE_PASS="$KEYSTORE_PASS"
KEY_PASS="$KEY_PASS"
EOF
      chmod 600 "$LOCAL_ENV"
      keytool -genkeypair -v \
        -keystore "$KEYSTORE_PATH" \
        -alias "$KEY_ALIAS" \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -storepass "$KEYSTORE_PASS" -keypass "$KEY_PASS" \
        -dname "CN=Kashif Shield Local Dev, OU=Security, O=Kashif, L=Cairo, C=EG" >/dev/null 2>&1
      echo "⚠️  Generated local-only dev keystore with random 192-bit password in .local-signing.env (gitignored)."
      echo "   For production releases, set KASHIF_RELEASE_MODE=1 with permanent GitHub Secrets keystore."
    fi
  fi
fi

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
  --version-code "$VERSION_CODE" \
  --version-name "$VERSION_NAME" \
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
FINAL_APK="$OUT_DIR/apk/kashif-shield-v${VERSION_NAME}.apk"
export KASHIF_KS_PASS_ENV="$KEYSTORE_PASS"
export KASHIF_KEY_PASS_ENV="$KEY_PASS"

"$BUILD_TOOLS/apksigner" sign \
  --ks "$KEYSTORE_PATH" \
  --ks-key-alias "$KEY_ALIAS" \
  --ks-pass env:KASHIF_KS_PASS_ENV \
  --key-pass env:KASHIF_KEY_PASS_ENV \
  --out "$FINAL_APK" \
  "$OUT_DIR/aligned.apk"

unset KASHIF_KS_PASS_ENV KASHIF_KEY_PASS_ENV

"$BUILD_TOOLS/apksigner" verify --verbose --print-certs "$FINAL_APK"
SHA256="$(sha256sum "$FINAL_APK" | awk '{print $1}')"
echo "=================================================="
echo "✅ SUCCESS! Signed installable APK built:"
echo "   Version: v${VERSION_NAME} (code ${VERSION_CODE})"
echo "   Mode:    $([ "$RELEASE_MODE" = "1" ] && echo "PRODUCTION RELEASE" || echo "LOCAL DEV")"
echo "   Path:    $FINAL_APK"
echo "   Size:    $(du -h "$FINAL_APK" | awk '{print $1}')"
echo "   SHA256:  $SHA256"
echo "=================================================="

mkdir -p "$SCRIPT_DIR/../storefront/public/releases"
cp "$FINAL_APK" "$SCRIPT_DIR/../storefront/public/releases/kashif-shield-v${VERSION_NAME}.apk"
cp "$FINAL_APK" "$SCRIPT_DIR/../storefront/public/releases/kashif-shield-latest.apk"
echo "✅ Published v${VERSION_NAME} APK into storefront/public/releases/"
