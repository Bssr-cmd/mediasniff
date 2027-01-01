#!/usr/bin/env python3
import sys
import os
import json
import struct
import urllib.request
import subprocess
import tempfile
import shutil
import ssl
import uuid
import re
import signal
import threading
import time

sys.dont_write_bytecode = True

COAPP_DIR = os.path.dirname(os.path.abspath(__file__))
if COAPP_DIR not in sys.path:
    sys.path.insert(0, COAPP_DIR)

import platform_bins

# Windows binary stdio configuration to prevent newline translation corruption
if sys.platform == "win32":
    import msvcrt
    try:
        msvcrt.setmode(sys.stdin.fileno(), os.O_BINARY)
        msvcrt.setmode(sys.stdout.fileno(), os.O_BINARY)
    except Exception:
        pass

# Windows flag to suppress console window flashing for child processes
CREATE_NO_WINDOW = subprocess.CREATE_NO_WINDOW if sys.platform == "win32" else 0

# Ensure SSL doesn't block downloads due to self-signed certs or enterprise MITM proxies
ctx = ssl.create_default_context()
ctx.check_hostname = False
ctx.verify_mode = ssl.CERT_NONE

# Logging helper since we cannot use print() (it would corrupt stdio messaging)
LOG_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "coapp.log")

def sanitize_for_log(data):
    """Sanitize data before writing to log to ensure cookie values are never leaked."""
    if isinstance(data, dict):
        safe = {}
        for k, v in data.items():
            if k.lower() in ('cookies', 'cookie', 'auth', 'password', 'token'):
                safe[k] = f"<{len(str(v))} bytes redacted>"
            elif isinstance(v, dict):
                safe[k] = sanitize_for_log(v)
            else:
                safe[k] = v
        return safe
    return data

def log(msg):
    try:
        with open(LOG_FILE, "a", encoding="utf-8") as f:
            f.write(f"{msg}\n")
    except Exception:
        pass

log("--- MediaSniff Companion App Started ---")

# Thread safety locks and state tracking
send_lock = threading.Lock()
ACTIVE_PROCESSES = {}
ACTIVE_PROCESSES_LOCK = threading.Lock()
CANCELLED_JOBS = set()
CANCELLED_JOBS_LOCK = threading.Lock()
TEMP_COOKIE_FILES = set()
TEMP_COOKIE_FILES_LOCK = threading.Lock()

def register_process(job_id, proc):
    if not job_id:
        return
    with ACTIVE_PROCESSES_LOCK:
        ACTIVE_PROCESSES[job_id] = proc

def unregister_process(job_id):
    if not job_id:
        return
    with ACTIVE_PROCESSES_LOCK:
        ACTIVE_PROCESSES.pop(job_id, None)

def cancel_job(job_id):
    if not job_id:
        return
    with CANCELLED_JOBS_LOCK:
        CANCELLED_JOBS.add(job_id)
    with ACTIVE_PROCESSES_LOCK:
        proc = ACTIVE_PROCESSES.get(job_id)
    if proc:
        kill_process(proc)

def is_job_cancelled(job_id):
    if not job_id:
        return False
    with CANCELLED_JOBS_LOCK:
        return job_id in CANCELLED_JOBS

def kill_process(proc):
    if not proc:
        return
    try:
        if sys.platform == "win32":
            subprocess.run(
                ["taskkill", "/F", "/T", "/PID", str(proc.pid)],
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
                creationflags=CREATE_NO_WINDOW
            )
        else:
            try:
                pgid = os.getpgid(proc.pid)
                os.killpg(pgid, signal.SIGTERM)
                try:
                    proc.wait(timeout=1.5)
                except subprocess.TimeoutExpired:
                    os.killpg(pgid, signal.SIGKILL)
            except ProcessLookupError:
                pass
            except Exception:
                proc.terminate()
    except Exception as e:
        log(f"Error terminating process tree: {e}")
        try:
            proc.kill()
        except Exception:
            pass

def popen_platform_kwargs():
    kwargs = {"env": platform_bins.build_subprocess_env(COAPP_DIR)}
    if sys.platform == "win32":
        kwargs["creationflags"] = CREATE_NO_WINDOW
    else:
        kwargs["start_new_session"] = True
    return kwargs

def sanitize_filename(filename, default="download.mp4"):
    """Sanitize filename to prevent directory traversal and cross-platform illegal characters."""
    if not filename or not isinstance(filename, str):
        return default
    # Strip directory components
    filename = os.path.basename(filename)
    # Replace forbidden characters across Windows/macOS/Linux and control chars
    filename = re.sub(r'[<>:"/\\|?*\x00-\x1f]', '_', filename)
    # Strip trailing periods and spaces (forbidden by Windows filesystem)
    filename = filename.strip('. ')
    if len(filename) > 200:
        stem, ext = os.path.splitext(filename)
        filename = stem[: max(1, 200 - len(ext))].strip('. ') + ext
    return filename or default


