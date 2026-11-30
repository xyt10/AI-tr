#!/bin/sh
# 运行 TranslateKit 的单元测试。
# 装了 Xcode 时 `swift test` 直接可用；只有命令行工具时需要手动指出 Swift Testing 的位置。
set -e
cd "$(dirname "$0")"

DEVELOPER_DIR_PATH="$(xcode-select -p)"
if [ "$DEVELOPER_DIR_PATH" = "/Library/Developer/CommandLineTools" ]; then
  FRAMEWORKS="$DEVELOPER_DIR_PATH/Library/Developer/Frameworks"
  exec swift test \
    -Xswiftc -plugin-path -Xswiftc "$DEVELOPER_DIR_PATH/usr/lib/swift/host/plugins/testing" \
    -Xswiftc -F -Xswiftc "$FRAMEWORKS" \
    -Xlinker -F -Xlinker "$FRAMEWORKS" \
    -Xlinker -rpath -Xlinker "$FRAMEWORKS" "$@"
fi
exec swift test "$@"
