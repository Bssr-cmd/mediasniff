#!/usr/bin/env python3
"""
MediaSniff Companion App Cross-Platform Installer & Uninstaller
Supports Windows, macOS, and Linux (Ubuntu/Debian/Fedora/Arch, Snap/Flatpak Chromium).
"""
import argparse
import glob
import hashlib
import json
import os
import shutil
import sys

sys.dont_write_bytecode = True

COAPP_DIR = os.path.dirname(os.path.abspath(__file__))
if COAPP_DIR not in sys.path:
    sys.path.insert(0, COAPP_DIR)

import platform_bins

HOST_NAME = "net.mediasniff.coapp"
FALLBACK_EXTENSION_ID = "jpjpgkedgcgbfghcbladidalmmchlgek"


def calculate_extension_id(path):
    """Calculate Chromium's unpacked extension ID from an installation path."""
    hasher = hashlib.sha256()
    hasher.update(path.encode("utf-8"))
    hex_digest = hasher.hexdigest()[:32]
    return "".join(chr(int(ch, 16) + ord("a")) for ch in hex_digest)


def get_browser_user_data_dirs():
    """Return candidate Chromium-based browser User Data directories for the current OS."""
    home = os.path.expanduser("~")
    if sys.platform == "win32":
        local_app = os.environ.get("LOCALAPPDATA", os.path.join(home, "AppData", "Local"))
        return [
            os.path.join(local_app, "Google", "Chrome", "User Data"),
            os.path.join(local_app, "Microsoft", "Edge", "User Data"),
            os.path.join(local_app, "BraveSoftware", "Brave-Browser", "User Data"),
            os.path.join(local_app, "Chromium", "User Data"),
            os.path.join(local_app, "Vivaldi", "User Data"),
        ]
    if sys.platform == "darwin":
        app_support = os.path.join(home, "Library", "Application Support")
        return [
            os.path.join(app_support, "Google", "Chrome"),
            os.path.join(app_support, "Google", "Chrome Beta"),
            os.path.join(app_support, "Google", "Chrome Canary"),
            os.path.join(app_support, "Chromium"),
            os.path.join(app_support, "Microsoft Edge"),
            os.path.join(app_support, "BraveSoftware", "Brave-Browser"),
            os.path.join(app_support, "Vivaldi"),
            os.path.join(app_support, "Arc", "User Data"),
        ]
    # Linux
    config_home = os.environ.get("XDG_CONFIG_HOME", os.path.join(home, ".config"))
    return [
        os.path.join(config_home, "google-chrome"),
        os.path.join(config_home, "google-chrome-beta"),
        os.path.join(config_home, "chromium"),
        os.path.join(config_home, "microsoft-edge"),
        os.path.join(config_home, "BraveSoftware", "Brave-Browser"),
        os.path.join(config_home, "vivaldi"),
        os.path.join(home, "snap", "chromium", "common", "chromium"),
        os.path.join(home, "snap", "chromium", "current", ".config", "chromium"),
        os.path.join(home, "snap", "brave", "current", ".config", "BraveSoftware", "Brave-Browser"),
        os.path.join(home, ".var", "app", "com.google.Chrome", "config", "google-chrome"),
        os.path.join(home, ".var", "app", "org.chromium.Chromium", "config", "chromium"),
        os.path.join(home, ".var", "app", "com.brave.Browser", "config", "BraveSoftware", "Brave-Browser"),
        os.path.join(home, ".var", "app", "com.microsoft.Edge", "config", "microsoft-edge"),
    ]


def scan_profiles_for_extension_ids():
    """Scan installed Chromium browser profile Preferences for loaded MediaSniff extension IDs."""
    found_ids = set()
    for user_data in get_browser_user_data_dirs():
        if not os.path.isdir(user_data):
            continue
        profile_dirs = [os.path.join(user_data, "Default")]
        profile_dirs.extend(glob.glob(os.path.join(user_data, "Profile *")))
        for pdir in profile_dirs:
            if not os.path.isdir(pdir):
                continue
            for pref_name in ("Preferences", "Secure Preferences"):
                pref_path = os.path.join(pdir, pref_name)
                if not os.path.isfile(pref_path):
                    continue
                try:
                    with open(pref_path, "r", encoding="utf-8", errors="ignore") as f:
                        content = f.read()
                    if "mediasniff" not in content.lower():
                        continue
                    data = json.loads(content)
                    settings = data.get("extensions", {}).get("settings", {})
                    if not isinstance(settings, dict):
                        continue
                    for eid, ext_data in settings.items():
                        if not isinstance(ext_data, dict):
                            continue
                        path_val = str(ext_data.get("path", ""))
                        manifest_name = str(ext_data.get("manifest", {}).get("name", ""))
                        if "mediasniff" in path_val.lower() or "mediasniff" in manifest_name.lower():
                            found_ids.add(eid)
                            print(f"  -> Found loaded Extension ID in browser profile ({pdir}): {eid}")
                except Exception:
                    pass
    return found_ids


