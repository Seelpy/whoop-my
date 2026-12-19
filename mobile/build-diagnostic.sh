#!/usr/bin/env bash
set -euo pipefail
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
work="$(mktemp -d "$PWD/build/diagnostic.XXXXXX")"
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/dex" "$work/classes"
javac -encoding UTF-8 -source 8 -target 8 -Xlint:-options -d "$work/classes" lab/Signals.java
jar cf "$work/signals.jar" -C "$work/classes" .

"${compiler[@]}" -classpath "$work/signals.jar:$stdlib" -d "$work/test.jar" diagnostic/src/Measurements.kt diagnostic/src/SleepPreview.kt diagnostic/test/MeasurementsTest.kt diagnostic/test/SleepPreviewTest.kt
java -cp "$work/signals.jar:$work/test.jar:$stdlib" local.wearable.tracker.diagnostic.MeasurementsTestKt
java -cp "$work/signals.jar:$work/test.jar:$stdlib" local.wearable.tracker.diagnostic.SleepPreviewTestKt

"${compiler[@]}" -classpath "$work/signals.jar:$platform:$stdlib:$annotations" -d "$work/app.jar" diagnostic/src/*.kt
"$tools/d8" --min-api 31 --lib "$platform" --output "$work/dex" "$work/signals.jar" "$work/app.jar" "$stdlib" "$annotations"
"$tools/aapt2" link -I "$platform" --manifest diagnostic/AndroidManifest.xml --min-sdk-version 31 --target-sdk-version 35 \
    --version-code 1 --version-name 0.1.0 -o "$work/base.apk"
(cd "$work/dex" && zip -q "$work/base.apk" classes*.dex)
"$tools/zipalign" -f 4 "$work/base.apk" "$work/aligned.apk"

key="$PWD/build/diagnostic.keystore"
if [[ ! -f "$key" ]]; then
    keytool -genkeypair -keystore "$key" -storepass android -keypass android -alias androiddebugkey \
        -dname 'CN=Ritm Diagnostic' -keyalg RSA -keysize 2048 -validity 3650
fi
"$tools/apksigner" sign --ks "$key" --ks-pass pass:android --out "$work/RITM-diagnostic-v0.1.0.apk" "$work/aligned.apk"
apk="$work/RITM-diagnostic-v0.1.0.apk"
"$tools/apksigner" verify --verbose "$apk"
"$tools/zipalign" -c 4 "$apk"
permission_list="$("$tools/aapt" dump permissions "$apk")"
printf '%s\n' "$permission_list"
if [[ "$permission_list" == *android.permission.INTERNET* ]]; then
    printf 'The diagnostic APK unexpectedly requests internet access.\n' >&2
    exit 1
fi
mv "$apk" "$PWD/build/"
shasum -a 256 "$PWD/build/RITM-diagnostic-v0.1.0.apk"