def sanitize_subfolder(subfolder):
    """Sanitize a single folder name inside Downloads to prevent traversal."""
    if not subfolder or not isinstance(subfolder, str):
        return ""
    folder = re.sub(r'[<>:"/\\|?*\x00-\x1f]', '_', subfolder)
    folder = folder.strip('. ')
    if folder in ("", ".", ".."):
        return ""
    if len(folder) > 100:
        folder = folder[:100].strip('. ')
    return folder


def uniquify_output_path(path):
    """Append ' (N)' before extension if target file already exists on disk."""
    if not os.path.exists(path):
        return path
    base, ext = os.path.splitext(path)
    idx = 1
    while os.path.exists(f"{base} ({idx}){ext}"):
        idx += 1
    return f"{base} ({idx}){ext}"

def get_message():
    raw_length = sys.stdin.buffer.read(4)
    if not raw_length or len(raw_length) < 4:
        return None
    message_length = struct.unpack('@I', raw_length)[0]
    raw_data = bytearray()
    while len(raw_data) < message_length:
        chunk = sys.stdin.buffer.read(message_length - len(raw_data))
        if not chunk:
            return None
        raw_data.extend(chunk)
    return json.loads(raw_data.decode('utf-8'))

def send_message(message_content):
    encoded_content = json.dumps(message_content, separators=(',', ':')).encode('utf-8')
    with send_lock:
        sys.stdout.buffer.write(struct.pack('@I', len(encoded_content)))
        sys.stdout.buffer.write(encoded_content)
        sys.stdout.buffer.flush()

def download_file(url, filepath, label, start_pct, end_pct, custom_headers=None, job_id=None):
    log(f"Downloading {label} from {url[:80]}... to {filepath}")
    req_headers = {'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36'}
    if custom_headers and isinstance(custom_headers, dict):
        for hk, hv in custom_headers.items():
            req_headers[hk] = hv
    req = urllib.request.Request(url, headers=req_headers)
    
    with urllib.request.urlopen(req, context=ctx) as response:
        try:
            content_length = int(response.headers.get('content-length', 0))
        except (ValueError, TypeError):
            content_length = 0
            
        chunk_size = 1024 * 256
        downloaded = 0
        
        with open(filepath, 'wb') as out_file:
            while True:
                if job_id and is_job_cancelled(job_id):
                    raise Exception("Job cancelled by user")
                    
                chunk = response.read(chunk_size)
                if not chunk:
                    break
                out_file.write(chunk)
                downloaded += len(chunk)
                
                # Report progress
                mb_downloaded = downloaded / (1024 * 1024)
                if content_length > 0:
                    fraction = downloaded / content_length
                    pct = int(start_pct + fraction * (end_pct - start_pct))
                    mb_total = content_length / (1024 * 1024)
                    status_lbl = f"Downloading {label}: {mb_downloaded:.1f}MB / {mb_total:.1f}MB"
                else:
                    pct = start_pct
                    status_lbl = f"Downloading {label}: {mb_downloaded:.1f}MB"
                    
                msg_out = {
                    "status": "progress",
                    "percent": pct,
                    "statusLabel": status_lbl
                }
                if job_id:
                    msg_out["jobId"] = job_id
                send_message(msg_out)

def find_ffmpeg():
    found = platform_bins.find_tool("ffmpeg", COAPP_DIR)
    if found:
        log(f"Found FFmpeg: {found}")
    return found

def find_ffprobe():
    found = platform_bins.find_tool("ffprobe", COAPP_DIR)
    if found:
        log(f"Found FFprobe: {found}")
    return found

def verify_with_ffprobe(filepath):
    """Verify final media output with ffprobe when available."""
    if not filepath or not os.path.exists(filepath):
        return False, "Output file missing on disk"
    ffprobe_bin = find_ffprobe()
    if not ffprobe_bin:
        return True, None
    try:
        cmd = [
            ffprobe_bin,
            "-v", "error",
            "-show_entries", "format=duration,size:stream=codec_type,codec_name,width,height",
            "-of", "json",
            filepath
        ]
        proc = subprocess.run(
            cmd,
            stdin=subprocess.DEVNULL,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=10,
            **popen_platform_kwargs()
        )
        if proc.returncode != 0:
            err = (proc.stderr or "").strip() or f"ffprobe exit code {proc.returncode}"
            log(f"FFprobe verification failed for {filepath}: {err}")
            return False, err
        info = json.loads(proc.stdout or "{}")
        streams = info.get("streams") or []
        if not streams:
            return False, "FFprobe found no decodable video/audio streams"
        summary = ", ".join(f"{s.get('codec_type')}:{s.get('codec_name')}" for s in streams)
        log(f"FFprobe verified {filepath}: [{summary}]")
        return True, summary
    except Exception as e:
        log(f"FFprobe verification warning: {e}")
        return True, None

