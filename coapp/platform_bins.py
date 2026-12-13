#!/usr/bin/env python3
"""
Cross-platform OS/architecture detection, binary resolution, and download helpers
for MediaSniff Companion App (Windows, macOS, and Linux).
"""
import gzip
import os
import platform
import shutil
import ssl
import subprocess
import sys
import urllib.request
import zipfile


def get_ssl_context():
    ctx = ssl.create_default_context()
    ctx.check_hostname = False
    ctx.verify_mode = ssl.CERT_NONE
    return ctx


def get_os_arch():
    """Return normalized (os_name, arch) tuple:
    os_name in {'win32', 'darwin', 'linux'}
    arch in {'x64', 'arm64', 'other'}
    """
    if sys.platform == "win32":
        os_name = "win32"
    elif sys.platform == "darwin":
        os_name = "darwin"
    else:
        os_name = "linux"

    machine = platform.machine().lower()
    if machine in ("x86_64", "amd64", "x64", "i386", "i686"):
        arch = "x64"
    elif machine in ("arm64", "aarch64", "arm64e"):
        arch = "arm64"
    else:
        arch = "other"

    return os_name, arch


def get_binary_name(base_name):
    """Return platform-appropriate binary filename (e.g. 'ffmpeg.exe' or 'ffmpeg')."""
    return f"{base_name}.exe" if os.name == "nt" else base_name


def get_extra_bin_dirs(coapp_dir=None):
    """Return common binary directories that GUI-launched browsers may omit from PATH."""
    dirs = []
    if coapp_dir:
        dirs.append(coapp_dir)
    if sys.executable:
        dirs.append(os.path.dirname(os.path.abspath(sys.executable)))
    if sys.platform == "win32":
        dirs.append(os.path.join(os.path.expanduser("~"), ".deno", "bin"))
    elif sys.platform == "darwin":
        dirs.extend([
            "/opt/homebrew/bin",
            "/usr/local/bin",
            "/opt/local/bin",
            os.path.expanduser("~/.deno/bin"),
            os.path.expanduser("~/.local/bin"),
        ])
    elif sys.platform != "win32":
        dirs.extend([
            os.path.expanduser("~/.deno/bin"),
            os.path.expanduser("~/.local/bin"),
            "/usr/local/bin",
            "/usr/bin",
            "/bin",
            "/snap/bin",
        ])
    # Deduplicate while preserving order
    seen = set()
    result = []
    for d in dirs:
        if d and d not in seen:
            seen.add(d)
            result.append(d)
    return result


def build_subprocess_env(coapp_dir=None):
    """Return an environment dict with common tool paths prepended for child processes."""
    env = os.environ.copy()
    extra = get_extra_bin_dirs(coapp_dir)
    current_path = env.get("PATH", "")
    parts = [p for p in current_path.split(os.pathsep) if p]
    for d in reversed(extra):
        if os.path.isdir(d) and d not in parts:
            parts.insert(0, d)
    env["PATH"] = os.pathsep.join(parts)
    env["PYTHONUNBUFFERED"] = "1"
    return env


def ensure_executable(path):
    """Ensure POSIX executable bits are set on non-Windows platforms."""
    if os.name != "nt" and os.path.exists(path):
        try:
            mode = os.stat(path).st_mode
            if not (mode & 0o111):
                os.chmod(path, mode | 0o755)
        except OSError:
            pass


def is_valid_binary_header(path):
    """Basic sanity check that a downloaded binary is an executable, not an HTML error page."""
    try:
        if not os.path.exists(path) or os.path.getsize(path) < 10000:
            return False
        with open(path, "rb") as f:
            head = f.read(16)
        if head.lstrip().startswith(b"<"):
            return False
        if sys.platform == "win32":
            return head.startswith(b"MZ")
        if sys.platform == "darwin":
            return head[:4] in (
                b"\xcf\xfa\xed\xfe",
                b"\xfe\xed\xfa\xcf",
                b"\xca\xfe\xba\xbe",
                b"\xbe\xba\xfe\xca",
                b"\xce\xfa\xed\xfe",
            ) or head.startswith(b"#!")
        # Linux ELF or script shebang
        return head.startswith(b"\x7fELF") or head.startswith(b"#!")
    except OSError:
        return False


