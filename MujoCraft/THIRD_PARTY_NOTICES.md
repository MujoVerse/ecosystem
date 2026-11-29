# Third-party notices and provenance

- **MuJoCo** — https://github.com/google-deepmind/mujoco — Apache License 2.0.
  The build bundles the platform-specific MuJoCo shared library with its license.
  Its upstream third-party copyright notices are preserved at
  `natives/<platform>/LICENSES-MuJoCo-THIRD-PARTY.md` inside the mod jar.
- **Fabric Loader / Fabric API** — https://fabricmc.net/ — Apache License 2.0.
  Declared as mod dependencies, not copied into the project source.
- **Valkyrien Skies 2** — https://github.com/ValkyrienSkies/Valkyrien-Skies-2 —
  LGPL-3.0. Architectural reference only; no VS2 source is copied or bundled.
- **Gradle wrapper** — https://gradle.org/ — Apache License 2.0.
- **Create** — https://github.com/Creators-of-Create/Create — MIT.
  Architectural reference only; no Create source is copied or bundled.
- **JBullet 1.0.3 / stack-alloc 1.0.2** —
  https://github.com/stephengold/jbullet and
  https://github.com/stephengold/stack-alloc — Zlib license.
  Bundled as nested jars for convex collision queries; no dynamics integration.
- **javax.vecmath 1.5.2** — GPLv2 with the Classpath exception, as declared in
  the upstream Maven artifact. Bundled unchanged as a nested jar. The complete
  upstream source archive is included under `META-INF/mujocraft-third-party/sources/`;
  notices and license texts are under `META-INF/mujocraft-third-party/licenses/`.
- Minecraft is a Mojang/Microsoft product. Its runtime is obtained by the normal
  development toolchain, not distributed in the MujoCraft mod jar.
