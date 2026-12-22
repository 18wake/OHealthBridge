#!/usr/bin/env bash
# OHealthBridge 免 Gradle 构建脚本 (Windows Git-Bash + JDK17)
# 现代 libxposed API 模块: META-INF/xposed/{java_init.list,module.prop,scope.list}
set -e

ROOT="$(cd "$(dirname "$0")" && pwd)"
SDK="$(cygpath -u "${ANDROID_HOME:-$ROOT/../analysis/tools/android-sdk}")"
BT="$SDK/build-tools/36.0.0"
AJAR="$SDK/platforms/android-34/android.jar"
BUILD="$ROOT/build"
OUT_APK="$ROOT/OHealthBridge-v2.100.75.apk"
KOTLIN_LIB="${KOTLIN_LIB:-}"
if [ -z "$KOTLIN_LIB" ]; then
    PROFILE_DIR="$(cygpath -u "$USERPROFILE" 2>/dev/null || echo "$USERPROFILE")"
    KOTLIN_LIB="$(find "$PROFILE_DIR/.gradle/wrapper/dists" -name 'kotlin-compiler-embeddable-1.9.23.jar' -print -quit | xargs -r dirname)"
fi
STDLIB="$KOTLIN_LIB/kotlin-stdlib-1.9.23.jar"
[ -f "$STDLIB" ] || { echo "Set KOTLIN_LIB to the Gradle 8.9 lib directory (Kotlin 1.9.23)." >&2; exit 1; }

JAVAC="${JAVAC:-javac}"
AAPT="$BT/aapt.exe"
ZIPALIGN="$BT/zipalign.exe"
D8() { java -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 "$@"; }
APKSIGNER() { java -cp "$BT/lib/apksigner.jar" com.android.apksigner.ApkSignerTool "$@"; }

# Windows javac/d8 读不了 /c/... 风格路径, 统一转 C:/...
to_win() { cygpath -m "$1" 2>/dev/null || echo "$1"; }

