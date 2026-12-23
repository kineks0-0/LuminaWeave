#!/usr/bin/env python3
"""Build signed universal and arm64 APKs with the project's Kotlin toolchain."""

import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from zipfile import ZipFile


APP = Path(__file__).resolve().parents[1]
OUTPUT = APP / "build/release"
MODULE = Path("androidApp/module.yaml")


def build(project, version, variant, abis):
    wrapper = project / ("kotlin.bat" if os.name == "nt" else "kotlin")
    subprocess.run([wrapper, "build", "-m", "androidApp", "-p", "android", "-v", "release"],
                   cwd=project, check=True)
    apk = project / "build/tasks/_androidApp_buildAndroidRelease/gradle-project-release.apk"
    with ZipFile(apk) as archive:
        actual = {name.split("/")[1] for name in archive.namelist() if name.startswith("lib/") and name.endswith(".so")}
        if actual != abis:
            raise SystemExit(f"Unexpected ABIs for {variant}: {actual}")
        if not archive.getinfo("assets/dexopt/baseline.prof").file_size:
            raise SystemExit(f"Empty Baseline Profile for {variant}")
    target = OUTPUT / f"LuminaWeave-v{version}-{variant}.apk"
    shutil.copyfile(apk, target)
    print(target, flush=True)


def main():
    if not (APP / "key.properties").is_file():
        raise SystemExit("Configure app/key.properties before building release APKs.")
    OUTPUT.mkdir(parents=True, exist_ok=True)
    config = (APP / MODULE).read_text()
    version = re.search(r'versionName: "([^"]+)"', config).group(1)
    # Start clean because Kotlin CLI can reuse an APK after a profile-only change.
    with tempfile.TemporaryDirectory() as directory:
        project = Path(directory)
        for module in ("androidApp", "desktopApp", "plugin-sdk", "plugins", "shared"):
            shutil.copytree(APP / module, project / module, copy_function=shutil.copyfile)
        for name in ("project.yaml", "libs.versions.toml", "key.properties", "kotlin", "kotlin.bat"):
            shutil.copy(APP / name, project / name)
        build(project, version, "universal", {"arm64-v8a", "armeabi-v7a", "x86", "x86_64"})
        (project / MODULE).write_text(config.replace("  android:\n", "  android:\n    abiFilters: [ arm64-v8a ]\n", 1))
        build(project, version, "arm64-v8a", {"arm64-v8a"})


if __name__ == "__main__":
    main()