def auto_download_ffmpeg(job_id=None):
    log("Auto-downloading FFmpeg static binary dependency...")

    def _progress(pct, lbl):
        msg_dl = {"status": "progress", "percent": pct, "statusLabel": lbl}
        if job_id:
            msg_dl["jobId"] = job_id
        send_message(msg_dl)

    return platform_bins.download_ffmpeg_binary(COAPP_DIR, progress_cb=_progress, log_fn=log)

def find_ytdlp():
    found = platform_bins.find_tool("yt-dlp", COAPP_DIR)
    if found:
        log(f"Found yt-dlp: {found}")
    return found

def auto_download_ytdlp(job_id=None):
    log("Auto-downloading yt-dlp dependency...")

    def _progress(pct, lbl):
        msg_dl = {"status": "progress", "percent": pct, "statusLabel": lbl}
        if job_id:
            msg_dl["jobId"] = job_id
        send_message(msg_dl)

    return platform_bins.download_ytdlp_binary(COAPP_DIR, progress_cb=_progress, log_fn=log)

def handle_ytdlp_download(msg):
    job_id = msg.get("jobId") or msg.get("itemId")
    url = msg.get("url")
    raw_filename = msg.get("filename", "download.mp4")
    filename = sanitize_filename(raw_filename)
    cookies = msg.get("cookies")
    headers = msg.get("headers") or {}

    def report(status, percent=None, status_label=None, error=None, output_file=None):
        out = {"status": status}
        if job_id:
            out["jobId"] = job_id
        if percent is not None:
            out["percent"] = percent
        if status_label is not None:
            out["statusLabel"] = status_label
        if error is not None:
            out["error"] = error
        if output_file is not None:
            out["outputFile"] = output_file
        send_message(out)
    
    if not url:
        report("failed", status_label="Missing download URL", error="url is required")
        return
        
    with CANCELLED_JOBS_LOCK:
        CANCELLED_JOBS.discard(job_id)

    downloads_dir = platform_bins.get_downloads_dir()
    safe_sub = sanitize_subfolder(msg.get("subfolder"))
    target_dir = os.path.join(downloads_dir, safe_sub) if safe_sub else downloads_dir
    if safe_sub:
        os.makedirs(target_dir, exist_ok=True)
    output_path = uniquify_output_path(os.path.join(target_dir, filename))
    filename = os.path.basename(output_path)
    log(f"yt-dlp Output path: {output_path} (jobId: {job_id})")
    
    ytdlp_bin = find_ytdlp()
    if not ytdlp_bin:
        ytdlp_bin = auto_download_ytdlp(job_id=job_id)
        
    if not ytdlp_bin:
        log("yt-dlp not found and auto-download failed.")
        report("failed", status_label="yt-dlp dependency missing.", error="yt-dlp dependency missing.")
        return
        
    # We also need ffmpeg for yt-dlp to merge formats
    ffmpeg_bin = find_ffmpeg()
    if not ffmpeg_bin:
        ffmpeg_bin = auto_download_ffmpeg(job_id=job_id)

    audio_only = bool(msg.get("audioOnly"))
    quality = msg.get("quality") or msg.get("ytQuality")
    embed_subs = bool(msg.get("embedSubs"))
    sub_langs = [str(s).strip() for s in (msg.get("subLangs") or []) if str(s).strip()]
    all_audio = bool(msg.get("allAudio"))
    audio_langs = [str(a).strip() for a in (msg.get("audioLangs") or []) if str(a).strip()]

    sort_spec = "ext:mp4:m4a"
    qh_str = ""
    if quality:
        q_match = re.search(r'\d+', str(quality))
        if q_match:
            qh_str = f"[height<={int(q_match.group(0))}]"
            sort_spec = f"res:{int(q_match.group(0))},ext:mp4:m4a"

    if audio_only:
        if len(audio_langs) == 1 and audio_langs[0].lower() != "und":
            lang_b = audio_langs[0].split("-")[0]
            format_spec = f"bestaudio[language^={lang_b}][ext=m4a]/bestaudio[language^={lang_b}]/bestaudio[ext=m4a]/bestaudio/best"
        else:
            format_spec = "bestaudio[ext=m4a]/bestaudio/best"
        sort_spec = "acodec:aac,ext:m4a"
    elif all_audio:
        format_spec = f"bestvideo{qh_str}+mergeall[vcodec=none]/bestvideo{qh_str}+bestaudio/best{qh_str}/best"
    elif len(audio_langs) > 1:
        uniq_langs = []
        for al in audio_langs:
            lb = al.split("-")[0]
            if lb and lb.lower() != "und" and lb not in uniq_langs:
                uniq_langs.append(lb)
        if len(uniq_langs) > 1:
            aud_terms = "+".join(f"bestaudio[language^={lb}]" for lb in uniq_langs)
            format_spec = f"bestvideo{qh_str}+{aud_terms}/bestvideo{qh_str}+bestaudio[language^={uniq_langs[0]}]/bestvideo{qh_str}+bestaudio/best{qh_str}/best"
        else:
            format_spec = f"bestvideo{qh_str}+mergeall[vcodec=none]/bestvideo{qh_str}+bestaudio/best{qh_str}/best"
    elif len(audio_langs) == 1 and audio_langs[0].lower() != "und":
        lang_b = audio_langs[0].split("-")[0]
        format_spec = f"bestvideo{qh_str}+bestaudio[language^={lang_b}]/bestvideo{qh_str}+bestaudio/best{qh_str}/best"
    elif qh_str:
        format_spec = f"bestvideo{qh_str}+bestaudio/best{qh_str}/best"
    else:
        format_spec = "bestvideo+bestaudio/best"

    wants_subs = bool((embed_subs or len(sub_langs) > 0) and not audio_only)
    wants_mkv = bool(wants_subs or all_audio or len(audio_langs) > 1 or output_path.lower().endswith(".mkv"))
    if wants_mkv and not audio_only:
        merge_fmt = "mkv"
        if not output_path.lower().endswith(".mkv"):
            output_path = os.path.splitext(output_path)[0] + ".mkv"
            output_path = uniquify_output_path(output_path)
            filename = os.path.basename(output_path)
    else:
        merge_fmt = "webm" if output_path.lower().endswith(".webm") else "mp4"

    # Track pre-existing subtitle sidecars so we never delete files the user already had,
    # while ensuring newly downloaded .vtt/.srt files are embedded and never left loose in Downloads.
    out_dir = os.path.dirname(output_path)
    out_stem = os.path.splitext(os.path.basename(output_path))[0]
    preexisting_files = set()
    try:
        preexisting_files = set(os.listdir(out_dir))
    except Exception:
        pass

    sub_temp_dir = tempfile.mkdtemp(prefix=f"ms_ytdlp_{uuid.uuid4().hex[:8]}_")
    report("progress", percent=3, status_label="Starting yt-dlp (audio only)..." if audio_only else "Starting yt-dlp...")
    cmd = [
        ytdlp_bin,
        "--no-playlist",
        "--newline",
        "--socket-timeout", "15",
        "--retries", "2",
        "-P", f"temp:{sub_temp_dir}",
        "-f", format_spec,
        "-S", sort_spec,
    ]
    if all_audio or len(audio_langs) > 1:
        cmd.append("--audio-multistreams")
    if wants_subs:
        sub_lang_arg = ",".join(sub_langs) if sub_langs else "en.*,en"
        cmd.extend(["--write-subs", "--write-auto-subs", "--sub-langs", sub_lang_arg, "--sub-format", "srt/vtt/best"])
        if ffmpeg_bin:
            cmd.extend(["--convert-subs", "srt", "--embed-subs"])
        else:
            cmd.append("--embed-subs")
    if audio_only:
        lower_out = output_path.lower()
        if lower_out.endswith(".mp3"):
            audio_ext = "mp3"
        elif lower_out.endswith(".opus"):
            audio_ext = "opus"
        elif lower_out.endswith(".ogg"):
            audio_ext = "vorbis"
        else:
            audio_ext = "m4a"
        if ffmpeg_bin:
            cmd.extend(["-x", "--audio-format", audio_ext, "--audio-quality", "0", "--add-metadata"])
            # FFmpeg natively embeds thumbnails into m4a/mp3; yt-dlp uses mutagen for opus/vorbis
            has_mutagen = False
            try:
                if os.path.basename(ytdlp_bin).lower().startswith("yt-dlp"):
                    # PyInstaller standalone yt-dlp binaries on Win/macOS/Linux bundle mutagen;
                    # system Python wrapper scripts need an import check
                    if sys.platform == "win32" or not os.path.isfile(ytdlp_bin):
                        has_mutagen = True
                    else:
                        with open(ytdlp_bin, "rb") as _yf:
                            has_mutagen = not _yf.read(2) == b"#!"
                if not has_mutagen:
                    import importlib.util
                    has_mutagen = importlib.util.find_spec("mutagen") is not None
            except Exception:
                has_mutagen = False
            if audio_ext in ("m4a", "mp3") or has_mutagen:
                cmd.extend(["--embed-thumbnail", "--convert-thumbnails", "jpg"])
    else:
        cmd.extend(["--merge-output-format", merge_fmt])
    cmd.extend(["-o", output_path])
    if sys.platform == 'win32':
        cmd.append("--windows-filenames")

    if ffmpeg_bin:
        ffmpeg_dir = os.path.dirname(ffmpeg_bin) if os.path.isabs(ffmpeg_bin) else None
        if ffmpeg_dir:
            cmd.extend(["--ffmpeg-location", ffmpeg_dir])
        elif os.path.isabs(ffmpeg_bin):
            cmd.extend(["--ffmpeg-location", ffmpeg_bin])

    # Headers delegation
    if isinstance(headers, dict):
        if headers.get("User-Agent"):
            cmd.extend(["--user-agent", headers["User-Agent"]])
        if headers.get("Referer"):
            cmd.extend(["--referer", headers["Referer"]])

    # Temporary Netscape cookie delegation
    cookie_file = None
    if cookies and isinstance(cookies, str) and cookies.strip():
        try:
            cookie_file = os.path.join(tempfile.gettempdir(), f"ms_cookies_{uuid.uuid4().hex}.txt")
            with open(cookie_file, "w", encoding="utf-8") as f:
                f.write(cookies)
            if os.name != "nt":
                os.chmod(cookie_file, 0o600)
            with TEMP_COOKIE_FILES_LOCK:
                TEMP_COOKIE_FILES.add(cookie_file)
            cmd.extend(["--cookies", cookie_file])
            log(f"Injected temporary cookie jar ({len(cookies)} bytes) for jobId: {job_id}")
        except Exception as ce:
            log(f"Failed to create temporary cookie file: {ce}")

    deno_bin = platform_bins.find_tool("deno", COAPP_DIR)
    if deno_bin:
        log(f"Found deno JS runtime: {deno_bin}")
    elif "youtube.com" in url.lower() or "youtu.be" in url.lower():
        log("WARNING: deno JS runtime not found in coapp/, PATH, or ~/.deno/bin; yt-dlp YouTube challenge solving may fail.")

    cmd.append(url)
    log(f"Executing: {' '.join(cmd)}")
    
    try:
        process = subprocess.Popen(
            cmd,
            stdin=subprocess.DEVNULL,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            bufsize=1,
            universal_newlines=True,
            encoding='utf-8',
            errors='replace',
            **popen_platform_kwargs()
        )
        register_process(job_id, process)
        report("progress", percent=5, status_label="Fetching YouTube formats...")

        progress_pattern = re.compile(r'\[download\]\s+([0-9.]+)%')
        speed_pattern = re.compile(r'\bat\s+([^\s]+/s)')
        last_output_lines = []
        track_num = 0
        last_reported_pct = 5
        last_reported_ts = 0.0

        for line in iter(process.stdout.readline, ''):
            clean_line = line.strip()
            if clean_line:
                last_output_lines.append(clean_line)
                if len(last_output_lines) > 10:
                    last_output_lines.pop(0)

            if track_num == 0:
                if "Solving JS challenges" in clean_line:
                    if last_reported_pct < 8:
                        last_reported_pct = 8
                        report("progress", percent=8, status_label="Solving YouTube JS challenge...")
                    continue
                if "Downloading m3u8 information" in clean_line or "Downloading 1 format" in clean_line:
                    if last_reported_pct < 10:
                        last_reported_pct = 10
                        report("progress", percent=10, status_label="Starting stream download...")
                    continue

            if clean_line.startswith("[download] Destination:"):
                track_num += 1
                pct_base = 12 if track_num == 1 else 82
                if pct_base > last_reported_pct:
                    last_reported_pct = pct_base
                    lbl = "Downloading video..." if track_num == 1 else "Downloading audio..."
                    report("progress", percent=pct_base, status_label=lbl)
                continue

            if "[Merger]" in clean_line or "Merging formats into" in clean_line:
                if last_reported_pct < 96:
                    last_reported_pct = 96
                    report("progress", percent=96, status_label="Muxing audio & video (FFmpeg)...")
                continue

            match = progress_pattern.search(line)
            if match:
                try:
                    pct = float(match.group(1))
                    if track_num <= 1:
                        overall = int(12 + pct * 0.70)  # video: 12% -> 82%
                        stage_lbl = f"Downloading video: {pct:.0f}%"
                    else:
                        overall = int(82 + pct * 0.13)  # audio: 82% -> 95%
                        stage_lbl = f"Downloading audio: {pct:.0f}%"
                    overall = max(last_reported_pct, min(95, overall))
                    now = time.time()
                    if overall > last_reported_pct or (now - last_reported_ts) >= 0.4:
                        last_reported_pct = overall
                        last_reported_ts = now
                        sp_m = speed_pattern.search(clean_line)
                        out_msg = {
                            "status": "progress",
                            "percent": overall,
                            "statusLabel": stage_lbl,
                        }
                        if sp_m:
                            out_msg["speedLabel"] = sp_m.group(1)
                        if job_id:
                            out_msg["jobId"] = job_id
                        send_message(out_msg)
                except Exception:
                    pass
        
        process.wait()
        
        if is_job_cancelled(job_id):
            log(f"yt-dlp job {job_id} was cancelled, suppressing exit report.")
            return
            
        if process.returncode == 0:
            ok, probe_info = verify_with_ffprobe(output_path)
            if not ok:
                log(f"yt-dlp output failed FFprobe validation (jobId: {job_id}): {probe_info}")
                report("failed", status_label=f"Output validation failed: {probe_info}", error=probe_info)
                return
            log(f"yt-dlp download completed successfully! (jobId: {job_id})")
            saved_rel = f"{safe_sub}/{filename}" if safe_sub else filename
            report("complete", status_label=f"Saved to Downloads/{saved_rel}", output_file=output_path)
        else:
            error_detail = next((l for l in reversed(last_output_lines) if "ERROR" in l.upper()), None)
            if not error_detail and last_output_lines:
                error_detail = last_output_lines[-1]
            error_msg = error_detail or f"yt-dlp exit code {process.returncode}"
            if not deno_bin:
                joined_out = " ".join(last_output_lines).lower()
                if "challenge solving failed" in joined_out or "js runtimes: none" in joined_out or "requested format is not available" in joined_out:
                    install_cmd = (
                        "irm https://deno.land/install.ps1 | iex (or re-run coapp\\install.bat)"
                        if sys.platform == "win32"
                        else "brew install deno or curl -fsSL https://deno.land/install.sh | sh"
                        if sys.platform == "darwin"
                        else "curl -fsSL https://deno.land/install.sh | sh (or re-run bash coapp/install.sh)"
                    )
                    error_msg = f"{error_msg} (Deno JS runtime missing — install via: {install_cmd})"
            log(f"yt-dlp failed with exit code {process.returncode} (jobId: {job_id}): {error_msg}")
            report("failed", status_label=f"yt-dlp failed: {error_msg}", error=error_msg)
            
    except Exception as e:
        if is_job_cancelled(job_id):
            log(f"yt-dlp job {job_id} cancelled during exception: {e}")
            return
        log(f"yt-dlp task error: {e} (jobId: {job_id})")
        report("failed", status_label=f"yt-dlp Error: {str(e)}", error=str(e))
    finally:
        unregister_process(job_id)
        # Clean up any loose sidecar subtitle/thumbnail files created during this job
        if wants_subs or audio_only:
            sidecar_exts = (".vtt", ".srt", ".ass", ".ssa", ".ttml", ".srv1", ".srv2", ".srv3", ".lrc", ".json3", ".jpg", ".jpeg", ".png", ".webp")
            try:
                for entry in os.listdir(out_dir):
                    if entry in preexisting_files:
                        continue
                    low = entry.lower()
                    if entry.startswith(out_stem) and low.endswith(sidecar_exts):
                        sidecar = os.path.join(out_dir, entry)
                        try:
                            os.remove(sidecar)
                            log(f"Removed sidecar file after embed: {entry}")
                        except Exception as s_err:
                            log(f"Warning: could not remove sidecar {entry}: {s_err}")
            except Exception:
                pass
        if sub_temp_dir and os.path.exists(sub_temp_dir):
            try:
                import shutil
                shutil.rmtree(sub_temp_dir, ignore_errors=True)
            except Exception:
                pass
        # Secure cleanup: delete temporary cookie file immediately upon completion/failure
        if cookie_file:
            with TEMP_COOKIE_FILES_LOCK:
                TEMP_COOKIE_FILES.discard(cookie_file)
            if os.path.exists(cookie_file):
                try:
                    os.remove(cookie_file)
                    log(f"Cleaned up temporary cookie jar for jobId: {job_id}")
                except Exception as d_err:
                    log(f"Warning: Failed to remove temp cookie file: {d_err}")

