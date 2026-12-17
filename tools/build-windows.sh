#!/usr/bin/env bash
# Linux, JDK 21+, NSIS with amd64-unicode stubs, curl and unzip.
set -euo pipefail
cd "$(dirname "$0")/.."
base="$PWD/build/windows"
mkdir -p "$base" dist
archive="$base/java.zip"
checksum=e15ee1e54a5a3b38027a09cedfa87bc3348d7dd3ce50866dd3d9671d7fffc6c1
url='https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.13.1%2B2/OpenJDK21U-jre_x64_windows_hotspot_21.0.13.1_2.zip'
if ! echo "$checksum  $archive" | sha256sum --check --status; then
    curl -fL --retry 2 "$url" -o "$archive"
    echo "$checksum  $archive" | sha256sum --check
fi
stage=$(mktemp -d "$base/stage.XXXXXXXX")
trap 'rm -rf "$stage"' EXIT
unzip -q "$archive" -d "$stage"
jre="$stage/jdk-21.0.13.1+2-jre"
test -f "$jre/bin/keytool.exe"
ln -s "$PWD/modules" "$stage/modules"
(cd "$stage" && java "$OLDPWD/tools/Build.java")
jar="$stage/dist/locallink.jar"
id=$( { cat "$jar" dist/LocalLink-QR.jar; echo "$checksum  java.zip"; } | sha256sum | cut -c1-16)
makensis -V2 "-DAPP_JAR=$jar" "-DJRE=$jre" "-DBUILD_ID=$id" tools/LocalLink.nsi
echo 'dist/LocalLink.exe'