def find_tool(base_name, coapp_dir):
    """Locate a companion binary (e.g. 'ffmpeg' or 'yt-dlp') locally, in PATH, or common dirs."""
    bin_name = get_binary_name(base_name)
    local_bin = os.path.join(coapp_dir, bin_name)
    if is_valid_binary_header(local_bin):
        ensure_executable(local_bin)
        return local_bin

    found = shutil.which(base_name)
    if found and os.path.exists(found):
        return found

    for d in get_extra_bin_dirs():
        candidate = os.path.join(d, bin_name)
        if os.path.isfile(candidate) and (os.name == "nt" or os.access(candidate, os.X_OK)):
            return candidate

    return None


def get_ffmpeg_download_urls():
    """Return ordered candidate gzipped ffmpeg-static URLs for the current OS and architecture."""
    os_name, arch = get_os_arch()
    platform_key = f"{os_name}-{arch}" if arch != "other" else f"{os_name}-x64"
    return [
        f"https://github.com/eugeneware/ffmpeg-static/releases/download/b6.0/ffmpeg-{platform_key}.gz",
        f"https://github.com/eugeneware/ffmpeg-static/releases/download/b5.0.1/{platform_key}.gz",
    ]


def get_ytdlp_download_urls():
    """Return ordered candidate yt-dlp release URLs for the current OS and architecture."""
    os_name, arch = get_os_arch()
    if os_name == "win32":
        return ["https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp.exe"]
    if os_name == "darwin":
        return [
            "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp_macos",
            "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp",
        ]
    # Linux
    if arch == "arm64":
        return [
            "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp_linux_aarch64",
            "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp",
        ]
    if arch == "x64":
        return [
            "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp_linux",
            "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp",
        ]
    return ["https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp"]


def get_deno_download_urls():
    """Return ordered candidate official Deno release zip URLs for the current OS and architecture."""
    os_name, arch = get_os_arch()
    if os_name == "win32":
        return ["https://github.com/denoland/deno/releases/latest/download/deno-x86_64-pc-windows-msvc.zip"]
    if os_name == "darwin":
        target = "aarch64-apple-darwin" if arch == "arm64" else "x86_64-apple-darwin"
        return [f"https://github.com/denoland/deno/releases/latest/download/deno-{target}.zip"]
    target = "aarch64-unknown-linux-gnu" if arch == "arm64" else "x86_64-unknown-linux-gnu"
    return [f"https://github.com/denoland/deno/releases/latest/download/deno-{target}.zip"]


def download_deno_binary(coapp_dir, progress_cb=None, log_fn=None):
    """Download and extract official Deno JS runtime binary into coapp_dir (for yt-dlp JS challenges)."""
    bin_name = get_binary_name("deno")
    output_bin = os.path.join(coapp_dir, bin_name)
    zip_path = os.path.join(coapp_dir, "deno.zip")
    ctx = get_ssl_context()

    for url in get_deno_download_urls():
        try:
            if log_fn:
                log_fn(f"Downloading Deno JS runtime from {url}...")
            if progress_cb:
                progress_cb(6, "Downloading Deno JS runtime...")

            req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
            with urllib.request.urlopen(req, context=ctx, timeout=90) as resp, open(zip_path, "wb") as out_f:
                shutil.copyfileobj(resp, out_f)

            if progress_cb:
                progress_cb(8, "Extracting Deno JS runtime...")

            extracted = False
            with zipfile.ZipFile(zip_path, "r") as zf:
                member = next((m for m in zf.namelist() if os.path.basename(m) == bin_name), None)
                if member:
                    with zf.open(member) as src_f, open(output_bin, "wb") as dst_f:
                        shutil.copyfileobj(src_f, dst_f)
                    extracted = True

            if extracted:
                ensure_executable(output_bin)
                if is_valid_binary_header(output_bin) and os.path.getsize(output_bin) > 1_000_000:
                    if log_fn:
                        log_fn(f"Deno JS runtime successfully installed to {output_bin}")
                    return output_bin

            if log_fn:
                log_fn(f"Downloaded Deno from {url} failed validation.")
            if os.path.exists(output_bin):
                os.remove(output_bin)
        except Exception as e:
            if log_fn:
                log_fn(f"Failed to download Deno from {url}: {e}")
            if os.path.exists(output_bin):
                try:
                    os.remove(output_bin)
                except OSError:
                    pass
        finally:
            if os.path.exists(zip_path):
                try:
                    os.remove(zip_path)
                except OSError:
                    pass

    return None


