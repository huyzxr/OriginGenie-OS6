#!/usr/bin/env bash
# Clean reproducible build of OriginGenie-1.8 ported to OriginOS 6 (+ OriginOS 7 support).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
ORIG_APK="${1:-${ORIG_APK:-$ROOT/OriginGenie-1.8.apk}}"
if [ ! -f "$ORIG_APK" ]; then
  echo "Usage: $0 /path/to/OriginGenie-1.8.apk" >&2
  echo "Or place original OriginGenie-1.8.apk in $ROOT/" >&2
  exit 1
fi
SDK="${ANDROID_HOME:-/opt/antigem/android-sdk}"
BT="$SDK/build-tools/36.0.0"
ANDROID_JAR="$SDK/platforms/android-36/android.jar"
RES_JAR="$SDK/platforms/android-28/android.jar"

BUILD="$ROOT/build"
DIST="$ROOT/dist"
rm -rf "$BUILD"
mkdir -p "$BUILD/stubs" "$BUILD/classes" "$BUILD/dex" "$BUILD/apk" "$DIST"

echo "[1/6] Decoding original OriginGenie-1.8.apk..."
apktool d -q -f -o "$BUILD/apk" "$ORIG_APK"

echo "[2/6] Compiling Os6Contract.java..."
javac -Xlint:all,-options -source 17 -target 17 -cp "$ANDROID_JAR" -d "$BUILD/stubs" \
  $(find "$ROOT/stub" -name '*.java')
javac -Xlint:all,-options,-classfile -source 17 -target 17 -cp "$ANDROID_JAR:$BUILD/stubs" -d "$BUILD/classes" \
  $(find "$ROOT/src" -name '*.java')

echo "[3/6] Converting custom classes to smali via d8 + apktool..."
"$BT/d8" --release --min-api 34 --lib "$ANDROID_JAR" --classpath "$BUILD/stubs" \
  --output "$BUILD/dex" $(find "$BUILD/classes" -name '*.class')
python3 -c "import zipfile; z=zipfile.ZipFile('$BUILD/dex/os6.apk','w'); z.write('$BUILD/dex/classes.dex','classes.dex'); z.close()"
apktool d -q -r -f -o "$BUILD/os6_smali" "$BUILD/dex/os6.apk"
cp "$BUILD"/os6_smali/smali/io/github/genie/originos/Os6Contract*.smali \
   "$BUILD"/os6_smali/smali/io/github/genie/originos/Os5Contract*.smali \
   "$BUILD"/os6_smali/smali/io/github/genie/originos/GeniePerf*.smali \
   "$BUILD"/os6_smali/smali/io/github/genie/originos/ForceStopLauncher*.smali \
   "$BUILD"/os6_smali/smali/io/github/genie/originos/AppLocale*.smali \
   "$BUILD"/os6_smali/smali/io/github/genie/originos/AuthorGitHub*.smali \
   "$BUILD/apk/smali/io/github/genie/originos/"

echo "[4/6] Patching LauncherContract.smali & metadata..."
python3 "$ROOT/patch_smali.py" "$BUILD/apk"

echo "[5/6] Repackaging and aligning APK..."
# Debian aapt2 2.19 does not accept --no-compile-sdk-metadata or API 36 framework resource tables
cat > "$BUILD/aapt2_wrap" <<WRAP
#!/usr/bin/env bash
args=()
for x in "\$@"; do
  case "\$x" in
    --no-compile-sdk-metadata) ;;
    */apktool/framework/1.apk) args+=("$RES_JAR") ;;
    *) args+=("\$x") ;;
  esac
done
exec /usr/bin/aapt2 "\${args[@]}"
WRAP
chmod 755 "$BUILD/aapt2_wrap"

apktool b -q -f --aapt "$BUILD/aapt2_wrap" -o "$BUILD/unaligned.apk" "$BUILD/apk"
python3 "$ROOT/align_apk.py" "$BUILD/unaligned.apk" "$BUILD/aligned.apk"

echo "[6/6] Signing and verifying APK..."
KS="$ROOT/keystore/origingenie-os6.jks"
if [ ! -f "$KS" ]; then
  mkdir -p "$ROOT/keystore"
  keytool -genkeypair -keystore "$KS" -storepass android -keypass android \
    -alias origingenie -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=OriginGenie-OS6" >/dev/null 2>&1
fi

OUT_APK="$DIST/OriginGenie-1.8.2-OS5-6-7.apk"
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:android --v4-signing-enabled false \
  --out "$OUT_APK" "$BUILD/aligned.apk"
"$BT/apksigner" verify -v "$OUT_APK" | head -n 6
ls -lh "$OUT_APK"
