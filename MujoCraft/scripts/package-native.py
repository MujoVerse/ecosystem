"""Package the built bridge, matching MuJoCo runtime, and license as resources."""
import importlib.metadata
import hashlib
import pathlib
import platform
import shutil

import mujoco

root = pathlib.Path(__file__).resolve().parents[1]
system = {"Darwin": "macos", "Linux": "linux", "Windows": "windows"}[platform.system()]
arch = {"aarch64": "arm64", "arm64": "arm64", "x86_64": "x86_64", "AMD64": "x86_64"}[platform.machine()]
destination = root / "build/generated/native-resources/natives" / f"{system}-{arch}"
destination.mkdir(parents=True, exist_ok=True)
mjroot = pathlib.Path(mujoco.__file__).parent
patterns = {"macos": "libmujoco.*.dylib", "linux": "libmujoco.so.*", "windows": "mujoco.dll"}
libraries = sorted(mjroot.glob(patterns[system]))
if len(libraries) != 1:
    raise RuntimeError(f"Expected one MuJoCo runtime, got {libraries}")
runtime = libraries[0]
bridge_name = {"macos": "libmujocraft.dylib", "linux": "libmujocraft.so", "windows": "mujocraft.dll"}[system]
# Single-config generators (Makefiles, Ninja) write build/native/<lib>; Visual Studio writes build/native/Release/<lib>.
bridge = next((p for p in (root / "build/native" / bridge_name, root / "build/native/Release" / bridge_name)
               if p.is_file()), None)
if bridge is None:
    raise RuntimeError(f"Built bridge {bridge_name} was not found under build/native")
shutil.copy2(bridge, destination / bridge_name)
shutil.copy2(runtime, destination / runtime.name)
distribution = importlib.metadata.distribution("mujoco")
license_file = next((distribution.locate_file(f) for f in distribution.files or []
                     if str(f).endswith("licenses/LICENSE")), None)
if license_file is None:
    raise RuntimeError("MuJoCo package license was not found")
shutil.copy2(license_file, destination / "LICENSE-MuJoCo.txt")
third_party = next((distribution.locate_file(f) for f in distribution.files or []
                    if str(f).endswith("licenses/LICENSES_THIRD_PARTY.md")), None)
if third_party is None:
    raise RuntimeError("MuJoCo third-party copyright notices were not found")
shutil.copy2(third_party, destination / "LICENSES-MuJoCo-THIRD-PARTY.md")
(destination / "manifest.properties").write_text(
    f"mujoco={runtime.name}\nbridge={bridge_name}\nversion={mujoco.__version__}\nbridgeApi=3\n"
    + "bridgeSourceSha256=" + hashlib.sha256((root/"native/bridge.cpp").read_bytes()
        + (root/"native/CMakeLists.txt").read_bytes()).hexdigest() + "\n", encoding="utf-8"
)
print(f"Packaged MuJoCo {mujoco.__version__} for {system}-{arch}: {destination}")