def collect_extension_ids(ext_path, extra_ids=None):
    """Collect deterministic path-hashed IDs, active profile IDs, and any explicit IDs."""
    unique_ids = set()

    if sys.platform == "win32":
        raw_candidates = [ext_path, os.path.realpath(ext_path)]
        paths_to_hash = []
        for cand in raw_candidates:
            if len(cand) >= 2 and cand[1] == ":":
                drive = cand[:2]
                rest = cand[2:]
                variations = [
                    cand,
                    drive.lower() + rest,
                    drive.upper() + rest,
                    cand.replace("\\", "/"),
                    drive.lower() + rest.replace("\\", "/"),
                    drive.upper() + rest.replace("\\", "/"),
                    cand.replace("/", "\\"),
                    drive.lower() + rest.replace("/", "\\"),
                    drive.upper() + rest.replace("/", "\\"),
                ]
            else:
                variations = [cand, cand.replace("\\", "/"), cand.replace("/", "\\")]
            paths_to_hash.extend(variations)
    else:
        abs_path = os.path.abspath(ext_path).rstrip("/")
        real_path = os.path.realpath(ext_path).rstrip("/")
        paths_to_hash = [p for p in (abs_path, real_path) if p]

    paths_to_hash = list(dict.fromkeys(paths_to_hash))
    for p in paths_to_hash:
        eid = calculate_extension_id(p)
        if eid not in unique_ids:
            unique_ids.add(eid)
            print(f"  -> Calculated ID ({p}): {eid}")

    unique_ids.add(FALLBACK_EXTENSION_ID)
    unique_ids.update(scan_profiles_for_extension_ids())

    if extra_ids:
        for eid in extra_ids:
            clean = eid.strip()
            if clean:
                unique_ids.add(clean)

    return sorted(unique_ids)


def write_launcher_wrapper():
    """Write OS-native launcher script (coapp.bat on Windows, coapp.sh on macOS/Linux)."""
    coapp_py = os.path.join(COAPP_DIR, "coapp.py")
    platform_bins.ensure_executable(coapp_py)

    if sys.platform == "win32":
        bat_path = os.path.join(COAPP_DIR, "coapp.bat")
        bundled_py = os.path.join(COAPP_DIR, "python", "python.exe")
        if os.path.isfile(bundled_py):
            bat_content = '@echo off\r\n"%~dp0python\\python.exe" -B -u "%~dp0coapp.py" %*\r\n'
        else:
            py_exe = sys.executable or "python"
            bat_content = f'@echo off\r\n"{py_exe}" -B -u "%~dp0coapp.py" %*\r\n'
        with open(bat_path, "w", encoding="utf-8", newline="") as f:
            f.write(bat_content)
        print(f"  -> Wrote Windows launcher: {bat_path}")
        return bat_path

    # POSIX (macOS & Linux)
    sh_path = os.path.join(COAPP_DIR, "coapp.sh")
    py_exe = sys.executable or "python3"
    sh_content = (
        "#!/bin/sh\n"
        "set -e\n"
        'DIR="$(cd "$(dirname "$0")" && pwd)"\n'
        'export PATH="$DIR:$HOME/.deno/bin:/opt/homebrew/bin:/usr/local/bin:$HOME/.local/bin:/snap/bin:/usr/bin:/bin:$PATH"\n'
        f'PYTHON_BIN="{py_exe}"\n'
        'if [ ! -x "$PYTHON_BIN" ]; then\n'
        '  PYTHON_BIN="$(command -v python3 || command -v python || true)"\n'
        "fi\n"
        'if [ -z "$PYTHON_BIN" ]; then\n'
        '  echo "MediaSniff Companion: Python 3 not found" >&2\n'
        "  exit 1\n"
        "fi\n"
        'exec "$PYTHON_BIN" -B -u "$DIR/coapp.py" "$@"\n'
    )
    with open(sh_path, "w", encoding="utf-8", newline="") as f:
        f.write(sh_content)
    platform_bins.ensure_executable(sh_path)
    print(f"  -> Wrote POSIX launcher: {sh_path}")
    return sh_path