# Signing identity must match the official Release. No key generation or fallback.
# Local configuration (never commit credentials):
# OHEALTH_RELEASE_APK / OHEALTH_RELEASE_CERT_SHA256 (trusted Release reference)
# OHEALTH_KEYSTORE / OHEALTH_KEY_ALIAS / OHEALTH_KS_PASS / OHEALTH_KEY_PASS
fail() { echo "ERROR: $*" >&2; exit 1; }
normalize_digest() { printf '%s' "$1" | tr -d '[:space:]:' | tr '[:upper:]' '[:lower:]'; }
apk_cert_digest() {
    local report digest
    report="$(APKSIGNER verify --print-certs "$(to_win "$1")")" || return 1
    digest="$(printf '%s\n' "$report" | awk '/^Signer #[0-9]+ certificate SHA-256 digest:/ {n++; print $NF} END {if(n != 1) exit 1}')" || return 1
    digest="$(normalize_digest "$digest")"
    [[ "$digest" =~ ^[0-9a-f]{64}$ ]] || return 1
    printf '%s\n' "$digest"
}
resolve_release_digest() {
    local reference="${OHEALTH_RELEASE_APK:-}" pinned="${OHEALTH_RELEASE_CERT_SHA256:-}"
    local urls digest badging tmp=""
    if [ -n "$pinned" ]; then
        pinned="$(normalize_digest "$pinned")"
        [[ "$pinned" =~ ^[0-9a-f]{64}$ ]] || fail "Invalid trusted Release certificate fingerprint."
    fi
    if [ -z "$reference" ] && [ -z "$pinned" ]; then
        echo "== signing: resolve latest official GitHub Release ==" >&2
        command -v powershell.exe >/dev/null || fail "Provide a trusted OHEALTH_RELEASE_APK or OHEALTH_RELEASE_CERT_SHA256."
        urls="$(powershell.exe -NoProfile -NonInteractive -Command '$ErrorActionPreference="Stop"; $r=Invoke-RestMethod -Uri "https://api.github.com/repos/18wake/OHealthBridge/releases/latest"; $r.assets | Where-Object { $_.name -like "*.apk" } | ForEach-Object { $_.browser_download_url }' | tr -d '\r')" || fail "Cannot query official Release; ask the maintainer for a trusted reference APK or fingerprint."
        [ -n "$urls" ] && [[ "$urls" != *$'\n'* ]] || fail "Expected one official Release APK."
        tmp="$(mktemp -d)" || fail "Cannot prepare Release verification."
        reference="$tmp/reference.apk"
        curl -fsSL "$urls" -o "$reference" || fail "Cannot download official Release APK."
    fi
    if [ -n "$reference" ]; then
        reference="$(cygpath -u "$reference")" || fail "Invalid reference path."
        badging="$("$AAPT" dump badging "$reference")" || fail "Invalid reference APK."
        [[ "$badging" == "package: name='dev.ohealth.bridge' "* ]] || fail "Unexpected reference package."
        digest="$(apk_cert_digest "$reference")" || fail "Release verification failed."
        if [ -n "$tmp" ]; then rm -f "$tmp/reference.apk"; rmdir "$tmp"; fi
        [ -z "$pinned" ] || [ "$digest" = "$pinned" ] || fail "Release certificate does not match pin."
        pinned="$digest"
    fi
    [ -n "$pinned" ] || fail "No trusted Release certificate."
    printf '%s\n' "$pinned"
}
resolve_signing_key() {
    local report digest
    [ -n "${OHEALTH_KEYSTORE:-}" ] || fail "Set OHEALTH_KEYSTORE to an existing authorized key."
    KS="$(cygpath -u "$OHEALTH_KEYSTORE")"
    KS_ALIAS="${OHEALTH_KEY_ALIAS:-}"
    [ -f "$KS" ] && [ -n "${OHEALTH_KS_PASS:-}" ] || fail "Signing key or local credentials unavailable."
    export OHB_STORE_PASS="$OHEALTH_KS_PASS" OHB_KEY_PASS="${OHEALTH_KEY_PASS:-$OHEALTH_KS_PASS}"
    unset OHEALTH_KS_PASS OHEALTH_KEY_PASS
    if [ -z "$KS_ALIAS" ]; then
        report="$(keytool -J-Duser.language=en -list -v -keystore "$(to_win "$KS")" \
            -storepass:env OHB_STORE_PASS)" || fail "Cannot open signing key."
        KS_ALIAS="$(printf '%s\n' "$report" | tr -d '\r' | awk '
            /^Alias name: / { alias = substr($0, 13) }
            /^Entry type: PrivateKeyEntry$/ { print alias }')"
        [ -n "$KS_ALIAS" ] && [[ "$KS_ALIAS" != *$'\n'* ]] || fail "Set OHEALTH_KEY_ALIAS to select one private key."
    fi
    report="$(keytool -J-Duser.language=en -list -v -keystore "$(to_win "$KS")" \
        -alias "$KS_ALIAS" -storepass:env OHB_STORE_PASS)" || fail "Cannot open signing key."
    [[ "$report" == *"Entry type: PrivateKeyEntry"* ]] || fail "Alias is not a private key."
    digest="$(printf '%s\n' "$report" | awk '/SHA256:/{print $NF; exit}')"
    digest="$(normalize_digest "$digest")"
    [ "$digest" = "$RELEASE_CERT" ] || fail "Signing key does not match the official Release."
}

[ -f "$AJAR" ]   || { echo "missing android.jar: $AJAR"; exit 1; }
[ -f "$AAPT" ]   || { echo "missing aapt: $AAPT"; exit 1; }
[ -f "$BT/lib/d8.jar" ] || { echo "missing d8.jar"; exit 1; }

sign_and_verify() {
    echo "== 8. sign and verify =="
    SIGNED_APK="$BUILD/unsigned/signed.apk"
    if ! APKSIGNER sign --ks "$(to_win "$KS")" --ks-pass env:OHB_STORE_PASS --key-pass env:OHB_KEY_PASS --ks-key-alias "$KS_ALIAS" \
        --out "$(to_win "$SIGNED_APK")" "$(to_win "$BUILD/unsigned/aligned.apk")"; then
        unset OHB_STORE_PASS OHB_KEY_PASS
        fail "Signing failed; ask the authorized maintainer to verify local credentials."
    fi
    unset OHB_STORE_PASS OHB_KEY_PASS
    ACTUAL_CERT="$(apk_cert_digest "$SIGNED_APK")" || fail "Final APK signature verification failed."
    [ "$ACTUAL_CERT" = "$RELEASE_CERT" ] || fail "Final APK certificate differs from official Release."
    badging="$("$AAPT" dump badging "$SIGNED_APK")" || fail "Cannot read APK metadata."
    version="$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' "$ROOT/AndroidManifest.xml")"
    code="$(sed -n 's/.*android:versionCode="\([0-9]*\)".*/\1/p' "$ROOT/AndroidManifest.xml")"
    [ -n "$version" ] && [ -n "$code" ] && [ "$OUT_APK" = "$ROOT/OHealthBridge-v$version.apk" ] \
        || fail "Missing version or APK filename does not match Manifest."
    [[ "$badging" == "package: name='dev.ohealth.bridge' versionCode='$code' versionName='$version'"* ]] \
        || fail "Unexpected APK package or version."
    echo "Verified dev.ohealth.bridge $version ($code)"
    mv -f "$SIGNED_APK" "$OUT_APK"
    echo "== done: $OUT_APK =="
    echo "Signing certificate SHA-256: $ACTUAL_CERT"
    sha256sum "$OUT_APK"
    ls -la "$OUT_APK"
}