def handle_download_and_mux(msg):
    job_id = msg.get("jobId") or msg.get("itemId")
    video_url = msg.get("videoUrl")
    audio_url = msg.get("audioUrl")
    raw_filename = msg.get("filename", "download.mp4")
    filename = sanitize_filename(raw_filename)
    headers = msg.get("headers") or {}

    def report(status, percent=None, status_label=None, error=None, output_file=None):
        out = {"status": status}
        if job_id:
            out["jobId"] = job_id
        if percent is not None:
            out["percent"] = percent
        if status_label is not None:
            out["statusLabel"] = status_label
        if error is not None:
            out["error"] = error
        if output_file is not None:
            out["outputFile"] = output_file
        send_message(out)
    
    if not video_url:
        report("failed", status_label="Missing video URL", error="videoUrl is required")
        return
        
    with CANCELLED_JOBS_LOCK:
        CANCELLED_JOBS.discard(job_id)

    # Resolve user Downloads folder across Windows, macOS, and Linux
    downloads_dir = platform_bins.get_downloads_dir()
    output_path = os.path.join(downloads_dir, filename)
    log(f"Output path resolved: {output_path} (jobId: {job_id})")
    
    uid = uuid.uuid4().hex
    temp_video = os.path.join(tempfile.gettempdir(), f"ms_temp_video_{uid}.mp4")
    temp_audio = os.path.join(tempfile.gettempdir(), f"ms_temp_audio_{uid}.m4a")
    
    try:
        # 1. Download video
        download_file(video_url, temp_video, "video", 5, 50, custom_headers=headers, job_id=job_id)
        
        # 2. Download audio if present
        if audio_url:
            try:
                download_file(audio_url, temp_audio, "audio", 50, 80, custom_headers=headers, job_id=job_id)
            except Exception as audio_err:
                if is_job_cancelled(job_id):
                    return
                log(f"Audio download failed: {audio_err}")
                raise Exception(f"Audio download failed: {audio_err}")
        
        if is_job_cancelled(job_id):
            return
            
        # 3. Locate FFmpeg
        ffmpeg_bin = find_ffmpeg()
        if not ffmpeg_bin:
            ffmpeg_bin = auto_download_ffmpeg(job_id=job_id)
            
        if not ffmpeg_bin:
            log("FFmpeg not found and auto-download failed! Falling back to raw video copying.")
            if not audio_url:
                shutil.move(temp_video, output_path)
                report("complete", status_label=f"Saved: {filename}")
                return
            else:
                raise Exception("FFmpeg not found on host system and auto-download failed. Merging requires FFmpeg.")
                
        # 4. Mux tracks natively using FFmpeg
        report("progress", percent=85, status_label="Muxing tracks natively (FFmpeg)...")
        
        cmd = [ffmpeg_bin]
        if audio_url:
            cmd += ["-i", temp_video, "-i", temp_audio, "-c", "copy", "-y", output_path]
        else:
            cmd += ["-i", temp_video, "-c", "copy", "-y", output_path]
            
        log(f"Executing: {' '.join(cmd)}")
        proc = subprocess.Popen(
            cmd,
            stdin=subprocess.DEVNULL,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            encoding='utf-8',
            errors='replace',
            **popen_platform_kwargs()
        )
        register_process(job_id, proc)
        stdout, stderr = proc.communicate()
        unregister_process(job_id)
        
        if is_job_cancelled(job_id):
            log(f"Download/Mux job {job_id} cancelled during FFmpeg muxing.")
            return
            
        if proc.returncode != 0:
            log(f"FFmpeg copy failed: {stderr}. Retrying with auto-encoding...")
            # Fallback: copy video, transcode audio to aac
            cmd_fallback = [ffmpeg_bin]
            if audio_url:
                cmd_fallback += ["-i", temp_video, "-i", temp_audio, "-c:v", "copy", "-c:a", "aac", "-strict", "experimental", "-y", output_path]
            else:
                cmd_fallback += ["-i", temp_video, "-c:v", "copy", "-y", output_path]
                
            log(f"Executing fallback: {' '.join(cmd_fallback)}")
            proc_fallback = subprocess.Popen(
                cmd_fallback,
                stdin=subprocess.DEVNULL,
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                text=True,
                encoding='utf-8',
                errors='replace',
                **popen_platform_kwargs()
            )
            register_process(job_id, proc_fallback)
            stdout, stderr = proc_fallback.communicate()
            unregister_process(job_id)
            
            if is_job_cancelled(job_id):
                return
                
            if proc_fallback.returncode != 0:
                log(f"FFmpeg failed with exit code {proc_fallback.returncode}. Error: {stderr}")
                err_snippet = (stderr or "").strip().splitlines()[-1] if stderr else f"Exit code {proc_fallback.returncode}"
                raise Exception(f"FFmpeg muxing failed: {err_snippet}")
            
        ok, probe_info = verify_with_ffprobe(output_path)
        if not ok:
            raise Exception(f"Output validation failed: {probe_info}")
        log(f"Lossless muxing completed successfully! (jobId: {job_id})")
        report("complete", status_label=f"Saved to Downloads: {filename}", output_file=output_path)
        
    except Exception as e:
        if is_job_cancelled(job_id):
            log(f"Download/Mux job {job_id} was cancelled, suppressing failure report.")
            return
        log(f"Download/Mux task error: {e} (jobId: {job_id})")
        report("failed", status_label=f"Host Error: {str(e)}", error=str(e))
        
    finally:
        unregister_process(job_id)
        # Clean up temp files
        for f in (temp_video, temp_audio):
            if os.path.exists(f):
                try:
                    os.remove(f)
                except Exception:
                    pass

