#!/usr/bin/env bash
# ==============================================================================
# PGE (Pygame Emulator) - python-for-android SDL2 Runtime Builder
# ==============================================================================
# Run this script on Linux, WSL2 (Ubuntu), or inside GitHub Actions CI.
# It builds the CPython + SDL2 + Pygame + NumPy + Pillow Android runtime via p4a
# and syncs the compiled native libraries, Python assets, and SDL2 Java bindings
# into android/p4a-runtime/ so Gradle can assemble the final hybrid Kotlin APK.
#
# Prerequisites:
#   - Python 3.10+, pip, git, zip, unzip, autoconf, automake, libtool, cmake, ninja
#   - Android SDK (ANDROIDSDK) & Android NDK r25b/r26b (ANDROIDNDK)
#   - Java 17 (JAVA_HOME)
#   - pip install python-for-android cython
# ==============================================================================

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
BOOTSTRAP_DIR="${SCRIPT_DIR}/pge_bootstrap"
RUNTIME_MODULE="${ROOT_DIR}/android/p4a-runtime"

DIST_NAME="${PGE_DIST_NAME:-pge_runtime}"
ANDROID_API="${ANDROIDAPI:-34}"
NDK_API="${NDKAPI:-24}"
ARCHS="${PGE_ARCHS:-arm64-v8a}"
# Pre-bundled C-extension packages alongside pygame + SDL2
REQUIREMENTS="${PGE_REQUIREMENTS:-python3,pygame,numpy,pillow,openssl,certifi}"

echo "=== PGE python-for-android Runtime Builder ==="
echo "Root Dir     : ${ROOT_DIR}"
echo "Bootstrap Dir: ${BOOTSTRAP_DIR}"
echo "Target Module: ${RUNTIME_MODULE}"
echo "Requirements : ${REQUIREMENTS}"
echo "Archs        : ${ARCHS}"
echo "Android API  : ${ANDROID_API} (min NDK API ${NDK_API})"

if ! command -v p4a >/dev/null 2>&1; then
  echo "ERROR: 'p4a' (python-for-android) is not installed."
  echo "Install it with: pip install python-for-android cython"
  exit 1
fi

ARCH_FLAGS=()
IFS=',' read -ra ARCH_LIST <<< "${ARCHS}"
for arch in "${ARCH_LIST[@]}"; do
  ARCH_FLAGS+=(--arch="${arch}")
done

# 1. Build the p4a SDL2 distribution containing our pge_bootstrap/main.py
p4a apk \
  --private="${BOOTSTRAP_DIR}" \
  --package="com.pge.emulator" \
  --name="PGE" \
  --version="1.0.0" \
  --bootstrap="sdl2" \
  --requirements="${REQUIREMENTS}" \
  --android-api="${ANDROID_API}" \
  --ndk-api="${NDK_API}" \
  --dist-name="${DIST_NAME}" \
  --ignore-setup-py \
  --no-compile-pyo \
  --debug \
  "${ARCH_FLAGS[@]}" \
  --force-build || true

# Locate generated p4a distribution directory
P4A_DIST_DIR="${HOME}/.local/share/python-for-android/dists/${DIST_NAME}"
if [[ ! -d "${P4A_DIST_DIR}" ]]; then
  echo "ERROR: Could not locate p4a dist directory at ${P4A_DIST_DIR}"
  exit 1
fi

echo "=== Syncing p4a SDL2 runtime into ${RUNTIME_MODULE} ==="

# Clean previous synced runtime artifacts (keep build.gradle.kts & AndroidManifest.xml)
rm -rf "${RUNTIME_MODULE}/src/main/jniLibs" \
       "${RUNTIME_MODULE}/src/main/assets" \
       "${RUNTIME_MODULE}/src/main/java/org/libsdl" \
       "${RUNTIME_MODULE}/src/main/java/org/kivy" \
       "${RUNTIME_MODULE}/src/main/java/org/renpy"

mkdir -p "${RUNTIME_MODULE}/src/main/jniLibs" \
         "${RUNTIME_MODULE}/src/main/assets" \
         "${RUNTIME_MODULE}/src/main/java"

# 2. Copy native .so libraries (libpython, libSDL2*, libmain, pygame/numpy/pillow .so)
if [[ -d "${P4A_DIST_DIR}/libs" ]]; then
  cp -r "${P4A_DIST_DIR}/libs/." "${RUNTIME_MODULE}/src/main/jniLibs/"
elif [[ -d "${P4A_DIST_DIR}/src/main/jniLibs" ]]; then
  cp -r "${P4A_DIST_DIR}/src/main/jniLibs/." "${RUNTIME_MODULE}/src/main/jniLibs/"
fi

# 3. Copy Python runtime private bundle (private.mp3 / private.tar) into assets
if [[ -d "${P4A_DIST_DIR}/src/main/assets" ]]; then
  cp -r "${P4A_DIST_DIR}/src/main/assets/." "${RUNTIME_MODULE}/src/main/assets/"
elif [[ -d "${P4A_DIST_DIR}/assets" ]]; then
  cp -r "${P4A_DIST_DIR}/assets/." "${RUNTIME_MODULE}/src/main/assets/"
fi

# 4. Copy SDL2 + p4a PythonActivity Java classes
P4A_JAVA_SRC="${P4A_DIST_DIR}/src/main/java"
if [[ -d "${P4A_JAVA_SRC}/org" ]]; then
  cp -r "${P4A_JAVA_SRC}/org" "${RUNTIME_MODULE}/src/main/java/"
fi

# 5. Flip gradle.properties flag so the app builds with the real p4a runtime instead of stubs
if grep -q "pge.useRuntimeStubs=" "${ROOT_DIR}/android/gradle.properties"; then
  sed -i 's/pge.useRuntimeStubs=true/pge.useRuntimeStubs=false/' "${ROOT_DIR}/android/gradle.properties"
fi

echo "=== Runtime sync complete! ==="
echo "You can now build the full Android APK with:"
echo "  cd android && ./gradlew assembleDebug"