def get_posix_native_messaging_dirs():
    """Return list of NativeMessagingHosts directories for macOS or Linux Chromium browsers."""
    home = os.path.expanduser("~")
    if sys.platform == "darwin":
        app_support = os.path.join(home, "Library", "Application Support")
        always_create = [
            os.path.join(app_support, "Google", "Chrome", "NativeMessagingHosts"),
            os.path.join(app_support, "Chromium", "NativeMessagingHosts"),
            os.path.join(app_support, "Microsoft Edge", "NativeMessagingHosts"),
            os.path.join(app_support, "BraveSoftware", "Brave-Browser", "NativeMessagingHosts"),
            os.path.join(app_support, "Vivaldi", "NativeMessagingHosts"),
        ]
        conditional = [
            (os.path.join(app_support, "Google", "Chrome Beta"), os.path.join(app_support, "Google", "Chrome Beta", "NativeMessagingHosts")),
            (os.path.join(app_support, "Google", "Chrome Canary"), os.path.join(app_support, "Google", "Chrome Canary", "NativeMessagingHosts")),
            (os.path.join(app_support, "Arc", "User Data"), os.path.join(app_support, "Arc", "User Data", "NativeMessagingHosts")),
        ]
    else:
        config_home = os.environ.get("XDG_CONFIG_HOME", os.path.join(home, ".config"))
        always_create = [
            os.path.join(config_home, "google-chrome", "NativeMessagingHosts"),
            os.path.join(config_home, "chromium", "NativeMessagingHosts"),
            os.path.join(config_home, "microsoft-edge", "NativeMessagingHosts"),
            os.path.join(config_home, "BraveSoftware", "Brave-Browser", "NativeMessagingHosts"),
            os.path.join(config_home, "vivaldi", "NativeMessagingHosts"),
        ]
        conditional = [
            (os.path.join(config_home, "google-chrome-beta"), os.path.join(config_home, "google-chrome-beta", "NativeMessagingHosts")),
            (os.path.join(home, "snap", "chromium"), os.path.join(home, "snap", "chromium", "common", "chromium", "NativeMessagingHosts")),
            (os.path.join(home, "snap", "chromium", "current"), os.path.join(home, "snap", "chromium", "current", ".config", "chromium", "NativeMessagingHosts")),
            (os.path.join(home, "snap", "brave", "current"), os.path.join(home, "snap", "brave", "current", ".config", "BraveSoftware", "Brave-Browser", "NativeMessagingHosts")),
            (os.path.join(home, ".var", "app", "com.google.Chrome"), os.path.join(home, ".var", "app", "com.google.Chrome", "config", "google-chrome", "NativeMessagingHosts")),
            (os.path.join(home, ".var", "app", "org.chromium.Chromium"), os.path.join(home, ".var", "app", "org.chromium.Chromium", "config", "chromium", "NativeMessagingHosts")),
            (os.path.join(home, ".var", "app", "com.brave.Browser"), os.path.join(home, ".var", "app", "com.brave.Browser", "config", "BraveSoftware", "Brave-Browser", "NativeMessagingHosts")),
            (os.path.join(home, ".var", "app", "com.microsoft.Edge"), os.path.join(home, ".var", "app", "com.microsoft.Edge", "config", "microsoft-edge", "NativeMessagingHosts")),
        ]

    dirs = list(always_create)
    for probe_dir, target_dir in conditional:
        if os.path.isdir(probe_dir):
            dirs.append(target_dir)
    return dirs


def get_windows_registry_paths():
    return [
        rf"Software\Google\Chrome\NativeMessagingHosts\{HOST_NAME}",
        rf"Software\Microsoft\Edge\NativeMessagingHosts\{HOST_NAME}",
        rf"Software\BraveSoftware\Brave-Browser\NativeMessagingHosts\{HOST_NAME}",
        rf"Software\Chromium\NativeMessagingHosts\{HOST_NAME}",
        rf"Software\Vivaldi\NativeMessagingHosts\{HOST_NAME}",
    ]


