# Third-party assets, models and notices

MujoBots code is licensed under Apache-2.0 (see `LICENSE`). The robot models,
learned controllers, motions and visual assets listed below keep their own terms.
Licence texts that must travel with an asset are bundled next to it inside the jar.

## Robot packs

Booster T2 in the catalogue is a display exhibit made from the BSD-3-Clause booster_assets model. The separate T2 adapter supplies MujoVerse visual assets and integration metadata, without firmware or weights.

G1 uses the GEAR-SONIC encoder/decoder: Licensed by NVIDIA Corporation under the NVIDIA Open Model License. The complete license is in the G1 pack. All 36 source meshes are available under Unitree's BSD-3-Clause license (unitree_mujoco, revision 1eb6642e3f3fdfb7fb13a9794fd6a2dd93ea0e7d); corresponding geometry derivatives retain those terms. The NVIDIA integration and generated motions have separate provenance. The 34 exhibits each include their source and terms. The K1 and T1 packs also include Booster's publicly released Apache-2.0 walking controllers (booster_deploy, 7bb1462e2ac742eba5c01659b815e2e99fbe617f).

## Football

- Physical parameters and resistance follow the team's RoboCup Arena runtime.
- Black-and-white ball texture: the team's original work.

## Runtime libraries

- [ONNX Runtime](https://github.com/microsoft/onnxruntime) Java 1.31.1, MIT License,
  shipped by `mujobots-onnxruntime` (macOS arm64, Linux x64 and Windows x64 natives;
  debug symbols removed). The MujoBots core does not bundle this runtime.
- MuJoCo and its notices ship in the separate MujoCraft jar.
- Minecraft and Fabric API are dependencies, not bundled.

## Policy Robot Packs

- Booster K1/T1 walking and in-walk kick networks: B-Human 2026 code release,
  repository `bhuman/BHumanCodeRelease`, tag `coderelease2026`, commit
  `2e3374ba896da8288607f9a1881b876642fe18b8`. Full unchanged `BHUMAN-LICENSE`
  is bundled in both robot roots, including its copyright, redistribution
  conditions and disclaimer. Condition4 concerns RoboCup competition use.
  This product includes software developed by B-Human (http://www.b-human.de).
  Release motion-training documentation, configs and WalkingEngine authorship
  support attribution of these models to B-Human. Nao Devils' credited whistle
  detector/network is not included. Leading batch metadata is specialized to1;
  no model weights or operators are changed. Observations/actions are independently
  reimplemented from the release source; arms/head hold declared defaults.
  Robot plants, meshes and derived visuals use booster_assets
  `12a97516f57469078707afb587a5f84c1cb110d1`, BSD-3-Clause, Booster Robotics.
- Unitree Go1 joystick policy and feet-only plant modifications:
  google-deepmind/mujoco_playground `66640404324ddfefd0223359a7b15974c22d6d63`,
  Apache-2.0. Its five unchanged STL meshes are imported directly from
  Menagerie unitree_go1 `98a70c569c4c1b6da467a20012f766ee1f8dc521`,
  BSD-3-Clause, Unitree Robotics. Derived visual meshes retain that notice.
- Each pack contains its full license texts and source/file hash provenance.
