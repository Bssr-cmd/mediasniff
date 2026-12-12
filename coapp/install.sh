#!/bin/sh
# MediaSniff Companion App Installer for macOS and Linux (Ubuntu/Debian/Fedora/Arch)
set -eu

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"

echo "==================================================="
echo "  MediaSniff Companion App Installer (macOS/Linux)"
echo "==================================================="
echo ""

# Locate a working Python 3 interpreter safely.
# On macOS, avoid invoking /usr/bin/python3 if Xcode Command Line Tools are missing,
# because macOS's stub triggers a GUI install prompt.
find_python3() {
  for candidate in \
    /opt/homebrew/bin/python3 \
    /usr/local/bin/python3 \
    /Library/Frameworks/Python.framework/Versions/Current/bin/python3 \
    /Library/Frameworks/Python.framework/Versions/*/bin/python3
  do
    if [ -x "$candidate" ]; then
      if "$candidate" -c "import sys; assert sys.version_info >= (3, 7)" >/dev/null 2>&1; then
        echo "$candidate"
        return 0
      fi
    fi
  done

  if command -v python3 >/dev/null 2>&1; then
    py3_path="$(command -v python3)"
    if [ "$(uname -s)" = "Darwin" ] && [ "$py3_path" = "/usr/bin/python3" ]; then
      if xcode-select -p >/dev/null 2>&1; then
        echo "$py3_path"
        return 0
      fi
    else
      if "$py3_path" -c "import sys; assert sys.version_info >= (3, 7)" >/dev/null 2>&1; then
        echo "$py3_path"
        return 0
      fi
    fi
  fi

  if command -v python >/dev/null 2>&1; then
    py_path="$(command -v python)"
    if "$py_path" -c "import sys; assert sys.version_info >= (3, 7)" >/dev/null 2>&1; then
      echo "$py_path"
      return 0
    fi
  fi

  return 1
}

PYTHON_BIN=""
if ! PYTHON_BIN="$(find_python3)"; then
  echo "ERROR: Python 3.7+ is required but was not found." >&2
  if [ "$(uname -s)" = "Darwin" ]; then
    echo "Install Python 3 on macOS with Homebrew or Xcode CLT:" >&2
    echo "  brew install python3" >&2
    echo "or:" >&2
    echo "  xcode-select --install" >&2
  else
    echo "Install Python 3 on Ubuntu/Debian with:" >&2
    echo "  sudo apt update && sudo apt install -y python3" >&2
  fi
  exit 1
fi

echo "Using Python: $PYTHON_BIN"
chmod +x "$SCRIPT_DIR/install.sh" "$SCRIPT_DIR/uninstall.sh" "$SCRIPT_DIR/coapp.py" "$SCRIPT_DIR/install_coapp.py" 2>/dev/null || true

exec "$PYTHON_BIN" -B "$SCRIPT_DIR/install_coapp.py" "$@"
