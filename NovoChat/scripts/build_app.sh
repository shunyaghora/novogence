#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APP_NAME="NovoChat"
BUILD_DIR="$ROOT_DIR/build"
APP_BUNDLE="$BUILD_DIR/$APP_NAME.app"
CONTENTS_DIR="$APP_BUNDLE/Contents"
MACOS_DIR="$CONTENTS_DIR/MacOS"
RESOURCES_DIR="$CONTENTS_DIR/Resources"

echo "==> Building $APP_NAME (Universal: arm64 + x86_64, release)..."
cd "$ROOT_DIR"

# If running with macOS 27 Command Line Tools (without Xcode.app's SwiftUIMacros plugin),
# automatically select MacOSX26.5.sdk when available so SwiftUI builds cleanly via CLT.
if [[ -z "${SDKROOT:-}" ]] && [[ ! -f "/Library/Developer/CommandLineTools/usr/lib/swift/host/plugins/libSwiftUIMacros.dylib" ]]; then
    if [[ -d "/Library/Developer/CommandLineTools/SDKs/MacOSX26.5.sdk" ]]; then
        export SDKROOT="/Library/Developer/CommandLineTools/SDKs/MacOSX26.5.sdk"
        echo "    Using SDKROOT=$SDKROOT (Command Line Tools compatibility)"
    fi
fi

ARCH_FLAGS=(--arch arm64 --arch x86_64)
if [[ "${NOVOCHAT_SINGLE_ARCH:-0}" == "1" ]]; then
    ARCH_FLAGS=()
fi

swift build -c release --disable-sandbox "${ARCH_FLAGS[@]}" --product "$APP_NAME"

BIN_PATH="$(swift build -c release --disable-sandbox "${ARCH_FLAGS[@]}" --show-bin-path)/$APP_NAME"
if [[ ! -f "$BIN_PATH" ]]; then
    echo "Error: Built executable not found at $BIN_PATH"
    exit 1
fi

echo "==> Assembling $APP_BUNDLE..."
rm -rf "$APP_BUNDLE"
mkdir -p "$MACOS_DIR" "$RESOURCES_DIR"

cp "$BIN_PATH" "$MACOS_DIR/$APP_NAME"
chmod +x "$MACOS_DIR/$APP_NAME"
cp "$ROOT_DIR/Resources/Info.plist" "$CONTENTS_DIR/Info.plist"

if [[ -f "$ROOT_DIR/Resources/AppIcon.icns" ]]; then
    echo "==> Copying custom AppIcon.icns..."
    cp "$ROOT_DIR/Resources/AppIcon.icns" "$RESOURCES_DIR/AppIcon.icns"
else
    echo "==> Generating fallback AppIcon.icns..."
    swift - "$RESOURCES_DIR/AppIcon.icns" <<'EOF'
import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers

let outURL = URL(fileURLWithPath: CommandLine.arguments[1])
// Standard PNG-backed Apple ICNS chunk types
let specs: [(String, Int)] = [
    ("icp4", 16),
    ("icp5", 32),
    ("icp6", 64),
    ("ic07", 128),
    ("ic08", 256),
    ("ic09", 512),
    ("ic10", 1024),
    ("ic11", 32),
    ("ic12", 64),
    ("ic13", 256),
    ("ic14", 512),
]

let colorSpace = CGColorSpaceCreateDeviceRGB()

