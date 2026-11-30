#!/bin/bash

set -ex

PROJECT_DIR="$(cd "$(dirname "$0")/../../.." && pwd -P)"
SETTINGS_GRADLE="$PROJECT_DIR/settings.gradle"

config_value() {
    sed -n "s/^ *$1: \"\{0,1\}\([^\",]*\)\"\{0,1\},\{0,1\}\$/\1/p" "$SETTINGS_GRADLE"
}

BUILD_TOOLS_VERSION="$(config_value buildToolsVersion)"
COMPILE_SDK_VERSION="$(config_value compileSdkMajorVersion).$(config_value compileSdkMinorVersion)"
: "${BUILD_TOOLS_VERSION:?failed to parse buildToolsVersion from settings.gradle}"
[[ "$COMPILE_SDK_VERSION" =~ ^[0-9]+\.[0-9]+$ ]] || { echo "failed to parse compileSdk from settings.gradle: $COMPILE_SDK_VERSION" >&2; exit 1; }

export ANDROID_SDK_ROOT=$MOZ_FETCHES_DIR

JAVA25PATH="/usr/lib/jvm/java-25-openjdk-amd64/bin/:$PATH"

PATH=$JAVA25PATH "${ANDROID_SDK_ROOT}/cmdline-tools/bin/android" --no-metrics --sdk "${ANDROID_SDK_ROOT}" \
    sdk install "platforms;android-${COMPILE_SDK_VERSION}" "build-tools;${BUILD_TOOLS_VERSION}"

# It's nice to have the build logs include the state of the world upon completion.
PATH=$JAVA25PATH "${ANDROID_SDK_ROOT}/cmdline-tools/bin/android" --no-metrics --sdk "${ANDROID_SDK_ROOT}" sdk list

tar cf - -C "$ANDROID_SDK_ROOT" . --transform 's,^\./,android-sdk-linux/,' | xz > "$UPLOAD_DIR/android-sdk-linux.tar.xz"