def download_ffmpeg_binary(coapp_dir, progress_cb=None, log_fn=None):
    """Download and extract platform-native static ffmpeg binary into coapp_dir."""
    output_bin = os.path.join(coapp_dir, get_binary_name("ffmpeg"))
    gz_path = os.path.join(coapp_dir, "ffmpeg.gz")
    ctx = get_ssl_context()

    for url in get_ffmpeg_download_urls():
        try:
            if log_fn:
                log_fn(f"Downloading FFmpeg static binary from {url}...")
            if progress_cb:
                progress_cb(81, "Downloading FFmpeg dependency...")

            req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
            with urllib.request.urlopen(req, context=ctx, timeout=60) as resp, open(gz_path, "wb") as out_f:
                shutil.copyfileobj(resp, out_f)

            if progress_cb:
                progress_cb(83, "Extracting FFmpeg binary...")

            with gzip.open(gz_path, "rb") as f_in, open(output_bin, "wb") as f_out:
                shutil.copyfileobj(f_in, f_out)

            ensure_executable(output_bin)
            if is_valid_binary_header(output_bin) and os.path.getsize(output_bin) > 500_000:
                if log_fn:
                    log_fn(f"FFmpeg dependency successfully downloaded to {output_bin}")
                return output_bin

            if log_fn:
                log_fn(f"Downloaded FFmpeg from {url} failed validation, trying next mirror...")
            if os.path.exists(output_bin):
                os.remove(output_bin)
        except Exception as e:
            if log_fn:
                log_fn(f"Failed to download FFmpeg from {url}: {e}")
            if os.path.exists(output_bin):
                try:
                    os.remove(output_bin)
                except OSError:
                    pass
        finally:
            if os.path.exists(gz_path):
                try:
                    os.remove(gz_path)
                except OSError:
                    pass

    return None


def download_ytdlp_binary(coapp_dir, progress_cb=None, log_fn=None):
    """Download platform-native yt-dlp binary into coapp_dir."""
    output_bin = os.path.join(coapp_dir, get_binary_name("yt-dlp"))
    ctx = get_ssl_context()

    for url in get_ytdlp_download_urls():
        try:
            if log_fn:
                log_fn(f"Downloading yt-dlp dependency from {url}...")
            if progress_cb:
                progress_cb(5, "Downloading yt-dlp dependency...")

            req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
            with urllib.request.urlopen(req, context=ctx, timeout=60) as resp, open(output_bin, "wb") as out_f:
                shutil.copyfileobj(resp, out_f)

            ensure_executable(output_bin)
            if is_valid_binary_header(output_bin) and os.path.getsize(output_bin) > 100_000:
                if log_fn:
                    log_fn(f"yt-dlp dependency successfully downloaded to {output_bin}")
                return output_bin

            if log_fn:
                log_fn(f"Downloaded yt-dlp from {url} failed validation, trying next mirror...")
            if os.path.exists(output_bin):
                os.remove(output_bin)
        except Exception as e:
            if log_fn:
                log_fn(f"Failed to download yt-dlp from {url}: {e}")
            if os.path.exists(output_bin):
                try:
                    os.remove(output_bin)
                except OSError:
                    pass

    return None


def get_downloads_dir():
    """Resolve user's Downloads directory safely across Windows, macOS, and Linux."""
    home = os.path.expanduser("~")
    if sys.platform not in ("win32", "darwin"):
        # Respect XDG user-dirs on Linux (e.g. localized Ubuntu desktops)
        xdg_tool = shutil.which("xdg-user-dir")
        if xdg_tool:
            try:
                res = subprocess.run(
                    [xdg_tool, "DOWNLOAD"],
                    stdout=subprocess.PIPE,
                    stderr=subprocess.DEVNULL,
                    text=True,
                    timeout=2,
                )
                cand = (res.stdout or "").strip()
                if cand and os.path.isabs(cand):
                    os.makedirs(cand, exist_ok=True)
                    return cand
            except Exception:
                pass
        user_dirs_file = os.path.join(home, ".config", "user-dirs.dirs")
        if os.path.isfile(user_dirs_file):
            try:
                with open(user_dirs_file, "r", encoding="utf-8", errors="ignore") as f:
                    for line in f:
                        line = line.strip()
                        if line.startswith("XDG_DOWNLOAD_DIR="):
                            val = line.split("=", 1)[1].strip().strip('"').strip("'")
                            val = val.replace("$HOME", home)
                            if val and os.path.isabs(val):
                                os.makedirs(val, exist_ok=True)
                                return val
            except Exception:
                pass

    downloads_dir = os.path.join(home, "Downloads")
    try:
        os.makedirs(downloads_dir, exist_ok=True)
        return downloads_dir
    except OSError:
        return home
