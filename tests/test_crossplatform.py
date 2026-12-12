#!/usr/bin/env python3
"""
Cross-platform unit & packaging verification for MediaSniff Companion App
Tests Windows, macOS (x64 & arm64), and Ubuntu/Linux (x64 & arm64, Snap/Flatpak).
"""
import json
import os
import platform
import shutil
import sys
import tempfile
import unittest
import zipfile
from unittest import mock

sys.dont_write_bytecode = True

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
COAPP_DIR = os.path.join(REPO_ROOT, "coapp")
if REPO_ROOT not in sys.path:
    sys.path.insert(0, REPO_ROOT)
if COAPP_DIR not in sys.path:
    sys.path.insert(0, COAPP_DIR)

import install_coapp
import platform_bins


class TestCrossPlatformCompanion(unittest.TestCase):
    def test_os_arch_and_binary_urls(self):
        cases = [
            ("win32", "AMD64", "win32-x64", "yt-dlp.exe"),
            ("darwin", "arm64", "darwin-arm64", "yt-dlp_macos"),
            ("darwin", "x86_64", "darwin-x64", "yt-dlp_macos"),
            ("linux", "x86_64", "linux-x64", "yt-dlp_linux"),
            ("linux", "aarch64", "linux-arm64", "yt-dlp_linux_aarch64"),
        ]
        for plat, mach, expected_ffmpeg_key, expected_ytdlp_asset in cases:
            with mock.patch.object(sys, "platform", plat), \
                 mock.patch.object(platform, "machine", return_value=mach):
                ffmpeg_urls = platform_bins.get_ffmpeg_download_urls()
                ytdlp_urls = platform_bins.get_ytdlp_download_urls()
                self.assertTrue(
                    any(expected_ffmpeg_key in u for u in ffmpeg_urls),
                    f"Missing {expected_ffmpeg_key} in {ffmpeg_urls}",
                )
                self.assertTrue(
                    ytdlp_urls[0].endswith("/" + expected_ytdlp_asset),
                    f"Expected primary yt-dlp asset {expected_ytdlp_asset}, got {ytdlp_urls}",
                )

    def test_shell_scripts_lf_endings(self):
        for fname in ("install.sh", "uninstall.sh"):
            fpath = os.path.join(COAPP_DIR, fname)
            self.assertTrue(os.path.isfile(fpath), f"Missing {fpath}")
            with open(fpath, "rb") as f:
                data = f.read()
            self.assertTrue(data.startswith(b"#!/bin/sh\n"), f"{fname} missing LF #!/bin/sh shebang")
            self.assertNotIn(b"\r\n", data, f"{fname} contains CRLF line endings")

    def test_posix_native_messaging_dirs_macos(self):
        with tempfile.TemporaryDirectory() as fake_home:
            arc_dir = os.path.join(fake_home, "Library", "Application Support", "Arc", "User Data")
            os.makedirs(arc_dir, exist_ok=True)
            with mock.patch.object(sys, "platform", "darwin"), \
                 mock.patch("os.path.expanduser", return_value=fake_home):
                dirs = install_coapp.get_posix_native_messaging_dirs()
                self.assertIn(
                    os.path.join(fake_home, "Library", "Application Support", "Google", "Chrome", "NativeMessagingHosts"),
                    dirs,
                )
                self.assertIn(
                    os.path.join(fake_home, "Library", "Application Support", "Chromium", "NativeMessagingHosts"),
                    dirs,
                )
                self.assertIn(
                    os.path.join(fake_home, "Library", "Application Support", "BraveSoftware", "Brave-Browser", "NativeMessagingHosts"),
                    dirs,
                )
                self.assertIn(os.path.join(arc_dir, "NativeMessagingHosts"), dirs)

    def test_posix_native_messaging_dirs_linux_and_snap(self):
        with tempfile.TemporaryDirectory() as fake_home:
            snap_dir = os.path.join(fake_home, "snap", "chromium")
            os.makedirs(snap_dir, exist_ok=True)
            with mock.patch.object(sys, "platform", "linux"), \
                 mock.patch("os.path.expanduser", return_value=fake_home), \
                 mock.patch.dict(os.environ, {}, clear=False):
                os.environ.pop("XDG_CONFIG_HOME", None)
                dirs = install_coapp.get_posix_native_messaging_dirs()
                self.assertIn(os.path.join(fake_home, ".config", "google-chrome", "NativeMessagingHosts"), dirs)
                self.assertIn(os.path.join(fake_home, ".config", "chromium", "NativeMessagingHosts"), dirs)
                self.assertIn(os.path.join(fake_home, ".config", "BraveSoftware", "Brave-Browser", "NativeMessagingHosts"), dirs)
                self.assertIn(os.path.join(snap_dir, "common", "chromium", "NativeMessagingHosts"), dirs)

    def test_posix_launcher_and_install_uninstall_in_temp(self):
        with tempfile.TemporaryDirectory() as tmp:
            fake_home = os.path.join(tmp, "home")
            fake_ext = os.path.join(tmp, "mediasniff")
            fake_coapp = os.path.join(fake_ext, "coapp")
            os.makedirs(fake_home, exist_ok=True)
            os.makedirs(fake_coapp, exist_ok=True)
            with open(os.path.join(fake_ext, "manifest.json"), "w", encoding="utf-8") as f:
                f.write('{"name": "MediaSniff"}')
            with open(os.path.join(fake_coapp, "coapp.py"), "w", encoding="utf-8") as f:
                f.write("#!/usr/bin/env python3\n")

            with mock.patch.object(install_coapp, "COAPP_DIR", fake_coapp), \
                 mock.patch.object(sys, "platform", "linux"), \
                 mock.patch("os.path.expanduser", return_value=fake_home), \
                 mock.patch.dict(os.environ, {}, clear=False):
                os.environ.pop("XDG_CONFIG_HOME", None)
                install_coapp.install(extra_ids=["aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"], skip_deps=True)

                sh_path = os.path.join(fake_coapp, "coapp.sh")
                self.assertTrue(os.path.isfile(sh_path))
                with open(sh_path, "rb") as f:
                    sh_bytes = f.read()
                self.assertTrue(sh_bytes.startswith(b"#!/bin/sh\n"))
                self.assertNotIn(b"\r\n", sh_bytes)

                chrome_manifest = os.path.join(
                    fake_home, ".config", "google-chrome", "NativeMessagingHosts", "net.mediasniff.coapp.json"
                )
                self.assertTrue(os.path.isfile(chrome_manifest))
                with open(chrome_manifest, "r", encoding="utf-8") as f:
                    data = json.load(f)
                self.assertEqual(data["path"], sh_path)
                self.assertIn("chrome-extension://aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa/", data["allowed_origins"])

                install_coapp.uninstall_native_host()
                self.assertFalse(os.path.exists(chrome_manifest))

    def test_unix_release_zip_permissions_and_contents(self):
        import package_release
        zip_path = package_release.package_companion_unix()
        self.assertTrue(os.path.isfile(zip_path))
        with zipfile.ZipFile(zip_path, "r") as zf:
            names = zf.namelist()
            for req in ("install.sh", "uninstall.sh", "install_coapp.py", "coapp.py", "platform_bins.py", "download_ffmpeg.py"):
                self.assertTrue(any(n.endswith("/" + req) for n in names), f"Missing {req} in {names}")
            for info in zf.infolist():
                if info.filename.endswith(".sh") or info.filename.endswith("coapp.py") or info.filename.endswith("install_coapp.py"):
                    raw = zf.read(info.filename)
                    self.assertNotIn(b"\r\n", raw, f"CRLF found in {info.filename}")
                    mode = (info.external_attr >> 16) & 0o777
                    self.assertTrue(mode & 0o111, f"Missing +x bit in zip for {info.filename}: {oct(mode)}")


if __name__ == "__main__":
    unittest.main(verbosity=2)
