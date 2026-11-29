# Native runtime

`bridge.cpp` is the JNI bridge (`libmujocraft`). `CMakeLists.txt` links it
against the `libmujoco` shipped in the pinned `mujoco` pip wheel
(`requirements-build.txt`, currently 3.8.0). `scripts/package-native.py` copies
the bridge, that exact `libmujoco`, its licenses and a `manifest.properties` to
`build/generated/native-resources/natives/<os>-<arch>/`. At runtime
`NativeLoader` picks `natives/<os>-<arch>/` from the jar.

Platform names: `macos-arm64`, `linux-x86_64`, `windows-x86_64`.

## Multi-platform jars

Native code must be built on its target platform. Outputs from other machines
are staged in `native/prebuilt/<os>-<arch>/`. `processResources` copies every
staged platform into `natives/`, except the platform of the current machine:
that one always comes from the local build. `verifyPrebuiltNatives` rejects a
staged directory without a manifest, without its listed libraries, or with a
MuJoCo version other than the pinned one.

Entity-collision bridges carry `bridgeApi=3` and `bridgeSourceSha256` (SHA-256 of
`bridge.cpp` followed by `CMakeLists.txt`). Resource packaging excludes stale
platforms and removes their obsolete generated resources; it never packages a
bridge with different source or an older JNI API. `verifyReleaseNativeCoverage`
requires current builds for all three platforms. The final check in
`MujoBots/scripts/check-release-build.sh` runs that gate. A local/test jar with
only rebuilt platforms is not a complete cross-platform release.

API 3 adds compiled convex collider geometry/pose queries and indexed entity
contact impulses. Existing dynamics, state, and controller APIs are retained.
See `../docs/entity-collision.md` for the vanilla entity bridge and its limits.

On each build machine:

```bash
bash scripts/setup.sh            # JDK 21 + uv venv with the pinned mujoco wheel
./gradlew test stageNative       # builds, tests and writes native/prebuilt/<os>-<arch>/
```

Copy that `native/prebuilt/<os>-<arch>/` directory to the release checkout, then
run `./gradlew build` there. Check the jar with
`unzip -l build/libs/mujocraft-*.jar 'natives/*'`.

Requirements by platform: CMake >= 3.20, a C++17 compiler, JDK 21 headers and
`uv`. On Linux, without the macOS `.tools/jdk` bundle, set `JAVA_HOME` (or place
a JDK at `.tools/jdk`). The Linux bridge built on Ubuntu 24.04 / GCC 13 only
requires GLIBC 2.14 and GLIBCXX 3.4.21 symbols.

Windows x86_64 is built with MSVC (Visual Studio 2026 / MSVC 14.50 verified) from
Git Bash inside an x64 Native Tools (`vcvars64`) environment; the Gradle `Exec`
tasks call Git Bash explicitly because a bare `bash` resolves to WSL. The `mujoco`
Windows wheel ships `mujoco.dll` without a `mujoco.lib` import library, so
`CMakeLists.txt` generates one from that DLL's export table (`dumpbin /exports`,
`lib /def`); the bridge therefore links exactly the DLL that is packaged. Use a
single-config generator (`CMAKE_GENERATOR=Ninja`, bundled with Visual Studio);
`package-native.py` also accepts the Visual Studio `build/native/Release/` layout.
Both DLLs use the release VC++ runtime (`MSVCP140`, `VCRUNTIME140`, `VCRUNTIME140_1`,
UCRT); the upstream `mujoco.dll` requires it regardless. JDK builds for Windows
(Corretto 21 verified) ship these DLLs in `bin/`, the application directory on the
DLL search path; otherwise the VC++ 2015-2022 x64 redistributable is needed.
`../docs/evidence/windows-x86_64/env.cmd` records the exact build environment.

## Fatal errors and recovery

`JNI_OnLoad` installs process-global error/warning callbacks once. Each MuJoCo
call has its own same-thread `setjmp` boundary and a thread-local message buffer.
The error callback never returns into MuJoCo: it `longjmp`s out of the C call,
then the bridge throws a C++ exception solely within bridge frames and converts
it to Java `NativePhysicsException`. Cleanup uses guarded nonthrowing deleters.
No JNI call, bridge RAII destructor, or Java callback is crossed by the jump.
This follows the pinned 3.8.0 Python binding's `python/mujoco/errors.h:97–110`;
we do not assume the wheel's C frames support C++ exception unwinding.

Per-world reusable `mjSTATE_INTEGRATION` checkpoints retain time, qpos/qvel,
warmstart, controls, forces, histories and other integration inputs. On a failed
step, `PhysicsWorld` resets unfinished native scratch data, restores the last
valid state, selects PGS/sparse (which avoids Newton's sparse Hessian factorization)
and retries integration once without repeating controllers/listeners. A second
failure restores state without forwarding the damaged world, then allocates a
fresh scene from current geometry and surviving state. Controller instances and
histories remain registered. Recovery options persist through recomposition.
Ordinary scenes retain their original options and collision semantics. During
stepping AUTORESET is temporarily disabled: BADQPOS/BADQVEL/BADQACC or invalid
integration output enters the rollback path rather than silently resetting roots
and native time to the model's initial state.

MuJoCo 3.8.0 native mesh CCD can produce finite but physically impossible contact
positions. The captured F10 state had two mesh contacts billions of metres from
both bodies. A second captured failure involved terrain box/mesh contacts at
1.95e10 metres, so every dispatch using that same routine is covered. A process-global wrapper for the generic convex collision routine returns valid contacts
unchanged. It retries only an invalid pair with libccd, using a shallow temporary
model copy with NATIVECCD disabled; shared model options are not mutated. The
conservative bound is an AABB enclosing both geometry bounding spheres, including
margin and floating-point tolerance. A second invalid result raises the same
guarded fatal error. Per-world CONVEX_FALLBACK counts expose this path. The
original failing state passes with normal-sized contacts and unchanged native
clock advancement. This is separate from the PGS fallback for other solver
errors.

Warnings are nonfatal and reported once per kind/world with lifetime counters.
The first recovery logs dimension, participant IDs and state summary and sends
operators a translated message. `-Dmujocraft.failureDump=/absolute/prefix`
captures a first-failure compiled `.mjb` plus raw `mjSTATE_INTEGRATION` `.state`
when at least 3 GB remains; these diagnostic artifacts may contain installed
private robot geometry and must stay local. `-Dmujocraft.profileTicks=true`
enables optional contact/inference/observation timers. These timers are nested
within the control/sync phase timings and must not be added together.

`NativeErrorTest` exercises forced and genuine rank-deficient sparse-Hessian
failures, concurrent world isolation, integration/time rollback and warning
counters. Real server GameTests cover retries, fresh rebuild after repeated
failures, controller preservation, clock continuity and animated terrain.

On the Windows build machine, inside its MSVC x64 Native Tools/Git Bash
environment (JDK 21 and `CMAKE_GENERATOR=Ninja`):

```bash
bash scripts/setup.sh
./gradlew test stageNative --no-daemon --max-workers=1
```

Copy `native/prebuilt/windows-x86_64/` back without altering its manifest, then
run `./gradlew verifyReleaseNativeCoverage --no-daemon --max-workers=1` in the
release checkout. An unchanged old Windows prebuilt cannot satisfy this check.
