#!/usr/bin/env python3
"""
MediaSniff Release Packager
Packages the companion app (Windows and macOS/Linux) and extension into clean zip archives.
"""
import argparse
import os
import time
import zipfile

REPO_ROOT = os.path.dirname(os.path.abspath(__file__))
DIST_DIR = os.path.join(REPO_ROOT, "dist")
COAPP_DIR = os.path.join(REPO_ROOT, "coapp")

os.makedirs(DIST_DIR, exist_ok=True)


def _write_zip_entry(zf, src_path, arcname, unix_mode=None, force_lf=False):
    if force_lf or unix_mode is not None:
        with open(src_path, "rb") as f:
            data = f.read()
        if force_lf:
            data = data.replace(b"\r\n", b"\n")
        st = os.stat(src_path)
        zinfo = zipfile.ZipInfo(arcname, date_time=time.localtime(st.st_mtime)[:6])
        zinfo.compress_type = zipfile.ZIP_DEFLATED
        if unix_mode is not None:
            zinfo.create_system = 3  # Unix
            zinfo.external_attr = (unix_mode & 0xFFFF) << 16
        zf.writestr(zinfo, data)
    else:
        zf.write(src_path, arcname)


def package_companion_windows(bundle_binaries=False):
    zip_name = "mediasniff-companion-windows-x64.zip"
    zip_path = os.path.join(DIST_DIR, zip_name)

    print(f"Building {zip_name}...")

    include_files = [
        "coapp.py",
        "platform_bins.py",
        "install.bat",
        "install_coapp.ps1",
        "install_coapp.py",
        "uninstall.bat",
        "uninstall_coapp.ps1",
        "download_ffmpeg.py",
    ]

    if bundle_binaries:
        for bin_file in ["yt-dlp.exe", "ffmpeg.exe"]:
            bin_path = os.path.join(COAPP_DIR, bin_file)
            if os.path.exists(bin_path):
                include_files.append(bin_file)

    with zipfile.ZipFile(zip_path, "w", zipfile.ZIP_DEFLATED) as zf:
        for fname in include_files:
            fpath = os.path.join(COAPP_DIR, fname)
            if os.path.exists(fpath):
                arcname = os.path.join("mediasniff-companion", fname).replace("\\", "/")
                _write_zip_entry(zf, fpath, arcname)
                print(f"  + Added: {fname} ({os.path.getsize(fpath):,} bytes)")
            else:
                print(f"  - Missing: {fname}")

        if bundle_binaries:
            py_dir = os.path.join(COAPP_DIR, "python")
            if os.path.exists(py_dir):
                print("  + Packaging portable Python runtime...")
                for root, _, files in os.walk(py_dir):
                    for file in files:
                        fpath = os.path.join(root, file)
                        rel_to_coapp = os.path.relpath(fpath, COAPP_DIR)
                        arcname = os.path.join("mediasniff-companion", rel_to_coapp).replace("\\", "/")
                        zf.write(fpath, arcname)
                print("  + Portable Python packaged successfully.")

    print(f"Package created: {zip_path} ({os.path.getsize(zip_path):,} bytes)")
    return zip_path


def package_companion_unix():
    zip_name = "mediasniff-companion-macos-linux.zip"
    zip_path = os.path.join(DIST_DIR, zip_name)

    print(f"\nBuilding {zip_name}...")

    files = [
        ("coapp.py", 0o100755, True),
        ("platform_bins.py", 0o100644, True),
        ("install_coapp.py", 0o100755, True),
        ("install.sh", 0o100755, True),
        ("uninstall.sh", 0o100755, True),
        ("download_ffmpeg.py", 0o100755, True),
    ]

    with zipfile.ZipFile(zip_path, "w", zipfile.ZIP_DEFLATED) as zf:
        for fname, mode, force_lf in files:
            fpath = os.path.join(COAPP_DIR, fname)
            if os.path.exists(fpath):
                arcname = f"mediasniff-companion/{fname}"
                _write_zip_entry(zf, fpath, arcname, unix_mode=mode, force_lf=force_lf)
                print(f"  + Added: {fname} (mode {oct(mode)})")
            else:
                print(f"  - Missing: {fname}")

    print(f"Package created: {zip_path} ({os.path.getsize(zip_path):,} bytes)")
    return zip_path


def package_extension():
    zip_name = "mediasniff-chrome-extension.zip"
    zip_path = os.path.join(DIST_DIR, zip_name)

    print(f"\nBuilding {zip_name}...")

    ignore_dirs = {
        ".git",
        ".github",
        ".agents",
        "android",
        "assets",
        "scratch",
        "dist",
        "__pycache__",
        "coapp",
        "yt-dlp-repo",
        "tests",
    }
    ignore_files = {
        "test.html",
        "test.js",
        "test_fetch.html",
        "test_hls.mp4",
        ".gitignore",
        ".gitattributes",
        ".DS_Store",
        "package_release.py",
        "ORIGINAL_REQUEST.md",
        "README.md",
        "ROUTING.md",
    }
    ignore_exts = {".pyc", ".log", ".zip", ".exe"}

    with zipfile.ZipFile(zip_path, "w", zipfile.ZIP_DEFLATED) as zf:
        for root, dirs, files in os.walk(REPO_ROOT):
            dirs[:] = [d for d in dirs if d not in ignore_dirs and not d.startswith(".")]
            for file in files:
                if file in ignore_files or file.startswith("."):
                    continue
                ext = os.path.splitext(file)[1].lower()
                if ext in ignore_exts:
                    continue
                fpath = os.path.join(root, file)
                relpath = os.path.relpath(fpath, REPO_ROOT).replace("\\", "/")
                zf.write(fpath, relpath)
                print(f"  + Added: {relpath}")

    print(f"Package created: {zip_path} ({os.path.getsize(zip_path):,} bytes)")
    return zip_path


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Package MediaSniff release archives.")
    parser.add_argument(
        "--bundle-binaries",
        action="store_true",
        help="Include local yt-dlp.exe, ffmpeg.exe, and portable Python in the Windows companion zip.",
    )
    args = parser.parse_args()

    print("=" * 60)
    print("MediaSniff Release Packaging")
    print("=" * 60)
    win_zip = package_companion_windows(bundle_binaries=args.bundle_binaries)
    unix_zip = package_companion_unix()
    ext_zip = package_extension()
    print("\nRelease packages successfully built in /dist:")
    print(f"  1. Companion App (Windows):     {win_zip}")
    print(f"  2. Companion App (macOS/Linux): {unix_zip}")
    print(f"  3. Extension:                   {ext_zip}")
    print("=" * 60)
