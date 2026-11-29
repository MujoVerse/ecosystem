# Official GameController rules

MineArena embeds the upstream `game_controller_api` C ABI from
`RoboCup-HumanoidSoccerLeague/GameController`, version 7.0.0, pinned source commit
`64ce6bb2129893aa2eb9c14c278f93b987eab3ac` (MIT; see GAMECONTROLLER-LICENSE).
The upstream core owns transitions, timers, penalties, substitution, score,
halftime, extra time, and penalty shoot-outs. MineArena detects scene events and
submits legal actions; it does not reimplement the official state machine.

`../scripts/build-gamecontroller.sh` archives that commit from the local source
checkout into MineArena/build, builds only its API crate, and packages the library
as `natives/<os>-<arch>/<library>` (`macos-arm64`, `linux-x86_64`, `windows-x86_64`).
Set `GAMECONTROLLER_SOURCE` to a checkout containing the pinned commit. Rust/cargo,
libclang and the normal C/C++ toolchain are required. `minearena.gameControllerLibrary`
may override the native library path at runtime. The loader tries
`/natives/<os>-<arch>/<library>` first and then the older flat `/natives/<library>`.

Each library must be built on its target platform. To ship several platforms in
one jar, run `./gradlew stageGameController` on each build machine and copy the
resulting `native/prebuilt/<os>-<arch>/` directory to the release checkout.
`processResources` adds every staged platform under `natives/`; the platform built
on the current machine always replaces its staged copy. Built and tested:
macOS arm64, Linux x86_64 and Windows x86_64 (`game_controller_api.dll`, MSVC Rust
target, built from Git Bash in a `vcvars64` environment; see
`../../MujoCraft/docs/evidence/windows-x86_64/env.cmd`). On Windows, set `LIBCLANG_PATH`
to an LLVM `bin` directory for bindgen, and pin `CARGO_TARGET_X86_64_PC_WINDOWS_MSVC_LINKER`
to MSVC's `link.exe` when Git's `usr/bin/link.exe` precedes it on `PATH`.
On Linux, bindgen needs clang's builtin headers; if `libclang-common-*-dev` is
missing, set `BINDGEN_EXTRA_CLANG_ARGS=-I/usr/lib/gcc/x86_64-linux-gnu/<gcc>/include`.
The staged Linux library was built on Ubuntu 24.04 and requires glibc >= 2.34.

The public wire decoder supports RGme v19 (198 bytes) and v20 (158 bytes). The
embedded official core emits v20 and its true RGTD monitor channel separately.
Robot command gates use delayed RGme; HUD/referee geometry use true state. The
official PLAY observation delay is retained by default. No UDP listener is
started automatically, so an external GC application can coexist without port
3838/3939 ownership conflicts. External-GC authority and UDP transport are not
implemented by this embedded backend.

Accepted actions and simulation timestamps form a journal in the Minecraft save.
Loading reconstructs the exact pinned engine and replays these actions and timers.
The full internal upstream state is not copied into a second Java state machine.
