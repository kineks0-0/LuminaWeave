#!/usr/bin/env bash
set -euo pipefail

APP_DIR="$(cd "$(dirname "$0")/.." && pwd)"
PLUGINS_DIR="$APP_DIR/shared/composeResources/files/plugins"
OUT_DIR="$APP_DIR/build"
mkdir -p "$OUT_DIR"

if [ "$#" -eq 0 ]; then
  TARGETS=("luminaweave.tavern")
elif [ "$1" = "--all" ]; then
  TARGETS=()
  for dir in "$PLUGINS_DIR"/*; do
    [ -d "$dir" ] && TARGETS+=("$(basename "$dir")")
  done
else
  TARGETS=("$@")
fi

for id in "${TARGETS[@]}"; do
  dir="$PLUGINS_DIR/$id"
  manifest="$dir/manifest.json"
  if [ ! -f "$manifest" ]; then
    echo "错误：未找到插件清单 $manifest" >&2
    exit 1
  fi

  python3 - "$dir" "$OUT_DIR" <<'PY'
import json, os, shutil, subprocess, sys, zipfile

plugin_dir, out_dir = sys.argv[1], sys.argv[2]
manifest_path = os.path.join(plugin_dir, "manifest.json")
with open(manifest_path, "r", encoding="utf-8") as f:
    info = json.load(f)

plugin_id = info.get("id", "")
version = info.get("version", "")
entry = info.get("entry", "")
modules = info.get("modules", [])

if not plugin_id or not version or not entry:
    sys.exit(f"错误：{manifest_path} 缺少 id、version 或 entry")
if plugin_id != os.path.basename(plugin_dir):
    sys.exit(f"错误：清单 id ({plugin_id}) 与目录名不一致")
if not isinstance(modules, list) or any(
    not isinstance(m, str) or not m.endswith(".js") or "/" in m or "\\" in m or m == entry
    for m in modules
):
    sys.exit(f"错误：{manifest_path} 中的 modules 字段无效")
if len(set(modules)) != len(modules):
    sys.exit(f"错误：{manifest_path} 中的 modules 存在重复项")

scripts = [*modules, entry]
has_node = shutil.which("node") is not None
for name in scripts:
    path = os.path.join(plugin_dir, name)
    if not os.path.isfile(path):
        sys.exit(f"错误：缺少声明的脚本 {path}")
    if has_node:
        subprocess.run(["node", "--check", path], check=True)

zip_path = os.path.join(out_dir, f"{plugin_id}-{version}.zip")
files = ["manifest.json", *scripts]
with zipfile.ZipFile(zip_path, "w", compression=zipfile.ZIP_DEFLATED) as zf:
    for name in files:
        zf.write(os.path.join(plugin_dir, name), arcname=name)

size = os.path.getsize(zip_path)
print(f"已打包: {zip_path} ({size} bytes) -> {', '.join(files)}")
PY
done
