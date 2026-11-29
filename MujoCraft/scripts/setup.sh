#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p .tools
if [[ ! -x .tools/jdk/Contents/Home/bin/javac && ! -x .tools/jdk/bin/javac && ! -x "${JAVA_HOME:-/missing}/bin/javac" ]]; then
    if [[ "$(uname -s)" != Darwin || "$(uname -m)" != arm64 ]]; then
        echo 'For this platform, install JDK 21 and set JAVA_HOME. Automatic JDK setup targets macOS arm64.' >&2
        exit 1
    fi
    if [[ ! -f .tools/corretto21.tar.gz ]]; then
        curl --fail --location --retry 2 'https://corretto.aws/downloads/latest/amazon-corretto-21-aarch64-macos-jdk.tar.gz' -o .tools/corretto21.tar.gz.part
        mv .tools/corretto21.tar.gz.part .tools/corretto21.tar.gz
    fi
    mkdir -p .tools/jdk-extract
    tar -xzf .tools/corretto21.tar.gz -C .tools/jdk-extract
    for candidate in .tools/jdk-extract/*; do
        if [[ -x "$candidate/Contents/Home/bin/javac" ]]; then
            mv "$candidate" .tools/jdk
            break
        fi
    done
fi
if ! command -v uv >/dev/null; then
    echo 'Missing uv (https://docs.astral.sh/uv/). Install it, then rerun this script.' >&2
    exit 1
fi
uv venv --python 3.12 --allow-existing .venv
venv_python=.venv/bin/python
[[ -x .venv/Scripts/python.exe ]] && venv_python=.venv/Scripts/python.exe  # Windows venv layout
uv pip install --python "$venv_python" -r requirements-build.txt
chmod +x gradlew
echo 'Ready: ./gradlew build, ./gradlew runGametest, ./gradlew runClient'