# CI runs compilation without signing credentials. Local builds still do both.
case "${1:-}" in
    --compile-only) ;;
    ""|--sign-only)
        set +x
        RELEASE_CERT="$(resolve_release_digest)" || exit 1
        resolve_signing_key
        echo "== signing: matching local certificate found (SHA-256: $RELEASE_CERT) =="
        if [ "${1:-}" = --sign-only ]; then
            [ -f "$BUILD/unsigned/aligned.apk" ] || fail "Missing aligned APK."
            sign_and_verify
            exit 0
        fi
        ;;
    *) fail "Usage: bash build.sh [--compile-only|--sign-only]" ;;
esac

rm -rf "$BUILD"
mkdir -p "$BUILD/obj" "$BUILD/apistub" "$BUILD/dex" "$BUILD/unsigned" "$BUILD/meta/META-INF/xposed" "$BUILD/aidl"

DEPS="$BUILD/music-deps"
mkdir -p "$DEPS"
curl -fsSL 'https://repo.maven.apache.org/maven2/org/luckypray/dexkit/2.3.1/dexkit-2.3.1.aar' -o "$DEPS/dexkit.aar"
curl -fsSL 'https://repo.maven.apache.org/maven2/com/google/flatbuffers/flatbuffers-java/23.5.26/flatbuffers-java-23.5.26.jar' -o "$DEPS/flatbuffers.jar"
echo "da4448017a2a66dd299da2a300db05987e253aa6e865ad7a7879a7a48906b373  $DEPS/dexkit.aar" | sha256sum -c -
echo "8d10cac2ea9878896077ba437d76fdb1b9a07f55a863c560bb8a024b04103f8b  $DEPS/flatbuffers.jar" | sha256sum -c -
(cd "$DEPS" && jar xf dexkit.aar)
DEXKIT="$DEPS/classes.jar"
FLATBUFFERS="$DEPS/flatbuffers.jar"
LIBXPOSED_VERSION=102.0.0
LIBXPOSED_REPO=https://repo.maven.apache.org/maven2/io/github/libxposed
curl -fsSL "$LIBXPOSED_REPO/service/$LIBXPOSED_VERSION/service-$LIBXPOSED_VERSION.aar" -o "$DEPS/service.aar"
curl -fsSL "$LIBXPOSED_REPO/interface/$LIBXPOSED_VERSION/interface-$LIBXPOSED_VERSION.aar" -o "$DEPS/interface.aar"
echo "a665e4af4638924047f5d5cb610553e15bc2c0ea2ce64a27afb6dee257ff014c  $DEPS/service.aar" | sha256sum -c -
echo "4e0b76d6050be1d3dc0d35525180ad7d9b60a47fd8d8fe1d18c2bdc840be9ddb  $DEPS/interface.aar" | sha256sum -c -
mkdir -p "$DEPS/service" "$DEPS/interface"
(cd "$DEPS/service" && jar xf ../service.aar classes.jar)
(cd "$DEPS/interface" && jar xf ../interface.aar classes.jar)
SERVICE="$(to_win "$DEPS/service/classes.jar")"
SERVICE_INTERFACE="$(to_win "$DEPS/interface/classes.jar")"

echo "== 1. compile libxposed API stub (compile-only, never dexed) =="
find "$ROOT/apistub" -name '*.java' | while read -r f; do to_win "$f"; done > "$BUILD/api_sources.txt"
"$JAVAC" -encoding UTF-8 -source 8 -target 8 -bootclasspath "$(to_win "$AJAR")" \
    -d "$(to_win "$BUILD/apistub")" @"$(to_win "$BUILD/api_sources.txt")"

echo "== 2. generate and compile camera Binder interfaces =="
find "$ROOT/camera/aidl" -name '*.aidl' | while read -r f; do
    MSYS2_ARG_CONV_EXCL='*' "$BT/aidl.exe" "-p$(cygpath -w "$SDK/platforms/android-34/framework.aidl")" \
        "-I$(cygpath -w "$ROOT/camera/aidl")" "-o$(cygpath -w "$BUILD/aidl")" "$(cygpath -w "$f")"
