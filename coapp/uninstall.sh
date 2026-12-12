#!/bin/sh
# MediaSniff Companion App Uninstaller for macOS and Linux
set -eu

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"

echo "==================================================="
echo "  MediaSniff Companion App Uninstaller"
echo "==================================================="
echo ""

exec sh "$SCRIPT_DIR/install.sh" --uninstall "$@"