func renderPNG(px: Int) -> Data? {
    guard let ctx = CGContext(
        data: nil,
        width: px,
        height: px,
        bitsPerComponent: 8,
        bytesPerRow: 0,
        space: colorSpace,
        bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
    ) else { return nil }

    let size = CGFloat(px)
    let inset = size * 0.08
    let iconRect = CGRect(x: inset, y: inset, width: size - inset * 2, height: size - inset * 2)
    let corner = iconRect.width * 0.22
    let path = CGPath(roundedRect: iconRect, cornerWidth: corner, cornerHeight: corner, transform: nil)

    ctx.saveGState()
    ctx.addPath(path)
    ctx.clip()
    let colors = [
        CGColor(red: 0.17, green: 0.44, blue: 0.96, alpha: 1.0),
        CGColor(red: 0.44, green: 0.24, blue: 0.92, alpha: 1.0)
    ] as CFArray
    if let gradient = CGGradient(colorsSpace: colorSpace, colors: colors, locations: [0.0, 1.0]) {
        ctx.drawLinearGradient(
            gradient,
            start: CGPoint(x: iconRect.minX, y: iconRect.maxY),
            end: CGPoint(x: iconRect.maxX, y: iconRect.minY),
            options: []
        )
    }
    ctx.restoreGState()

    let cx = size * 0.5
    let cy = size * 0.5
    let rOuter = iconRect.width * 0.30
    let rInner = iconRect.width * 0.09
    let spark = CGMutablePath()
    spark.move(to: CGPoint(x: cx, y: cy + rOuter))
    spark.addQuadCurve(to: CGPoint(x: cx + rOuter, y: cy), control: CGPoint(x: cx + rInner, y: cy + rInner))
    spark.addQuadCurve(to: CGPoint(x: cx, y: cy - rOuter), control: CGPoint(x: cx + rInner, y: cy - rInner))
    spark.addQuadCurve(to: CGPoint(x: cx - rOuter, y: cy), control: CGPoint(x: cx - rInner, y: cy - rInner))
    spark.addQuadCurve(to: CGPoint(x: cx, y: cy + rOuter), control: CGPoint(x: cx - rInner, y: cy + rInner))
    spark.closeSubpath()

    ctx.setFillColor(CGColor(red: 1, green: 1, blue: 1, alpha: 0.96))
    ctx.addPath(spark)
    ctx.fillPath()

    let sx = cx + iconRect.width * 0.23
    let sy = cy + iconRect.width * 0.22
    let srOuter = iconRect.width * 0.11
    let srInner = iconRect.width * 0.032
    let star2 = CGMutablePath()
    star2.move(to: CGPoint(x: sx, y: sy + srOuter))
    star2.addQuadCurve(to: CGPoint(x: sx + srOuter, y: sy), control: CGPoint(x: sx + srInner, y: sy + srInner))
    star2.addQuadCurve(to: CGPoint(x: sx, y: sy - srOuter), control: CGPoint(x: sx + srInner, y: sy - srInner))
    star2.addQuadCurve(to: CGPoint(x: sx - srOuter, y: sy), control: CGPoint(x: sx - srInner, y: sy - srInner))
    star2.addQuadCurve(to: CGPoint(x: sx, y: sy + srOuter), control: CGPoint(x: sx - srInner, y: sy + srInner))
    star2.closeSubpath()
    ctx.setFillColor(CGColor(red: 1, green: 1, blue: 1, alpha: 0.82))
    ctx.addPath(star2)
    ctx.fillPath()

    guard let cgImg = ctx.makeImage() else { return nil }
    let mutable = NSMutableData()
    guard let dest = CGImageDestinationCreateWithData(mutable, UTType.png.identifier as CFString, 1, nil) else {
        return nil
    }
    CGImageDestinationAddImage(dest, cgImg, nil)
    guard CGImageDestinationFinalize(dest) else { return nil }
    return mutable as Data
}

var body = Data()
var cache: [Int: Data] = [:]
for (fourCC, px) in specs {
    let png = cache[px] ?? renderPNG(px: px)
    if let png {
        cache[px] = png
        body.append(contentsOf: fourCC.utf8)
        var chunkLen = UInt32(8 + png.count).bigEndian
        withUnsafeBytes(of: &chunkLen) { body.append(contentsOf: $0) }
        body.append(png)
    }
}

var icns = Data("icns".utf8)
var totalLen = UInt32(8 + body.count).bigEndian
withUnsafeBytes(of: &totalLen) { icns.append(contentsOf: $0) }
icns.append(body)
try icns.write(to: outURL)
EOF
fi

echo "==> Ad-hoc code signing $APP_BUNDLE..."
codesign --force --deep --sign - "$APP_BUNDLE" >/dev/null 2>&1 || true

echo "==> Done! Built: $APP_BUNDLE"
echo "    Launch:  open \"$APP_BUNDLE\""
echo "    Install: cp -R \"$APP_BUNDLE\" /Applications/"