def handle_fetch_playlist(msg):
    job_id = msg.get("jobId") or msg.get("itemId")
    url = msg.get("url")
    cookies = msg.get("cookies")

    def report(status, status_label=None, error=None, playlist=None):
        out = {"status": status}
        if job_id:
            out["jobId"] = job_id
        if status_label is not None:
            out["statusLabel"] = status_label
        if error is not None:
            out["error"] = error
        if playlist is not None:
            out["playlist"] = playlist
        send_message(out)

    if not url:
        report("failed", status_label="Missing playlist URL", error="url is required")
        return

    ytdlp_bin = find_ytdlp()
    if not ytdlp_bin:
        ytdlp_bin = auto_download_ytdlp(job_id=job_id)
    if not ytdlp_bin:
        report("failed", status_label="yt-dlp is not available", error="yt-dlp not found")
        return

    cookie_file = None
    try:
        cmd = [
            ytdlp_bin,
            "--flat-playlist",
            "-J",
            "--no-warnings",
            "--playlist-end", "150",
        ]
        if cookies:
            cookie_file = os.path.join(tempfile.gettempdir(), f"ms_pl_cookies_{uuid.uuid4().hex}.txt")
            with open(cookie_file, "w", encoding="utf-8") as cf:
                cf.write(cookies)
            try:
                os.chmod(cookie_file, 0o600)
            except Exception:
                pass
            with TEMP_COOKIE_FILES_LOCK:
                TEMP_COOKIE_FILES.add(cookie_file)
            cmd.extend(["--cookies", cookie_file])
        cmd.append(url)

        proc = subprocess.run(
            cmd,
            stdin=subprocess.DEVNULL,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=45,
            **popen_platform_kwargs()
        )
        if proc.returncode != 0 or not (proc.stdout or "").strip():
            err_msg = (proc.stderr or "").strip().splitlines()[-1] if proc.stderr else f"Exit code {proc.returncode}"
            report("failed", status_label=f"Playlist fetch failed: {err_msg}", error=err_msg)
            return

        root = json.loads(proc.stdout)
        entries = root.get("entries") or []
        videos = []
        seen = set()
        for entry in entries:
            if not isinstance(entry, dict):
                continue
            vid = str(entry.get("id") or "").strip()
            if len(vid) != 11 or vid in seen:
                continue
            seen.add(vid)
            title = str(entry.get("title") or "").strip() or f"YouTube Video {vid}"
            if title in ("[Deleted video]", "[Private video]"):
                continue
            channel = (entry.get("uploader") or entry.get("channel") or "").strip() or None
            dur = int(entry.get("duration") or 0)
            videos.append({
                "videoId": vid,
                "url": f"https://www.youtube.com/watch?v={vid}",
                "title": title,
                "channel": channel,
                "durationSec": dur,
                "thumbnailUrl": f"https://i.ytimg.com/vi/{vid}/hqdefault.jpg",
                "index": len(videos) + 1,
            })

        if not videos:
            report("failed", status_label="No downloadable videos found in playlist", error="empty playlist")
            return

        playlist = {
            "playlistId": str(root.get("id") or ""),
            "url": str(root.get("webpage_url") or url),
            "title": str(root.get("title") or "YouTube Playlist").strip(),
            "author": (root.get("uploader") or root.get("channel") or "").strip() or None,
            "videos": videos,
        }
        report("complete", status_label=f"Loaded {len(videos)} playlist videos", playlist=playlist)
    except Exception as e:
        report("failed", status_label=f"Playlist fetch error: {e}", error=str(e))
    finally:
        if cookie_file:
            with TEMP_COOKIE_FILES_LOCK:
                TEMP_COOKIE_FILES.discard(cookie_file)
            if os.path.exists(cookie_file):
                try:
                    os.remove(cookie_file)
                except Exception:
                    pass