def register_native_host(manifest_data):
    """Write native messaging manifest and register with browsers for the current OS."""
    local_manifest_path = os.path.join(COAPP_DIR, f"{HOST_NAME}.json")
    manifest_text = json.dumps(manifest_data, indent=2) + "\n"
    with open(local_manifest_path, "w", encoding="utf-8", newline="\n") as f:
        f.write(manifest_text)
    print(f"  -> Wrote local manifest: {local_manifest_path}")

    if sys.platform == "win32":
        import winreg
        for reg_path in get_windows_registry_paths():
            try:
                key = winreg.CreateKey(winreg.HKEY_CURRENT_USER, reg_path)
                winreg.SetValue(key, "", winreg.REG_SZ, local_manifest_path)
                winreg.CloseKey(key)
                print(f"  -> Registered HKCU\\{reg_path}")
            except Exception as e:
                print(f"  -> Warning: Could not register HKCU\\{reg_path}: {e}")
        return

    for nm_dir in get_posix_native_messaging_dirs():
        try:
            os.makedirs(nm_dir, exist_ok=True)
            target_manifest = os.path.join(nm_dir, f"{HOST_NAME}.json")
            with open(target_manifest, "w", encoding="utf-8", newline="\n") as f:
                f.write(manifest_text)
            print(f"  -> Installed manifest: {target_manifest}")
        except Exception as e:
            print(f"  -> Warning: Could not write manifest to {nm_dir}: {e}")


def uninstall_native_host():
    """Remove native messaging host registrations for the current OS."""
    print(">>> Uninstalling MediaSniff Companion App registrations...")
    if sys.platform == "win32":
        import winreg
        for reg_path in get_windows_registry_paths():
            try:
                winreg.DeleteKey(winreg.HKEY_CURRENT_USER, reg_path)
                print(f"  -> Removed HKCU\\{reg_path}")
            except FileNotFoundError:
                pass
            except Exception as e:
                print(f"  -> Warning removing HKCU\\{reg_path}: {e}")
    else:
        for nm_dir in get_posix_native_messaging_dirs():
            target_manifest = os.path.join(nm_dir, f"{HOST_NAME}.json")
            if os.path.exists(target_manifest):
                try:
                    os.remove(target_manifest)
                    print(f"  -> Removed: {target_manifest}")
                except Exception as e:
                    print(f"  -> Warning removing {target_manifest}: {e}")
    print(">>> Uninstallation complete.")


def ensure_companion_dependencies():
    """Ensure yt-dlp and ffmpeg are available (download platform binaries if missing)."""
    print("Checking companion binaries (yt-dlp & ffmpeg)...")
    ytdlp_bin = platform_bins.find_tool("yt-dlp", COAPP_DIR)
    if ytdlp_bin:
        print(f"  -> Found yt-dlp: {ytdlp_bin}")
    else:
        print("  -> yt-dlp not found; downloading platform binary...")
        ytdlp_bin = platform_bins.download_ytdlp_binary(
            COAPP_DIR,
            log_fn=lambda msg: print(f"     {msg}")
        )
        if not ytdlp_bin:
            print("  -> WARNING: Could not pre-download yt-dlp (will retry automatically on first download).")

    ffmpeg_bin = platform_bins.find_tool("ffmpeg", COAPP_DIR)
    if ffmpeg_bin:
        print(f"  -> Found ffmpeg: {ffmpeg_bin}")
    else:
        print("  -> ffmpeg not found; downloading static binary...")
        ffmpeg_bin = platform_bins.download_ffmpeg_binary(
            COAPP_DIR,
            log_fn=lambda msg: print(f"     {msg}")
        )
        if not ffmpeg_bin:
            print("  -> WARNING: Could not pre-download ffmpeg (will retry automatically on first download).")

    deno_bin = platform_bins.find_tool("deno", COAPP_DIR)
    if deno_bin:
        print(f"  -> Found deno (JS runtime for yt-dlp): {deno_bin}")
    else:
        print("  -> deno JS runtime not found (required by yt-dlp to solve YouTube JS challenges).")
        should_install = True
        try:
            if sys.stdin and sys.stdin.isatty():
                ans = input("     Install Deno automatically into coapp/ now? [Y/n]: ").strip().lower()
                should_install = ans in ("", "y", "yes")
        except (EOFError, OSError):
            should_install = True

        if should_install:
            deno_bin = platform_bins.download_deno_binary(
                COAPP_DIR,
                log_fn=lambda msg: print(f"     {msg}")
            )

        if not deno_bin:
            print("  -> WARNING: Deno is not installed; YouTube challenge solving in yt-dlp may fail.")
            if sys.platform == "win32":
                print("     Install Deno manually in PowerShell with:")
                print("       irm https://deno.land/install.ps1 | iex")
                print("     Then reload MediaSniff in chrome://extensions/ (coapp searches %USERPROFILE%\\.deno\\bin).")
            elif sys.platform == "darwin":
                print("     Install Deno manually on macOS with:")
                print("       brew install deno   # or: curl -fsSL https://deno.land/install.sh | sh")
                print("     Then reload MediaSniff in chrome://extensions/ (coapp.sh already searches ~/.deno/bin and Homebrew).")
            else:
                print("     Install Deno manually on Linux with:")
                print("       curl -fsSL https://deno.land/install.sh | sh")
                print("     Then reload MediaSniff in chrome://extensions/ (coapp.sh already searches ~/.deno/bin).")