done
find "$BUILD/aidl" -name '*.java' | while read -r f; do to_win "$f"; done > "$BUILD/aidl_sources.txt"
"$JAVAC" -encoding UTF-8 -source 8 -target 8 -bootclasspath "$(to_win "$AJAR")" -d "$(to_win "$BUILD/obj")" @"$(to_win "$BUILD/aidl_sources.txt")"

echo "== 3. compile camera bridge Kotlin =="
find "$ROOT/camera/src" -name '*.kt' | while read -r f; do to_win "$f"; done > "$BUILD/kotlin_sources.txt"
java -cp "$(to_win "$KOTLIN_LIB")/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 11 \
    -classpath "$(to_win "$AJAR");$(to_win "$BUILD/apistub");$(to_win "$BUILD/obj");$(to_win "$STDLIB");$(to_win "$DEXKIT");$(to_win "$FLATBUFFERS")" \
    -d "$(to_win "$BUILD/obj")" @"$(to_win "$BUILD/kotlin_sources.txt")"

echo "== 4. compile module sources (Java 8, bootclasspath=android.jar) =="
find "$ROOT/src" -name '*.java' | while read -r f; do to_win "$f"; done > "$BUILD/module_sources.txt"
"$JAVAC" -encoding UTF-8 -source 8 -target 8 \
    -bootclasspath "$(to_win "$AJAR")" \
    -classpath "$(to_win "$BUILD/apistub");$(to_win "$BUILD/obj");$(to_win "$STDLIB");$(to_win "$DEXKIT");$(to_win "$FLATBUFFERS");$SERVICE;$SERVICE_INTERFACE" \
    -d "$(to_win "$BUILD/obj")" \
    -nowarn @"$(to_win "$BUILD/module_sources.txt")"

echo "== 3. dex (module classes only, API stubs excluded) ="
(cd "$BUILD/obj" && find . -name '*.class' | while read -r f; do to_win "$PWD/$f"; done) > "$BUILD/dex_inputs.txt"
D8 --release --min-api 26 --lib "$AJAR" --classpath "$(to_win "$BUILD/apistub")" --output "$BUILD/dex" @"$(to_win "$BUILD/dex_inputs.txt")" "$(to_win "$STDLIB")" "$(to_win "$DEXKIT")" "$(to_win "$FLATBUFFERS")" "$SERVICE" "$SERVICE_INTERFACE"

echo "== 4. package resources/manifest =="
"$AAPT" package -f \
    -M "$ROOT/AndroidManifest.xml" \
    -A "$ROOT/assets" \
    -S "$ROOT/res" \
    -I "$AJAR" \
    -F "$BUILD/unsigned/base.apk"

echo "== 5. add classes.dex =="
(cd "$BUILD/dex" && "$AAPT" add "$BUILD/unsigned/base.apk" classes.dex)

echo "== 6. add META-INF/xposed files =="
cp "$ROOT/META-INF/xposed/java_init.list" "$ROOT/META-INF/xposed/module.prop" "$ROOT/META-INF/xposed/scope.list" \
   "$BUILD/meta/META-INF/xposed/"
cp "$ROOT/META-INF/OHealthFluidUnlock-LICENSE.txt" "$ROOT/META-INF/DexKit-LICENSE.txt" "$ROOT/META-INF/FlatBuffers-LICENSE.txt" "$ROOT/META-INF/libxposed-service-LICENSE.txt" "$BUILD/meta/META-INF/"
(cd "$BUILD/meta" && "$AAPT" add "$(to_win "$BUILD/unsigned/base.apk")" \
    META-INF/xposed/java_init.list META-INF/xposed/module.prop META-INF/xposed/scope.list META-INF/OHealthFluidUnlock-LICENSE.txt META-INF/DexKit-LICENSE.txt META-INF/FlatBuffers-LICENSE.txt META-INF/libxposed-service-LICENSE.txt)

for abi in arm64-v8a armeabi-v7a x86 x86_64; do
    mkdir -p "$BUILD/native/lib/$abi"
    cp "$DEPS/jni/$abi/libdexkit.so" "$BUILD/native/lib/$abi/"
    (cd "$BUILD/native" && "$AAPT" add "$(to_win "$BUILD/unsigned/base.apk")" "lib/$abi/libdexkit.so")
done

echo "== 7. zipalign =="
"$ZIPALIGN" -f 4 "$BUILD/unsigned/base.apk" "$BUILD/unsigned/aligned.apk"

if [ "${1:-}" != --compile-only ]; then
    sign_and_verify
fi
