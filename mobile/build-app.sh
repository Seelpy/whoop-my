#!/usr/bin/env bash
set -euo pipefail
umask 077
cd "$(dirname "$0")"

sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
tools="$sdk/build-tools/35.0.0"
platform="$sdk/platforms/android-35/android.jar"
cache="${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1"

jar_from_cache() {
    local directory="$cache/$1/$2/$3" item
    for item in "$directory"/*/"$2-$3.jar"; do
        if [[ -f "$item" ]]; then printf '%s\n' "$item"; return; fi
    done
    printf 'Missing cached dependency: %s\n' "$directory" >&2
    return 1
}

kotlin="$(jar_from_cache org.jetbrains.kotlin kotlin-compiler-embeddable 2.1.20)"
compiler_stdlib="$(jar_from_cache org.jetbrains.kotlin kotlin-stdlib 2.1.20)"
stdlib="$(jar_from_cache org.jetbrains.kotlin kotlin-stdlib 2.0.20)"
script="$(jar_from_cache org.jetbrains.kotlin kotlin-script-runtime 2.1.20)"
reflect="$(jar_from_cache org.jetbrains.kotlin kotlin-reflect 2.1.0)"
daemon="$(jar_from_cache org.jetbrains.kotlin kotlin-daemon-embeddable 2.1.20)"
trove="$(jar_from_cache org.jetbrains.intellij.deps trove4j 1.0.20200330)"
coroutines="$(jar_from_cache org.jetbrains.kotlinx kotlinx-coroutines-core-jvm 1.8.0)"
annotations="$(jar_from_cache org.jetbrains annotations 13.0)"
compiler=(java -cp "$kotlin:$compiler_stdlib:$script:$reflect:$daemon:$trove:$coroutines:$annotations" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -language-version 2.0 -api-version 2.0 -jvm-target 1.8)

mkdir -p build
work="$(mktemp -d "$PWD/build/ritm.XXXXXX")"
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/dex" "$work/classes"
model=build/private/ModelData.java
if [[ -f "$model" && "${RITM_STANDARD:-0}" != 1 ]]; then
    echo 'Personal build. Keep the APK private.'
    mode=personal
else
    mode=standard
    model="$work/ModelData.java"
    echo 'package local.wearable.tracker; final class ModelData { static String bytes() { return ""; } }' > "$model"
fi
javac -encoding UTF-8 -source 8 -target 8 -Xlint:-options -d "$work/classes" lab/*.java "$model"
jar cf "$work/lab.jar" -C "$work/classes" .
javac -source 8 -target 8 -Xlint:-options -cp "$work/lab.jar" -d "$work/classes" labtest/SignalTest.java
java -cp "$work/lab.jar:$work/classes" local.wearable.tracker.SignalTest "$mode"

"${compiler[@]}" -classpath "$work/lab.jar:$stdlib" -d "$work/test.jar" diagnostic/src/Measurements.kt diagnostic/src/DeviceIdentity.kt diagnostic/test/MeasurementsTest.kt diagnostic/test/DeviceIdentityTest.kt
java -cp "$work/lab.jar:$work/test.jar:$stdlib" local.wearable.tracker.diagnostic.MeasurementsTestKt
java -cp "$work/lab.jar:$work/test.jar:$stdlib" local.wearable.tracker.diagnostic.DeviceIdentityTestKt

"${compiler[@]}" -classpath "$work/lab.jar:$stdlib" -d "$work/product-test.jar" app/src/{Morning,BackupEnvelope,Training,DayPlan,Entry,HeartRecorder,Life,Trends,BodyIndex,Estimates}.kt app/test/*.kt
java -cp "$work/lab.jar:$work/product-test.jar:$stdlib" local.wearable.tracker.ProductTestKt
java -cp "$work/lab.jar:$work/product-test.jar:$stdlib" local.wearable.tracker.DayPlanTestKt
java -cp "$work/lab.jar:$work/product-test.jar:$stdlib" local.wearable.tracker.LifeTestKt
java -cp "$work/lab.jar:$work/product-test.jar:$stdlib" local.wearable.tracker.BodyIndexTestKt

"${compiler[@]}" -classpath "$work/lab.jar:$platform:$stdlib:$annotations" -d "$work/app.jar" diagnostic/src/BleSession.kt diagnostic/src/DeviceIdentity.kt diagnostic/src/Measurements.kt app/src/*.kt
if [[ "${1:-}" == "--ux" || "${1:-}" == "--audit" ]]; then
    mkdir -p build/ux
    cp "$work/app.jar" "$work/lab.jar" build/ux/
    bash ux/run.sh "$1"
    exit 0
fi
"$tools/d8" --min-api 31 --lib "$platform" --output "$work/dex" "$work/lab.jar" "$work/app.jar" "$stdlib" "$annotations"
"$tools/aapt2" compile --dir app/res -o "$work/resources.zip"
"$tools/aapt2" link -I "$platform" --manifest app/AndroidManifest.xml --min-sdk-version 31 --target-sdk-version 35 \
    --version-code 321 --version-name 3.2.0 -o "$work/base.apk" "$work/resources.zip"
(cd "$work/dex" && zip -q "$work/base.apk" classes*.dex)
"$tools/zipalign" -f 4 "$work/base.apk" "$work/aligned.apk"

key="${RITM_KEYSTORE:-$PWD/build/ritm.keystore}"
password="$PWD/build/private/signing.pass"
if [[ -z "${RITM_STORE_PASS:-}" ]]; then
    if [[ ! -f "$key" && ! -f "$password" ]]; then
        mkdir -p "$PWD/build/private"
        openssl rand -hex 24 > "$password"
    fi
    [[ -s "$password" ]] || { echo "Provide RITM_STORE_PASS for existing keystore." >&2; exit 1; }
    RITM_STORE_PASS="$(cat "$password")"
fi
export RITM_STORE_PASS
if [[ ! -f "$key" ]]; then
    keytool -genkeypair -keystore "$key" -storepass:env RITM_STORE_PASS -keypass:env RITM_STORE_PASS -alias ritm \
        -dname 'CN=Ritm Local' -keyalg RSA -keysize 3072 -validity 10000
fi
"$tools/apksigner" sign --ks "$key" --ks-pass env:RITM_STORE_PASS --out "$work/RITM-v3.2.0.apk" "$work/aligned.apk"
unset RITM_STORE_PASS
apk="$work/RITM-v3.2.0.apk"
"$tools/apksigner" verify --verbose "$apk"
"$tools/zipalign" -c 4 "$apk"
permission_list="$("$tools/aapt" dump permissions "$apk")"
printf '%s\n' "$permission_list"
if [[ "$permission_list" == *android.permission.INTERNET* ]]; then
    printf 'The APK unexpectedly requests internet access.\n' >&2
    exit 1
fi
out="$PWD/build/RITM-v3.2.0.apk"
if [[ "$mode" == standard && -f build/private/ModelData.java ]]; then out="$PWD/build/RITM-v3.2.0-standard.apk"; fi
mv "$apk" "$out"
shasum -a 256 "$out"
