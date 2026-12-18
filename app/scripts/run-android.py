#!/usr/bin/env python3
"""Build and launch LuminaWeave on one Android device."""

import argparse
import os
from pathlib import Path
import shutil
import subprocess


APP = Path(__file__).resolve().parents[1]
APK = APP / "build/tasks/_androidApp_buildAndroidDebug/gradle-project-debug.apk"
ACTIVITY = "io.github.kineks0_0.luminaweave/.MainActivity"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("-s", "--serial", default=os.getenv("ANDROID_SERIAL"),
                        help="device serial from adb devices")
    args = parser.parse_args()

    adb = shutil.which("adb")
    if not adb:
        raise SystemExit("Add Android SDK platform-tools to PATH to use adb.")

    output = subprocess.check_output([adb, "devices"], text=True)
    devices = [line.split()[0] for line in output.splitlines() if line.endswith("\tdevice")]
    if args.serial and args.serial not in devices:
        raise SystemExit(f"Device {args.serial} is unavailable. Check adb devices.")
    if not devices:
        raise SystemExit("Connect an authorized device or start an Android emulator.")
    if not args.serial and len(devices) > 1:
        raise SystemExit("Select a device with -s SERIAL: " + ", ".join(devices))

    target = [adb, "-s", args.serial or devices[0]]
    kotlin = APP / ("kotlin.bat" if os.name == "nt" else "kotlin")
    subprocess.run([kotlin, "build", "-m", "androidApp", "-p", "android"], cwd=APP, check=True)
    subprocess.run([*target, "install", "-r", APK], check=True)
    # The launcher icons are activity aliases, which Amper 0.14.1 cannot resolve.
    subprocess.run([*target, "shell", "am", "start", "-W", "-n", ACTIVITY], check=True)


if __name__ == "__main__":
    try:
        main()
    except subprocess.CalledProcessError as error:
        raise SystemExit(error.returncode)
