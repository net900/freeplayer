"""Read-only, on-device playback check. Run after reproducing with the app still open.
Usage: python -I tools/playback-check.py D:/tools/android-sdk/platform-tools/adb.exe
"""
import argparse
import re
import subprocess
from pathlib import Path

PACKAGE = "cn.freeplayer.mini"
# Never print device output, stack traces, request parameters or arbitrary exception text.
SIGNALS = {
    "dns": "UnknownHostException",
    "timeout": "SocketTimeoutException|ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT",
    "connection": "ConnectException|NoRouteToHostException",
    "tls": "SSLHandshakeException|SSLPeerUnverifiedException|CertPathValidatorException",
    "http": "InvalidResponseCodeException|ERROR_CODE_IO_BAD_HTTP_STATUS",
    "read": "EOFException|ERROR_CODE_IO_UNSPECIFIED",
    "media_format": "ParserException|UnrecognizedInputFormatException|MalformedContainerException",
    "decoder": "DecoderInitializationException|MediaCodecVideoDecoderException|ERROR_CODE_DECODING_FAILED",
}


def summarize(log, memory, graphics):
    metrics = {"signals": [name for name, pattern in SIGNALS.items() if re.search(pattern, log)]}
    for key, pattern, data in [
        ("pss_kib", r"TOTAL PSS: +([0-9]+)", memory),
        ("ui_frames", r"Total frames rendered: +([0-9]+)", graphics),
        ("ui_janky", r"Janky frames: +([0-9]+)", graphics),
    ]:
        match = re.search(pattern, data)
        if match:
            metrics[key] = int(match[1])
    return metrics


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("adb", type=Path, help="Absolute path to installed Android SDK adb")
    tool = parser.parse_args().adb
    if (not tool.is_absolute() or not tool.is_file() or tool.name.lower() not in ("adb", "adb.exe")
            or tool.resolve().is_relative_to(Path(__file__).resolve().parents[1])):
        parser.error("Use an installed Android SDK outside the workspace.")

    def query(*args):
        result = subprocess.run([str(tool), "-d", *args], capture_output=True, timeout=12)
        if result.returncode:
            raise SystemExit("Connect one authorized USB phone and leave FreePlayer Mini open.")
        return result.stdout.decode(errors="replace").strip()

    pid = query("shell", "pidof", PACKAGE)
    if not re.fullmatch("[0-9]+", pid):
        raise SystemExit("Expected one active release app process.")
    metrics = summarize(
        query("logcat", "-d", "--pid=" + pid, "-t", "1500", "-v", "brief", "*:W"),
        query("shell", "dumpsys", "meminfo", pid),
        query("shell", "dumpsys", "gfxinfo", PACKAGE),
    )
    if query("shell", "pidof", PACKAGE) != pid:
        raise SystemExit("App restarted during capture; reproduce and repeat.")
    print(metrics)
    if not metrics["signals"]:
        print("No matching warnings in recent logs. This does not establish successful playback.")


if __name__ == "__main__":
    try:
        main()
    except (subprocess.TimeoutExpired, OSError):
        raise SystemExit("Could not read the USB device through the installed SDK.") from None
