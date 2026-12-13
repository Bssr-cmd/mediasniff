#!/usr/bin/env python3
"""
Cross-platform unit & packaging verification for MediaSniff Companion App
Tests Windows, macOS (x64 & arm64), and Ubuntu/Linux (x64 & arm64, Snap/Flatpak).
"""
import io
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
                self.assertIn(b"$HOME/.deno/bin", sh_bytes)

                install_coapp.uninstall_native_host()
                self.assertFalse(os.path.exists(chrome_manifest))

    def test_deno_urls_path_and_installer_check_all_platforms(self):
        cases = [
            ("linux", "x86_64", "deno-x86_64-unknown-linux-gnu.zip"),
            ("linux", "aarch64", "deno-aarch64-unknown-linux-gnu.zip"),
            ("darwin", "arm64", "deno-aarch64-apple-darwin.zip"),
            ("darwin", "x86_64", "deno-x86_64-apple-darwin.zip"),
            ("win32", "AMD64", "deno-x86_64-pc-windows-msvc.zip"),
        ]
        for plat, mach, expected_asset in cases:
            with mock.patch.object(sys, "platform", plat), \
                 mock.patch.object(platform, "machine", return_value=mach):
                urls = platform_bins.get_deno_download_urls()
                self.assertTrue(urls[0].endswith("/" + expected_asset), f"Unexpected deno URL: {urls}")

        with tempfile.TemporaryDirectory() as tmp:
            fake_home = os.path.join(tmp, "home")
            deno_dir = os.path.join(fake_home, ".deno", "bin")
            fake_coapp = os.path.join(tmp, "coapp")
            os.makedirs(deno_dir, exist_ok=True)
            os.makedirs(fake_coapp, exist_ok=True)
            for plat in ("win32", "darwin", "linux"):
                with mock.patch.object(sys, "platform", plat), \
                     mock.patch("os.path.expanduser", side_effect=lambda p, fh=fake_home: p.replace("~", fh)):
                    env = platform_bins.build_subprocess_env(fake_coapp)
                    norm_parts = [os.path.normpath(p) for p in env["PATH"].split(os.pathsep) if p]
                    self.assertIn(os.path.normpath(deno_dir), norm_parts)
                    self.assertIn(os.path.normpath(fake_coapp), norm_parts)

                    # Verify ensure_companion_dependencies checks deno on all OSes and downloads when missing
                    with mock.patch.object(install_coapp, "COAPP_DIR", fake_coapp), \
                         mock.patch.object(platform_bins, "find_tool", side_effect=["yt-dlp", "ffmpeg", None]), \
                         mock.patch.object(platform_bins, "download_deno_binary", return_value=os.path.join(fake_coapp, "deno")) as dl_deno, \
                         mock.patch("sys.stdin") as mock_stdin:
                        mock_stdin.isatty.return_value = False
                        install_coapp.ensure_companion_dependencies()
                        dl_deno.assert_called_once()

    def test_coapp_ytdlp_resolution_sort_and_format_spec(self):
        import coapp
        captured_cmds = []

        class FakeProc:
            def __init__(self):
                self.stdout = io.StringIO(
                    "[youtube] [jsc:deno] Solving JS challenges using deno\n"
                    "[download] Destination: vid.f400.mp4\n"
                    "[download]  50.0% of 100.0MiB at 5.00MiB/s ETA 00:10\n"
                    "[download] Destination: aud.f140.m4a\n"
                    "[download]  50.0% of 10.0MiB at 2.00MiB/s ETA 00:02\n"
                    "[Merger] Merging formats into \"out.mp4\"\n"
                )
                self.returncode = 0
            def wait(self):
                return 0

        def fake_popen(cmd, **kwargs):
            captured_cmds.append(list(cmd))
            return FakeProc()

        sent_msgs = []
        with mock.patch.object(coapp, "find_ytdlp", return_value="/usr/bin/yt-dlp"), \
             mock.patch.object(coapp, "find_ffmpeg", return_value="/usr/bin/ffmpeg"), \
             mock.patch.object(coapp, "send_message", side_effect=lambda m: sent_msgs.append(m)), \
             mock.patch.object(coapp.subprocess, "Popen", side_effect=fake_popen):
            coapp.handle_ytdlp_download({
                "jobId": "job-4k",
                "url": "https://www.youtube.com/watch?v=LXb3EKWsInQ",
                "quality": "2160",
                "filename": "test_4k.mp4",
            })
            coapp.handle_ytdlp_download({
                "jobId": "job-1080",
                "url": "https://www.youtube.com/watch?v=LXb3EKWsInQ",
                "quality": "1080",
                "filename": "test_1080.mp4",
            })

        self.assertEqual(len(captured_cmds), 2)
        cmd_4k, cmd_1080 = captured_cmds
        self.assertEqual(cmd_4k[cmd_4k.index("-f") + 1], "bestvideo[height<=2160]+bestaudio/best[height<=2160]/best")
        self.assertEqual(cmd_4k[cmd_4k.index("-S") + 1], "res:2160,ext:mp4:m4a")
        self.assertEqual(cmd_1080[cmd_1080.index("-f") + 1], "bestvideo[height<=1080]+bestaudio/best[height<=1080]/best")
        self.assertEqual(cmd_1080[cmd_1080.index("-S") + 1], "res:1080,ext:mp4:m4a")
        pcts_4k = [m["percent"] for m in sent_msgs if m.get("jobId") == "job-4k" and m.get("status") == "progress"]
        self.assertTrue(len(pcts_4k) >= 4 and pcts_4k == sorted(pcts_4k), f"Non-monotonic progress: {pcts_4k}")
        self.assertIn(96, pcts_4k)

        with tempfile.TemporaryDirectory() as tmp:
            p1 = os.path.join(tmp, "video.mp4")
            with open(p1, "wb") as f:
                f.write(b"x")
            self.assertEqual(coapp.uniquify_output_path(p1), os.path.join(tmp, "video (1).mp4"))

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
