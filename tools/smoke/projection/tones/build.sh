#!/usr/bin/env bash
# Run inside project_step.py with the emulator test that consumes the APKs.

build_projection_apk() (
    set -euo pipefail
    local name=$1 manifest=$2 source=$3
    local sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}
    local tools=$sdk/build-tools/37.0.0 platform=$sdk/platforms/android-37.1/android.jar
    local scratch out work
    scratch=$(realpath "${TMPDIR:?Use project_step.py}")
    out="$scratch/projection"
    work=$(mktemp -d "$scratch/projection-apk.XXXXXXXX")
    trap 'rm -rf -- "$work"' EXIT
    export JAVA_HOME=${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk}
    export PATH="$JAVA_HOME/bin:$PATH"
    mkdir -p "$out" "$work"/{classes,dex,generated}
    "$tools/aapt2" link -I "$platform" --manifest "$manifest" --java "$work/generated" \
        --min-sdk-version 37 --target-sdk-version 37 --version-code 1 --version-name 1 \
        -o "$work/raw.apk"
    local sources=()
    mapfile -d '' -t sources < <(find "$source" "$work/generated" -name '*.java' -print0)
    javac -J-Djava.io.tmpdir="$work" --release 17 -cp "$platform" -d "$work/classes" "${sources[@]}"
    jar --create --file "$work/classes.jar" -C "$work/classes" .
    # Build Tools 37.0.0's D8 supports bytecode up to API 36. The manifest requires API 37.
    "$tools/d8" -JDjava.io.tmpdir="$work" --lib "$platform" --min-api 36 \
        --output "$work/dex" "$work/classes.jar"
    jar --update --file "$work/raw.apk" --no-compress -C "$work/dex" classes.dex
    "$tools/zipalign" -f 4 "$work/raw.apk" "$work/aligned.apk"
    # Every temporary APK has its own disposable signer and a separate UID.
    export FIXTURE_PASSWORD
    FIXTURE_PASSWORD=$(openssl rand -hex 16)
    keytool -genkeypair -keystore "$work/test.p12" -alias fixture -dname 'CN=Emulator fixture' \
        -keyalg RSA -keysize 2048 -validity 2 -storepass:env FIXTURE_PASSWORD
    "$tools/apksigner" sign --ks "$work/test.p12" --ks-pass env:FIXTURE_PASSWORD \
        --v4-signing-enabled false --out "$out/$name.apk" "$work/aligned.apk"
    "$tools/apksigner" verify "$out/$name.apk"
)

build_projection_tones() (
    set -euo pipefail
    [[ ${TMPDIR:-} == /var/tmp/project-step.* ]] || { echo 'Use project_step.py.' >&2; exit 1; }
    local dir work name capture file
    dir=$(dirname "${BASH_SOURCE[0]}")
    work=$(mktemp -d "$TMPDIR/projection-tones.XXXXXXXX")
    trap 'rm -rf -- "$work"' EXIT
    mkdir "$work/src"
    for name in a b c d; do
        capture=true
        if [[ $name == d ]]; then capture=false; fi
        sed -e "s/fixture[.]tone/fixture.$name/" -e "s/label=\"Tone\"/label=\"Tone ${name^^}\"/" \
            -e "s/allowAudioPlaybackCapture=\"true\"/allowAudioPlaybackCapture=\"$capture\"/" \
            "$dir/AndroidManifest.xml" > "$work/AndroidManifest.xml"
        for file in "$dir"/src/*.java; do
            sed -e "s/fixture[.]tone/fixture.$name/" -e "s/TONE = Tone[.]A;/TONE = Tone.${name^^};/" \
                "$file" > "$work/src/${file##*/}"
        done
        build_projection_apk "$name" "$work/AndroidManifest.xml" "$work/src"
    done
)

build_projection_tones
