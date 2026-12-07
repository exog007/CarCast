#!/bin/bash
# CarCast iOS 一键出 ipa —— 只在 macOS 上能跑
#
# 用法：
#   chmod +x build_ipa.sh
#   DEVELOPMENT_TEAM=你的10位TeamID ./build_ipa.sh
#
# 前置：
#   1. 已装 Xcode（首次启动同意协议、登录 Apple ID）
#   2. brew install xcodegen
#   3. 想侧载到自己的 iPhone，手机要先连过这台 Mac 并信任

set -euo pipefail
cd "$(dirname "$0")"

echo "==> 环境检查"
if ! command -v xcodebuild >/dev/null 2>&1; then
  echo "找不到 xcodebuild，请先安装 Xcode 命令行工具：xcode-select --install"
  exit 1
fi
if ! command -v xcodegen >/dev/null 2>&1; then
  echo "缺少 xcodegen，请执行：brew install xcodegen"
  exit 1
fi

if [ -z "${DEVELOPMENT_TEAM:-}" ]; then
  echo "没给 DEVELOPMENT_TEAM。可以这样跑："
  echo "  DEVELOPMENT_TEAM=ABCDE12345 ./build_ipa.sh"
  echo "Team ID 在 developer.apple.com → Membership 里看，10 位字母数字。"
  exit 1
fi

echo "==> 生成 Xcode 工程"
xcodegen generate --spec project.yml

echo "==> Archive"
rm -rf build
xcodebuild \
  -project CarCastSender.xcodeproj \
  -scheme CarCastSender \
  -configuration Release \
  -sdk iphoneos \
  -archivePath build/CarCastSender.xcarchive \
  DEVELOPMENT_TEAM="$DEVELOPMENT_TEAM" \
  CODE_SIGN_STYLE=Automatic \
  -allowProvisioningUpdates \
  archive

echo "==> 导出 ipa"
xcodebuild \
  -exportArchive \
  -archivePath build/CarCastSender.xcarchive \
  -exportOptionsPlist ExportOptions.plist \
  -exportPath build/ipa \
  -allowProvisioningUpdates

if [ -f build/ipa/CarCastSender.ipa ]; then
  echo ""
  echo "✅ 好了：$(pwd)/build/ipa/CarCastSender.ipa"
  ls -lh build/ipa/
else
  echo ""
  echo "⚠️  exportArchive 没出 ipa（常见于免费账号不支持导出流程），改用打包兜底方案："
  mkdir -p build/Payload
  cp -R build/CarCastSender.xcarchive/Products/Applications/CarCastSender.app build/Payload/
  ( cd build && zip -qry CarCastSender.ipa Payload )
  echo "✅ 已手动打包：$(pwd)/build/CarCastSender.ipa"
  echo "   这个包可以用 Sideloadly / AltStore / 爱思助手 侧载。"
fi