#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
APP_NAME="NovoTunes"
BUILD_DIR="${PROJECT_DIR}/build"
RELEASES_DIR="${PROJECT_DIR}/releases"
APP_BUNDLE="${BUILD_DIR}/${APP_NAME}.app"
DMG_STAGING="${BUILD_DIR}/dmg-staging"
DMG_PATH="${RELEASES_DIR}/${APP_NAME}.dmg"
ZIP_PATH="${RELEASES_DIR}/${APP_NAME}.zip"

echo "==> Building ${APP_NAME} (Universal: arm64 + x86_64, release)..."
cd "${PROJECT_DIR}"

if [[ -z "${SDKROOT:-}" ]] && [[ ! -f "/Library/Developer/CommandLineTools/usr/lib/swift/host/plugins/libSwiftUIMacros.dylib" ]]; then
    if [[ -d "/Library/Developer/CommandLineTools/SDKs/MacOSX26.5.sdk" ]]; then
        export SDKROOT="/Library/Developer/CommandLineTools/SDKs/MacOSX26.5.sdk"
        echo "    Using SDKROOT=${SDKROOT} (Command Line Tools compatibility)"
    fi
fi

ARCH_FLAGS=(--arch arm64 --arch x86_64)
if [[ "${NOVOTUNES_SINGLE_ARCH:-0}" == "1" ]]; then
    ARCH_FLAGS=()
fi

swift build -c release --disable-sandbox "${ARCH_FLAGS[@]}" --product "${APP_NAME}"

BINARY_PATH="$(swift build -c release --disable-sandbox "${ARCH_FLAGS[@]}" --show-bin-path)/${APP_NAME}"
if [[ ! -f "${BINARY_PATH}" ]]; then
    echo "Error: Release binary not found at ${BINARY_PATH}" >&2
    exit 1
fi
lipo -info "${BINARY_PATH}"

echo "==> Assembling ${APP_BUNDLE}..."
rm -rf "${APP_BUNDLE}" "${DMG_STAGING}"
mkdir -p "${APP_BUNDLE}/Contents/MacOS"
mkdir -p "${APP_BUNDLE}/Contents/Resources"
mkdir -p "${RELEASES_DIR}"

cp "${BINARY_PATH}" "${APP_BUNDLE}/Contents/MacOS/${APP_NAME}"
chmod +x "${APP_BUNDLE}/Contents/MacOS/${APP_NAME}"
cp "${PROJECT_DIR}/Resources/Info.plist" "${APP_BUNDLE}/Contents/Info.plist"
cp "${PROJECT_DIR}/Resources/NovoTunes.icns" "${APP_BUNDLE}/Contents/Resources/NovoTunes.icns"
printf 'APPL????' > "${APP_BUNDLE}/Contents/PkgInfo"

echo "==> Ad-hoc code signing ${APP_BUNDLE}..."
codesign --force --deep --sign - "${APP_BUNDLE}"
codesign --verify --deep --strict "${APP_BUNDLE}"

echo "==> Creating ${ZIP_PATH}..."
rm -f "${ZIP_PATH}"
ditto -c -k --sequesterRsrc --keepParent "${APP_BUNDLE}" "${ZIP_PATH}"

echo "==> Creating ${DMG_PATH}..."
rm -f "${DMG_PATH}"
mkdir -p "${DMG_STAGING}"
cp -R "${APP_BUNDLE}" "${DMG_STAGING}/"
ln -s /Applications "${DMG_STAGING}/Applications"
hdiutil create \
    -volname "${APP_NAME}" \
    -srcfolder "${DMG_STAGING}" \
    -ov \
    -format UDZO \
    "${DMG_PATH}"
rm -rf "${DMG_STAGING}"

echo "==> Done!"
echo "    App Bundle: ${APP_BUNDLE}"
echo "    ZIP Archive: ${ZIP_PATH}"
echo "    DMG Installer: ${DMG_PATH}"