def install(extra_ids=None, skip_deps=False):
    os_name, arch = platform_bins.get_os_arch()
    ext_path = os.path.dirname(COAPP_DIR)
    print(f">>> MediaSniff Companion App Installer ({os_name} / {arch})")
    print(f"  -> Companion directory: {COAPP_DIR}")
    print(f"  -> Extension parent directory: {ext_path}")

    launcher_path = write_launcher_wrapper()

    print("Discovering Chromium Extension IDs...")
    extension_ids = collect_extension_ids(ext_path, extra_ids=extra_ids)
    allowed_origins = [f"chrome-extension://{eid}/" for eid in extension_ids]

    manifest_data = {
        "name": HOST_NAME,
        "description": "MediaSniff Companion App for native video downloading and remuxing",
        "path": launcher_path,
        "type": "stdio",
        "allowed_origins": allowed_origins,
    }

    print("Registering Native Messaging Host...")
    register_native_host(manifest_data)

    if not skip_deps:
        ensure_companion_dependencies()

    # Remove any __pycache__ directories so Chrome's Load Unpacked never rejects _-prefixed dirs
    for d in (COAPP_DIR, ext_path):
        pc = os.path.join(d, "__pycache__")
        if os.path.isdir(pc):
            shutil.rmtree(pc, ignore_errors=True)

    has_ext_manifest = os.path.isfile(os.path.join(ext_path, "manifest.json"))
    if not has_ext_manifest and len(extension_ids) <= 1 and not extra_ids:
        print("\nNOTE: Extension folder was not found next to coapp/ and no loaded MediaSniff extension")
        print("was detected in browser profiles yet. After loading the extension in chrome://extensions/,")
        print("re-run this installer (or pass --extension-id <YOUR_EXTENSION_ID>).")

    if sys.platform.startswith("linux") and os.path.isdir(os.path.join(os.path.expanduser("~"), "snap", "chromium")):
        print("\nUbuntu Snap Chromium detected:")
        print("  Keep the MediaSniff folder inside a non-hidden directory in your home folder (e.g. ~/mediasniff)")
        print("  so Snap confinement permits Chromium to execute coapp.sh.")

    print("\n>>> MediaSniff Companion App installed successfully!")
    print("Please reload the MediaSniff extension in your browser (chrome://extensions/) to activate.")


def main():
    parser = argparse.ArgumentParser(description="Install or uninstall the MediaSniff Native Companion App.")
    parser.add_argument("--uninstall", action="store_true", help="Remove native messaging registrations.")
    parser.add_argument("--extension-id", action="append", default=[], help="Additional Chrome Extension ID(s) to allow.")
    parser.add_argument("--skip-deps", action="store_true", help="Skip pre-downloading yt-dlp and ffmpeg.")
    args = parser.parse_args()

    if args.uninstall:
        uninstall_native_host()
    else:
        install(extra_ids=args.extension_id, skip_deps=args.skip_deps)


if __name__ == "__main__":
    main()
