#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
default_python="$PWD/.venv/bin/python"
[[ -x "$PWD/.venv/Scripts/python.exe" ]] && default_python="$PWD/.venv/Scripts/python.exe"  # Windows venv layout
MUJOCRAFT_PYTHON="${MUJOCRAFT_PYTHON:-$default_python}"
if [[ ! -x "$MUJOCRAFT_PYTHON" ]]; then
    echo 'Missing build Python. Run bash scripts/setup.sh first.' >&2
    exit 1
fi
# Forward slashes: CMake treats backslashes in Windows paths as escapes.
MUJOCRAFT_MUJOCO_DIR=$("$MUJOCRAFT_PYTHON" -c 'import pathlib,mujoco; print(pathlib.Path(mujoco.__file__).parent.as_posix())')
# Project-local JDK: macOS bundle layout or a plain (Linux) layout; otherwise keep JAVA_HOME.
if [[ -d .tools/jdk/Contents/Home ]]; then
    export JAVA_HOME="$PWD/.tools/jdk/Contents/Home"
elif [[ -x .tools/jdk/bin/javac ]]; then
    export JAVA_HOME="$PWD/.tools/jdk"
fi
case "${1:-build}" in
    configure)
        cmake -S native -B build/native -DCMAKE_BUILD_TYPE=Release "-DMUJOCO_ROOT=$MUJOCRAFT_MUJOCO_DIR"
        ;;
    build)
        cmake --build build/native --config Release --parallel 2
        "$MUJOCRAFT_PYTHON" scripts/package-native.py
        ;;
    *) echo 'usage: build-native.sh configure|build' >&2; exit 2 ;;
esac
