#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
source_repo="${GAMECONTROLLER_SOURCE:-../robocup_ws/GameController}"
commit=64ce6bb2129893aa2eb9c14c278f93b987eab3ac
case "$(uname -s)" in
 Darwin) os=macos library=libgame_controller_api.dylib ;;
 Linux) os=linux library=libgame_controller_api.so ;;
 MINGW*|MSYS*|CYGWIN*) os=windows library=game_controller_api.dll ;;
 *) echo 'Build the official GameController library for this platform and set minearena.gameControllerLibrary.' >&2; exit 1 ;;
esac
case "$(uname -m)" in
 arm64|aarch64) arch=arm64 ;;
 x86_64|amd64) arch=x86_64 ;;
 *) echo "Unsupported architecture: $(uname -m)" >&2; exit 1 ;;
esac
# Resources: natives/<os>-<arch>/<library> plus one shared license (see native/README.md).
resources="$PWD/build/generated/gc-resources/natives"
output="$resources/$os-$arch"
mkdir -p build/gamecontroller-source
if [[ ! -f build/gamecontroller-source/.source-commit ]] || [[ "$(cat build/gamecontroller-source/.source-commit)" != "$commit" ]]; then
  git -C "$source_repo" archive "$commit" | tar -x -C build/gamecontroller-source
  printf '%s\n' "$commit" > build/gamecontroller-source/.source-commit
fi
cargo build --locked --release -p game_controller_api --manifest-path build/gamecontroller-source/Cargo.toml --target-dir "$PWD/build/gamecontroller-native"
# Generated directory only: drop stale flat-layout files from older builds.
rm -rf "$resources"
mkdir -p "$output"
cp "build/gamecontroller-native/release/$library" "$output/$library"
printf '%s\n' "$commit" > "$output/gamecontroller-source-commit.txt"
cp native/GAMECONTROLLER-LICENSE "$resources/GAMECONTROLLER-LICENSE"
