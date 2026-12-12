#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
SRC="$SCRIPT_DIR/qmi_helper.c"
OUT_DIR="$ROOT_DIR/app/src/main/jniLibs/arm64-v8a"
OUT_BIN="$OUT_DIR/libqmi_helper.so"
CC_BIN="${CC:-clang}"

mkdir -p "$OUT_DIR"

TMP_BASE="$(mktemp "${TMPDIR:-/tmp}/qmi_helper.XXXXXX")"
TMP_OBJ="${TMP_BASE}.o"
trap 'rm -f "$TMP_BASE" "$TMP_OBJ"' EXIT

echo "Compiling $SRC -> $OUT_BIN (CC=$CC_BIN) ..."
"$CC_BIN" -march=armv8-a -std=c99 -O2 -Wall -Wextra -Werror -fPIE -c "$SRC" -o "$TMP_OBJ"

if ! command -v patchelf >/dev/null 2>&1 && \
   "$CC_BIN" -march=armv8-a -fPIE -pie -Wl,--gc-sections -Wl,-z,max-page-size=16384 -s -### "$TMP_OBJ" -o "$OUT_BIN" 2>&1 | grep -q -- "-rpath="; then
    python3 - "$CC_BIN" "$TMP_OBJ" "$OUT_BIN" <<'PYEOF'
import shlex, subprocess, sys

cc_bin, obj_path, out_bin = sys.argv[1:4]
dry = subprocess.run(
    [cc_bin, "-march=armv8-a", "-fPIE", "-pie", "-Wl,--gc-sections",
     "-Wl,-z,max-page-size=16384", "-s", "-###", obj_path, "-o", out_bin],
    stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, check=True
)
ld_cmd = None
for line in dry.stdout.splitlines():
    toks = shlex.split(line.strip()) if line.strip() else []
    if toks and ("ld.lld" in toks[0] or toks[0].endswith("/ld")):
        ld_cmd = [t for t in toks if not t.startswith("-rpath=") and not t.startswith("--rpath=")]
        break
if not ld_cmd:
    raise SystemExit("Failed to extract linker invocation from clang -###")
subprocess.run(ld_cmd, check=True)
PYEOF
else
    "$CC_BIN" -march=armv8-a -fPIE -pie -Wl,--gc-sections -Wl,-z,max-page-size=16384 -s \
        "$TMP_OBJ" -o "$OUT_BIN"
    if command -v patchelf >/dev/null 2>&1; then
        patchelf --remove-rpath "$OUT_BIN"
    fi
fi

ls -lh "$OUT_BIN"
echo "=== readelf -d ($OUT_BIN) ==="
readelf -d "$OUT_BIN" | grep -E "NEEDED|RPATH|RUNPATH" || true
