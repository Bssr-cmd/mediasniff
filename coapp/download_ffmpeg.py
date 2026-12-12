#!/usr/bin/env python3
"""
Cross-platform FFmpeg static binary downloader for MediaSniff Companion App.
"""
import os
import sys

sys.dont_write_bytecode = True

COAPP_DIR = os.path.dirname(os.path.abspath(__file__))
if COAPP_DIR not in sys.path:
    sys.path.insert(0, COAPP_DIR)

import platform_bins


def download_ffmpeg():
    bin_name = platform_bins.get_binary_name("ffmpeg")
    output_bin = os.path.join(COAPP_DIR, bin_name)

    if platform_bins.is_valid_binary_header(output_bin):
        platform_bins.ensure_executable(output_bin)
        print(f"{bin_name} is already present at {output_bin}.")
        return output_bin

    os_name, arch = platform_bins.get_os_arch()
    print(f"Downloading compact FFmpeg static binary for {os_name} ({arch})...")
    result = platform_bins.download_ffmpeg_binary(
        COAPP_DIR,
        log_fn=lambda msg: print(f"  {msg}")
    )
    if result:
        print(f"Success! {bin_name} has been downloaded to {result}.")
    else:
        print("Error downloading FFmpeg for this platform.")
    return result


if __name__ == '__main__':
    download_ffmpeg()