def main():
    while True:
        try:
            msg = get_message()
            if msg is None:
                log("Stdin closed, exiting host.")
                break
                
            log(f"Received message: {json.dumps(sanitize_for_log(msg))}")
            action = msg.get("action")
            job_id = msg.get("jobId") or msg.get("itemId")
            
            if action == "ping":
                resp = {"status": "pong"}
                if job_id:
                    resp["jobId"] = job_id
                send_message(resp)
            elif action == "ytdlp_download":
                t = threading.Thread(target=handle_ytdlp_download, args=(msg,), daemon=True)
                t.start()
            elif action == "download_and_mux":
                t = threading.Thread(target=handle_download_and_mux, args=(msg,), daemon=True)
                t.start()
            elif action == "fetch_playlist":
                t = threading.Thread(target=handle_fetch_playlist, args=(msg,), daemon=True)
                t.start()
            elif action == "cancel":
                target_job = msg.get("jobId") or msg.get("itemId")
                log(f"Processing cancel request for jobId: {target_job}")
                if target_job:
                    cancel_job(target_job)
                resp = {"status": "cancelled", "statusLabel": "Job cancelled"}
                if target_job:
                    resp["jobId"] = target_job
                send_message(resp)
            else:
                resp = {"status": "failed", "statusLabel": "Unknown action: " + str(action)}
                if job_id:
                    resp["jobId"] = job_id
                send_message(resp)
                
        except Exception as e:
            log(f"Main loop error: {e}")
            break

    # Clean up all active child processes and ephemeral cookie files on exit
    with ACTIVE_PROCESSES_LOCK:
        for jid, p in list(ACTIVE_PROCESSES.items()):
            try:
                kill_process(p)
            except Exception:
                pass
    with TEMP_COOKIE_FILES_LOCK:
        for cf in list(TEMP_COOKIE_FILES):
            try:
                if os.path.exists(cf):
                    os.remove(cf)
                    log(f"Cleaned up temporary cookie jar on exit: {cf}")
            except Exception:
                pass
        TEMP_COOKIE_FILES.clear()

if __name__ == '__main__':
    main()
